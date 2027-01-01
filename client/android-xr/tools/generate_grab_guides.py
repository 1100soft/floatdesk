#!/usr/bin/env python3
"""Generate the native glTF model of the outline around a grabbed screen (no input components).

All parts are nodes of one model, because the app may only make one instance of it. The order of the
nodes is fixed by `GrabOutlines.kt`: 24 edges, a point at each pinch, a point at each held place.
"""
import json
import math
from pathlib import Path
import struct

EDGES = 24
CYAN, VIOLET = [.15, .95, 1, 1], [.68, .34, 1, 1]
out = Path(__file__).parents[1] / 'app/src/main/assets/grab-guides/grab-outline.glb'


def write(shapes, materials, meshes, nodes):
    """Write shapes (vertices, normals, indices), colors, meshes (shape, material) and node meshes."""
    data = b''
    views, accessors = [], []
    for vertices, normals, indices in shapes:
        for values, kind, target in ((vertices, 'VEC3', 34962), (normals, 'VEC3', 34962), (indices, 'SCALAR', 34963)):
            packed = (struct.pack('<%dH' % len(values), *values) if kind == 'SCALAR'
                      else struct.pack('<%df' % (len(values) * 3), *(x for v in values for x in v)))
            views.append({'buffer': 0, 'byteOffset': len(data), 'byteLength': len(packed), 'target': target})
            accessor = {'bufferView': len(accessors), 'componentType': 5123 if kind == 'SCALAR' else 5126, 'count': len(values), 'type': kind}
            if values is vertices:
                accessor['min'] = [min(v[i] for v in vertices) for i in range(3)]
                accessor['max'] = [max(v[i] for v in vertices) for i in range(3)]
            accessors.append(accessor)
            data += packed + b'\0' * (-len(packed) % 4)
    doc = {
        'asset': {'version': '2.0', 'generator': 'Floatdesk grab guide generator'},
        'extensionsUsed': ['KHR_materials_unlit'],
        'scene': 0, 'scenes': [{'nodes': list(range(len(nodes)))}],
        'nodes': [{'mesh': mesh, 'name': f'part-{i}'} for i, mesh in enumerate(nodes)],
        'meshes': [{'primitives': [{'attributes': {'POSITION': shape * 3, 'NORMAL': shape * 3 + 1}, 'indices': shape * 3 + 2, 'material': material}]} for shape, material in meshes],
        'materials': [{'extensions': {'KHR_materials_unlit': {}}, 'pbrMetallicRoughness': {'baseColorFactor': color, 'metallicFactor': 0, 'roughnessFactor': 1}, 'doubleSided': True} for color in materials],
        'buffers': [{'byteLength': len(data)}], 'bufferViews': views, 'accessors': accessors,
    }
    encoded = json.dumps(doc, separators=(',', ':')).encode()
    encoded += b' ' * (-len(encoded) % 4)
    out.write_bytes(struct.pack('<III', 0x46546c67, 2, 12 + 8 + len(encoded) + 8 + len(data))
                    + struct.pack('<II', len(encoded), 0x4e4f534a) + encoded
                    + struct.pack('<II', len(data), 0x004e4942) + data)


# A centered unit box; the mesh node scales it into a thin beam.
cube = [(x,y,z) for x in (-.5,.5) for y in (-.5,.5) for z in (-.5,.5)]
faces = [(0,1,3,2),(4,6,7,5),(0,4,5,1),(2,3,7,6),(0,2,6,4),(1,5,7,3)]
face_normals = [(-1,0,0),(1,0,0),(0,-1,0),(0,1,0),(0,0,-1),(0,0,1)]
vertices=[]; normals=[]; indices=[]
for face,normal in zip(faces,face_normals):
    i=len(vertices); vertices.extend(cube[x] for x in face); normals.extend([normal]*4)
    indices.extend([i,i+1,i+2,i,i+2,i+3])
sphere=[]; tri=[]
for row in range(9):
    phi=math.pi*row/8
    for col in range(17):
        theta=math.tau*col/16
        sphere.append((math.sin(phi)*math.cos(theta),math.cos(phi),math.sin(phi)*math.sin(theta)))
for row in range(8):
    for col in range(16):
        a=row*17+col; b=a+17; tri.extend([a,b,a+1,a+1,b,b+1])

# Meshes: a cyan edge, and points for the left and right hand.
write([(vertices, normals, indices), (sphere, sphere, tri)], [CYAN, VIOLET], [(0, 0), (1, 0), (1, 1)], [0] * EDGES + [1, 2] * 2)
