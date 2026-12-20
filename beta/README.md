# Kav Beta

`beta/dev` is the development line. Every push to a `beta/**` branch builds a **beta build of Kav
itself** (same app id, same signing key, so places, widgets and settings carry over) and publishes it
as a `beta-2.0.N` prerelease. `main` builds the normal releases.

Settings → "Beta channel" (in every build) picks which Kav updates to. On: the newest beta build,
and in a beta build the experiments, switches and log below run. Off: they stop at once, and the
next normal release replaces the beta build (Android won't install an older build over a newer one,
so there's no instant way back). Keep `beta/dev` merged up with `main` so beta users aren't behind.
`Beta.on` = beta build && channel on; everything beta-only checks it, so the code can sit on `main`
inert.

## Switches

`beta/flags.json` on the beta branch holds the experiments' on/off switches. Kav Beta re-reads it
every 5 minutes (and from Settings → "Check switches"). Editing it doesn't trigger a build.
In code: `Beta.flag("name")`, always false in Kav.

| switch | what it does |
|---|---|
| `bus_status` (shipped: on for everyone; set false here to turn it off in the beta) | Tells a real bus (its own GPS) from Moovit's timetable placeholder parked at the first stop; shows Live / Live at first stop / Scheduled / Not seen yet / Cancelled on the wait step, the floating window and the map (placeholders drawn faded). |
| `dual_gps` (shipped: on for everyone, Google's library is in every build; set false here to turn it off in the beta) | Runs Kav's own location (Android GPS + network) and Google's fused location (Play services, Kav Beta only) side by side: both on the trip map (Kav amber, Google blue; main solid, other a ring) with a legend that shows accuracy and distance apart and switches the main source; Settings has the same switch. Every fix from both is logged (`fix` with `src`). If the main source is silent 15 s the other stands in (`gps_standin`). |
| `bus_estimate` (Kav Beta only) | Draws live buses on the trip map where they should be now: moved along their route by the age of their last sample (median ~40 s), at the pace Moovit's own prediction at your next stop implies, never past that stop, nothing for samples over 3 min. Every bus's next sample is checked against both the reported and the estimated position (`bus_est`: `rawErr` vs `estErr` in metres). |
| `route_variants` (Kav Beta only, nothing shown) | After each search, asks Moovit's planner again with each other value of its route preference field (0, 2, 3, 4; Kav normally sends 1, as Moovit's app does) and logs what comes back (`plan_variant`): routes the normal search didn't have and whether they arrive sooner (`newBestArrDelta`, seconds). |
| `get_off_nearest` (Kav Beta only) | On the ride card: "Get off closest to where you're going". Looks along the rest of the bus's stops (its trip pattern) for the one physically closest to the destination, times the bus there (Moovit's prediction, else scaled from your stop's), and the way on (Moovit's walking route, else a straight line +30%) walking (~4.5 km/h) and cycling (~15 km/h), next to the current plan. "Walk/Bike from there" replaces the rest of the trip with this bus to that stop and a walk or bike leg. Logs `nearest_find` and `nearest_switch`. |
| `bike_to_line` (Kav Beta only) | Search results also offer "cycle, then ride". Lines come from two places: Kav's own timetable (every line, trains included, stopping within 500 m of the destination, and its stop nearest you before that) and Moovit, for lines that timetable lacks such as the cities' weekend Na'im lines (the lines serving the 4 stops nearest the destination right now, each boarded at the regular stop on its route nearest you before them). Boarding 0.5–4 km away; the 5 nearest are planned with Moovit, leaving when you'd get there by bike (~15 km/h, straight line +30%, a minute to park); up to 3 added, none more than 15 min behind the best normal route. Logs `bike_line` (`src` timetable or moovit). |
| `claude_button` (Kav Beta only) | An orange ✳ button on the screen's edge (drag it up or down). Press it, tap the part you mean, say what you want: the last ~15 s of Kav's own screen (one frame a second, nothing outside Kav), the spot, the app state and the last 15 s of the log (no locations) go to the relay (`/v1/feedback`, kept 3 days). `.github/workflows/claude-feedback.yml` checks every 5 minutes, has Claude change the app on `beta/dev`, pushes and starts a beta build; the phone gets a notification with Claude's summary. |
| `change_destination` (Kav Beta only) | On the ride card: "Change destination". Opens the place search; the routes to the place you pick are planned from the next stop the bus you're on reaches, at the time it gets there (Moovit's prediction for that bus there, else scaled from your stop's), so they start with this bus rather than from where you happen to be. The running trip carries on until you start one of them. Logs `change_dest`. |
| `warm_mode` (Kav Beta only) | A "Warm mode" switch under the Leave-now row of the route list. On, the routes are listed least-time-outside first in their own warm look (ember on cocoa, or on cream in the light look): each card leads with its minutes outside and says what they're made of. Outside = walking (not walks inside a station), cycling, and waiting at a bus or light-rail stop (from reaching the stop until the ride leaves). Not outside: riding, taxis, waiting for a train (shown separately as waiting in the station). Kav can't tell which stops have a shelter. The choice is remembered. Logs `warm_mode`, `warm_list` (each route's breakdown), `warm_pick`. |
| `walk_recal` (Kav Beta only) | On a walking step, when you're more than 40 m off the planned path on two checks running (5 s apart) and within 1.5 km of where it leads, the walk is planned again from where you are (Moovit's walking route; a straight line +30% if it gives none): the line on the map, the distance, the minutes and "you're at the stop in" follow on every surface, and so does which bus you can catch. At most every 30 s; not within 60 m of the end. Further than 1.5 km it's left to Smart reroute. The trip's legs keep their count and order (`WalkRecal.legs`), covered by `WalkRecalTest`. Logs `walk_recal`. |
| `lime_parking` (Kav Beta only) | On a trip with a ride of your own in it (bike or scooter), the Live Directions map shows Lime's marked parking spots in Tel Aviv as green dots within 500 m of the ride, the one nearest the ride's end larger, and the zones where a ride can't end in red; the cycling step names the nearest spot and its distance, and warns when the ride ends inside a no-parking zone. The data is Lime's open GBFS feed (`data.lime.bike`, no key, nothing about you is sent), read by `data/LimeParking.kt` as GBFS 2.x or 3.0, kept on the phone for a day; an older copy is used when the network fails. Slow zones, "marked spots only" zones and a zone the size of the city are left out. Outside Lime's area (no spot within 2 km of the ride's end) nothing shows. Covered by `LimeParkingTest`. Logs `lime_parking` (what the feed gave, or the error) and `lime_ride`. |

