# GEAR-SUMMARY - split landing-gear aircraft models

Branch grok/aircraft-gear (based on main 4308c92). Built by Skunkworks (vc-studio) for Claude Code integration. Generated 2026-12-16 16:25 IST.

## Status

**Scope: narrow only.** Aditya reduced the scope on 16 Dec 2026: "Lets not do it for all the models. we dont need for ATR etc. Just 737/Airbus 320 is good". So only `narrow` (the generic narrowbody standing for the 737/A320 class) is delivered and listed in the manifest. The other models on main (bizjet, ga_single, quad, turboprop, wide) were not done.

Note: `regional` was built and pushed (commit f035343) before the scope change. Its files stay under assets/models/aircraft/regional/ without any history rewrite, but it is **not in the manifest and not maintained**. Its part files also still use the old body-coordinate convention (vertices in body frame, not hinge-local), so do not integrate it as-is.

| model | category | gear | status | body tris | parts | max gear tris | max door tris | bytes (obj+mtl+glb+atlas) | validator |
|---|---|---|---|---|---|---|---|---|---|
| narrow | narrowbody | retractable | done | 4590 | 11 | 388 | 76 | 603,884 | PASS |

Validator (tools/assets2/validate_gear.py, report in tools/assets2/validate_gear-report.txt): **RESULT: PASS - 1 aircraft, 789 checks, 0 failures**

Branch addition so far: 1.60 MB (limit 15 MB).

## Frame and file layout (read this first)

