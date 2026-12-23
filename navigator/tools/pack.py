#!/usr/bin/env python3
"""Build a bounded city offline package from an OSM XML extract (not a planet file)."""
import argparse
import collections
import json
import math
import pathlib
import sqlite3
import struct
import tempfile
import xml.etree.ElementTree as ET
import zipfile

SPEED = dict(motorway=100, trunk=80, primary=60, secondary=50, tertiary=40,
             residential=30, unclassified=30, living_street=15, service=15,
             motorway_link=40, trunk_link=40, primary_link=30, secondary_link=30,
             tertiary_link=25)
MAX_NODES = 1_000_000
MAX_EDGES = 4_000_000

def distance(a, b):
    lat1, lon1, lat2, lon2 = map(math.radians, (*a, *b))
    h = math.sin((lat2-lat1)/2)**2 + math.cos(lat1)*math.cos(lat2)*math.sin((lon2-lon1)/2)**2
    return 12742000 * math.asin(math.sqrt(min(1, h)))

def tags(element):
    return {t.attrib['k']: t.attrib['v'] for t in element.findall('tag')}

def elements(path):
    root = None
    for event, elem in ET.iterparse(path, events=('start', 'end')):
        if root is None:
            root = elem
        if event == 'end' and elem.tag in ('node', 'way', 'relation'):
            yield elem
            root.remove(elem)

def addr(t):
    street = t.get('addr:street') or t.get('addr:place')
    if street and t.get('addr:housenumber'):
        return ', '.join(filter(None, (t.get('addr:city'), street, t['addr:housenumber'])))
    return t.get('name') if t.get('place') or t.get('amenity') or t.get('shop') else None

