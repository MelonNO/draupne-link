# Rover roads: where the way data comes from, and on what terms

The rover's path finder (`pc/rover/roads`) works on way data kept on this PC. Three sources, each with its own
licence. Everything below was read from each source's own documentation or service on 2 Dec 2026 (marked
**READ**), or tried against the live service with a small public area by Sognsvann, Oslo (marked **TRIED**).

## What the app must show

Wherever a road path is shown (the roads box under the map), one line:

> Roads © OpenStreetMap contributors (ODbL). Norway: Statens vegvesen (NLOD), © Kartverket (CC BY 4.0).

Each name links to its licence where the screen allows it. The app changes the data (joins the three, leaves out
what a rover cannot use), so "changed" is said in the About text: "Road data joined and filtered by DRAUPNE Link".

## 1. OpenStreetMap, through Overpass (everywhere)

| | |
|---|---|
| Licence | Open Database License (ODbL) 1.0. The Overpass answer itself says so: "The data included in this document is from www.openstreetmap.org. The data is made available under ODbL." **READ** |
| Attribution | "© OpenStreetMap contributors", with a link to openstreetmap.org/copyright. |
| Service | `https://overpass-api.de/api/interpreter`, POST `data=<query>`. A public server for people using tools by hand; when at capacity it answers **HTTP 502** with a text body ("All query workers are busy ... retry using exponential backoff") **TRIED**. It also uses 429 (too many requests) and 504. |
| Query | `[out:json][timeout:25];way["highway"~"^(...)$"](s,w,n,e);(._;>;);out body qt;` - the ways a rover may use (motorways and ways under construction included, steps not) and their points with tags (gates, fords). |
| Format | JSON: `elements` with `node` (id, lat, lon, tags) and `way` (id, nodes, tags). A server out of time sends what it has plus a `remark` "runtime error: ..." - such an answer is never kept. |
| Kept | `%APPDATA%\DraupneLink\roads\osm_<row>_<col>.json.gz`, tiles of 0.03 x 0.06 degrees (about 3.3 x 3.3 km in southern Norway). |

Share-alike: the app keeps the answers on this PC and never hands the joined data on, so ODbL's share-alike does not
come into play. The test resource `src/test/resources/roads/osm-sognsvann.json.gz` is a small OpenStreetMap extract
and stays under ODbL (its copyright line is inside the file).

## 2. NVDB, the national road database (Statens vegvesen)

| | |
|---|---|
| Licence | Norsk lisens for offentlige data (NLOD). The dataset page (dataut.vegvesen.no, "NVDB Les") names NLOD; the API's own description names NLOD 1.0. **READ** |
| Attribution | NLOD 2.0 section 5: "Contains data under the Norwegian licence for Open Government data (NLOD) distributed by Statens vegvesen", with a link to the licence and the source where practical; changed data must say it was changed. NLOD also forbids using the data in a misleading way or using the licensor's name to market the app. **READ** |
| Service | NVDB API Les v4, `https://nvdbapiles.atlas.vegvesen.no/vegnett/api/v4/veglenkesekvenser/segmentert`. Header `X-Client` names the app. **TRIED** |
| Query | `srid=4326`, `kartutsnitt=minLon,minLat,maxLon,maxLat`, `detaljniva=VT,VTKB` (one line per road, not one per lane), `antall` per page; the next page's `start` is in `metadata.neste` (the last page returns fewer than asked). **READ**, **TRIED** |
| Format | JSON `objekter`: one road link segment each, with `geometri.wkt` = `LINESTRING Z (lat lon h, ...)` (latitude first in 4326), `startnode` / `sluttnode`, `typeVeg` (Enkel bilveg, Kanalisert veg, Rampe, Rundkjøring, Bilferje, Passasjerferje, Gang- og sykkelveg, Sykkelveg, Gangveg, Gågate, Fortau, Trapp, Gangfelt, Gatetun, Traktorveg, Sti, Annet), `vegsystemreferanse.vegsystem.vegkategori` (E, R, F, K = public; P private; S forest road; U), `fase` (V = exists), `feltoversikt` (lanes: odd numbers run with the line, even against it). **READ**, **TRIED** |
| Kept | `nvdb_<row>_<col>.json.gz`, the same tiles. |

How a segment becomes a way: E/R/F roads as trunk/primary/secondary, K as unclassified (all marked public road);
P car roads as private service roads; S as forest tracks (gravel); Traktorveg as a rough track; Sti as a path;
walking and cycling links as footway/cycleway; Trapp never (steps); ferries never; `fase` V, and A (being built:
marked under construction); P (planned) and F never. One-way from the lane list (the pilot may drive against it:
marked). NVDB's barriers (gates are road objects of their own, not in the road network) are not read: OpenStreetMap's
are.

