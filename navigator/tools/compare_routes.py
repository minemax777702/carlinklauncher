#!/usr/bin/env python3
"""Compare car routes against independently hosted routing engines."""
import argparse
import json
import urllib.parse
import urllib.request


def request(base, path, parameters):
    url = base.rstrip("/") + path + "?" + urllib.parse.urlencode(parameters)
    with urllib.request.urlopen(url, timeout=30) as response:
        return json.load(response)


def compare(valhalla, graphhopper, start, end):
    payload = {
        "locations": [{"lat": p[0], "lon": p[1]} for p in (start, end)],
        "costing": "auto",
        "units": "kilometers",
    }
    trip = request(valhalla, "/route", {"json": json.dumps(payload)})["trip"]
    parameters = [("point", ",".join(map(str, p))) for p in (start, end)]
    parameters.extend([("profile", "car"), ("points_encoded", "false"), ("instructions", "true")])
    route = request(graphhopper, "/route", parameters)["paths"][0]
    return {
        "valhalla": {
            "distance_m": trip["summary"]["length"] * 1000,
            "duration_s": trip["summary"]["time"],
            "instructions": [m["instruction"] for leg in trip["legs"] for m in leg.get("maneuvers", [])],
        },
        "graphhopper": {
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
    args = parser.parse_args()
    print(json.dumps(compare(args.valhalla, args.graphhopper, args.start, args.end), ensure_ascii=False, indent=2))
