# Manual checks
Checks that need a person, judged on the images `make screenshots` writes,
plus anything a device must show.

------------------------------------------------------------------------
## Phone and tablet
- No spinner, half-loaded art, system alert, keyboard or debug overlay in any
  shot: every image in `screenshots/phone/` and `screenshots/tablet/`.
- The status bar reads 9:41 with full Wi-Fi and battery, no notifications:
  every image in `screenshots/phone/` and `screenshots/tablet/`.
- Home features Sprite Fright in Continue watching, and shows the Christmas
  occasion row where the layout leaves room for it:
  `screenshots/tablet/01-home.png`.
- Now Playing shows the large album art and the whole title where there is
  room for it: `screenshots/phone/04-now-playing.png`,
  `screenshots/tablet/04-now-playing.png`.
- Every person's picture looks the same wherever it appears, only its size
  differs: Maya's in Who's watching and in the Watch Together lobby wear the
  same color: `screenshots/phone/05-whos-watching.png` against
  `screenshots/phone/07-watch-together.png`.
- Every movie station shows its art: `screenshots/phone/06-stations.png`,
  `screenshots/tablet/06-stations.png`.
- The Watch Together banner names each person in it once, on a second device
  of the household while someone else's Watch Together is open.
- An item or play link opens the title, or an album, while another title's
  details are open: open `rabbit-ears://item/<album id>` from `adb shell am
  start` on a details screen.

------------------------------------------------------------------------
## Television
- No spinner, half-loaded art, system alert, keyboard or debug overlay in any
  shot: every image in `screenshots/tv/`.
- Something is focused, and its focus is plainly visible against its
  neighbors, in every shot: every image in `screenshots/tv/`.
- Nothing that matters sits within the outer 5% of the frame, where a TV's
  overscan can cut it off: every image in `screenshots/tv/`, then the same
  screens on a real TV.
- The player's controls show with the position at 2:48:
  `screenshots/tv/03-player.png`.
- Now Playing names Chris Zabriskie's Are You Afraid of the Dark Content?,
  played from Songs, and shows the album art:
  `screenshots/tv/04-now-playing.png`.
- Who's watching offers Maya, Theo, Ivy and Leo:
  `screenshots/tv/05-whos-watching.png`.
- Every person's picture looks the same wherever it appears, only its size
  differs: Maya's in Who's watching and in the Watch Together lobby wear the
  same color: `screenshots/tv/05-whos-watching.png` against
  `screenshots/tv/07-watch-together.png`.
- Every movie station shows its art: `screenshots/tv/06-stations.png`.
- On a real TV, the remote alone does everything: arrows reach every control,
  Center selects, Play/Pause toggles playback, Rewind and Fast-forward and
  the arrows seek, and Back leaves each screen, stops nothing it should not,
  and never traps focus.
- On a real TV, sign-in by link code: the code screen shows the code and a QR
  code, approving it from a phone signs the TV in, and "Sign in with a
  password instead" works with the remote or a phone's keyboard.
- The Watch Together banner shows on a TV while someone else's Watch Together
  is open, and the remote can join or dismiss it.
- The Play Console TV listing shows the banner and the TV screenshots, and
  the app is offered to TV devices only after the form-factor opt-in there.

------------------------------------------------------------------------
## Android Auto
- `make screenshots-auto` runs only with a physical phone attached whose
  Android Auto runs its head unit server (Android Auto, Developer settings,
  Start head unit server); emulators have no Android Auto.
- The head unit's taps are at fixed places of its default 800×480 layout:
  `screenshots/auto/01-playlist.png` shows Playlists with Road Trip, and
  `screenshots/auto/02-now-playing.png` shows Monkeys Spinning Monkeys
  playing from it.
- The screenshots build installs beside the Play app as
  `enterprises.legitimate.rabbitears.screenshots` and leaves the Play install
  and its sign-in untouched: the phone's app list after a run.


------------------------------------------------------------------------
*End of Manual checks*
