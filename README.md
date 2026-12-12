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
- `make test-e2e` runs the downloads, error-report and sync tests against a
  real server built at `openapi.yaml`'s version from a clone of its tag
  under `build/`, or from the checkout `RABBIT_EARS_SERVER_SRC` names.
- Every green CI run on `main` signs the App Bundle with the upload key and
  sends it to Google Play's Internal testing track.
- `make deploy` tags `main` `v<M.m.N>` once CI is green there. The tag's
  release job promotes that versionCode to Closed testing without a second
  upload and, once Play has taken it, publishes the signed APK and the
  changelog's new entries as a GitHub release.

Limitations: promotion to production, and an app's first upload, are done by
hand in Play Console.

------------------------------------------------------------------------
## Requirements
- macOS with Homebrew, `make` and `git`.
- JDK 21 and the Android SDK, which `make deps` installs.
- `make test-e2e`: Go and `ffmpeg`, which it installs, and Python 3.

------------------------------------------------------------------------
*End of README*