**"In beta, not in prod" widget (beta channel only, no switch).** "Kav beta features" in the launcher's widget list while the beta channel is on: one short row per feature that is in the beta and not in prod, newest first, with the beta build it came in and, under its name, one short line saying what it does (kept by hand under `about` in `beta/feature_names.json`, in English and Hebrew; give every new feature one) ("152", or "149–157" for a feature built over several; amber when part of it is newer than the beta on the phone). Nothing in it is kept by hand: every beta build runs `tools/beta_features.py`, which takes the changes main doesn't have (`git log origin/main..HEAD`, gathered by the `Feature:` trailer of each commit) and the features main has but only runs on the beta channel (switches used as `Beta.flag(...)` in main, plus the files named in `beta/feature_names.json`). The list is written into the APK and published on the `features-in-beta` release; the widget shows the newer of the two and refreshes whenever Kav is opened, hourly and on a tap of its heading (the hourly one runs in the background, where a phone may give Kav no network; that isn't shown as a failure). `beta/feature_names.json` holds the short names of switches and of commits from before the trailer. The widget has two sections, "Recommended for prod" and "Still in beta": the one judgement in the list, kept by hand under `recommended` in that file (feature name → the evidence in a few words); a feature not named there is still in beta.

**Places usage widget (beta channel only, no switch).** "Kav Places usage" in the launcher's widget list while the beta channel is on: Google Places requests that went through the relay today against the daily cap (bar, "37 of 300", requests left, when it resets), and this month's against Google's free 10,000 of each kind. It asks the relay's `/v1/usage` (owner's key only) every 15 minutes and on a tap. It counts what goes through the relay; a key of your own pasted in Settings goes straight to Google and isn't counted.

## Log

Kav Beta logs everything it does to a 7-day file on the phone and streams it to a private ntfy.sh
topic made on the phone (Settings → Kav Beta; never commit it). Read with
`python3 tools/beta_log.py <topic> [--type live,fix,step,trip,api,logcat] [--since 12h]`.

- Stream: every 2 min on a trip, 10 min otherwise, slower if the day's 250-message ntfy budget runs
  low. Small batches inline (kept ~12 h), bigger ones as gzip attachments (kept ~3 h).
- Settings → "Upload last 3 h / 24 h" re-sends a stretch from the phone's file.
- Events: `app`, `app_open`/`app_close`, `screen`, `flags`, `plan`/`plan_refused`, `trip`, `step`,
  `here` (location, ≤ every 30 s), `fix` (trip GPS every 10 s: accuracy, provider), `live` (each bus
  on the trip: Moovit's raw record `raw` plus the state Kav made of it), `api` (every Moovit request:
  service, code, ms, bytes), `logcat` (Kav's whole Android log), `crash` (stack trace), `upload`.

## To prod

When an experiment is approved: make its behaviour the default (drop the `Beta.flag` check), merge
`beta/dev` into `main`.
