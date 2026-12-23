# Kav (GigiKav)

Android app (Kotlin, Jetpack Compose) for public transport in Israel, built on Moovit's private API.
No ads, no account, no tracking. Hebrew and English, right-to-left in Hebrew.

## Layout

`android/app/src/main/java/uk/noammm/kav/`
- `MainActivity.kt`: `KavModel` (app state), `Prefs`, `Root`, the trip loops (live polling every
  `pollSecs`, step progress every 2 s, alerts), `Pip` (floating window state).
- `data/Moovit.kt`: the Moovit client. `Resolved` holds a trip's live data (`live` arrivals per
  stop and trip, `shapes`, `stops`, `patterns`); `Arrival` is Moovit's record of one bus at one stop;
  `Departure` its time and state. `data/Net.kt` is the bundled national timetable (stops, lines, trips).
- `ui/Navigate.kt`: the trip screen: `StepCard` (walk / wait / ride cards), `NavigateMap`.
- `ui/Progress.kt`: the shared trip maths. `tripTimes` (each get-off time still ahead and the arrival),
  `getOff` (the ride you're on), `myBus`, `rideEta`, `liveArrival`, `stopsLeft`,
  `catchDeparture`, `readyAt`, `walkLeft`, `minsUp`. Every surface (cards, header, floating window
  `ui/Pip.kt`, notification `TripNotice.kt`, alerts) must use these, never its own copy. Rounding:
  a bus leaving rounds down ("now" under a minute); getting off / arriving rounds up.
- `ui/BusStatus.kt`: what's known about a bus (live, at first stop, lost, scheduled, not seen, cancelled).
- `Beta.kt`: Kav Beta (same app, a channel toggle in Settings): remote switches, full log.
- Widgets: `LiveWidget.kt`, `StationWidget.kt`, `TripWidget.kt`, `PlacesWidget.kt`.
- `relay/`: the Cloudflare Worker (Google Places relay, Claude-button reports, usage numbers). `tools/`: scripts.
  The app reaches it through `data/RelayNet.kt` only (it works around networks whose DNS refuses `workers.dev`).

## Conventions

- Every user-visible string is `T("English", "עברית")`. Write natural Hebrew, not a word-for-word copy.
- Colours and sizes come from the theme object `K` (`K.text`, `K.dim`, `K.live`, `K.gap2`...).
- Network and disk work off the main thread (`withContext(Dispatchers.IO)`).
- Kav Beta switches live in `beta/flags.json`, documented in `beta/README.md`.
  `Beta.flag("name")`: an experiment, beta only, off unless switched on.
  `Beta.shipped("name")`: on for everyone, but the beta can switch it off remotely.
  Log what an experiment needs judging with `Beta.log("event", "key" to value)`.
- Comments say why, in plain words; match the surrounding style. Keep changes small.
- Never commit secrets: API keys, the beta's ntfy topic, anything from a user's report.

## Build

- CI / Claude workflow: `cd android && ./gradlew :app:compileReleaseKotlin` (Java 17).
- Local: `tools/android_toolchain.sh` once, then `tools/android_build.sh :app:compileReleaseKotlin`.
- A clean compile is the main check. A few plain JVM tests cover trip maths that can't be judged by
  eye (`android/app/src/test`, run with `:app:testDebugUnitTest`). Pushing to `beta/**` builds a beta
  prerelease; `main` builds the release.
