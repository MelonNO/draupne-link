"""Turns the Xbox controller FBX (the pilot's model, used with its owner's permission - THIRD-PARTY.md) into DRAUPNE's
pad model for the rover calibration's picture: model/xbox-pad.bin.gz (gzip, big-endian as Java's DataInputStream reads
it): 'XBP1', part count, each part's name (UTF), vertex count, per vertex x y z float32 (the pad's axes: x right, y up -
towards the bumpers, z out of the face; centred, the pad 1.0 wide), triangle count, per triangle three vertex indices
uint16 and its part byte. No textures: each part is coloured by the app, lit and tinted when it is used.

Pure Python (no numpy, no Blender): fbx_binary.py reads binary FBX 7.x. Each piece (a connected set of faces) of each
mesh is given to a control by where it sits: A B X Y, the bumpers and triggers, the sticks, the D-pad's arms, VIEW,
MENU, the Xbox and share buttons, the body; the rest is drawn as the body's detail. Thinned by vertex clustering per part.

python export_xbox_pad.py "<path to Xbox Controller.fbx>" src/main/resources/model"""
import sys, os, math, struct, gzip
from fbx_binary import read

src, dst = sys.argv[1], sys.argv[2]
CELL = float(sys.argv[3]) if len(sys.argv) > 3 else 0.42  # clustering grid, in the FBX's units (the pad is ~46 wide)

PARTS = ["BODY", "A", "B", "X", "Y", "LB", "RB", "LT", "RT", "LSTICK", "RSTICK", "DUP", "DDOWN", "DLEFT", "DRIGHT",
         "VIEW", "MENU", "GUIDE", "SHARE", "DETAIL"]
P = {n: i for i, n in enumerate(PARTS)}
FACE = {"X": (11.34, 36.88), "A": (15.42, 33.08), "Y": (15.35, 40.35), "B": (19.54, 36.36)}
LSTICK, RSTICK, DPAD = (-14.54, 37.5), (7.31, 29.0), (-7.42, 28.2)

ver, top = read(src)
objs = [t for t in top if t[0] == 'Objects'][0][2]
conns = [t for t in top if t[0] == 'Connections'][0][2]
geo = {k[1][0]: k for k in objs if k[0] == 'Geometry'}
mod = {k[1][0]: k for k in objs if k[0] == 'Model'}
g2m = {c[1][1]: c[1][2] for c in conns if c[1][0] == 'OO' and c[1][1] in geo and c[1][2] in mod}


def props70(node):
    out = {}
    for k in node[2]:
        if k[0] == 'Properties70':
            for p in k[2]:
                out[p[1][0]] = p[1][4:]
    return out


