#!/usr/bin/env python3
"""Ten icon-set directions for DRAUPNE Link drone states + badges. Writes per-set SVGs and an HTML sheet per set."""
import math, os, sys

OUT = sys.argv[1] if len(sys.argv) > 1 else "sets_out"
FONT_DIR = "/home/claude/fonts/package/files"

STATES = ["active", "flown", "armed", "follower", "standby", "sleep", "overwatch", "unknown", "lost", "ooa"]
NAMES = dict(active="ACTIVE", flown="FLOWN BY YOU", armed="ARMED – NO PILOT", follower="FOLLOWER", standby="STANDBY",
             sleep="DEEP SLEEP", overwatch="OVERWATCH", unknown="UNKNOWN", lost="LOST", ooa="OUT OF ACTION")
SUB = dict(active="awake, nobody flying", flown="your sticks reach it", armed="motors armed, no pilot", follower="in a lead's group",
           standby="camera off, ~2 s back", sleep="asleep, checks in", overwatch="asleep, camera watching", unknown="missed check-in",
           lost="link lost, may fly", ooa="marked by hand")
COL = dict(active="#4fc3f7", flown="#fcd405", armed="#e31b23", follower="#4fc3f7", standby="#9ccc65", sleep="#9fa8da",
           overwatch="#4db6ac", unknown="#8c8c7e", lost="#ef5350", ooa="#8a8a8a")
OK, WARN, BAD, VIOLET, MAG, WHITE, TEXT = "#009639", "#fcd405", "#ff5a4e", "#9fa8da", "#e040fb", "#ffffff", "#e6e6e0"
BADGES = ["launch", "battery", "overdue", "listening", "virtual", "queued"]
BNAMES = dict(launch="SAFE TO AUTOLAUNCH / RESERVE", battery="LOW BATTERY", overdue="CHECK-IN OVERDUE", listening="LISTENING",
              virtual="VIRTUAL", queued="MODE QUEUED")
SLOT = dict(launch=(-11, -11), battery=(11.5, -11), overdue=(-11, 11), listening=(-11, 11), virtual=(11, 11))

DEFS = ('<defs><filter id="hl" x="-40%" y="-40%" width="180%" height="180%">'
        '<feMorphology in="SourceAlpha" operator="dilate" radius="1.3" result="d"/><feFlood flood-color="#000" flood-opacity=".7"/>'
        '<feComposite in2="d" operator="in" result="s"/><feMerge><feMergeNode in="s"/><feMergeNode in="SourceGraphic"/></feMerge></filter>'
        '<filter id="glow" x="-60%" y="-60%" width="220%" height="220%"><feGaussianBlur in="SourceGraphic" stdDeviation="1.3" result="b"/>'
        '<feMorphology in="SourceAlpha" operator="dilate" radius="1.2" result="d"/><feFlood flood-color="#000" flood-opacity=".75"/>'
        '<feComposite in2="d" operator="in" result="s"/><feMerge><feMergeNode in="s"/><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter></defs>')


def P(d, fill="none", stroke="none", w=0, op=None, extra=""):
    o = f' fill-opacity="{op}"' if op is not None else ""
    return f'<path d="{d}" fill="{fill}"{o} stroke="{stroke}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round" {extra}/>'


def circ(r, cx=0, cy=0):
    return f"M{cx-r},{cy} a{r},{r} 0 1,0 {2*r},0 a{r},{r} 0 1,0 {-2*r},0 Z"


def arc(r, a0, a1, cx=0, cy=0):
    x0, y0 = cx + r * math.sin(math.radians(a0)), cy - r * math.cos(math.radians(a0))
    x1, y1 = cx + r * math.sin(math.radians(a1)), cy - r * math.cos(math.radians(a1))
    big = 1 if (a1 - a0) % 360 > 180 else 0
    return f"M{x0:.2f},{y0:.2f} A{r},{r} 0 {big},1 {x1:.2f},{y1:.2f}"


def poly(n, r, rot=0):
    pts = [(r * math.sin(math.radians(rot + i * 360 / n)), -r * math.cos(math.radians(rot + i * 360 / n))) for i in range(n)]
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z"


def brackets(r, leg, col, w=1.8):
    d = " ".join(f"M{sx*r},{sy*(r-leg)} V{sy*r} H{sx*(r-leg)}" for sx in (-1, 1) for sy in (-1, 1))
    return P(d, stroke=col, w=w, extra='stroke-linecap="square"')


def G(inner, filt="hl"):
    return f'<g filter="url(#{filt})">{inner}</g>'


