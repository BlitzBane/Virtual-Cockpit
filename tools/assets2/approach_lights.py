"""Generate data/approach_lights/<system>.json from cited standards (no invented geometry).

Every coordinate below comes from a dimension stated in a cited source, or from an explicit rule in it
(e.g. "equidistant between ..."). Where a source leaves a value open (crossbar light spacing in ICAO
systems, the number of lights in a barrette, the reference runway width for threshold lights) the value
chosen is flagged on each affected light with "verified": false and explained in "unverified".

Run: python3 tools/assets2/approach_lights.py      (writes data/approach_lights/*.json)
CC0 1.0 - original work for Virtual Cockpit.
"""
import json
import math
import os

FT = 0.3048
IN = 0.0254
FETCHED = "2026-12-16"
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "data", "approach_lights")

SRC = {
    "faa_6850_2c": {"title": "FAA Order JO 6850.2C, Visual Guidance Lighting Systems (08/30/2022)",
                    "url": "https://www.faa.gov/documentLibrary/media/Order/FAA_Order_6850.2C.pdf"},
    "faa_6850_2b": {"title": "FAA Order JO 6850.2B, Visual Guidance Lighting Systems (8/20/2010), superseded by 6850.2C; used only to cross-check",
                    "url": "https://www.faa.gov/documentLibrary/media/Order/FINAL%20FAA%20Order%206850.2B.pdf"},
    "faa_ac_30j": {"title": "FAA AC 150/5340-30J, Design and Installation Details for Airport Visual Aids (2/12/2018), the current revision on the FAA AC page when fetched",
                   "url": "https://www.faa.gov/documentLibrary/media/Advisory_Circular/150-5340-30J.pdf"},
    "ufc_3_535_01": {"title": "UFC 3-535-01, Visual Air Navigation Facilities (11 April 2017), WBDG archive copy (watermarked CANCELLED; a later revision exists)",
                     "url": "https://www.wbdg.org/FFC/DOD/UFC/ARCHIVES/ufc_3_535_01_2017.pdf"},
    "icao_a14": {"title": "ICAO Annex 14, Aerodromes, Volume I, Aerodrome Design and Operations, 9th edition (July 2022), copy published by the Swiss FOCA (BAZL)",
                 "url": "https://www.bazl.admin.ch/dam/en/sd-web/PzvzqQpFptul/%5B722611283%5D%20an14_v1_cons%20corr3.pdf"},
    "easa_cs_adr_dsn": {"title": "CS-ADR-DSN (EASA aerodrome design certification specifications, national edition 02, March 2026, CAA Moldova), cross-check of the ICAO text",
                        "url": "https://caa.md/sites/default/files/users-media/media-12/2026/CS-ADR-DSN_ed.02.pdf"},
}

FRAME = {
    "x_m": "along the extended runway centre line, measured from the landing threshold; negative = before the threshold (in the approach), positive = on the runway",
    "y_m": "lateral offset from the extended centre line; positive = to the RIGHT of an aircraft on final approach",
    "z_m": "height above the horizontal plane through the threshold. 0 = the ideal horizontal light plane (Order 6850.2C ch.2, Annex 14 5.3.4.6/5.3.4.13/5.3.4.29); real station heights are site-specific and not modelled",
    "units": "metres; FAA/UFC feet and inches converted with 1 ft = 0.3048 m, 1 in = 0.0254 m, rounded to 3 decimals",
    "sequence_index": "for sequenced flashers: 0 = first to flash (the outermost light), increasing toward the threshold; null for steady lights and for flashing lights outside the sequence",
}


def r3(v):
    return round(v + 0.0, 3)


