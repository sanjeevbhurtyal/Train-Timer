# Brisbane Train Widget (Android)

A ready-to-run Android app and home-screen widget showing **live & scheduled Brisbane (Translink SEQ) train departures** and **minutes to the next train by line** for any of the 155 Queensland Rail stations.

## Features

- **Home-Screen Widget (`Brisbane Train Times`)**
  - **Next by Line** summary grid showing each line's official Queensland Rail color badge, line name, and countdown (`Due`, `4m`, `12m`).
  - **Upcoming Departures** schedule rows with line badge, destination, platform number, 4-letter Translink route code (e.g. `BRCL`, `FGBN`, `BDVL`), departure time, delay indicator (`+2m`), status (`LIVE` / `SCHED`), and countdown (`5 min`, `Due`).
  - **Resizable** (`min 180×110dp`, default `4×3`) — dynamically adapts the number of line chips and departure rows to fit the widget size.
  - **One-tap Refresh**, **Gear/Config button** (change station, toggle summary strip, filter specific lines), and **tap header/rows** to open the full station board.
  - Background updates via **WorkManager** every 15 minutes (when connected).
- **Live Data — Zero API Key Required**
  - Fetches Translink South East Queensland public GTFS-Realtime `TripUpdates` (`https://gtfsrt.api.translink.com.au/api/realtime/SEQ/TripUpdates`) using a compact pure-Kotlin protobuf decoder ([GtfsRtParser.kt](app/src/main/java/com/brisbane/trainwidget/data/GtfsRtParser.kt)).
  - Bundles real Queensland Rail static schedules (`SEQ_GTFS.zip` snapshot from 2026-12-18) so the app & widget work **100% offline** immediately and fall back gracefully if the network is unavailable or outside the bundled calendar window.
- **Companion App (`Brisbane Trains`)**
  - Searchable station picker covering all 155 stations (major Brisbane hubs pinned at top; defaults to **Central**).
  - Horizontal **Next by Line** cards (tap any line to filter departures).
  - Pull-to-refresh and 30-second live countdown ticker.
  - **Add Widget** button to pin the widget directly to your home screen (API 26+).

## Prebuilt APK (Ready to Install)

The compiled debug APK is ready at:

```
app/build/outputs/apk/debug/app-debug.apk
```

### Install on a connected Android phone or emulator

1. Enable **USB Debugging** on your phone (or launch an Android emulator).
2. Run:
   ```powershell
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. Open **Brisbane Trains** (or long-press your home screen → **Widgets** → **Brisbane Train Times**) and pick your station.

## Rebuild from Source

This project includes the Gradle wrapper (`gradlew.bat` / `gradlew`):

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

> **Note:** On another machine, set `sdk.dir` in `local.properties` and ensure `JAVA_HOME` points to JDK 17 (or open the folder directly in Android Studio).

## Refresh Bundled Timetable Assets (Optional)

The bundled offline rail schedules in `app/src/main/assets/` cover `2026-12-19` through `2027-02-17` (with automatic day-of-week template fallback beyond that window, plus live GTFS-RT overrides). To regenerate them from the latest Translink `SEQ_GTFS.zip`:

```powershell
python scripts/generate_rail_assets.py
```

## Project Structure

- [app/src/main/java/com/brisbane/trainwidget/data/GtfsRtParser.kt](app/src/main/java/com/brisbane/trainwidget/data/GtfsRtParser.kt) — pure-Kotlin GTFS-RT protobuf decoder (filters to rail only)
- [app/src/main/java/com/brisbane/trainwidget/data/GtfsScheduleEngine.kt](app/src/main/java/com/brisbane/trainwidget/data/GtfsScheduleEngine.kt) — `Australia/Brisbane` calendar engine, overnight (`24:xx+`) handling, live delay/platform merge, next-by-line grouping
- [app/src/main/java/com/brisbane/trainwidget/data/RailRepository.kt](app/src/main/java/com/brisbane/trainwidget/data/RailRepository.kt) — asset loader, binary per-station schedule reader, GTFS-RT HTTP fetcher & cache
- [app/src/main/java/com/brisbane/trainwidget/widget/TrainWidgetProvider.kt](app/src/main/java/com/brisbane/trainwidget/widget/TrainWidgetProvider.kt) — responsive `RemoteViews` widget renderer & refresh/config actions
- [app/src/main/java/com/brisbane/trainwidget/widget/TrainRefreshWorker.kt](app/src/main/java/com/brisbane/trainwidget/widget/TrainRefreshWorker.kt) — periodic & immediate `WorkManager` refresh jobs
- [app/src/main/java/com/brisbane/trainwidget/ui/MainActivity.kt](app/src/main/java/com/brisbane/trainwidget/ui/MainActivity.kt) — live departure board, station picker & pin-widget button
- [app/src/main/java/com/brisbane/trainwidget/ui/WidgetConfigActivity.kt](app/src/main/java/com/brisbane/trainwidget/ui/WidgetConfigActivity.kt) — per-widget station, summary toggle, and line filter settings
- [scripts/generate_rail_assets.py](scripts/generate_rail_assets.py) — extracts rail-only metadata, trips, and binary station schedules from `SEQ_GTFS.zip`