ARROW = "M0,-9.5 L7.5,8 L0,4 L-7.5,8 Z"
TRI = "M0,-9.5 L9.5,7.5 L-9.5,7.5 Z"
SQ = "M-7.5,-7.5 H7.5 V7.5 H-7.5 Z"
ROTORS = " ".join(arc(12, a - 22, a + 22) for a in (45, 135, 225, 315))


# ---- glyphs, about ±5 units, colour c
def glyph(k, c, s=1.0, w=1.6):
    g = {
        "active": P("M-4.5,4.5 L0,-5 L4.5,4.5", stroke=c, w=w),
        "flown": P(circ(3.4), stroke=c, w=w) + P("M0,-6.5 V-4 M0,6.5 V4 M-6.5,0 H-4 M6.5,0 H4", stroke=c, w=w) + P(circ(1), fill=c),
        "armed": "".join(f'<ellipse cx="0" cy="-3.3" rx="1.7" ry="3" fill="{c}" transform="rotate({a})"/>' for a in (0, 120, 240))
                 + P(circ(1.5), fill=c) + P(arc(6.4, 20, 90) + " " + arc(6.4, 140, 210) + " " + arc(6.4, 260, 330), stroke=c, w=w * .7),
        "follower": P("M-4.5,-0.8 L0,-5.3 L4.5,-0.8 M-4.5,5 L0,0.5 L4.5,5", stroke=c, w=w),
        "standby": f'<rect x="-3.6" y="-4.3" width="2.5" height="8.6" fill="{c}"/><rect x="1.1" y="-4.3" width="2.5" height="8.6" fill="{c}"/>',
        "sleep": P("M3.2,-4.4 A5.5,5.5 0 1,0 3.2,4.4 A4.4,4.4 0 1,1 3.2,-4.4 Z", fill=c),
        "overwatch": P("M-6.2,0 Q0,-6.2 6.2,0 Q0,6.2 -6.2,0 Z", stroke=c, w=w * .85) + P(circ(2.1), fill=c),
        "unknown": P("M-2.6,-2.6 A2.8,2.8 0 1,1 1.2,0 C0.2,0.5 0,1 0,2", stroke=c, w=w * 1.1) + P(circ(1.1, 0, 4.6), fill=c),
        "lost": f'<rect x="-1.1" y="-5" width="2.2" height="6.4" rx=".6" fill="{c}"/>' + P(circ(1.2, 0, 4), fill=c),
        "ooa": P("M-4,-4 L4,4 M4,-4 L-4,4", stroke=c, w=w * 1.25),
    }[k]
    return g if s == 1 else f'<g transform="scale({s})">{g}</g>'


# ---- badge glyphs, ±3.5 units
def bglyph(k, c, cell=BAD):
    return {
        "launch": P("M0,-3 L2.6,0.4 H0.9 V3 H-0.9 V0.4 H-2.6 Z", fill=c),
        "battery": f'<rect x="-3.6" y="-2.1" width="6.4" height="4.2" fill="none" stroke="{c}" stroke-width=".9"/>'
                   f'<rect x="2.8" y="-.9" width="1" height="1.8" fill="{c}"/><rect x="-3" y="-1.5" width="1.8" height="3" fill="{cell}"/>',
        "overdue": P("M0,-2.8 V0 L2,1.3", stroke=c, w=1.2),
        "listening": P(circ(.9), fill=c) + P("M-1.9,-1.7 A2.5,2.5 0 0,0 -1.9,1.7 M1.9,-1.7 A2.5,2.5 0 0,1 1.9,1.7 M-3.2,-2.9 A4.2,4.2 0 0,0 -3.2,2.9 M3.2,-2.9 A4.2,4.2 0 0,1 3.2,2.9", stroke=c, w=.85),
        "virtual": P("M-2.4,-2.6 L0,2.8 L2.4,-2.6", stroke=c, w=1.4),
    }[k]


BCOL = dict(launch=OK, battery=BAD, overdue=WARN, listening=VIOLET, virtual=MAG)


def badge_std(k):  # set 1 look
    if k == "launch": return P(circ(4.8), fill=OK, stroke="#000", w=1.2) + bglyph(k, WHITE)
    if k == "battery": return '<rect x="-5.2" y="-3.4" width="10.4" height="6.8" rx="1.2" fill="#000" fill-opacity=".85"/>' + bglyph(k, WHITE)
    if k == "overdue": return P(circ(4.8), fill=WARN, stroke="#000", w=1.2) + bglyph(k, "#000")
    if k == "listening": return P(circ(4.8), fill="#161616", stroke=VIOLET, w=1) + bglyph(k, WHITE)
    if k == "virtual": return '<rect x="-4.6" y="-4.6" width="9.2" height="9.2" rx="1.5" fill="#e040fb" stroke="#000" stroke-width="1.2"/>' + bglyph(k, WHITE)