class System:
    def __init__(self, sid, name, authority, description, sources, length_m):
        self.d = {"schema": "vc.approach_lights.v1", "id": sid, "system": name, "authority": authority,
                  "description": description, "coordinate_frame": FRAME, "length_m": r3(length_m),
                  "sources": [dict(id=s, section=sec, fetched=FETCHED, **SRC[s]) for s, sec in sources],
                  "lights": [], "unverified": [], "notes": []}

    def light(self, x, y, colour, typ, group, seq=None, verified=True, z=0.0):
        self.d["lights"].append({"x_m": r3(x), "y_m": r3(y), "z_m": r3(z), "colour": colour, "type": typ,
                                 "sequence_index": seq, "group": group, "verified": verified})

    def bar(self, x, ys, colour, typ, group, verified=True):
        for y in ys:
            self.light(x, y, colour, typ, group, verified=verified)

    def flashers(self, xs_outer_first, group="sequenced_flasher", verified=True):
        for i, x in enumerate(xs_outer_first):
            self.light(x, 0.0, "white", "sequenced", group, seq=i, verified=verified)

    def finish(self):
        L = self.d["lights"]
        self.d["light_count"] = len(L)
        self.d["counts_by_group"] = {}
        for l in L:
            self.d["counts_by_group"][l["group"]] = self.d["counts_by_group"].get(l["group"], 0) + 1
        self.d["verified"] = all(l["verified"] for l in L)
        n_seq = sum(1 for l in L if l["type"] == "sequenced")
        if n_seq:
            self.d.setdefault("sequenced_flashers", {})
            self.d["sequenced_flashers"].update({"count": n_seq, "rate_per_s": 2,
                                                 "order": "outermost first, progressing toward the threshold"})
        return self.d


def centred(n, spacing):
    """n lights centred on 0 with the given spacing (metres)."""
    return [(i - (n - 1) / 2.0) * spacing for i in range(n)]


def sym(ys):
    out = []
    for y in ys:
        out += [-y, y]
    return sorted(out)


def faa_threshold_row(sysobj, runway_width_ft, note_src):
    """Green threshold lights on 10 ft centres coincident with the runway edge lights (6850.2C 200.c/d).
    For a 150 ft runway 6850.2C 200.d states 18 lights; edge lights are taken 10 ft outside the edge
    (so 18 lights span 170 ft), which reproduces that count."""
    n = 18 if runway_width_ft == 150 else 23
    for y in centred(n, 10 * FT):
        sysobj.light(0.0, y, "green", "steady", "threshold_bar", verified=False)
    sysobj.d["reference_runway_width_m"] = r3(runway_width_ft * FT)
    sysobj.d["unverified"].append(
        "threshold_bar: depends on runway width. Generated for a %d ft (%.2f m) runway: %d green lights on 10 ft centres "
        "across the threshold (count from Order 6850.2C para 200.d: 18 for 150 ft, 23 for 200 ft runways). Placed at x=0; the "
        "source puts them in line with the runway edge lights 'near the threshold' (Figure: 10 ft max). Regenerate for other widths. %s"
        % (runway_width_ft, runway_width_ft * FT, n, note_src))


