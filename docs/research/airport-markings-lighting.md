# Airport markings and lighting: reference dimensions for procedural drawing

Purpose: the numbers Virtual Cockpit's procedural runway/taxiway painter and night-light layer should use. These come from
public regulatory text. No vendor chart artwork was copied or used.

Every row cites a document **and** its section or paragraph. Values were read from the PDF text of the sources below,
which were downloaded to `/workspace/vc-studio/research/refs/` on the build box. Anything I could not confirm in that text is marked **(unverified)**.

## Sources (revision status checked December 2026)

| Key | Document | Revision / date | URL |
|---|---|---|---|
| FAA-M | FAA AC 150/5340-1M, *Standards for Airport Markings*, Change 1 | AC 5/10/2019, Chg 1 12/23/2020. Current on the FAA AC list when checked (errata page updated 6/24/2025). | https://www.faa.gov/documentLibrary/media/Advisory_Circular/150-5340-1M-Chg-1-Airport-Markings.pdf |
| FAA-L | FAA AC 150/5340-30J, *Design and Installation Details for Airport Visual Aids* | 2/12/2018 (errata 17 Nov 2020). Current when checked. | https://www.faa.gov/documentLibrary/media/Advisory_Circular/150-5340-30J.pdf |
| ICAO | ICAO Annex 14, *Aerodromes*, Volume I, 9th edition (July 2022). The pages carry amendment date 3/11/22. | Consolidated copy published by the Swiss FOCA (BAZL) | https://www.bazl.admin.ch/dam/en/sd-web/PzvzqQpFptul/an14_v1_cons |

Caveat: ICAO Annex 14 is sold by ICAO. The BAZL copy is the Swiss authority's public consolidated version. India (AAI/DGCA) follows Annex 14 through
DGCA CAR Section 4 Series B Part I. I did **not** cross-check that CAR here **(unverified)**.

## 1. Runway markings: FAA vs ICAO

All markings are white unless noted. FAA-M ¶1.4.1.1 lists the markings that need black borders on light pavement.

| Element | FAA AC 150/5340-1M Chg 1 | Cite (FAA) | ICAO Annex 14 Vol I | Cite (ICAO) |
|---|---|---|---|---|
| Threshold stripes: length × width | 150 ft (45.7 m) × 5.75 ft (1.75 m). Gaps 5.75 ft (1.75 m). The two stripes nearest the centreline are double-spaced (11.5 ft / 3.5 m). | ¶2.5 Characteristics, item 2 | ≥30 m long, ≈1.80 m wide, ≈1.80 m spacing. Double spacing at the centreline. 22.5 m centre gap where the designator sits inside the threshold marking. | §5.2.4.5 |
| Threshold set-back | Starts 20 ft (6 m) from the start of the runway | ¶2.5 Location | Not stated in the extracted text **(unverified)**. Figure 5-2 shows the layout. | §5.2.4 / Fig. 5-2 |
| Threshold stripe count vs runway width | 60 ft (18.3 m): 4. 75 ft (22.9 m): 6. 100 ft (30.5 m): 8. 150 ft (45.7 m): 12. 200 ft (61 m): 16. | ¶2.5, Table 2-2 | 45 m: 12. 60 m: 16. For 18/23/30 m (4/6/8), the text extraction garbled the table, so those three rows are **(unverified)**. | §5.2.4.4 |
| Threshold stripe lateral extent | — | — | Stripes reach within 3 m of the runway edge or 27 m either side of the centreline, whichever is smaller | §5.2.4.5 |
| Designator (numbers/letters) | 60 ft (18.3 m) tall. Numerals 6 and 9 are 63 ft (18.9 m) ("Rule of 69"). Number = magnetic azimuth ÷ 10, rounded. Parallel runways add L/C/R. | ¶2.3 Characteristics; ¶2.3.6 centring; Fig. A-6 | Figure 5-3 (not extracted) **(unverified)** | §5.2.2 |
| Centreline stripe/gap | 120 ft (36.5 m) stripe, 80 ft (24.3 m) gap. Near midpoint the minimum is an 80 ft stripe and a 40 ft gap. | ¶2.4 Characteristics, items 1 and 3 | Stripe + gap 50–75 m. Stripe ≥ the longer of the gap or 30 m. | §5.2.3.3 |
| Centreline width | Precision 36 in (90 cm). Non-precision 18 in (45 cm). Visual 12 in (30 cm). | ¶2.4 Characteristics, item 2 | 0.90 m (PA CAT II/III). 0.45 m (NPA code 3–4 and CAT I). 0.30 m (NPA code 1–2 and non-instrument). | §5.2.3.4 |
| Aiming point: start | Preferred 1,020 ft (311 m) from the threshold (±200 ft / 61 m tolerance allowed) | ¶2.6 Location | By landing distance available (LDA): <800 m → 150 m. 800–1200 m → 250 m. 1200–2400 m → 300 m. ≥2400 m → 400 m. With a VASI/PAPI, it coincides with the visual approach slope origin. | §5.2.5.3, Table 5-1 |
| Aiming point: length | 150 ft (45.7 m) if the runway is ≥4,200 ft (1,280 m), otherwise 100 ft (30.5 m) | ¶2.6.5 | 30–45 m (LDA <1200 m). 45–60 m (≥1200 m). | Table 5-1 |
| Aiming point: width | 30 ft (9.1 m) for runways ≥150 ft wide. 20 ft (6 m) for 100 ft. 15 ft (5 m) for 75 ft. 12 ft (3.7 m) for 60 ft. | ¶2.6.5 | 4 m / 6 m / 6–10 m / 6–10 m (Table 5-1 columns 2–5) | Table 5-1 |
| Aiming point: inner lateral spacing | 72 ft (21.6 m) for ≥150 ft wide. 48 ft (14.6 m) for 100 ft. 36 ft (11.0 m) for 75 ft. 28.8 ft (8.8 m) for 60 ft. | ¶2.6.5 (repeated in ¶2.7) | 6 m / 9 m / 18–22.5 m / 18–22.5 m | Table 5-1 |
| Touchdown zone (TDZ) bars | Runways ≥150 ft: each bar 75 ft (22.9 m) × 6 ft (1.8 m), 5 ft (1.5 m) between bars on one side. Narrower runways scale the width and gap pro rata; the length is unchanged. | ¶2.7 Characteristics, items 1–2 | Pattern A: ≥22.5 m × 3 m. Pattern B: stripes ≥22.5 m × 1.8 m with 1.5 m between them. | §5.2.6.4 |
| TDZ longitudinal layout | 500 ft groupings up to 3,000 ft from the threshold, with a 900 ft (275 m) no-marking zone either side of the midpoint. Tables 2-3/2-4 set groupings by runway length. | ¶2.7.3.1, Tables 2-3/2-4 | Pairs every 150 m from the threshold. Delete pairs within 50 m of the aiming point. Number of pairs by LDA: <900 m: 1. 900–1200 m: 2. 1200–1500 m: 3. 1500–2400 m: 4. ≥2400 m: 6. | §5.2.6.3 (table), §5.2.6.4 |
| Edge / side stripe | Width ≥36 in (90 cm) on runways ≥100 ft wide, ≥18 in (45 cm) on narrower runways. Full length. | ¶2.8 Characteristics | Outer edge of the stripe on the runway edge. On runways >60 m wide, place it 30 m from the centreline. Width: Annex §5.2.7.5 not extracted **(unverified)**. | §5.2.7.3 |