def badge_line(k, mono=None):
    c = mono or BCOL[k]
    shape = P(circ(4.6), fill="#000", op=".75", stroke=c, w=1.1)
    return G(shape + bglyph(k, c, BAD))


def badge_mono(k):
    if k == "battery": return P(circ(4.8), fill="#000", stroke=WHITE, w=1) + bglyph(k, WHITE, "#e31b23")
    if k == "launch": return P(circ(4.8), fill=WHITE, stroke="#000", w=1.2) + bglyph(k, "#000")
    if k == "overdue": return P(circ(4.8), fill="#e31b23", stroke="#000", w=1.2) + bglyph(k, WHITE)
    return P(circ(4.8), fill="#000", stroke=WHITE, w=1) + bglyph(k, WHITE)


def badge_tile(k):
    c = BCOL[k]
    return G(f'<rect x="-4.8" y="-4.8" width="9.6" height="9.6" rx="2.4" fill="#161616" stroke="{c}" stroke-width="1.1"/>' + bglyph(k, c))


def badge_hex(k):
    c = BCOL[k]
    gc = "#000" if k == "overdue" else WHITE
    return G(P(poly(6, 5.3, 30), fill=c, stroke="#000", w=.8) + bglyph(k, gc, "#000" if k == "battery" else BAD))


def badge_tag(k):
    letter = dict(launch="R", battery="B", overdue="!", listening="L", virtual="V")[k]
    c = BCOL[k]
    tc = "#000" if k in ("overdue", "listening") else WHITE
    return (f'<rect x="-4.4" y="-4.4" width="8.8" height="8.8" rx="1" fill="{c}" stroke="#000" stroke-width="1"/>'
            f'<text x="0" y="3" text-anchor="middle" font-family="Barlow Semi Condensed" font-weight="700" font-size="8.5" fill="{tc}">{letter}</text>')


RADAR, RADAR_DIM, AMBER, RRED = "#3dff8a", "#1f9e55", "#ffb300", "#ff3b30"


def badge_radar(k):
    c = dict(launch=RADAR, battery=RRED, overdue=AMBER, listening=RADAR, virtual="#d27bff")[k]
    return G(P(circ(4.4), fill="#000", op=".7", stroke=c, w=1) + bglyph(k, c, RRED), "glow")


# ---- pixel art (MAX7456-style: colour pixels, auto black border). unit 2.
PIXC = {"w": WHITE, "k": "#000", "r": "#ff3b30", "y": WARN, "g": "#00b84a", "v": VIOLET, "m": MAG}


def pix(rows, col, unit=2.0, border=True):
    h, w = len(rows), len(rows[0])
    filled = {(x, y) for y, r in enumerate(rows) for x, ch in enumerate(r) if ch != "."}
    ox, oy = -w * unit / 2, -h * unit / 2
    out = []
    if border:
        bset = set()
        for (x, y) in filled:
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    if (x + dx, y + dy) not in filled: bset.add((x + dx, y + dy))
        out += [f'<rect x="{ox+x*unit}" y="{oy+y*unit}" width="{unit}" height="{unit}" fill="#000" fill-opacity=".85"/>' for x, y in bset]
    for (x, y) in filled:
        ch = rows[y][x]
        c = col if ch == "#" else PIXC[ch]
        out.append(f'<rect x="{ox+x*unit}" y="{oy+y*unit}" width="{unit+.02}" height="{unit+.02}" fill="{c}"/>')
    return f'<g shape-rendering="crispEdges">{"".join(out)}</g>'


RING = ["....#####....", "..##.....##..", ".#.........#.", ".#.........#.", "#...........#", "#...........#", "#...........#",
        "#...........#", "#...........#", ".#.........#.", ".#.........#.", "..##.....##..", "....#####...."]


def ring_with(g7, fill_in="k"):
    rows = [list(r) for r in RING]
    for y in range(13):
        r = rows[y]
        idx = [i for i, ch in enumerate(r) if ch == "#"]
        if len(idx) >= 2 and fill_in:
            for i in range(idx[0] + 1, idx[-1]):
                if r[i] == ".": r[i] = fill_in
    for y, gr in enumerate(g7):
        for x, ch in enumerate(gr):
            if ch != ".": rows[3 + y][3 + x] = ch
    return ["".join(r) for r in rows]


