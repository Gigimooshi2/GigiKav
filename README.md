<p align="center">
  <img src=".github/icon.svg" width="112" alt="Kav">
</p>

<h1 align="center">Kav</h1>

<p align="center">
  Public transport in Israel, without the ads, the account or the tracking.
</p>

<p align="center">
  <a href="https://github.com/ImNoammm/kav/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/ImNoammm/kav?label=release&color=9ABEFF"></a>
  <img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white">
  <a href="LICENSE"><img alt="GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-lightgrey"></a>
</p>

<p align="center">
  <a href="https://www.buymeacoffee.com/Noamm"><img alt="Buy Me A Coffee" src="https://www.buymeacoffee.com/assets/img/custom_images/orange_img.png"></a>
</p>

An Android app for getting around on public transport in Israel. No ads, no
account, no analytics, nothing phoning home about where you go. Hebrew and
English, and it lays itself out right to left when you pick Hebrew.

I built it because Moovit is the only app that really covers Israeli transit and
it has become unusable: full-screen ads, a subscription nag, and a permissions
list that has nothing to do with catching a bus. Kav is the same job done
plainly: it plans a trip, tells you which bus, and walks you through it while
you're on the way.

## What it does

- Plans a trip, gives you a few ways there, and walks you through the one you
  pick. The step moves on by itself as you walk and ride, the map turns with
  you, and if you leave the app the current step follows you in a small
  floating window.
- Shows where your bus actually is. The trip stays in the notification shade
  while you're on the way, and on Android 16 it shows up as a live update.
- A live screen with every stop around you and the buses reporting their
  position.
- Departure boards for every station, and a page for every line with its route
  on a map, its stops and its buses on the road.
- OLED black, light and dark, with liquid glass or solid bars.
- Favourite places on the home screen, and backups of your places and settings
  to a `.kav` file.
- Private search, on by default, keeps your location out of searches.
- Says what's really known about your bus: live (and how many stops away), live but still at its
  first stop, only scheduled, not seen when it should have left, or cancelled. Moovit puts a
  made-up bus at the first stop for every trip that hasn't started; Kav doesn't pass that off as
  live.
- Two locations on the trip map: Google's (Play services, what Google Maps uses) and Kav's own
  (Android's GPS and network). Google's drives the trip by default, as it's usually about twice as
  precise; Settings switches to Kav's own if you'd rather nothing came from Google.
- Shops, restaurants and other businesses in search, from Google, through a small shared relay
  (`relay/`) that holds the Places key so it never ships in the app. The relay caps searches per
  phone per day and counts them by a random install id; it never stores what you type. Switch it
  off in Settings, or paste your own key instead. Where the network's DNS won't look the relay's
  address up, Kav asks a public resolver (1.1.1.1, then 8.8.8.8) for it over HTTPS.

## Getting it

Grab the APK from [Releases](https://github.com/ImNoammm/kav/releases) and open
it. It updates itself from the same page. No store, no update service.

First launch fetches the map, about 176 MB once. It lives on the phone from then
on, so the map works offline and no tile server sees where you look.

## Building it

You need a JDK and the Android SDK. There's a script that fetches both into
`~/Android` without touching your system packages:

```sh
tools/android_toolchain.sh
tools/android_build.sh :app:assembleRelease
```

The timetable isn't in the repo. The Ministry of Transport publishes its GTFS
feed with no licence attached, so build it yourself:

```sh
tools/fetch.sh
KAV_REGION=il KAV_BBOX=national python3 tools/export_web_bundle.py
```

## Credits

- Map data © OpenStreetMap contributors, from the Protomaps build, drawn with
  MapLibre.
- The liquid glass shaders come from Kyant0's
  [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (Apache
  License 2.0).
- Timetables from the Israel Ministry of Transport. Trip plans and live
  positions from Moovit.

## License

GPL-3.0. See [LICENSE](LICENSE).
