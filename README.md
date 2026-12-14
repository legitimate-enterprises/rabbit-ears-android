# Rabbit Ears for Android
The Android app for [Rabbit Ears](https://github.com/legitimate-enterprises/rabbit-ears),
a self-hosted open-source media server, for phones and tablets.

------------------------------------------------------------------------
## How It Works
- A Kotlin app in two Gradle modules: `api`, the client generated from the
  server's OpenAPI spec, and `app`, everything else.
- The app talks only to a Rabbit Ears server's REST API. `openapi.yaml` is
  the server's spec at the release the app is built against. `make spec
  VERSION=<server version>` replaces it with another release's and
  regenerates `api`; `make lint` fails when the two disagree.
- Unit tests run on the JVM, with no emulator.
- `make sim` installs the debug build on every Android Virtual Device,
  starting each stopped one with a window for it and stopping it again
  after. `make run` installs it on the running emulator or an attached
  device, and opens it.
- The app reports errors worth the server admin's attention to the server's
  Logs: an answer it cannot read, a refusal it has no flow for, an internal
  error shown to the person, a crash, and a playback failure the server is
  not otherwise told of. They queue on the device until a request to the
  server succeeds, are sent once, and are dropped on sign-out.
- `make screenshots` refreshes the store screenshots in `screenshots/phone/`,
  `screenshots/tablet/` and `screenshots/tv/` on the emulators `PHONE_AVD`,
  `TABLET_AVD` and `TV_AVD`, the last driven by remote keys, signed in to the demo server `.envrc.local` names. It fails on a screen
  that shows an error or lacks what its shot must show, or on a TV shot that
  is not 1920x1080. Before it boots `TV_AVD`, it sets that AVD's
  `hw.lcd.density` to 320 in `config.ini`: the Google TV image caps its UI
  at 1280x720 below xhdpi, and at 320 dpi it renders 1920x1080, 960x540 dp,
  natively.
  `make screenshots-auto` takes `screenshots/auto/` through the desktop head
  unit from an attached phone running Android Auto's head unit server, with a
  build of its own application id; without a phone it is skipped.
  [docs/manual-checks.md](docs/manual-checks.md) lists what a person judges.
- `make test-e2e` runs the downloads, error-report and sync tests against a
  real server built at `openapi.yaml`'s version from a clone of its tag
  under `build/`, or from the checkout `RABBIT_EARS_SERVER_SRC` names.
- Every green CI run on `main` signs the App Bundle with the upload key and
  sends it to Google Play's Internal testing track, then replaces the store
  listing's en-US phone, 10-inch tablet and TV screenshots with
  `screenshots/phone/`, `screenshots/tablet/` and `screenshots/tv/`, and its TV
  banner with `assets/google-play/tv-banner.png`, where their hashes differ.
- `make deploy` tags `main` `v<M.m.N>` once CI is green there. The tag's
  release job promotes that versionCode to Closed testing without a second
  upload and, once Play has taken it, publishes the signed APK and the
  changelog's new entries as a GitHub release.

Limitations: promotion to production, and an app's first upload, are done by
hand in Play Console.

------------------------------------------------------------------------
## Requirements
- macOS with Homebrew, `make` and `git`.
- JDK 21, the Android SDK and ruff, which `make deps` installs.
- `make test-e2e`: Go and `ffmpeg`, which it installs, and Python 3.

------------------------------------------------------------------------
*End of README*