def build(source, destination):
    points, ways, relations, addresses = {}, {}, [], []
    blocked_nodes = set()
    for elem in elements(source):
        t = tags(elem)
        if elem.tag == 'node':
            p = (float(elem.attrib['lat']), float(elem.attrib['lon']))
            node_id = int(elem.attrib['id'])
            points[node_id] = p
            access = t.get('motorcar', t.get('motor_vehicle', t.get('vehicle', t.get('access', ''))))
            if access in ('no', 'private') or (t.get('barrier') in ('bollard', 'block', 'cycle_barrier', 'bus_trap', 'jersey_barrier') and access not in ('yes', 'permissive', 'designated')):
                blocked_nodes.add(node_id)
            if addr(t):
                addresses.append((addr(t), *p))
        elif elem.tag == 'way':
            refs = [int(x.attrib['ref']) for x in elem.findall('nd')]
            if len(refs) >= 2:
                ways[int(elem.attrib['id'])] = (refs, t)
        elif t.get('type') == 'restriction' and 'motorcar' not in t.get('except', '').split(';') and 'motor_vehicle' not in t.get('except', '').split(';'):
            relations.append(([(x.attrib['role'], x.attrib['type'], int(x.attrib['ref'])) for x in elem.findall('member')],t))
    ids, edges, features = {}, collections.defaultdict(list), []
    for refs, t in ways.values():
        refs = [n for n in refs if n in points] if all(n in points for n in refs) else []
        if not refs:
            continue
        coords = [[points[n][1], points[n][0]] for n in refs]
        if addr(t):
            addresses.append((addr(t), sum(points[n][0] for n in refs)/len(refs), sum(points[n][1] for n in refs)/len(refs)))
        kind = t.get('highway')
        if kind or t.get('waterway') or t.get('building') or t.get('landuse') or t.get('natural'):
            area = refs[0] == refs[-1] and len(refs) >= 4 and not kind and not t.get('waterway')
            features.append({'type':'Feature','properties':{'kind': 'area' if area else 'road' if kind else 'water'},
                             'geometry':{'type':'Polygon' if area else 'LineString','coordinates':[coords] if area else coords}})
        access = t.get('motorcar', t.get('motor_vehicle', t.get('vehicle', t.get('access', 'yes'))))
        if kind not in SPEED or access in ('no','private','destination','customers','delivery') or t.get('area')=='yes':
            continue
        speed = SPEED[kind]
        try:
            speed = min(speed, max(5, int(t.get('maxspeed', speed))))
        except ValueError:
            pass
        direction = t.get('oneway:motorcar', t.get('oneway:motor_vehicle', t.get('oneway:vehicle', t.get('oneway', 'yes' if t.get('junction') in ('roundabout', 'circular') or kind=='motorway' else 'no'))))
        if direction in ('reversible', 'alternating'):
            continue
        forward = t.get('motorcar:forward', t.get('motor_vehicle:forward', t.get('vehicle:forward', t.get('access:forward', 'yes'))))
        backward = t.get('motorcar:backward', t.get('motor_vehicle:backward', t.get('vehicle:backward', t.get('access:backward', 'yes'))))
        for a,b in zip(refs,refs[1:]):
            if a==b or a in blocked_nodes or b in blocked_nodes:
                continue
            for n in (a,b):
                if n not in ids:
                    ids[n]=len(ids)
            cost=max(1, round(distance(points[a],points[b])*3600/speed))
            if direction not in ('-1', 'reverse') and forward not in ('no', 'private'):
                edges[ids[a]].append((ids[b],cost))
            if direction not in ('yes','1','true') and backward not in ('no', 'private'):
                edges[ids[b]].append((ids[a],cost))
    rules=set()
    for members,t in relations:
        fr=[i for r,k,i in members if r=='from' and k=='way']
        to=[i for r,k,i in members if r=='to' and k=='way']
        via=[i for r,k,i in members if r=='via' and k=='node']
        mode=t.get('restriction:motorcar',t.get('restriction:motor_vehicle',t.get('restriction:vehicle',t.get('restriction',''))))
        if len(fr)!=1 or len(to)!=1 or len(via)!=1 or not mode.startswith(('no_','only_')):
            continue
        v=via[0]
        if v not in ids or fr[0] not in ways or to[0] not in ways:
            continue
        def adjacent(w):
            refs=ways[w][0]
            return {ids[n] for a,b in zip(refs,refs[1:]) for n in ([a] if b==v else [b] if a==v else []) if n in ids}
        for a in adjacent(fr[0]):
            for b in adjacent(to[0]):
                if any(x==ids[v] for x,_ in edges[a]) and any(x==b for x,_ in edges[ids[v]]):
                    rules.add((a,ids[v],b,int(mode.startswith('only_'))))
    count=sum(map(len,edges.values()))
    if not ids or len(ids)>MAX_NODES or count>MAX_EDGES:
        raise ValueError('Extract is empty or too large; choose a smaller region')
    with tempfile.TemporaryDirectory() as temp:
        path=pathlib.Path(temp)
        with (path/'graph.bin').open('wb') as f:
            f.write(b'CLNAV001'+struct.pack('<III',len(ids),count,len(rules)))
            for n in ids:
                f.write(struct.pack('<ii',*(round(x*1e7) for x in points[n])))
            offset=0
            for i in range(len(ids)):
                f.write(struct.pack('<I',offset)); offset+=len(edges[i])
            f.write(struct.pack('<I',offset))
            for i in range(len(ids)):
                for edge in edges[i]:
                    f.write(struct.pack('<II',*edge))
            for rule in sorted(rules):
                f.write(struct.pack('<IIII',*rule))
        (path/'map.geojson').write_text(json.dumps({'type':'FeatureCollection','features':features},ensure_ascii=False,separators=(',',':')),encoding='utf-8')
        if (path/'map.geojson').stat().st_size>16*1024*1024:
            raise ValueError('Map exceeds 16 MiB; choose a smaller region')
        with sqlite3.connect(path/'addresses.sqlite') as db:
            db.execute('CREATE TABLE addresses (label TEXT NOT NULL, normalized TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL)')
            db.executemany('INSERT INTO addresses VALUES(?,?,?,?)',[(a,a.lower(),lat,lon) for a,lat,lon in addresses])
            db.execute('CREATE INDEX address_name ON addresses(normalized)')
            db.commit()
        with zipfile.ZipFile(destination,'w',zipfile.ZIP_DEFLATED) as z:
            for name in ('graph.bin','map.geojson','addresses.sqlite'):
                z.write(path/name,name)
    print(f'{len(ids)} nodes, {count} directed edges, {len(addresses)} addresses')

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('osm',type=pathlib.Path)
    parser.add_argument('output',type=pathlib.Path)
    args=parser.parse_args()
    build(args.osm,args.output)
