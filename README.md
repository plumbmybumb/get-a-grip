<p align="center">
  <a href="https://nuri.run/getagrip">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.png">
      <img src=".github/assets/banner-light.png" width="100%" alt="Get a Grip: finger training for climbers, measured by your force gauge. The session screen on an iPad, an iPhone and an Android phone.">
    </picture>
  </a>
</p>

<p align="center">
  <b>A free, open-source finger training app for climbers.</b><br>
  Build your routine once, then open the app and start pulling.
</p>

<p align="center">
  <a href="https://apps.apple.com/app/id6804236185"><img src="https://tools.applemediaservices.com/api/badges/download-on-the-app-store/black/en-us?size=250x83" alt="Download on the App Store" height="40" align="middle"></a>
  &nbsp;&nbsp;
  <a href="https://play.google.com/store/apps/details?id=run.nuri.getagrip"><img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" alt="Get it on Google Play" height="60" align="middle"></a>
</p>

<p align="center">
  <a href="https://github.com/plumbmybumb/get-a-grip/actions/workflows/tests.yml"><img src="https://github.com/plumbmybumb/get-a-grip/actions/workflows/tests.yml/badge.svg" alt="Tests"></a>
  <a href="https://apps.apple.com/app/id6804236185"><img src="https://img.shields.io/itunes/v/6804236185?label=App%20Store&color=1E6FC4" alt="App Store version"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MPL%202.0-1E6FC4" alt="License: MPL 2.0"></a>
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#supported-gauges">Gauges</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="docs/README.md">Docs</a> ·
  <a href="CONTRIBUTING.md">Contributing</a> ·
  <a href="https://nuri.run/getagrip">Website</a>
</p>

<br>

<p align="center">
  <img src=".github/assets/shot-setup.png" width="24%" alt="Today: a daily routine, one tap from starting">
  <img src=".github/assets/shot-rest.png" width="24%" alt="Rest between sets, with the next hand and grip">
  <img src=".github/assets/shot-critical-force.png" width="24%" alt="Critical force result for each hand">
  <img src=".github/assets/shot-history.png" width="24%" alt="History: five weeks of sessions and the load per grip">
</p>

## Features

- **The clock runs only while you hold.** Come off the edge and it stops. Rest can start when you let go.
- **Live force.** See your load on a graph, inside a target set in kg, lb, % of your max or % of your critical force.
- **Any grip.** Edge depth, fingers and position are set right on the set. There is no grip library to maintain.
- **Per-hand training.** Alternate hands, rest each one on its own timer, and compare left and right.
- **Benchmarks.** Max tests and the 4-minute critical force test, for each grip.
- **History.** Every session, the load per grip over time, and CSV export.
- **Share a routine** by QR code or link, between iPhone and Android.
- **Create with AI.** Describe a routine to any AI chat, paste its reply and check it before saving.
- **Works without a gauge.** Run any routine on the timer alone.
- **Private.** No account, no ads, no training server.

Native on iPhone, iPad, Apple Watch and Android, in English and French.

## Supported gauges

| Gauge | Status |
| --- | --- |
| Tindeq Progressor | Tested on hardware |
| WH-C06 crane scale | Tested on hardware |
| Frez Dyno | Tested on hardware |
| Entralpi force plate | Experimental |
| PitchSix Force Board | Experimental |
| Climbro | Experimental |
| Griptonite Motherboard | Experimental |
| Jlyscales CTS500 | Experimental |

*Experimental* means the protocol is implemented but has not been checked against a real
unit here. If you own one, [tell us how it goes](https://github.com/plumbmybumb/get-a-grip/issues/new/choose).
To add another gauge, follow [docs/ADDING_A_GAUGE.md](docs/ADDING_A_GAUGE.md).

Get a Grip is not affiliated with or endorsed by any gauge manufacturer.

## Privacy

Training stays on your device. On iOS it can also sync through your own private iCloud,
for the owner's profile only.

The apps make one network request to a server other than Apple's: the first time a Frez
Dyno connects, its serial number is sent to Frez to fetch that unit's calibration. The
answer is kept on the device. No other gauge needs it.

Read the [privacy policy](https://nuri.run/getagrip/privacy).

## Build from source

### iOS

You need a Mac, Xcode 26 or newer with **both** the iOS 26+ and watchOS 26+ simulators,
Python 3, and [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`).
The simulator needs no signing credentials, and a demo gauge stands in for the hardware.

```sh
./build.sh run         # build and launch with a demo gauge
./build.sh test        # unit tests
./build.sh watch-run   # the Apple Watch app
```

### Android

You need JDK 17–26 (21 recommended), Android SDK platform 37 (`platforms;android-37.0`) and
Build Tools 36.0.0. Set `ANDROID_HOME`, or copy `android/local.properties.example` to
`android/local.properties` and set `sdk.dir`. The app runs on Android 12 and newer.

```sh
./android/build.sh run    # build and launch on a connected device
./android/build.sh test   # engine and app tests
```

[BUILDING.md](BUILDING.md) covers running on your own iPhone, signing, forks and releases.

<details>
<summary><b>Project map</b></summary>

<br>

| Path | Contents |
| --- | --- |
| `Shared/` | Swift engine, gauge codecs, persistence values and design tokens |
| `Sources/` | SwiftUI app, Bluetooth clients, stores and the session runner |
| `Watch/` | Apple Watch app, shipped inside the iOS app |
| `Widget/` | iOS Live Activity |
| `Tests/`, `UITests/` | iOS unit and UI tests |
| `android/engine/` | Pure Kotlin engine and its tests |
| `android/app/` | Jetpack Compose app and its tests |
| `Fixtures/` | The contract both engines are tested against |
| `Legal/` | Terms and Privacy texts bundled in both apps |
| `LICENSES/` | Upstream license texts |
| `scripts/` | App icon generator and dependency-notice tools |
| `docs/` | Feature, format and release documentation |

There is also an [interactive map of the architecture](https://nuri.run/getagrip/structure).

</details>

## Contributing

Bug reports, gauge reports and pull requests are welcome. Start with
[CONTRIBUTING.md](CONTRIBUTING.md) and the [Code of Conduct](CODE_OF_CONDUCT.md), and report
security problems as described in [SECURITY.md](SECURITY.md). Shipped versions are listed in
the [changelog](CHANGELOG.md).

<a href="https://github.com/plumbmybumb/get-a-grip/graphs/contributors"><img src="https://contrib.rocks/image?repo=plumbmybumb/get-a-grip" alt="Contributors"></a>

## License

[MPL 2.0](LICENSE), except the third-party material listed in
[THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt). The name and identity are covered in
[BRANDING.md](BRANDING.md).

<sub>Apple, the Apple logo and App Store are trademarks of Apple Inc. Google Play and the Google Play logo are trademarks of Google LLC.</sub>