- One body frame per aircraft, the same as the existing models on main: metres, +X = right wing, +Y = up, +Z = aft, **nose points -Z**. The origin is on the fuselage centreline (nose near -L/2, tail near +L/2), so the gear-down ground plane is at a negative y, given per aircraft as `ground_plane_y_gear_down` (e.g. -3.32 for narrow).
- Primary format: Wavefront OBJ (`f v//vn`, triangulated, CCW = outward, `mtllib <part>.mtl`) with a same-named MTL (Kd = metadata base_color_hex). Each part also has a same-named .glb in the **same frame** (glTF 2.0, one mesh, one TRIANGLES primitive, POSITION/NORMAL/TEXCOORD_0 float32, UNSIGNED_SHORT indices, no extensions/materials/images). GLB colours come from `atlas.png` (1024x1024 flat-colour swatches, one 64 px cell per material; each UV points at its cell centre).
- Files: `assets/models/aircraft/<id>/body.*`, `gear_*.*`, `door_*.*`, `atlas.png`; manifest `assets/models/aircraft_manifest.json` (paths relative to assets/models/; `file` = OBJ).
- **Every gear/door part file has its origin at its HINGE** (as the spec requires): body-frame position = local vertex + `hinge_m`. The parts are modelled in the gear-DOWN pose. `hinge_m` and `axis` are in the body frame (as the correction requires). The first two pushes (narrow 6839828, regional f035343) had parts in body coordinates. The follow-up commits replaced them with hinge-local parts.
- Material names follow the existing style; the prefix before the first `_` is the SpotView paint key. One new material: `dark_wheel_well` (#17191D, paint key `dark`) for the wheel-well recesses.

## Animation contract

- t = retraction progress, 0 = down, 1 = up, over `retract_s`. Extension plays t from 1 to 0 over `extend_s`.
- angle(t) = piecewise-linear interpolation of `keys` [[t, deg], ...], clamped. Part model matrix = T(hinge_m) R(axis, angle(t)), applied to hinge-local vertices (right-hand rule about the unit `axis`). At t=0 it is just T(hinge_m), which gives the assembled gear-down aircraft. If a part has `parent` (bogie sub-parts only), pre-multiply by the parent pose in body coordinates, P_parent(t) = T(h_p) R_p(t) T(-h_p).
- `retract_deg` is the net down-to-up angle. Doors that open and then close again have retract_deg 0, and the excursion is in `keys` and `open_deg`. Doors with `open_when_down: true` are modelled open and close at the end of retraction.
- Fixed gear: `fixed: true`, retract_deg 0, no keys. hinge_m is only the structural attach point (top of the leg).

## Per-model detail

### narrow - Generic narrowbody twinjet

| part | kind | tris | obj bytes | glb bytes | hinge_m | axis | retract_deg | keys |
|---|---|---|---|---|---|---|---|---|
| body | body | 4590 | 276,627 | 147,044 | - | - | - | - |
| gear_nose | gear | 324 | 14,342 | 14,720 | [0.0, -1.35, -14.63] | [1.0, 0.0, 0.0] | 96.0 | [[0.15, 0.0], [0.85, 96.0]] |
| gear_main_l | gear | 388 | 16,886 | 17,156 | [-3.8, -0.74, 0.7] | [0.0, 0.0, 1.0] | 77.0 | [[0.15, 0.0], [0.85, 77.0]] |
| gear_main_r | gear | 388 | 16,894 | 17,156 | [3.8, -0.74, 0.7] | [0.0, 0.0, 1.0] | -77.0 | [[0.15, 0.0], [0.85, -77.0]] |
| door_nose_l | door | 76 | 4,647 | 4,504 | [-0.59, -1.782, -15.997] | [0.0, -0.123, 0.992] | 0.0 | [[0.0, 0.0], [0.15, -85.0], [0.85, -85.0], [1.0, 0.0]] |
| door_nose_r | door | 76 | 4,683 | 4,508 | [0.59, -1.781, -15.997] | [0.0, -0.123, 0.992] | 0.0 | [[0.0, 0.0], [0.15, 85.0], [0.85, 85.0], [1.0, 0.0]] |
| door_nose_aft_l | door, open when down | 76 | 4,705 | 4,528 | [-0.59, -1.891, -14.793] | [0.0, -0.035, 0.999] | 85.0 | [[0.85, 0.0], [1.0, 85.0]] |
| door_nose_aft_r | door, open when down | 76 | 4,675 | 4,528 | [0.59, -1.89, -14.793] | [0.0, -0.036, 0.999] | -85.0 | [[0.85, 0.0], [1.0, -85.0]] |
| door_main_l_inner | door | 76 | 3,801 | 4,516 | [-0.78, -1.901, 0.71] | [0.0, 0.0, 1.0] | 0.0 | [[0.0, 0.0], [0.15, 90.0], [0.85, 90.0], [1.0, 0.0]] |
| door_main_l_outer | door, open when down | 76 | 4,709 | 4,532 | [-4.42, -0.88, 0.71] | [0.0, 0.059, 0.998] | 88.0 | [[0.85, 0.0], [1.0, 88.0]] |
| door_main_r_inner | door | 76 | 3,775 | 4,536 | [0.78, -1.901, 0.71] | [0.0, 0.0, 1.0] | 0.0 | [[0.0, 0.0], [0.15, -90.0], [0.85, -90.0], [1.0, 0.0]] |
| door_main_r_outer | door, open when down | 76 | 4,683 | 4,532 | [4.42, -0.88, 0.71] | [0.0, 0.059, 0.998] | -88.0 | [[0.85, 0.0], [1.0, -88.0]] |

Retraction directions and sources:

- gear_nose: forward (about +X, +96 deg; wheels end above the hinge). Source: S1, S2 (A320); verified.
- gear_main_l/r: sideways inboard toward the centreline (about +Z, +/-77 deg). Source: S2 (A320); verified.
- doors: A320-style: nose forward doors open, then close after the gear moves; nose aft doors stay open while the gear is down (S1 "mechanically-operated rear doors"; same pattern documented for E190 in S5); main inner wheel doors open and close again; main outer leg doors stay open while down. Source: S1 verified for the nose; the main-door split is a generic simplification, UNVERIFIED in detail.
- Timing: retract_s 9.0 / extend_s 10.0 are the spec's "typical 8-10 s" default. UNVERIFIED for this type: no type-specific published timing was found; S11 (9 s retraction on a different jet) is only a plausibility reference. Phase split doors-open 0-0.15, gear 0.15-0.85, doors-close 0.85-1.0 is generic (S12 puts real door travel at ~3 s, i.e. longer than the 1.35 s used here).

- Note: Reference airframe style is A320neo / 737 MAX. Doors follow the A320 pattern; a 737 has no main wheel doors (S3), so this generic model does not match a 737 there.
- Note: Added a belly / wing-root fairing (belly_grey pod under the wing box) so the main wheels have somewhere to stow. Real types have one, but the body silhouette changes a little.

Preview: docs/gear-previews/narrow.png

## Sources

- S1: AviationHunt, "ATA 32: Airbus A320 (Technical Notes)" https://www.aviationhunt.com/airbus-a320-ata-32/ - NLG "retracts forward into a bay in the fuselage"; two hydraulically-operated forward doors, two mechanically-operated rear doors, fixed fairing on the NLG leg; "When the L/G is extended or retracted the related doors close".
- S2: PilotPulse360, "A320 Landing Gear: LGCIU and Gravity Extension" https://pilotpulse360.com/a320-landing-gear/ - "The main gears retract sideways towards the fuselage centerline"; nose gear retracts forward.
- S3: b737.org.uk, "Landing Gear" http://www.b737.org.uk/landinggear.htm - 737 main wheels have no outer doors; "the outer wall of the tyres meet with aerodynamic seals in the wheel well".
- S4: Aviation Stack Exchange q.92436 (accepted answer) https://aviation.stackexchange.com/questions/92436 - 747: "the wing gears tilt sideways, the body gears tilt forward"; "Wing gear, sideways retraction"; "Body gear, forward retraction".
- S5: Embraer ERJ-190 Series Training Manual p.44 (ManualsLib) https://www.manualslib.com/manual/2384655/Embraer-Erj-190-Series.html?page=44 - "forward retracting twin-wheel nose landing gear"; "the rear doors remain open while the front doors close after extension or retraction"; MLG "twin wheels retracting sideways".
- S6: Commercial Aviation Training, "How The Landing Gear Works on the ATR 72 500" (YouTube transcript) https://www.youtube.com/watch?v=tVd3BONHUgU - MLG "inboard retractable type mounted partially below the passenger compartment floor and partially in a specific fairing inside pods"; MLG doors "three panels attached to the trunion leg which are mechanically operated"; NLG "forward retracting".
- S7: SmartCockpit, "ATR 72 - Landing gear" quiz https://www.smartcockpit.com/wp_quiz/atr-72-landing-gear/ - "The two forward doors are closed after gear extension. The two aft doors remain opened while the gear is in extended position."
- S8: Simple Flying, "The 5 Key Landing Gear Differences Between The Boeing 787-10 Dreamliner & Airbus A350-900" https://simpleflying.com/5-key-landing-gear-differences-boeing-787-10-dreamliner-airbus-a350-900/ - A350-900 nose gear "follows a similar forward-retract path" to the 787.
- S9: code450.com "Landing Gear System" (quotes G450 AOM 2A-32-20) https://www.code450.com/landing-gear-system - main gear retracts "inward into the wheel well in the wing root next to the fuselage keel"; main door "hinged at the inboard side of the wheel well, closes after the gear retracts and mates with the fairing door panel linked to the outside of the main gear"; nose gear retracts "forward and up"; nose well "enclosed by two symmetrical curved doors and a fairing panel linked to the aft side of the nose gear".
- S10: Pacific Flying, "Cessna 172 Landing Gear, Tires and Brakes Explained" https://www.pacificflying.com/cessna-172-landing-gear/ - "The 172 uses fixed tricycle gear".
- S11: Just Flight support, "Why does the landing gear take so long to extend?" https://support.justflight.com/support/solutions/articles/17000151994 - F70/F100: "landing gear retraction takes just 9 seconds, but extension takes 32 seconds" (a different type; used only as an order-of-magnitude reference).
- S12: Simple Flying, "Why The Boeing 787's Gear Retraction System Is Unlike Any Other..." https://simpleflying.com/why-boeing-787-gear-retraction-system-unlike-any-other-commercial-aircraft/ - gear door travel closed->open "approximately three seconds".
- S13: The Points Guy, "How the landing gear on the 787 Dreamliner works" https://thepointsguy.com/news/landing-gear-787-dreamliner/ - gear "is retracted and folded away into the belly of the aircraft".

## Open issues / unverified

- Gear-up visual QA (16 Dec, follow-up to the first push): the t=1 panels really do render t=1. I rendered t=1 at 1200x675 twice from three views (3/4 below, straight below, side), once with the gear shown and once hidden, then diffed the images. Side and below: 0 pixels differ. 3/4: 43 pixels differ, all on the outline of the nose-door seam where the 3 cm hinge-edge gap is. No wheel or strut is visible. The shapes under the belly are the added wing-root/belly fairing pods (belly_grey), the engine pylons and the door seam outlines, not gear. The preview footer now says this. QA images are in /workspace/gear-spec/previews/qa/ (not committed).
- Hinge origin: the first push (6839828) wrote part vertices in body coordinates. That is consistent with M = T(h) R T(-h), but it breaks the spec rule "every part file: its own origin is at its HINGE point". If Claude Code applies T(hinge) R to them as the spec describes, the parts would be offset by hinge_m. Fixed in this commit: part files are now hinge-local (body = local + hinge_m), the contract is model matrix = T(hinge_m) R(axis, angle(t)), and the validator and preview renderer use the same convention.
- Open question for Mia: the manifest category enum and the frame (nose -Z, centreline origin) follow the correction. Please confirm that hinge-local part origins combined with the body-frame hinge_m is the intended reading.
- Design deviations: a belly/wing-root fairing was added to the narrow body so the main wheels can stow inside the skin, which changes the belly silhouette a little. Doors follow the A320 pattern; a real 737 has no main wheel doors (S3).
- All retraction timings are UNVERIFIED per type (spec default). The door/gear phase split is generic.
- validate_gear.py also does stricter checks than the spec asked for: retracted-gear enclosure by skin + closed doors (6-ray test), and edge-vs-skin/part crossing at t = 0, 0.1, ... 1. These are sampled, so I also checked the previews by eye. Thin gaps between door edges (3 to 30 mm insets) are intentional.

## Licence / provenance

All geometry is original: the bodies are this repo's own generic models on main (re-cut for wheel wells, plus procedural fairings), and gear legs, wheels and doors are generated procedurally by vc-studio scripts. No third-party meshes, textures, liveries, logos or brand names. Flat colours only. Safe to ship in a Play Store app under the repo's own licence.