PIX = {
    "active": ["......#......", "......#......", ".....#k#.....", ".....#k#.....", "....#kkk#....", "....#kkk#....", "...#kkkkk#...",
               "...#kkkkk#...", "..#kkkkkkk#..", "..#kkk#kkk#..", ".#kkk#.#kkk#.", ".#kk#...#kk#.", ".###.....###."],
    "flown": ["##...........##", "#......w......#", "......w#w......", "......w#w......", ".....w###w.....", ".....w###w.....", "....w#####w....",
              "....w#####w....", "...w#######w...", "...w###w###w...", "..w###w.w###w..", "..w##w...w##w..", "..ww.......ww..",
              "#.............#", "##...........##"],
    "armed": [".##.........##.", "#.............#", "#......#......#", "......###......", "......###......", ".....#####.....",
              ".....##w##.....", "....###w###....", "....###w###....", "...####w####...", "...#########...", "..#####w#####..",
              "..####...####..", "#.###.....###.#", ".##.........##."],
    "follower": ["......#......", ".....#.#.....", "....#...#....", "...#.....#...", ".............", "......w......", ".....w#w.....",
                 "....w###w....", "...w#####w...", "..w###w###w..", ".w###w.w###w.", ".w##w...w##w.", ".ww.......ww."],
    "standby": ring_with(["ww.ww..", "ww.ww..", "ww.ww..", "ww.ww..", "ww.ww..", "ww.ww..", "ww.ww.."], "#"),
    "sleep": ring_with(["..www..", ".ww....", "ww.....", "ww.....", "ww.....", ".ww....", "..www.."]),
    "overwatch": ring_with([".......", "..www..", ".w...w.", "w..w..w", ".w...w.", "..www..", "......."]),
    "unknown": ring_with(["..www..", ".w...w.", ".....w.", "....w..", "...w...", ".......", "...w..."]),
    "lost": ["......#......", ".....###.....", ".....###.....", "....##w##....", "....##w##....", "...###w###...", "...###w###...",
             "..####w####..", "..####w####..", ".###########.", ".#####w#####.", "#############", "#############"],
    "ooa": ["###########", "#w#######w#", "##w#####w##", "###w###w###", "####w#w####", "#####w#####", "####w#w####", "###w###w###",
            "##w#####w##", "#w#######w#", "###########"],
}
# shift the standby pause into the middle of the ring
PIX["standby"] = ring_with([".ww.ww.", ".ww.ww.", ".ww.ww.", ".ww.ww.", ".ww.ww.", ".ww.ww.", ".ww.ww."], "#")
PIXB = {
    "launch": ["ggwgg", "gwwwg", "wgwgw", "ggwgg", "ggwgg"],
    "battery": ["wwwww.", "wrkkww", "wrkkww", "wwwww."],
    "overdue": [".yyy.", "yykyy", "yykky", "yyyyy", ".yyy."],
    "listening": [".v...v.", "v..w..v", ".v...v."],
    "virtual": ["m...m", "m...m", ".m.m.", ".m.m.", "..m.."],
}


def badge_pixel(k):
    return pix(PIXB[k], "#fff", 1.6)


# =========================== the ten styles ===========================

def s01(k):  # SIGNAL: filled family shapes, halo, white glyph (the first proposal)
    c = COL[k]
    def body(d, solid, outline=WHITE, ow=1.2):
        under = "" if solid else P(d, fill="#000", op=".45")
        return P(d, stroke="#000", w=3, extra='stroke-opacity=".6"') + under + P(d, fill=c, op=".78" if solid else ".35", stroke=outline, w=ow)
    if k == "active": return body(ARROW, False, c, 1.6)
    if k == "flown": return body(ARROW, True) + G(brackets(11.5, 4.5, c))
    if k == "armed": return G(P(ROTORS, stroke=c, w=2)) + body(ARROW, True, WHITE, 1.3)
    if k == "follower":
        return G(P("M0,-11 L5.5,-3.5 L0,-5.8 L-5.5,-3.5 Z", stroke=c, w=1.5)) + body("M0,-2 L7.5,9.5 L0,6 L-7.5,9.5 Z", True)
    if k in ("standby", "sleep", "overwatch", "unknown"):
        solid = k == "standby"
        return body(circ(9), solid, WHITE if solid else c, 1.2 if solid else 1.6) + glyph(k, WHITE)
    if k == "lost": return body(TRI, True) + f'<g transform="translate(0,2)">{glyph(k, WHITE, .9)}</g>'
    if k == "ooa": return body(SQ, True) + glyph(k, WHITE, .95)


