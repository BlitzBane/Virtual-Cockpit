# Features

The app has four sections: **PLAN**, **FLY**, **RELIVE** and **SETTINGS**. FLY hosts the instrument panes; which panes show at once depends on the [layout](Foldable-layouts).

## Data philosophy

- **GPS first.** In an airliner the phone is handheld and the cabin is pressurised, so the phone barometer reads cabin altitude (about 6,000–8,000 ft), not aircraft altitude. Altitude, track, groundspeed and attitude are therefore derived from GNSS by default.
- **GPS attitude:** bank ≈ atan(GS × turn rate / g); pitch from flight-path angle plus a phase-based body angle. Phone gyro attitude is off by default and can be enabled in Settings.
- **Heading:** compass only on the ground; GPS track in flight.
- **QNH source order:** manual > GPS > METAR > stored.
- 1 Hz GPS is smoothed by interpolation (`NavSmoother`) so the map, charts and HUD move fluidly.
- Raw sensor and GNSS data appear only in **Stats for nerds**; main screens show derived values.

## PFD and HUD

A **HUD | PFD** switch selects the primary display.

- **PFD:** 737/A320-style attitude with sky-pointer bank scale, GS tape (no IAS source), altitude tape with trend vector, VSI (1/2/6k fpm scale), heading arc with track and bearing marks, flight phase. Slip/skid, TO/FROM and autopilot FMA are deliberately not shown (no reliable source). Geometry lives in `core/navmath` `PfdGeometry` with unit tests.
- **HUD:** flight-path marker from FPA + drift, pitch ladder, speed/alt/heading readouts. DECLUTTER keeps only horizon, FPM, readouts and flags; FULL adds the rest.
- **HSI** with an optional moving-map inset.

## Map

MapLibre moving map on offline Protomaps vector basemaps: route, trail, airports, airways, FIRs, NAT tracks, day/night terminator, typical tracks, and a TAWS-style terrain colouring relative to your altitude. Track-up / north-up. The trail clears on a new plan, on PARKED→TAXI, or via *Clear trail*.

## FMS

Pages: **PROC** (SIDs/STARs/approaches where available), **PROG** (progress, distance/ETA, TOC/TOD), **TERRAIN** (vertical situation profile, MORA), **AIR DATA** (winds, OAT, TAS, Mach from forecast winds aloft), **ATC** (FIR and frequencies), **NEAREST** (diversion airports), **SUN**.

## Charts

- Generated airport diagrams from OpenStreetMap aeroway data (worldwide fallback).
- Official charts and AD 2 data fetched on the phone from national AIPs where a provider exists, kept on the phone and never rehosted.
- Auto-picks the airport the phone is at. Approach charts with ILS pictures where data allows.

## 3D spot view and synthetic scenery

- Chase / wing / tower / top cameras of a generic narrowbody (737/A320 class) with animated landing gear.
- Terrain from worldwide DEM tiles; optional Sentinel-2 satellite imagery.
- 3D airports built from saved OSM layouts: runway markings, taxiways, buildings, PAPI, approach and edge lights, using the CC0 scenery kit.
- Sky: clouds from METAR, sun, moon phases, real star field; night city lights.

## Demos

Three built-in demos (from the ⋯ menu): **Taxi & take-off**, **Scenic flight**, **Landing & taxi in**. They follow an OSM taxi graph to a gate with a crosswind, so all panes can be explored on the ground.

## PLAN (Brief) and Flight Pack

Three views: **SETUP / FLIGHT / LIBRARY**. Scan a boarding pass or search airports, then one tap builds the [Flight Pack](Offline-data-and-Flight-Pack). Saved flights carry flight number, date, seat and aircraft type.

## RELIVE

Logbook of recorded flights (foreground-service recorder, GPX/KML export), replay with altitude/GS profile, and optional traffic replay from adsb.lol.

## Stats for nerds

Pages: SKY (satellite sky plot), CABIN (cabin pressure, g-meter, turbulence), SOUND (dB level, engine tone / relative N1, chime log — nothing recorded), WI-FI (in-flight portal telemetry where the airline exposes it), EVENTS (takeoff/touchdown g, gear/flap events, experimental), GNSS RAW, CONTROLS.

## Settings

Feature toggles (each shows its input channel and fallback), themes (GLASS, NIGHT, DAY), units, offline basemaps, recordings.
