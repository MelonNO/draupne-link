"""Turns the Xbox controller FBX (the pilot's model, used with its owner's permission - THIRD-PARTY.md) into DRAUPNE's
pad model for the rover calibration (round 4: drawn as the TX16S is, by PadRender): model/xbox-pad-mesh.bin.gz (gzip,
big-endian as Java's DataInputStream reads it): 'PXM1', part count; each part: its name (UTF), vertex count, per vertex
x y z float32 (cm, the pad's own frame as the TX16S's: x right, y up - towards the bumpers -, z out of the face; centred,
20 cm wide, the face's front at z 0), per vertex a normal (int8 x 3; per part, smooth within 40 degrees, a sharper edge
kept hard), triangle count, three vertex indices each (uint16; int32 for a part of 65536 vertices or more). No
textures: PadRender gives each part its material.

Pure Python (no numpy, no Blender): fbx_binary.py reads binary FBX 7.x. Each piece (a connected set of faces) of each
mesh is given to a control by where it sits: A B X Y, the bumpers and triggers, the sticks, the D-pad's arms, VIEW,
MENU, the Xbox and share buttons, the body; the rest is drawn as the body's detail. Thinned by vertex clustering per part.

python export_xbox_pad.py "<path to Xbox Controller.fbx>" src/main/resources/model"""
import sys, os, math, struct, gzip
from fbx_binary import read

src, dst = sys.argv[1], sys.argv[2]
CELL = float(sys.argv[3]) if len(sys.argv) > 3 else 0.12  # clustering grid, in the FBX's units (the pad is ~46 wide)

PARTS = ["BODY", "A", "B", "X", "Y", "LB", "RB", "LT", "RT", "LSTICK", "RSTICK", "DUP", "DDOWN", "DLEFT", "DRIGHT",
         "VIEW", "MENU", "GUIDE", "SHARE", "DETAIL", "GRIPS", "LWELL", "RWELL", "A_TXT", "B_TXT", "X_TXT", "Y_TXT",
         "A_RING", "B_RING", "X_RING", "Y_RING", "DPAD", "DCROSS"]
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
    if mesh.startswith("Circle.002"):
        return near(c, FACE, 3.0) or "DETAIL"
    if mesh.startswith("Text"):
        b = near(c, FACE, 3.0)
        return b + "_TXT" if b else "DETAIL"
    if mesh.startswith("Circle.009"):
        b = near(c, FACE, 3.0)
        return b + "_RING" if b else "DETAIL"
    if mesh.startswith("Circle.003"):
        return "SHARE" if abs(x) < 1.5 else "VIEW" if x < 0 else "MENU"
    if mesh.startswith("Circle.004"):
        return "GUIDE"
    if mesh.startswith(("Cube.002", "Cube.005")):
        return near(c, {"LSTICK": LSTICK, "RSTICK": RSTICK}, 6.5) or "DETAIL"
    if mesh.startswith("Circle.010"):
        return near(c, {"LWELL": LSTICK, "RWELL": RSTICK}, 6.5) or "DETAIL"
    if mesh.startswith("Cylinder"):
        dx, dy = x - DPAD[0], y - DPAD[1]
        if math.hypot(dx, dy) < 1.4:
            return "DCROSS"  # the cross's middle
        if abs(dx) > 1.4 and abs(dy) > 1.4:
            return "DPAD"  # the four diagonal pieces between the arms: they rock with it
        if abs(dy) >= abs(dx):
            return "DUP" if dy > 0 else "DDOWN"
        return "DRIGHT" if dx > 0 else "DLEFT"
    if mesh.startswith("Cube.003"):
        if abs(x) > 8 and z < -6:
            return "RT" if x > 0 else "LT"
        if abs(x) > 8:
            return "RB" if x > 0 else "LB"
        return "BODY"
    if mesh.startswith("Circle.011"):
        return "BODY"
    if mesh.startswith("Plane.001"):
        return "GRIPS"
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
        cell = CELL if PARTS[part] in ("BODY", "GRIPS", "DETAIL") else CELL / 4  # the small parts kept fine
        key = (part, round(x / cell), round(y / cell), round(z / cell))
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

