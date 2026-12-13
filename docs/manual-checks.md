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
