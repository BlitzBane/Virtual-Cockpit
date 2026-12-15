# Synthetic vision (SVS/SVT) display conventions

Purpose: give Virtual Cockpit's OpenGL ES 3 synthetic-vision PFD view the conventions that certified SVS follow. This covers terrain colouring, the horizon, the flight path marker, obstacles, runways and field of view (FOV).

Virtual Cockpit is **not** a certified avionics product. These sources describe what certified systems must do. We use them as design guidance only.

Every claim cites a document and section. The documents were read from local copies in `/workspace/vc-studio/research/refs/` on the build box. Items I could not confirm are marked **(unverified)**.

## Sources and revision status (checked December 2026)

| Key | Document | Status | URL |
|---|---|---|---|
| 20-185A | FAA AC 20-185A, *Airworthiness Approval of Synthetic Vision Systems* (01/27/2021) | Current SVS guidance | https://www.faa.gov/documentLibrary/media/Advisory_Circular/AC_20-185A.pdf |
| 20-167B | FAA AC 20-167B, *Airworthiness Approval of Enhanced Vision System, Enhanced Flight Vision System, and Combined Vision System* (09/08/2025) | Current. It **cancels AC 20-167A**, which the brief named. 20-167A/B cover EVS/EFVS/CVS, not pure SVS; SVS is in 20-185A. | FAA AC library: https://www.faa.gov/regulations_policies/advisory_circulars (search "20-167B"). The direct PDF path is **(unverified)**. |
| 23-26 | FAA AC 23-26, *Synthetic Vision and Pathway Depictions on the Primary Flight Display* (12/22/05) | Cancelled. Cited here as historical rationale only. | FAA AC library (search "23-26"). The direct PDF path is **(unverified)**. |
| TP-2008 | NASA/TP-2008-215130, *Aspects of Synthetic Vision Display Systems and the Best Practices of the NASA's SVS Project* (Parrish et al., May 2008) | Research | https://ntrs.nasa.gov/citations/20080018605 |
| TP-2007 | NASA/TP-2007-214864, *Terrain Portrayal for Synthetic Vision Systems Head-Down Displays Evaluation Results* (Hughes & Glaab, April 2007) | Research | https://ntrs.nasa.gov/citations/20070018034 |
| DO-315A | RTCA DO-315A, the SVS minimum aviation system performance standards (MASPS) that 20-185A §4.1.1 calls for | Paywalled. **Not read.** | https://www.rtca.org (purchase). Contents **(unverified)**. |


## 1. Terrain colouring and texture

| Convention | Source |
|---|---|
| Sky/ground separation must be obvious. Blue over brown is the conventional scheme. Constant brown terrain works, and is better with texturing and shading. | 23-26 §7.g |
| Show large bodies of water (oceans, major rivers, large lakes), e.g. blue over dark blue or black. Use texturing to tell water from sky. | 23-26 §7.g(1); 20-185A §4.1.2.7.3 |
| Colour bands showing terrain height *relative to the aircraft* can improve elevation cues. Control the sun angle so shadows don't hide terrain. Consider sunlight readability and night brightness. | 23-26 §7.g(2) |
| Terrain depiction must not make the threat look smaller. Beware of non-1:1 (minified) depiction. | 20-185A §4.1.2.7.1–4.1.2.7.2 |
| NASA "hybrid"/elevation-based texture: green at field elevation, getting darker then lighter brown with height. Red/yellow altitude shading was distracting except for TAWS cautions. | TP-2008 §6.1.1.4 (pp. 60–62) |
| Elevation-based generic (EBG) texture: 12 equal-height bands styled like VFR sectional colours, dark low to light high, with green at field elevation | TP-2007 (texture concepts section) |
| DEM resolution: 30 arc-sec "rounds off" peaks and fills valleys. New systems should meet 15 equatorial arc-sec or better. | 20-185A App. C.4; 23-26 §7.j |
| Airport terrain: flatten ("bulldoze") the DEM under the airport and insert runway models | TP-2008 §6.1.1.4 |

**Virtual Cockpit choice:**
- Copernicus GLO-30 (1 arc-sec) beats the 15 arc-sec guidance. Use max-per-cell downsampling for LODs, so peaks are never lowered (matches 20-185A C.4 intent).
- Use relative-altitude colour bands only as an optional TAWS-style overlay (amber/red), per TP-2008.