# the pad's own frame, as the TX16S's (cm, x right, y up - towards the bumpers -, z out of the face): the FBX's pad is
# tipped forward by its face's slope (the four face buttons' plane), turned back here; centred, WIDTH_CM wide
WIDTH_CM = 20.0
a = math.atan2(3.33, 7.27)  # the face's tilt: Y (top button) lies 3.33 lower than A over 7.27 up the face
ca, sa = math.cos(a), math.sin(a)
fr = [(x, y * ca - z * sa, y * sa + z * ca) for x, y, z in out_v]
xs = [v[0] for v in fr]; ys = [v[1] for v in fr]; zs = [v[2] for v in fr]
cx, cy, cz = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, max(zs)
scale = WIDTH_CM / (max(xs) - min(xs))
fr = [((x - cx) * scale, (y - cy) * scale, (z - cz) * scale) for x, y, z in fr]

# the letters lie under their caps' domes in the model (its texture showed them): laid onto the cap, just above it
for letter in ("A", "B", "X", "Y"):
    li, ci = PARTS.index(letter + "_TXT"), PARTS.index(letter)
    cap = {v for t in out_t if t[3] == ci for v in t[:3]}
    lv = {v for t in out_t if t[3] == li for v in t[:3]}
    capv = [fr[v] for v in cap]
    for v in lv:
        x, y, z = fr[v]
        near = [q[2] for q in capv if (q[0] - x) ** 2 + (q[1] - y) ** 2 < 0.18 ** 2]
        top = max(near) if near else max(q[2] for q in capv)
        fr[v] = (x, y, max(z, top + 0.012))


def unit(v):
    l = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    return (v[0] / l, v[1] / l, v[2] / l) if l > 1e-12 else (0.0, 0.0, 1.0)


CREASE = math.cos(math.radians(40))  # faces meeting more sharply than this keep their own normals (a hard edge)
os.makedirs(dst, exist_ok=True)
with gzip.open(os.path.join(dst, "xbox-pad-mesh.bin.gz"), "wb", compresslevel=9) as o:
    o.write(b"PXM1")
    used = [pi for pi in range(len(PARTS)) if any(t[3] == pi for t in out_t)]
    o.write(struct.pack(">i", len(used)))
    total_v = total_t = 0
    for pi in used:
        tris_p = [t for t in out_t if t[3] == pi]
        fn = []  # each face's normal (area weighted)
        for a_, b_, c_, _ in tris_p:
            A, B, C = fr[a_], fr[b_], fr[c_]
            u = (B[0] - A[0], B[1] - A[1], B[2] - A[2]); w = (C[0] - A[0], C[1] - A[1], C[2] - A[2])
            fn.append((u[1] * w[2] - u[2] * w[1], u[2] * w[0] - u[0] * w[2], u[0] * w[1] - u[1] * w[0]))
        faces_of = {}
        for f, (a_, b_, c_, _) in enumerate(tris_p):
            for v in (a_, b_, c_):
                faces_of.setdefault(v, []).append(f)
        verts_p, norms_p, index = [], [], {}
        tri_out = []
        for f, (a_, b_, c_, _) in enumerate(tris_p):
            nf = unit(fn[f])
            corner = []
            for v in (a_, b_, c_):
                acc = [0.0, 0.0, 0.0]
                for g in faces_of[v]:
                    ng = unit(fn[g])
                    if ng[0] * nf[0] + ng[1] * nf[1] + ng[2] * nf[2] >= CREASE:
                        acc[0] += fn[g][0]; acc[1] += fn[g][1]; acc[2] += fn[g][2]
                n = unit(acc)
                key = (v, round(n[0], 2), round(n[1], 2), round(n[2], 2))
                if key not in index:
                    index[key] = len(verts_p)
                    verts_p.append(fr[v])
                    norms_p.append(n)
                corner.append(index[key])
            tri_out.append(corner)
        name = PARTS[pi].encode("utf-8")
        o.write(struct.pack(">H", len(name)) + name)
        o.write(struct.pack(">i", len(verts_p)))
        for x, y, z in verts_p:
            o.write(struct.pack(">fff", x, y, z))
        for n in norms_p:
            o.write(struct.pack(">bbb", *[max(-127, min(127, int(round(c * 127)))) for c in n]))
        o.write(struct.pack(">i", len(tri_out)))
        wide = len(verts_p) >= 65536
        for t in tri_out:
            o.write(struct.pack(">iii" if wide else ">HHH", *t))
        total_v += len(verts_p); total_t += len(tri_out)
print("from", len(verts), "vertices,", len(tris), "triangles to", total_v, "and", total_t, "in", len(used), "parts")