def build():
    systems = []

    # ---------------- FAA ALSF-2 ----------------
    s = System("alsf_2", "ALSF-2", "FAA",
               "High-intensity approach lighting system with sequenced flashers, FAA standard for CAT II/III runways (2,400 ft).",
               [("faa_6850_2c", "Chapter 2, para 200.a and 200.b; Figure 2-1 ALSF-2 Configuration"),
                ("faa_ac_30j", "para 3.3.2 and Figure A-35 Touchdown Zone Lighting Layout (TDZ bar position, used for the side row bars per Figure 2-1 Note 1)"),
                ("faa_6850_2b", "para 200.a/200.b, Figure 2-1 (identical dimensions)")], 2400 * FT)
    cl = centred(5, 40.5 * IN)
    for st in range(1, 25):
        s.bar(-st * 100 * FT, cl, "white", "steady", "centreline_bar")
    s.bar(-1000 * FT, sym([(15 + 5 * k) * FT for k in range(8)]), "white", "steady", "crossbar_1000ft")
    inner_tdz = 36 * FT
    cl_out = 2 * 40.5 * IN
    gap = (inner_tdz - cl_out - 15 * FT) / 2.0
    s.bar(-500 * FT, sym([cl_out + gap + 5 * FT * k for k in range(4)]), "white", "steady", "crossbar_500ft")
    for st in range(1, 10):
        s.bar(-st * 100 * FT, sym([(36 + 5 * k) * FT for k in range(3)]), "red", "steady", "side_row_bar")
    rw = 150
    half = rw / 2.0 + 45
    n = int(round(2 * half / 5)) + 1
    for y in centred(n, 5 * FT):
        s.light(0.0, y, "green", "steady", "threshold_bar", verified=False)
    s.d["reference_runway_width_m"] = r3(rw * FT)
    s.flashers([-st * 100 * FT for st in range(24, 9, -1)])
    s.d["sequenced_flashers"] = {"appearance": "bluish-white, three intensity steps (6850.2C 200.b)", "stations_ft": [1000, 2400]}
    s.d["unverified"] += [
        "threshold_bar: 'a row of green filtered lights on 5 foot centers located within 10 feet of the threshold and extends across the runway threshold and outwards a distance of approximately 45 feet from the runway edge' (200.a). Generated for a 150 ft (45.72 m) runway as %d lights spanning +-120 ft, placed at x=0. Width-dependent and 'approximately'; regenerate for other runways." % n,
        "crossbar_500ft: lateral position derived, not stated: Figure 2-1 Note 2 puts the 4-light barrettes 'equidistant between side row bars and centerline bars'. With the centre-line bar edge at 2 x 40.5 in = 6.75 ft and the side-row inner light at 36 ft, each 15 ft barrette spans 13.875-28.875 ft. Marked verified because it follows from the stated rule.",
        "side_row_bar: Figure 2-1 Note 1 'locate side row bars in line with TDZ lights'; TDZ inner lights 36 ft from the centre line with 5 ft spacing (AC 150/5340-30J Figure A-35), so the red lights are at 36/41/46 ft.",
    ]
    s.d["notes"] += ["Sequenced flashers share the station of the centre-line bar (z=0 here). UFC 3-535-01 3-1.3.5 allows mounting them up to 4 ft below the steady lights.",
                     "Station tolerances (e.g. 1000 ft +-50 ft) from Figure 2-1 are not modelled; nominal positions are used."]
    systems.append(s.finish())

    # ---------------- FAA SSALR ----------------
    s = System("ssalr", "SSALR", "FAA",
               "Simplified short approach lighting system with runway alignment indicator lights; a CAT I operating mode of the ALSF-2/SSALR (2,400 ft).",
               [("faa_6850_2c", "Chapter 2, para 200.c; Figure 2-2 SSALR Configuration"), ("faa_6850_2b", "para 200.c, Figure 2-2")], 2400 * FT)
    faa_threshold_row(s, 150, "SSALR text (200.c) gives 10 ft centres but no count; the 150 ft count is taken from the MALS paragraph 200.d.")
    for st in range(2, 15, 2):
        s.bar(-st * 100 * FT, cl, "white", "steady", "centreline_bar")
    s.bar(-1000 * FT, sym([(15 + 5 * k) * FT for k in range(5)]), "white", "steady", "crossbar_1000ft")
    s.flashers([-x * FT for x in (2400, 2200, 2000, 1800, 1600)], group="rail_flasher")
    s.d["sequenced_flashers"] = {"appearance": "bluish-white (6850.2C 200.c)"}
    s.d["notes"] += ["Crossbar: two extra five-light bars, 5 ft light spacing, forming a 70 ft crossbar (outer lights 35 ft from the centre line; Figure 2-2 shows 20 ft bars 15 ft from the centre line)."]
    systems.append(s.finish())

    # ---------------- FAA MALS family ----------------
    def mals(sid, name, desc, extra_src, flash_xs_ft=None, group="sequenced_flasher", length_ft=1400):
        s = System(sid, name, "FAA", desc,
                   [("faa_6850_2c", "Chapter 2, para 200.d (MALS)%s" % extra_src[0])] + extra_src[1], length_ft * FT)
        faa_threshold_row(s, 150, "")
        bar_l = centred(5, 2.5 * FT)
        for st in range(2, 15, 2):
            s.bar(-st * 100 * FT, bar_l, "white", "steady", "centreline_bar")
        s.bar(-1000 * FT, sym([(23 + 2.5 * k) * FT for k in range(5)]), "white", "steady", "crossbar_1000ft")
        if flash_xs_ft:
            s.flashers([-x * FT for x in flash_xs_ft], group=group)
        s.d["notes"].append("MALS bars: five lights at about 2.5 ft spacing ('approximately 2 1/2 feet', 200.d); the 1000 ft crossbar is 66 ft wide, i.e. two extra bars whose centres are 28 ft from the centre line (Figure 2-3), spanning 23-33 ft.")
        return s

    s = mals("malsr", "MALSR", "Medium-intensity approach lighting system with runway alignment indicator lights, FAA standard CAT I system (2,400 ft).",
             (" and 200.f (MALSR); Figure 2-4 MALSR Configuration", [("faa_6850_2b", "para 200.d/200.f, Figure 2-4")]),
             [2400, 2200, 2000, 1800, 1600], group="rail_flasher", length_ft=2400)
    systems.append(s.finish())
    s = mals("malsf", "MALSF", "Medium-intensity approach lighting system with three sequenced flashers (1,400 ft).",
             (" and 200.e (MALSF); Figure 2-3 MALS and MALSF Configuration",
              [("faa_ac_30j", "para 7.4.1 MALSF (7.4.1.2: one flashing light at each of the three outermost centerline bars) and Figure A-78"),
               ("faa_6850_2b", "para 200.e ('located at the last three light bar stations')")]),
             [1400, 1200, 1000])
    systems.append(s.finish())

    # ---------------- FAA ODALS ----------------
    s = System("odals", "ODALS", "FAA",
               "Omnidirectional approach lighting system: five sequenced omnidirectional strobes on the extended centre line plus two threshold strobes, for non-precision runways (1,500 ft).",
               [("faa_6850_2c", "Chapter 2, para 200.g; Figure 2-5 ODALS Configuration"),
                ("faa_ac_30j", "para 7.4.3 ODALS (7.4.3.2, 7.4.3.3) and Figure A-80")], 1500 * FT)
    s.flashers([-x * FT for x in (1500, 1200, 900, 600, 300)], group="centreline_strobe")
    rw = 100
    for side in (-1, 1):
        s.light(0.0, side * (rw / 2.0 + 40) * FT, "white", "flashing", "threshold_strobe", verified=False)
    s.d["reference_runway_width_m"] = r3(rw * FT)
    s.d["unverified"] += [
        "threshold_strobe: 40 ft from each runway edge (75 ft when the runway has a VASI) per 200.g / AC 7.4.3.3. Generated for a 100 ft (30.48 m) runway at x=0 ('adjacent to the runway threshold'). Width-dependent; regenerate for other runways.",
        "threshold_strobe timing relative to the centre-line sequence is not stated in the sources read, so sequence_index is null.",
    ]
    s.d["notes"].append("All seven lights are omnidirectional strobes (AC 7.4.3.1); colour taken as white (not stated as coloured in the sources).")
    systems.append(s.finish())

    # ---------------- ALSF-1 (US DoD UFC) ----------------
    s = System("alsf_1", "ALSF-1", "US DoD (UFC)",
               "High-intensity approach lighting system with sequenced flashers, CAT I (3,000 ft military configuration).",
               [("ufc_3_535_01", "para 3-1.3 Configuration, 3-1.3.1 to 3-1.3.5; Figure 3-1 ALSF-1 Configuration")], 3000 * FT)
    for st in range(1, 31):
        s.bar(-st * 100 * FT, cl, "white", "steady", "centreline_bar")
    s.bar(-100 * FT, sym([(75 + 3.5 * k) * FT for k in range(5)]), "red", "steady", "pre_threshold_bar", verified=False)
    s.bar(-200 * FT, sym([(15 + 5 * k) * FT for k in range(3)]), "red", "steady", "terminating_bar")
    s.bar(-1000 * FT, sym([(15 + 5 * k) * FT for k in range(8)]), "white", "steady", "crossbar_1000ft")
    s.flashers([-st * 100 * FT for st in range(30, 9, -1)])
    s.d["unverified"] += [
        "pre_threshold_bar: innermost light 'not less than 75 feet (22.5 m) nor more than 80 feet (24 m)' from the centre line (3-1.3.1); 75 ft chosen.",
        "Source status: this is the 2017 UFC (archive copy watermarked CANCELLED). The current FAA Order 6850.2C does not describe ALSF-1, so no current FAA civil definition was available. The AIM shows ALSF-1 at 2,400 ft as well; this file follows the UFC 3,000 ft layout.",
    ]
    s.d["notes"] += ["Threshold lights are not part of the UFC ALSF-1 description (3-1.3.6 refers to chapter 4) and are not included.",
                     "21 sequenced flashers from station 10+00 to 30+00 (3-1.3.5)."]
    systems.append(s.finish())

    # ---------------- ICAO simple ----------------
    s = System("icao_simple", "ICAO simple approach lighting system", "ICAO",
               "Centre line of single light sources at 60 m intervals to 420 m, crossbar 30 m long at 300 m.",
               [("icao_a14", "Chapter 5, 5.3.4.2 to 5.3.4.7 (simple approach lighting system)"),
                ("easa_cs_adr_dsn", "CS ADR-DSN.M.626 (same rules; crossbar spacing guidance)")], 420)
    for x in range(60, 421, 60):
        s.light(-x, 0.0, "white", "steady", "centreline")
    s.bar(-300, sym([2.5 * k for k in range(1, 7)]), "white", "steady", "crossbar_300m", verified=False)
    s.d["unverified"] += [
        "crossbar_300m: Annex 14 5.3.4.3 asks for a 'linear effect' (gaps of up to 6 m each side of the centre line allowed for a 30 m crossbar) but fixes no light spacing; CS ADR-DSN.M.626(b)(3) notes spacings of 1 m to 4 m are in use. Generated with 2.5 m spacing out to +-15 m (30 m crossbar option of 5.3.4.2; the 18 m option is not generated).",
        "colour: Annex 14 5.3.4.7 requires fixed lights distinguishable from other lights but no colour; white chosen (CS ADR-DSN.M.626(d): 'preferably fixed lights showing variable white').",
        "centre line uses the 60 m interval / single-source options of 5.3.4.4 and 5.3.4.7 a); the 30 m interval and 3 m barrette options are not generated.",
    ]
    systems.append(s.finish())

    # ---------------- ICAO CAT I (barrettes + flashers) ----------------
    bl = centred(5, 1.0)
    s = System("icao_cat_1", "ICAO precision approach category I lighting system", "ICAO",
               "Centre line of barrettes at 30 m intervals to 900 m, each supplemented by a sequenced flashing light, crossbar 30 m at 300 m.",
               [("icao_a14", "Chapter 5, 5.3.4.10 to 5.3.4.18 (barrette option 5.3.4.14 b)); Attachment A section 11 not consulted"),
                ("easa_cs_adr_dsn", "CS ADR-DSN.M.630")], 900)
    for x in range(30, 901, 30):
        s.bar(-x, bl, "white", "steady", "centreline_barrette", verified=False)
    s.bar(-300, sym([2.0 + 2.6 * k for k in range(1, 6)]), "white", "steady", "crossbar_300m", verified=False)
    s.flashers([-x for x in range(900, 29, -30)])
    s.d["unverified"] += [
        "centreline_barrette: Annex 14 5.3.4.16 requires barrettes of at least 4 m with point sources at most 1.5 m apart; generated as 5 lights at 1.0 m (4 m). The exact light count per barrette is a choice.",
        "crossbar_300m: 30 m long (5.3.4.10) with a linear effect and gaps of at most 6 m (5.3.4.11); no spacing is given. Generated with 2.6 m spacing from the barrette end (2 m) to +-15 m.",
        "sequenced flashers: 5.3.4.17 is a Recommendation ('each barrette should be supplemented by a flashing light'); one flasher per barrette is generated at the barrette centre.",
    ]
    s.d["notes"].append("Alternative distance-coded single-source layout (5.3.4.14 a) with crossbars at 150/300/450/600/750 m) is in icao_cat_1_distance_coded.json.")
    systems.append(s.finish())

    # ---------------- ICAO CAT I distance-coded ----------------
    s = System("icao_cat_1_distance_coded", "ICAO precision approach category I lighting system (distance-coded single sources)", "ICAO",
               "Centre line of 1/2/3 light sources per position (inner/central/outer 300 m) at 30 m intervals, with crossbars at 150, 300, 450, 600 and 750 m whose ends converge on the runway centre line 300 m beyond the threshold.",
               [("icao_a14", "Chapter 5, 5.3.4.10 to 5.3.4.14 a), 5.3.4.19, 5.3.4.20; Attachment A section 11 not consulted")], 900)
    for x in range(30, 901, 30):
        if x <= 300:
            ys, v = [0.0], True
        elif x <= 600:
            ys, v = [-0.75, 0.75], False
        else:
            ys, v = [-1.5, 0.0, 1.5], False
        s.bar(-x, ys, "white", "steady", "centreline", verified=v)
    for x in (150, 300, 450, 600, 750):
        hw = 15.0 * (300 + x) / 600.0
        n = int(math.ceil((hw - 3.0) / 2.7))
        ys = [3.0 + (hw - 3.0) * k / n for k in range(n + 1)]
        s.bar(-x, sym(ys), "white", "steady", "crossbar_%dm" % x, verified=False)
    s.d["unverified"] += [
        "centreline: 5.3.4.14 a) gives one source in the inner 300 m, two in the central 300 m and three in the outer 300 m, but not their lateral spacing; 1.5 m apart is used (two at +-0.75 m, three at 0/+-1.5 m).",
        "crossbars: 5.3.4.20 lets the crossbar ends lie on lines parallel to the centre line or converging on the runway centre line 300 m from the threshold; the converging option is used, so the half-lengths are 11.25/15/18.75/22.5/26.25 m (300 m crossbar = 30 m long per 5.3.4.10). Light spacing (<= 2.7 m, starting 3 m from the centre line, i.e. a 6 m central gap) is a choice within 5.3.4.19.",
    ]
    systems.append(s.finish())

    # ---------------- ICAO CAT II/III ----------------
    s = System("icao_cat_2_3", "ICAO precision approach category II and III lighting system", "ICAO",
               "Centre line of barrettes at 30 m intervals to 900 m (flashers beyond 300 m), red side-row barrettes to 270 m, crossbars at 150 m and 300 m (Annex 14 Figure 5-14 layout).",
               [("icao_a14", "Chapter 5, 5.3.4.22 to 5.3.4.39, Figure 5-14; 5.3.13.2 to 5.3.13.4 (touchdown zone barrettes, which the side rows must match)"),
                ("easa_cs_adr_dsn", "CS ADR-DSN.M.635")], 900)
    for x in range(30, 901, 30):
        s.bar(-x, bl, "white", "steady", "centreline_barrette", verified=False)
    side = [9.0, 10.5, 12.0]
    for x in range(30, 271, 30):
        s.bar(-x, sym(side), "red", "steady", "side_row_barrette", verified=False)
    s.bar(-150, sym([2.0 + 7.0 * k / 3.0 for k in (1, 2)]), "white", "steady", "crossbar_150m", verified=False)
    s.bar(-300, sym([2.0 + 2.6 * k for k in range(1, 6)]), "white", "steady", "crossbar_300m", verified=False)
    s.flashers([-x for x in range(900, 300, -30)])
    s.d["unverified"] += [
        "centreline_barrette: at least 4 m, point sources at most 1.5 m apart (5.3.4.33); generated as 5 lights at 1.0 m.",
        "side_row_barrette: gauge between innermost side-row lights 18 m to 22.5 m, preferably 18 m, and equal to the TDZ gauge (5.3.4.24); 18 m used (inner lights at +-9 m). Barrette length and spacing must equal the TDZ barrettes (5.3.4.36): at least 3 lights at most 1.5 m apart, 3 m to 4.5 m long (5.3.13.3/5.3.13.4); 3 lights at 1.5 m used.",
        "crossbar_150m 'shall fill in the gaps between the centre line and side row lights' (5.3.4.25), lights at most 2.7 m apart (5.3.4.37): two lights each side at 4.33 m and 6.67 m (a choice).",
        "crossbar_300m extends to 15 m each side (5.3.4.26), at most 2.7 m spacing (5.3.4.37): lights every 2.6 m from 4.6 m to 15 m (a choice).",
        "sequenced flashers beyond 300 m: 5.3.4.34 is a Recommendation; one flasher per barrette from 330 m to 900 m is generated.",
    ]
    s.d["notes"].append("Threshold, runway edge, centre line and TDZ lights are runway lighting, not part of the approach lighting system, and are not included.")
    systems.append(s.finish())
    return systems


def main():
    os.makedirs(OUT, exist_ok=True)
    systems = build()
    index = {"schema": "vc.approach_lights.index.v1", "coordinate_frame": FRAME, "systems": []}
    for d in systems:
        with open(os.path.join(OUT, d["id"] + ".json"), "w") as f:
            json.dump(d, f, indent=1)
            f.write("\n")
        index["systems"].append({"id": d["id"], "file": d["id"] + ".json", "system": d["system"], "authority": d["authority"],
                                 "lights": d["light_count"], "length_m": d["length_m"], "fully_verified": d["verified"],
                                 "unverified_items": len(d["unverified"])})
        print("%-28s %4d lights  verified=%s" % (d["id"], d["light_count"], d["verified"]))
    with open(os.path.join(OUT, "index.json"), "w") as f:
        json.dump(index, f, indent=1)
        f.write("\n")


if __name__ == "__main__":
    main()