## 2. Horizon / zero-pitch line

| Convention | Source |
|---|---|
| The zero-pitch line needs high contrast on any background. Realistic or multi-hue terrain needs an outlined line. | 23-26 §7.e(1) |
| Terrain above the aircraft appears above the zero-pitch line, and terrain below appears below it. | 23-26 §7.c |
| The artificial horizon line and attitude symbology must stay prominent. Keep the SV image during unusual attitudes so recovery is toward the correct horizon. | 20-185A App. C.6.1–C.6.3 |
| Horizon line gapped around the velocity vector. Split pitch ladder. | TP-2008 §6.1.2.1.2.8 |
| The pitch ladder and symbology are always drawn on top of terrain and obstacles (layer priority). | 23-26 §7.g(3) |

**Virtual Cockpit choice:**
- Draw the zero-pitch line full-width, white with a 1 px black halo.
- Draw symbology last, with depth test off.

## 3. Flight path marker (FPM / velocity vector)

| Convention | Source |
|---|---|
| Recommended on an SVS PFD: a flight path or velocity vector shows the pilot where the aircraft is going against the terrain. | 20-185A §4.1.2.5.1 |
| A quickened FPM was used in NASA concepts | TP-2008 §6.1.2.1.2.1 |
| Halo/outline on symbology for legibility over terrain | TP-2008 §6.1.2.1.1 |

**Virtual Cockpit choice:**
- Compute the FPM from the GPS track/ground speed and vertical speed: γ = atan2(VS, GS), drift = track − heading.
- It must be conformal with the 3D camera.

## 4. Obstacles

| Convention | Source |
|---|---|
| Show obstacles judged hazardous. Above about 5,000 ft AGL most are not, but in the terminal area even obstacles under 1,000 ft can be. | 20-185A §4.1.2.7.5 |
| Government databases include all obstacles over 200 ft. Towers and tall buildings are a real threat on flat-looking terrain. | 23-26 §7.i(a) |
| NASA depiction: white "barber pole" with red stripes, orange when the height is unknown, haloed | TP-2008 §6.1.2.1.2.5 |

## 5. Runways

| Convention | Source |
|---|---|
| Runway elevations must be accurate at the approach ends | 20-185A §4.1.2.7.4 |
| Displaying runways is desirable. "The runway anchors the approach." | 23-26 §7.i(b) |
| Runway outline, and white markings with a black halo, in NASA concepts | TP-2008 §6.1.2.1.1, §6.1.2.1.2.7 |
| Runway data per DO-276C / AC 20-153B (aeronautical database integrity) | 20-185A §4.1.2.6 |

**Virtual Cockpit choice:**
- Generate runway meshes from OSM/AAI geometry, with markings drawn per `airport-markings-lighting.md`.
- Set the threshold elevation from the airport database, not the DEM.

## 6. Field of view and the complementary map

| Convention | Source |
|---|---|
| The SVS FOV is shown on a complementary plan-view map (navigation display/MFD) | 23-26 §7.f(2); 20-185A App. C.2 |
| Conformal FOV = unity minification. On an ARINC Size-D PFD, 30° FOV gave minification factor (MF) 2.1 and 60° gave MF 4.1. TP-2007's (different) display gave 2.6 / 5.3 / 7.9 for 30/60/90°. | TP-2008 §6.1.2.2.1; TP-2007 (FOV section) |
| Best practice: pilot-selectable 90/60/30° FOV, regardless of display size. Wider than 90° looked distorted, like a fish-eye. | TP-2008 §6.1.2.2.1.1 |
| (Context) The out-the-window projected scene in the TP-2007 simulator covered about 41° × 29°. That is the OTW visual, not the SVS FOV. | TP-2007 (Front Visual) |
| Minimums callout capability recommended | 20-185A App. C.3; 23-26 §7.h |

**Virtual Cockpit choice:**
- Default horizontal FOV 60°, with a 30/60/90° toggle.
- On the Z Fold unfolded (about 4:3.5), vertical FOV follows the aspect ratio.
- Draw the FOV wedge on the moving map.

## Not covered / unverified
- RTCA DO-315A/B and DO-341 contents (paywalled) **(unverified)**.
- AC 25-11B (10/07/14) colour-coding tables for transport displays were downloaded but not extracted for this note **(unverified)**.