def s02(k):  # HUD LINE: open strokes like the OSD ladder, single colour, no fills
    c = COL[k]
    if k == "active": inner = P("M-7.5,8 L0,-9 L7.5,8", stroke=c, w=1.8)
    elif k == "flown": inner = P("M-11,2 H-5 L0,-3.5 L5,2 H11", stroke=c, w=2) + P(circ(1.6, 0, 2), fill=c) + P("M-7.5,10 L0,4 L7.5,10", stroke=c, w=1.4)
    elif k == "armed": inner = P("M-7.5,8 L0,-9 L7.5,8", stroke=c, w=1.8) + P(ROTORS, stroke=c, w=1.8)
    elif k == "follower": inner = P("M-5.5,-5 L0,-11 L5.5,-5", stroke=c, w=1.4) + P("M-7.5,9 L0,-2 L7.5,9", stroke=c, w=1.8)
    elif k in ("standby", "sleep", "overwatch", "unknown"):
        ring = " ".join(arc(9, a + 12, a + 78) for a in (0, 90, 180, 270))
        g = glyph(k, c, .9, 1.5) if k != "standby" else P("M-2.4,-4 V4 M2.4,-4 V4", stroke=c, w=1.8)
        inner = P(ring, stroke=c, w=1.6) + g
    elif k == "lost": inner = P("M-3,-6.5 L0,-9.5 L3,-6.5 M6.5,1.8 L9.5,7.5 L3.5,7.5 M-6.5,1.8 L-9.5,7.5 L-3.5,7.5", stroke=c, w=1.8) + f'<g transform="translate(0,1.5)">{glyph("lost", c, .85)}</g>'
    else: inner = P("M-8,-8 H-3 M8,-8 H3 M-8,8 H-3 M8,8 H3 M-8,-8 V-3 M8,-8 V-3 M-8,8 V3 M8,8 V3", stroke=c, w=1.5) + glyph("ooa", c, 1.1)
    return G(inner)


def s03(k):  # BRACKET: the logo's target brackets frame every drone, glyph in the middle
    c = COL[k]
    w = 2.4 if k in ("flown", "armed") else 1.6
    if k == "lost": fr = P("M-9.5,-4.5 V-9.5 H-4.5 M9.5,4.5 V9.5 H4.5", stroke=c, w=w, extra='stroke-linecap="square"')
    elif k == "unknown": fr = P("M-9.5,-6 V-9.5 H-6 M9.5,-6 V-9.5 H6 M-9.5,6 V9.5 H-6 M9.5,6 V9.5 H6", stroke=c, w=1.2, extra='stroke-linecap="square"')
    else: fr = brackets(9.5, 4.5, c, w)
    fill = P("M-6.5,-6.5 H6.5 V6.5 H-6.5 Z", fill=c, op=".28") if k not in ("unknown", "ooa") else ""
    extra = P(ROTORS.replace("A12,12", "A13,13"), stroke=c, w=1.4) if k == "armed" else ""
    return G(fill + fr + extra + glyph(k, WHITE, .95))


def s04(k):  # MONO RED: black, white and signal red only (print / night / colour-blind safe)
    W, K, R, Gr = "#f2f2ea", "#000", "#e31b23", "#8c8c7e"
    halo = lambda d: P(d, stroke="#000", w=3, extra='stroke-opacity=".6"')
    if k == "active": return halo(ARROW) + P(ARROW, fill=K, op=".6", stroke=W, w=1.6)
    if k == "flown": return halo(ARROW) + P(ARROW, fill=W, stroke=K, w=.8) + G(brackets(11.5, 4.5, R))
    if k == "armed": return G(P(ROTORS, stroke=R, w=2.2)) + halo(ARROW) + P(ARROW, fill=R, stroke=W, w=1.2)
    if k == "follower": return G(P("M0,-11 L5.5,-3.5 L0,-5.8 L-5.5,-3.5 Z", stroke=W, w=1.4)) + halo("M0,-2 L7.5,9.5 L0,6 L-7.5,9.5 Z") + P("M0,-2 L7.5,9.5 L0,6 L-7.5,9.5 Z", fill=K, op=".6", stroke=W, w=1.5)
    if k == "standby": return halo(circ(9)) + P(circ(9), fill=W, stroke=K, w=.8) + glyph(k, K)
    if k in ("sleep", "overwatch"): return halo(circ(9)) + P(circ(9), fill=K, op=".75", stroke=W, w=1.5) + glyph(k, W)
    if k == "unknown": return halo(circ(9)) + P(circ(9), fill=K, op=".6", stroke=Gr, w=1.5) + glyph(k, Gr)
    if k == "lost": return halo(TRI) + P(TRI, fill=R, stroke=W, w=1.2) + f'<g transform="translate(0,2)">{glyph(k, W, .9)}</g>'
    return halo(SQ) + P(SQ, fill=K, op=".75", stroke=Gr, w=1.4) + glyph("ooa", Gr, .95)


