# Architecture

Kotlin, Jetpack Compose, MapLibre Android, OpenGL ES for 3D. Three Gradle modules:

| Module | Type | Role |
|---|---|---|
| `:core:navmath` | Pure JVM, unit-tested in CI | All aviation maths and parsers: `Geo`, `Atmosphere`, `GpsAttitude`, `PhaseMachine`/`FlightPhase`, `Fms`, `Airways`, `Arinc424` (CIFP), `Ad2`, `NatTracks`, `Terrain`, `Approach`, `PfdGeometry`, `GearLogic`/`GearRig`, `DemoFlights`, `AirportMesh`/`AirportGeometry`, `BoardingPass`, `VerticalFilter` |
| `:core:flightdata` | Android library | `FlightDataSource` (fuses GNSS + sensors into `NavData`), `FlightRecorder`, `DataSources` |
| `:app` | Android app | UI, stores, rendering |

## Key classes in `:app`

- **Shell:** `MainActivity`, `AppRoot` (PLAN/FLY/RELIVE/SETTINGS, pane enums), `UiShell`, `FoldPosture`, `SwipePanes` (☰ pane menu), `TabletopPanel`, `AvTheme`/`AvTokens`.
- **Instruments:** `PfdCanvas`, `PfdTheme`, `NavSmoother`, `QnhSheet`, `MetarQnh`.
- **Map:** `MapScreen`, `AirportLayer`, `BasemapPacks`, `TrailStore`, `RouteNav`, `RouteController`.
- **FMS/charts:** `FmsPane`, `Charts`, `ApproachChart`, `AirportDiagram`, `ProcSelection`.
- **3D:** `SpotView` (renderer), `SpotPane`, `PlaneModel`, `AircraftModels`, `SceneryKit`, `SceneryPane`, `Clouds`, `SatTrees`, `TerrainAwareness`.
- **Data stores:** `AirportRepository` (Room), `FlightPlans` (plans + Flight Pack runner), `TerrainStore`, `SatStore`, `AdsbStore`, `CifpStore`, `AirwayStore`, `AipStore`, `NatStore`, `FirStore`, `WeatherStore`, `LandmarkStore`, `ThresholdStore`, `Assets2`.
- **Sensors:** `CabinSensors`, `WifiPortal`, `Features` (capability toggles).
- **Recording:** `RecordingService` (foreground service), `RecordingsScreen`, `ReliveScreen`, `ReliveReplay`, `FlightReplay`.
- **Demos and tests:** `GroundDemo`, `TestHooks` (smoke-test intents such as `vc_demo`, `vc_icao`, `vc_lens`).

## Principles

- Maths in `navmath`, testable without a device.
- Every feature is behind `Features`/capability detection with a stated fallback.
- Heavy data comes from prebuilt GitHub releases, not live APIs.