The 500 ft grouping spacing in the TDZ row is drawn from Figure A-1 and the Note to Table 2-3 (975 ft + 3,000 ft scheme). Treat the exact per-group spacing as **(unverified)** until it is read off Figure A-1.

## 2. Taxiway and holding-position markings (yellow)

| Element | FAA AC 150/5340-1M Chg 1 | Cite | ICAO Annex 14 Vol I | Cite |
|---|---|---|---|---|
| Runway holding position, Pattern A | Two solid lines and two dashed lines with three spaces, all 12 in (30 cm), across the full taxiway width. A dash is centred on the taxiway centreline. The solid lines are on the holding side, so the dashed lines are nearer the runway. Non-Part-139 airports without a tower may use 6 in (15 cm). Black outline on light pavement. | ¶3.3.4.1, ¶3.3.4.4; Fig. A-13 | Pattern A at non-instrument/NPA/take-off runway intersections. Dimensions are in Figure 5-6 **(unverified, figure not extracted)**. | §5.2.10.2 |
| ILS holding position, Pattern B | Two parallel lines, 2 ft (0.6 m) wide and 4 ft (1.2 m) apart, joined by pairs of perpendicular lines 1 ft (0.3 m) wide and 1 ft apart, repeating every 10 ft (3 m). Full taxiway width. | ¶3.4.4.1 | At a precision-runway intersection with 2 or 3 holding positions: Pattern A closest to the runway, Pattern B farther out | §5.2.10.3 |
| Taxiway centreline width | 6 in (15 cm), or 12 in (30 cm) for LVO/SMGCS routes, confusing intersections, or where the operator chooses. Black outline on light pavement. | ¶4.2.5.1 and sub-paragraphs | ≥15 cm, continuous except at holding position markings | §5.2.8.10 |
| Enhanced taxiway centreline | Two parallel rows of yellow dashes, one either side of the centreline, only on taxiways that directly enter a runway. Case 1: the first dashes start 6–12 in (15–30 cm) from Pattern A, 9 ft (2.7 m) long × 6 in (15 cm) wide. | ¶4.3 Purpose / Characteristics; Fig. D-1 | — | — |
| Taxiway edge: continuous | Two 6 in (15 cm) lines, 6 in (15 cm) apart edge to edge | ¶4.4.1.1; Fig. C-3 | — | — |
| Taxiway edge: dashed | Two 6 in (15 cm) lines 6 in apart, as dashes 15 ft (4.5 m) long with 25 ft (7.5 m) gaps | ¶4.4.1.2 | — | — |