TAGT = dict(active="ACT", flown="YOU", armed="ARM", follower="FOL", standby="SBY", sleep="SLP", overwatch="OVW", unknown="UNK", lost="LOS", ooa="OOA")


def s05(k):  # TAG: ATC-style data chips with a three-letter code
    c = COL[k]
    hollow = k in ("unknown",)
    tc = WHITE if k in ("armed", "lost") else ("#000" if not hollow else c)
    fill = "#000" if hollow else c
    op = ".7" if hollow else "1"
    r = f'<rect x="-14" y="-7" width="28" height="14" rx="1.5" fill="{fill}" fill-opacity="{op}" stroke="{"#000" if not hollow else c}" stroke-width="{1.2 if not hollow else 1.3}"/>'
    t = f'<text x="0" y="4" text-anchor="middle" font-family="Barlow Semi Condensed" font-weight="700" font-size="11.5" letter-spacing=".4" fill="{tc}">{TAGT[k]}</text>'
    extra = ""
    if k == "flown": extra = brackets(15.5, 4, c, 1.6).replace(f'stroke="{c}"', 'stroke="#fcd405"')
    if k == "armed": extra = P("M-16,-4 V4 M16,-4 V4", stroke=c, w=2)
    if k == "ooa": extra = P("M-12,5 L12,-5", stroke="#000", w=1.4)
    if k == "follower": extra = P("M-4,-9 L0,-12 L4,-9", stroke=c, w=1.5)
    return G(r + t + extra)


def s06(k):  # QUAD: top-down quadcopter, rotors tell the state
    c = COL[k]
    arms = P("M-6.5,-6.5 L6.5,6.5 M6.5,-6.5 L-6.5,6.5", stroke=c, w=2.2)
    nose = P("M-2,-8.5 L0,-11 L2,-8.5 Z", fill=c)
    pos = [(-6.5, -6.5), (6.5, -6.5), (-6.5, 6.5), (6.5, 6.5)]
    if k == "armed":
        rot = "".join(P(arc(3.8, 0, 120, x, y) + " " + arc(3.8, 180, 300, x, y), stroke=c, w=1.6) for x, y in pos)
    else:
        op = {"flown": ".95", "standby": ".85", "active": ".25", "follower": ".25"}.get(k, ".15")
        rot = "".join(P(circ(3.5, x, y), fill=c, op=op, stroke=c, w=1.3) for x, y in pos)
    body = P(circ(4.6), fill="#111", stroke=c, w=1.2)
    g = {"active": P(circ(1.4), fill=WHITE), "flown": glyph("flown", WHITE, .55, 2), "armed": glyph("armed", WHITE, .5),
         "follower": glyph("follower", WHITE, .62, 2), "standby": glyph("standby", WHITE, .6), "sleep": glyph("sleep", WHITE, .62),
         "overwatch": glyph("overwatch", WHITE, .58, 2), "unknown": glyph("unknown", WHITE, .62, 2), "lost": glyph("lost", WHITE, .62),
         "ooa": ""}[k]
    out = arms + rot + nose + body + g
    if k == "unknown": out = f'<g opacity=".7">{out}</g>'
    if k == "ooa": out += P("M-9,-9 L9,9 M9,-9 L-9,9", stroke=WHITE, w=1.8)
    if k == "flown": out += brackets(13, 4, c, 1.6)
    return G(out)


def s07(k):  # RADAR: phosphor blips on a scope, alarms in amber/red
    c = {"armed": RRED, "lost": RRED, "unknown": AMBER, "ooa": RADAR_DIM}.get(k, RADAR)
    blip = "M0,-5 L4.2,4 L-4.2,4 Z"
    if k == "active": out = P(blip, fill=c) + P("M0,-6 V-12", stroke=c, w=1.4)
    elif k == "flown": out = P(blip, fill="#eafff1") + P("M0,-6 V-12", stroke="#eafff1", w=1.4) + P(circ(8.5), stroke=c, w=1.1) + P(circ(11.5), stroke=c, w=.8)
    elif k == "armed": out = P(blip, fill=c) + P(arc(8, -50, 50) + " " + arc(11.5, -40, 40) + " " + arc(8, 130, 230) + " " + arc(11.5, 140, 220), stroke=c, w=1.2)
    elif k == "follower": out = P(blip.replace("-5", "-1").replace("4)", "8"), fill=c) + P("M0,1 L0,-11", stroke=c, w=1, extra='stroke-dasharray="1 2"') + P(circ(1.6, 0, -11.5), stroke=c, w=1)
    elif k == "standby": out = P(blip, stroke=c, w=1.4) + P("M0,-6 V-10", stroke=c, w=1.2)
    elif k == "sleep": out = P(circ(5.2), stroke=RADAR_DIM, w=1.2) + glyph("sleep", c, .62)
    elif k == "overwatch": out = P("M0,0 L-6.4,-11 A12.7,12.7 0 0,1 6.4,-11 Z", fill=c, op=".22", stroke=c, w=.8) + P(circ(2.6), fill=c) + P(circ(5.2, 0, 0), stroke=RADAR_DIM, w=1)
    elif k == "unknown": out = P(circ(5.2), stroke=c, w=1.2) + glyph("unknown", c, .62, 1.8)
    elif k == "lost": out = P("M-5,-5 L5,5 M5,-5 L-5,5", stroke=c, w=2) + P(circ(9), stroke=c, w=1)
    else: out = P("M-5,-5 H5 V5 H-5 Z", stroke=c, w=1.2) + P("M-3,-3 L3,3 M3,-3 L-3,3", stroke=c, w=1.2)
    return G(out, "glow")


