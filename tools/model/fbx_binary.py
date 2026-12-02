"""Reads a binary FBX (7.x, as Blender exports it): its nodes as (name, properties, children); arrays unpacked (zlib).
Pure Python. Used by export_xbox_pad.py."""
import struct, zlib, sys
def read(path):
    b = open(path, 'rb').read()
    assert b[:20] == b'Kaydara FBX Binary  '
    ver = struct.unpack_from('<I', b, 23)[0]
    wide = ver >= 7500
    def node(o):
        if wide:
            end, nprops, plen = struct.unpack_from('<QQQ', b, o); o += 24
        else:
            end, nprops, plen = struct.unpack_from('<III', b, o); o += 12
        nl = b[o]; o += 1
        if end == 0: return None, o
        name = b[o:o+nl].decode('latin1'); o += nl
        props = []
        for _ in range(nprops):
            t = chr(b[o]); o += 1
            if t == 'Y': props.append(struct.unpack_from('<h', b, o)[0]); o += 2
            elif t == 'C': props.append(bool(b[o])); o += 1
            elif t == 'I': props.append(struct.unpack_from('<i', b, o)[0]); o += 4
            elif t == 'F': props.append(struct.unpack_from('<f', b, o)[0]); o += 4
            elif t == 'D': props.append(struct.unpack_from('<d', b, o)[0]); o += 8
            elif t == 'L': props.append(struct.unpack_from('<q', b, o)[0]); o += 8
            elif t in 'fdlib':
                n, enc, cl = struct.unpack_from('<III', b, o); o += 12
                raw = b[o:o+cl]; o += cl
                if enc == 1: raw = zlib.decompress(raw)
                fmt = {'f':'f','d':'d','l':'q','i':'i','b':'?'}[t]
                props.append(list(struct.unpack('<%d%s' % (n, fmt), raw)))
            elif t in 'SR':
                n = struct.unpack_from('<I', b, o)[0]; o += 4
                v = b[o:o+n]; o += n
                props.append(v.decode('latin1') if t == 'S' else v)
            else: raise ValueError(t)
        kids = []
        while o < end:
            k, o2 = node(o)
            o = o2
            if k is None: break
            kids.append(k)
        return (name, props, kids), end
    o = 27; top = []
    while o < len(b) - 13:
        n, o = node(o)
        if n is None: break
        top.append(n)
    return ver, top
if __name__ == '__main__':
    ver, top = read(sys.argv[1])
    print('version', ver, [t[0] for t in top])
    objs = [t for t in top if t[0] == 'Objects'][0][2]
    from collections import Counter
    print(Counter(k[0] for k in objs))
    for k in objs:
        if k[0] == 'Model': print('Model', k[1][0], k[1][1].split('\x00')[0], k[1][2])
        if k[0] == 'Geometry':
            v = [c for c in k[2] if c[0] == 'Vertices']
            pv = [c for c in k[2] if c[0] == 'PolygonVertexIndex']
            print('Geometry', k[1][0], k[1][1].split('\x00')[0], len(v[0][1][0])//3 if v else 0, 'verts', sum(1 for i in pv[0][1][0] if i < 0) if pv else 0, 'polys')
        if k[0] == 'Material': print('Material', k[1][1].split('\x00')[0])
