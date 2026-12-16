# Virtual Cockpit

An offline Android flight companion for avgeeks who want to follow an airliner flight from the passenger seat with sim-level detail: a glass PFD/HUD, moving map, FMS-style pages, charts, a 3D spot view over real terrain, and a full flight recorder.

> **Not for navigation.** Everything is derived from the phone's GNSS and sensors plus open data. It is a hobby and education tool, never a substitute for certified avionics or official charts.

- **Universal:** data and features work worldwide. Some sources are richer in some countries (see [Data sources and licences](Data-sources-and-licences)), and every feature falls back gracefully where data is missing.
- **Offline first:** build a Flight Pack on the ground, then fly in airplane mode.
- **Capability-aware:** each feature is tied to an input channel (GNSS, barometer, gyro, microphone, Wi-Fi portal, Flight Pack…) and hides itself when that channel is absent.
- **Foldable-aware:** cover, unfolded, tabletop and quad layouts.

Package: `com.adityaapte.virtualcockpit` · current version 2.19.x · min SDK 29.

## Pages

- [Features](Features)
- [Foldable layouts](Foldable-layouts)
- [Offline data and Flight Pack](Offline-data-and-Flight-Pack)
- [Data sources and licences](Data-sources-and-licences)
- [Architecture](Architecture)
- [Building and CI](Building-and-CI)
- [Roadmap and known limits](Roadmap-and-known-limits)