## 3. Kartverket's hiking and outdoor routes (Turrutebasen)

| | |
|---|---|
| Licence | The dataset "Turrutebasen" (Geonorge `d1422d17-6d95-4ef1-96ab-8af31744dd63`): Creative Commons BY 4.0. The WFS record (`882e96f2-...`) says "No conditions apply to access and use". The app follows the stricter one, CC BY 4.0. **READ** |
| Attribution | "© Kartverket", a link to the licence (creativecommons.org/licenses/by/4.0), and that the data was changed. |
| Service | WFS 2.0, `https://wfs.geonorge.no/skwms1/wfs.turogfriluftsruter`, `request=GetFeature`, `typeNames=app:Fotrute,app:Sykkelrute,app:AnnenRute`, namespace `app` = `http://skjema.geonorge.no/SOSI/produktspesifikasjon/TurOgFriluftsruter/20171210`, `srsName=urn:ogc:def:crs:EPSG::4326`, `bbox=minLat,minLon,maxLat,maxLon,urn:ogc:def:crs:EPSG::4326`, `count`. **TRIED** |
| Format | GML 3.2: each route's `senterlinje` is a `gml:LineString` with `gml:posList` "lat lon lat lon ..." in 4326; `ruteFølger` (ST trail, TR tractor road, SB forest road, US faint trail, TV built footpath, LT improved trail, GS walking/cycling road, SV cycle path, SF cycle lane, FO pavement, BV motor road, VV water, IT no visible track), `underlagstype` (1 asphalt, 2 gravel, 3 natural ground, 4 other), `sesong` (S summer, V winter, H all year). Also `Skiløype` and `RuteInfoPunkt`, not used. **READ** (DescribeFeatureType), **TRIED** |
| Kept | `tur_<row>_<col>.xml.gz`, the same tiles. |

How a route becomes a way: ST/LT/TV as paths, US as a mountain path (costs more), IT (no track on the ground) as a
hard trail, TR/SB as tracks, GS/SV as cycleways, FO as footway, BV as a minor road; **never** VV (water: a ski track
on ice or a paddling route), SF (a lane on a road the other sources have), ski trails, and winter-only routes.

## What is used, and what is marked (round 3, the pilot's rule)

The pilot, 2 Dec: "all routes are okay even highways, the user should decide whats smart and legal not the program".
So nothing is left out for legal or "is it wise" reasons. Each such way is used and MARKED on the path and in the
short list, and costs more, so an ordinary way about as short is taken first:

| Mark (short list word) | What | Cost |
|---|---|---|
| motorway | `highway=motorway` / `motorway_link` (also counted as public road) | 5 x its length |
| motor road | `motorroad=yes` (motortrafikkvei) | 1.5 x its road class |
| no access | `access=no` with no exception for foot, bicycle, horse or vehicles; bus-only roads, race tracks | 3 x |
| against one-way | a one-way (for every vehicle) driven the other way | 4 x |
| under construction | `highway=construction` (as the class it will be); NVDB `fase` A | 3 x |
| hard trail | `sac_scale` demanding mountain hiking and harder; a Kartverket route with no track on the ground (IT) | 3 to 6 x |
| private | private, customers, agricultural, forestry access | 1.3 x |
| public road | roads with car traffic | 1.6 to 5 x by class |
| locked gate (counted) | `locked=yes` on a barrier: the pilot may have the key | 1000 m |
| gate (counted) | a gate; one closed to everyone says "no access" in its note | 200 m (+200 m) |

Left out only what wheels cannot pass or what is not on the ground: steps; stiles, kissing gates, turnstiles,
blocks, fences and walls; bollards and cycle barriers with a stated width under 1 m (with no width they are passed
and marked "barrier"); `smoothness=impassable`; ways only planned or gone (`proposed`, `razed`, `abandoned`,
`disused`); indoor ways and area outlines; via ferratas; water routes, ski-only and winter-only routes; ferries.

## Joining the three

OpenStreetMap is read first. An NVDB or Kartverket line that runs within 8 m of ways already in the graph over its
whole length is the same way again and is left out; the rest is added, and each of its ends that comes within 10 m
of a way already there is joined to it (to its nearest point, which becomes a point of that way). Lines of one source
that share an end point are joined by that point.

## Fetching

Only when the pilot asks (FETCH ROADS), never while a vehicle on this PC may be armed (`PossiblyFlying`), and the
NVDB and Kartverket requests only for tiles that touch Norway (latitude 57.9 to 71.3, longitude 4.4 to 31.2).
Planning reads the disk only, so it works without internet and while armed.