def s08(k):  # OSD PIXEL: bitmap glyphs like the Betaflight OSD character set
    return pix(PIX[k], COL[k], 2.0)


def s09(k):  # HEX: one tile shape for all, colour + glyph carry the state
    c = COL[k]
    gc = "#000" if k in ("flown", "standby") else WHITE
    hexd = poly(6, 9.8, 0)
    if k in ("unknown",):
        return G(P(hexd, fill="#000", op=".55", stroke=c, w=1.5) + glyph(k, c))
    out = P(hexd, fill=c, op=".9", stroke="#000", w=.9) + glyph(k, gc)
    if k == "flown": out = P(poly(6, 13, 0), stroke=c, w=1.4) + out
    if k == "armed": out = P(" ".join(arc(13.2, a - 14, a + 14) for a in (0, 60, 120, 180, 240, 300)), stroke=c, w=2) + out
    if k == "follower": out = P(hexd, fill=c, op=".9", stroke="#000", w=.9) + glyph("follower", gc)
    return G(out)


def s10(k):  # TILE: dark rounded tile, coloured edge and glyph (fleet list / dark UI)
    c = COL[k]
    if k == "flown": return G('<rect x="-10" y="-10" width="20" height="20" rx="5" fill="#fcd405"/>' + glyph("active", "#000", 1, 2) + brackets(13, 4, c, 1.6))
    if k == "armed": return G('<rect x="-10" y="-10" width="20" height="20" rx="5" fill="#e31b23"/>' + glyph("armed", WHITE))
    return G(f'<rect x="-10" y="-10" width="20" height="20" rx="5" fill="#161616" stroke="{c}" stroke-width="1.5"/>'
             + (f'<rect x="-10" y="7" width="20" height="3" rx="1.5" fill="{c}"/>' if k not in ("unknown", "ooa") else "") + glyph(k, c, .95))


SETS = [
    ("SIGNAL", s01, badge_std, "Filled family shapes, white glyph: arrow = awake, circle = resting, triangle/square = trouble. The first proposal."),
    ("HUD LINE", s02, lambda k: badge_line(k), "Open single-colour strokes like the OSD ladder. No fills, so it hides less of the map."),
    ("BRACKET", s03, badge_std, "Every drone sits in the logo's corner brackets. Bracket weight and gaps say how sure we are of it."),
    ("MONO RED", s04, badge_mono, "Black, white and signal red only. Survives colour-blindness, night mode and B/W printouts."),
    ("TAG", s05, badge_tag, "ATC-style data chips with a three-letter code. Readable without a legend; wider than the others."),
    ("QUAD", s06, badge_std, "Top-down quadcopter. Spinning rotors = armed, solid rotors = live, faded = unsure."),
    ("RADAR", s07, badge_radar, "Phosphor-green scope blips; only alarms leave the green. Overwatch draws its camera sector."),
    ("OSD PIXEL", s08, badge_pixel, "Bitmap glyphs with a black border, like the MAX7456 / Betaflight OSD font. Crisp at 1:1."),
    ("HEX", s09, badge_hex, "One hexagon for every state; colour and glyph carry the meaning. Calm, uniform, tile-like."),
    ("TILE", s10, badge_tile, "Dark rounded tiles with a coloured edge and glyph. Made for the FLEET list and dark panels."),
]


def svg(inner, vb="-16 -16 32 32", w=32, h=32, cls=""):
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vb}" width="{w}" height="{h}"{cls}>{DEFS}{inner}</svg>'


def queued(fn, to="sleep"):
    d = "M11,0 H17"
    return (P(d, stroke="#000", w=3.5, extra='stroke-opacity=".6"') + P(d, stroke=WARN, w=1.8) + P("M21,0 L16,-3.5 L16,3.5 Z", fill=WARN)
            + f'<g transform="translate(30,0) scale(.72)">{fn(to)}</g>')