## 3. Lighting: spacing and colours

| Element | FAA AC 150/5340-30J | Cite (FAA) | ICAO Annex 14 Vol I | Cite (ICAO) |
|---|---|---|---|---|
| Runway edge lights: position | 2 ft (0.6 m) to 10 ft (3 m) outside the full-strength pavement edge (10 ft recommended for jets) | ¶2.3.1.2.1 items 1–2 | Along the declared runway edges or ≤3 m outside them. Two parallel rows. | §5.3.9.3–5.3.9.4 |
| Runway edge lights: spacing | ≤200 ft (61 m) longitudinal. Lights opposite each other across the runway, on a perpendicular line. | ¶2.3.1.2.1 items 3–4 | ≤60 m (instrument), ≤100 m (non-instrument). Opposite lights at right angles to the axis. | §5.3.9.6 |
| Runway edge lights: colour | White. On MIRL/HIRL instrument runways, yellow in the caution zone (last 2,000 ft / 610 m or half the runway, whichever is less), facing the instrument threshold. | ¶2.3.1.1.2 | Variable white. Exceptions: (a) red toward the approach before a displaced threshold. (b) Yellow allowed on the last 600 m or one-third of the runway, whichever is less, at the far end from the take-off start. | §5.3.9.7 |
| Threshold lights | Green outward (toward the approach), red toward the runway (runway end). Usually a split-lens fixture. | ¶2.3.2.1.1 | Threshold and wing-bar lights: fixed unidirectional green toward the approach | §5.3.10.9 |
| Runway end lights | Red, as part of the same threshold fixture | ¶2.3.2.1.1 | Fixed unidirectional red, shown in the direction of the runway | §5.3.11.4 |
| Displaced threshold | Edge lights before a displaced threshold show red toward the approach | ¶2.3.2.1.2 | Displaced-threshold exception to white edge lights | §5.3.9.7 a) |
| Taxiway edge lights | Blue | Fig. A-series note 4 (e.g. text near ¶2.5.1) | Fixed blue, visible up to ≥75° above the horizontal | §5.3.18.7 |
| Taxiway centreline lights | — | ch. 4 | Green. Exit taxiways alternate green/yellow out to the ILS critical-area boundary. | §5.3.17.6–5.3.17.7 |
| Simple approach lighting | — | — | Centreline ≥420 m. Crossbar 18 m or 30 m long at 300 m. | §5.3.4.2 |
| CAT I precision approach lighting | MALSR is the FAA system (see FAA-L for its layout) **(details not extracted)** | FAA-L ch. on ALS | Centreline over 900 m. Crossbar 30 m long at 300 m. Crossbar gaps ≤6 m either side of the centreline. | §5.3.4.10–5.3.4.11 |
| PAPI | — (FAA PAPI siting is in FAA-L; not extracted here) **(unverified)** | — | Wing bar of 4 equally spaced sharp-transition units, normally on the left side of the runway. On-slope: 2 red (inboard) + 2 white (outboard). Above slope: 1 red + 3 white. The red→white transition appears within 3′ of arc at ≥300 m. | §5.3.5.24, §5.3.5.26, §5.3.5.30 |
| APAPI | — | — | Wing bar of 2 units | §5.3.5.25 |

## 4. How Virtual Cockpit should use this (design decisions, not regulatory claims)

- **Default profile.** Use the ICAO values for India (VABB, VOMM, VIDP). AAI aerodromes follow Annex 14; the DGCA CAR cross-check is **(unverified)**. Use the FAA profile for US airports (K***).
  - Pick the profile from the ICAO prefix of the airport ident.
- **Precision runway default (ICAO, 45 m wide, LDA ≥2400 m):**
  - 12 threshold stripes, 30 m × 1.8 m with 1.8 m gaps
  - centreline 30 m stripe / 20–45 m gap, 0.90 m wide on CAT II/III
  - aiming point at 400 m, 45–60 m × 6–10 m, inner spacing 18–22.5 m
  - 6 TDZ pairs at 150 m pitch
- **Geometry source.** OSM `aeroway=runway` gives the centreline and width. Derive the threshold, designator, aiming point and TDZ procedurally from the table rows above. Never trace them from a chart image.
- **Night layer.**
  - edge white, with yellow for the last 600 m or one-third of the runway (ICAO §5.3.9.7 b)
  - threshold green, end red
  - taxiway edge blue, taxiway centreline green
  - PAPI 4 units on the left
  - These colours match the `lens_white` / `lens_red` / `lens_green` / `lens_yellow` emissive regions in `assets/kit/atlas/airside.json`.
- **Small screens.** At phone scale, 0.3–0.9 m lines fall under one pixel beyond about 1 km. Clamp line width to ≥1 px in screen space, but keep the true geometric positions.
