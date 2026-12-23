#!/usr/bin/env python3
"""Compare car routes against independently hosted routing engines."""
import argparse
import json
import math
import urllib.parse
import urllib.request


def request(base, path, parameters):
    url = base.rstrip("/") + path + "?" + urllib.parse.urlencode(parameters)
    with urllib.request.urlopen(url, timeout=30) as response:
        return json.load(response)


def decode_shape(encoded):
    coordinates = []
    position = latitude = longitude = 0
    while position < len(encoded):
        values = []
        for _ in range(2):
            value = shift = 0
            while True:
                byte = ord(encoded[position]) - 63
                position += 1
                value |= (byte & 31) << shift
                shift += 5
                if byte < 32:
                    break
            values.append(~(value >> 1) if value & 1 else value >> 1)
        latitude += values[0]
        longitude += values[1]
        coordinates.append([latitude / 1e6, longitude / 1e6])
    return coordinates


def distance_to_segment(point, start, end):
    scale = math.cos(math.radians(point[0]))
    x, y = (end[1] - start[1]) * scale, end[0] - start[0]
    px, py = (point[1] - start[1]) * scale, point[0] - start[0]
    length = x*x + y*y
    fraction = max(0, min(1, (px*x + py*y) / length)) if length else 0
    return math.hypot(px - fraction*x, py - fraction*y) * 111195


def check_exclusions(points, exclusions):
    if len(points) < 2:
        raise ValueError("Route geometry is missing")
    violations = []
    for exclusion in exclusions:
        distance = min(distance_to_segment(exclusion["point"], a, b)
                       for a, b in zip(points, points[1:]))
        if distance <= exclusion["radius_m"]:
            violations.append({"name": exclusion["name"], "distance_m": distance})
    return violations


def compare(valhalla, graphhopper, start, end, exclusions=()):
    payload = {
        "locations": [{"lat": p[0], "lon": p[1]} for p in (start, end)],
        "costing": "auto",
        "units": "kilometers",
    }
    trip = request(valhalla, "/route", {"json": json.dumps(payload)})["trip"]
    parameters = [("point", ",".join(map(str, p))) for p in (start, end)]
    parameters.extend([("profile", "car"), ("points_encoded", "false"), ("instructions", "true")])
    route = request(graphhopper, "/route", parameters)["paths"][0]
    valhalla_points = [point for leg in trip["legs"] for point in decode_shape(leg["shape"])]
    graphhopper_points = [[p[1], p[0]] for p in route["points"]["coordinates"]]
    return {
        "valhalla": {
            "violations": check_exclusions(valhalla_points, exclusions),
            "distance_m": trip["summary"]["length"] * 1000,
            "duration_s": trip["summary"]["time"],
            "instructions": [m["instruction"] for leg in trip["legs"] for m in leg.get("maneuvers", [])],
        },
        "graphhopper": {
            "violations": check_exclusions(graphhopper_points, exclusions),
            "distance_m": route["distance"],
            "duration_s": route["time"] / 1000,
            "instructions": [m["text"] for m in route.get("instructions", [])],
        },
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--valhalla", required=True)
    parser.add_argument("--graphhopper", required=True)
    parser.add_argument("--start", nargs=2, type=float, required=True, metavar=("LAT", "LON"))
    parser.add_argument("--end", nargs=2, type=float, required=True, metavar=("LAT", "LON"))
    parser.add_argument("--exclusions", help="JSON array of named exclusion points and radii in meters")
    args = parser.parse_args()
    exclusions = []
    if args.exclusions:
        with open(args.exclusions, encoding="utf-8") as source:
            exclusions = json.load(source)
        for exclusion in exclusions:
            if not math.isfinite(exclusion["radius_m"]) or exclusion["radius_m"] <= 0:
                parser.error("Exclusion radius must be positive and finite")
    result = compare(args.valhalla, args.graphhopper, args.start, args.end, exclusions)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(1 if any(engine["violations"] for engine in result.values()) else 0)