def compose(fn, bfn, k, badges=(), q=None):
    inner = fn(k)
    for b in badges:
        x, y = SLOT[b]
        if fn is s05: x, y = x * 1.3, y * .95  # chips are wider
        inner += f'<g transform="translate({x},{y})">{bfn(b)}</g>'
    if q: inner += queued(fn, q) if fn is not s05 else f'<g transform="translate(5,0)">{queued(fn, q)}</g>'
    return inner


COMBOS = [("Asleep, reachable now", "sleep", ("listening",), None), ("Overwatch, reserve, battery low", "overwatch", ("launch", "battery"), None),
          ("Standby, OVERWATCH queued", "standby", (), "overwatch"), ("Worst case", "sleep", ("launch", "battery", "overdue", "virtual"), "active")]

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    for i, (name, fn, bfn, desc) in enumerate(SETS, 1):
        d = f"{OUT}/{i:02d}_{name.lower().replace(' ', '_')}"
        os.makedirs(d, exist_ok=True)
        for k in STATES:
            open(f"{d}/sign_{k}.svg", "w").write(svg(fn(k)))
        for b in BADGES[:-1]:
            open(f"{d}/badge_{b}.svg", "w").write(svg(bfn(b), "-7 -7 14 14", 14, 14))
        open(f"{d}/badge_queued.svg", "w").write(svg(queued(fn), "-12 -12 52 24", 52, 24))
    print("ok")


# ---------------- AUTOPILOT (SIGNAL set): magenta arrow + mode chip in the tail notch ----------------
AP = "#e040fb"
AP_MODES = ["other", "takeoff", "guided", "loiter", "rtl", "land"]
AP_NAMES = dict(other="AUTOPILOT", takeoff="TAKEOFF", auto="AUTO", guided="GUIDED", rtl="RTL", loiter="HOLD", land="LAND")
AP_MAP = dict(other="AUTO (mission) · FOLLOW · AVOID_ADSB · any other", takeoff="TAKEOFF (Plane) · THROW · takeoff leg of AUTO/GUIDED",
              auto="AUTO (mission)", guided="GUIDED · GUIDED_NOGPS", rtl="RTL · SMART_RTL · AUTO_RTL · QRTL",
              loiter="BRAKE · CIRCLE · Plane LOITER", land="LAND · QLAND · landing leg of AUTO")


def ap_glyph(m, c=WHITE):
    return {
        "other": P("M-2.4,2.8 L0,-2.8 L2.4,2.8 M-1.3,0.9 H1.3", stroke=c, w=1.2),
        "auto": P("M-2.8,2.2 L-0.8,-1.4 L1,1.2 L2.8,-2.2", stroke=c, w=1.1) + P(circ(.8, -2.8, 2.2), fill=c) + P(circ(.8, 2.8, -2.2), fill=c),
        "guided": P(circ(1.7), stroke=c, w=1) + P("M0,-3.2 V-2.2 M0,3.2 V2.2 M-3.2,0 H-2.2 M3.2,0 H2.2", stroke=c, w=1) + P(circ(.55), fill=c),
        "rtl": P("M-2.9,0.2 L0,-2.9 L2.9,0.2 V2.9 H-2.9 Z", fill=c),
        "loiter": P(arc(2.4, 40, 320), stroke=c, w=1.1) + P("M-1.1,-3.4 L-2.2,-1.4 L0.1,-1.3 Z", fill=c),
        "takeoff": P("M-2.4,1 L1.6,-2.4", stroke=c, w=1.2) + P("M2.8,-3.4 L-0.2,-2.9 L2.3,-0.4 Z", fill=c) + P("M-2.9,2.9 H2.9", stroke=c, w=1.2),
        "land": P("M0,-3 V0.6", stroke=c, w=1.2) + P("M-1.8,-0.4 L0,1.6 L1.8,-0.4 Z", fill=c) + P("M-2.9,2.9 H2.9", stroke=c, w=1.2),
    }[m]


def s01_ap(m):
    body = (P(ARROW, stroke="#000", w=3, extra='stroke-opacity=".6"') + P(ARROW, fill=AP, op=".85", stroke=WHITE, w=1.2))
    chip = (f'<g transform="translate(0,10.4)">' + P(circ(4.5), fill="#000", op=".85", stroke="#000", w=2.2) +
            P(circ(4.5), fill="#161616", stroke=AP, w=1.1) + f'<g transform="scale(.95)">{ap_glyph(m)}</g></g>')
    return body + chip