def matrix(rx, ry, rz):
    rx, ry, rz = map(math.radians, (rx, ry, rz))
    cx, sx, cy, sy, cz, sz = math.cos(rx), math.sin(rx), math.cos(ry), math.sin(ry), math.cos(rz), math.sin(rz)
    X = [[1, 0, 0], [0, cx, -sx], [0, sx, cx]]
    Y = [[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]]
    Z = [[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]]
    mm = lambda A, B: [[sum(A[i][k] * B[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
    return mm(Z, mm(Y, X))


def near(c, points, within):
    best, d = None, within
    for name, (px, py) in points.items():
        dd = math.hypot(c[0] - px, c[1] - py)
        if dd < d:
            best, d = name, dd
    return best


def part_of(mesh, c, size):
    """The control a piece belongs to, by its mesh and where its centre c (x, y, z) sits."""
    x, y, z = c
    if mesh.startswith(("Circle.002", "Circle.009", "Text")):
        return near(c, FACE, 3.0) or "DETAIL"
    if mesh.startswith("Circle.003"):
        return "SHARE" if abs(x) < 1.5 else "VIEW" if x < 0 else "MENU"
    if mesh.startswith("Circle.004"):
        return "GUIDE"
    if mesh.startswith(("Cube.002", "Cube.005", "Circle.010")):
        return near(c, {"LSTICK": LSTICK, "RSTICK": RSTICK}, 6.5) or "DETAIL"
    if mesh.startswith("Cylinder"):
        dx, dy = x - DPAD[0], y - DPAD[1]
        if math.hypot(dx, dy) < 1.4 or abs(dx) > 1.4 and abs(dy) > 1.4:
            return "DETAIL"  # the dish and its middle, and the four diagonal pieces between the arms
        if abs(dy) >= abs(dx):
            return "DUP" if dy > 0 else "DDOWN"
        return "DRIGHT" if dx > 0 else "DLEFT"
    if mesh.startswith("Cube.003"):
        if abs(x) > 8 and z < -6:
            return "RT" if x > 0 else "LT"
        if abs(x) > 8:
            return "RB" if x > 0 else "LB"
        return "BODY"
    if mesh.startswith(("Circle.011", "Plane.001")):
        return "BODY"
    return "DETAIL"


verts, tris = [], []  # tris: (a, b, c, part)
for gid, g in geo.items():
    m = mod[g2m[gid]]
    name = m[1][1].split('\x00')[0]
    p = props70(m)
    t = p.get('Lcl Translation', [0, 0, 0])
    r = p.get('Lcl Rotation', [0, 0, 0])
    s = p.get('Lcl Scaling', [1, 1, 1])
    R = matrix(*r)
    v = [c for c in g[2] if c[0] == 'Vertices'][0][1][0]
    w = []
    for i in range(0, len(v), 3):
        x, y, z = v[i] * s[0], v[i + 1] * s[1], v[i + 2] * s[2]
        w.append((R[0][0] * x + R[0][1] * y + R[0][2] * z + t[0], R[1][0] * x + R[1][1] * y + R[1][2] * z + t[1],
                  R[2][0] * x + R[2][1] * y + R[2][2] * z + t[2]))
    pv = [c for c in g[2] if c[0] == 'PolygonVertexIndex'][0][1][0]
    polys, poly = [], []
    for i in pv:
        poly.append(i if i >= 0 else ~i)
        if i < 0:
            polys.append(poly)
            poly = []
    parent = list(range(len(w)))

    def f(a):
        while parent[a] != a:
            parent[a] = parent[parent[a]]
            a = parent[a]
        return a

    for q in polys:
        for k in q[1:]:
            a, b = f(q[0]), f(k)
            if a != b:
                parent[a] = b
    comp_pts = {}
    for i in range(len(w)):
        comp_pts.setdefault(f(i), []).append(i)
    comp_part = {}
    for root, idx in comp_pts.items():
        mn = [min(w[i][k] for i in idx) for k in range(3)]
        mx = [max(w[i][k] for i in idx) for k in range(3)]
        c = [(mn[k] + mx[k]) / 2 for k in range(3)]
        comp_part[root] = P[part_of(name, c, [mx[k] - mn[k] for k in range(3)])]
    base = len(verts)
    verts.extend(w)
    for q in polys:
        part = comp_part[f(q[0])]
        for k in range(1, len(q) - 1):
            tris.append((base + q[0], base + q[k], base + q[k + 1], part))

# thinned: per part, every vertex snapped to a grid cell's average; triangles that fold to a line dropped
cells, out_v, remap = {}, [], {}
for a, b, c, part in tris:
    for i in (a, b, c):
        if (i, part) in remap:
            continue
        x, y, z = verts[i]
        key = (part, round(x / CELL), round(y / CELL), round(z / CELL))
        if key not in cells:
            cells[key] = [0.0, 0.0, 0.0, 0]
        acc = cells[key]
        acc[0] += x; acc[1] += y; acc[2] += z; acc[3] += 1
        remap[(i, part)] = key
keys = list(cells)
index = {k: n for n, k in enumerate(keys)}
for k in keys:
    acc = cells[k]
    out_v.append((acc[0] / acc[3], acc[1] / acc[3], acc[2] / acc[3]))
seen, out_t = set(), []
for a, b, c, part in tris:
    ia, ib, ic = index[remap[(a, part)]], index[remap[(b, part)]], index[remap[(c, part)]]
    if ia == ib or ib == ic or ia == ic:
        continue
    key = (min(ia, ib, ic), max(ia, ib, ic), ia + ib + ic, part)
    if key in seen:
        continue
    seen.add(key)
    out_t.append((ia, ib, ic, part))
assert len(out_v) < 65536, len(out_v)

# the pad's axes: x right, y up (towards the bumpers), z out of the face; centred, 1.0 wide
xs = [v[0] for v in out_v]; ys = [v[1] for v in out_v]; zs = [v[2] for v in out_v]
cx, cy, cz = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, (min(zs) + max(zs)) / 2
scale = 1.0 / (max(xs) - min(xs))
os.makedirs(dst, exist_ok=True)
with gzip.open(os.path.join(dst, "xbox-pad.bin.gz"), "wb", compresslevel=9) as o:
    o.write(b"XBP1")
    o.write(struct.pack(">i", len(PARTS)))
    for n in PARTS:
        b = n.encode("utf-8")
        o.write(struct.pack(">H", len(b)) + b)
    o.write(struct.pack(">i", len(out_v)))
    for x, y, z in out_v:
        o.write(struct.pack(">fff", (x - cx) * scale, (y - cy) * scale, (z - cz) * scale))
    o.write(struct.pack(">i", len(out_t)))
    for a, b, c, part in out_t:
        o.write(struct.pack(">HHHB", a, b, c, part))
counts = {}
for t in out_t:
    counts[PARTS[t[3]]] = counts.get(PARTS[t[3]], 0) + 1
print("from", len(verts), "vertices,", len(tris), "triangles to", len(out_v), "and", len(out_t), "; per part", counts)
