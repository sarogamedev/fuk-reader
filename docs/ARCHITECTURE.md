# How it is put together

```
engine/      No UI. Shared by both apps.
  archive/   RemoteZip reading: index at the end of the file, then single pages
  drive/     Drive client, request queue
  cache/     Pages on disk, and what to load next
  library/   Database, opening issues, covers, offline downloads
  sync/      Drive folder → library; reading positions between devices
ui/          Every screen, shared by both apps.
  design/    Colours, type, icons and components from the design canvas
  motion/    Springs, press and hover effects
  reader/    Curl shader, page layout, page turns, gestures
androidApp/  Activity, Google sign-in, download worker
desktopApp/  Window, shortcuts, file opening, packaging, Perf.kt
devtools/    Simulated Google Drive, sample comics, icons
```

## .cbz and .cbr

A `.cbz` lists its pages at the end of the file, so one request finds them all. A `.cbr` has no such list: `RarIndex` hops from header to header instead. Pages can still be fetched one by one, because `extract` puts the archive's opening bytes in front of a single page and unpacks that. "Solid" archives can't be split and are unpacked whole. The page list is kept on disk, and the next issue's is prepared in advance.

## Comics on the device

`LibraryStore.putFolder` mirrors a folder: new files appear, missing ones go. Removing something hides its id, so the next look through the folder doesn't bring it back; adding the folder again does. `IssueName.all` names a title's files together, which is how a story arc across many series gets "Old Man Logan #01" instead of 241 times "Issue #01".

## Folders and series

A `Title` is normally a folder. `Library.series` holds the same issues again, collected by comic (`Series.kt`): the series comes from the file name, or from the folder if the name is only a number. Numbers that start over in a later year make a separate run, such as "Thor (2014)" and "Thor (2015)"; a series that carries on into the next year stays whole. Issues keep their ids in both views, so positions and downloads are shared. A series is only a view: removing one removes its issues, and `Screen.Reader.within` makes "next" follow it.

`SeriesFacts` asks the Grand Comics Database (comics.org, API v2) how many issues a series has. It is off until the reader turns it on, because it sends series names. Without an account the site allows 30 requests an hour, so the app counts its own, keeps every answer in `series.json`, asks again only about series still being published (once a month, one question each), and asks for everything a publisher started in a year once it knows the publisher: 64 series took 22 requests. Tests use `FakeComics`, never the real site; to check against it, run `./gradlew :desktopApp:run -Pmeasure=/tmp/x -Pseries=/tmp/series.json`.

## From tap to page

1. `ComicArchive.open` finds every page and where it is: for a `.cbz`, from the last 64 KB of the file.
2. `PageLoader.focus` is told where the reader is. It fetches the visible page first, alone, then the next 4 and the previous 1, then further ahead when idle. Neighbouring pages share one request. Pages left behind are cancelled.
3. `RequestGate` allows 4 requests at once and starts nothing else while a visible page is loading.
4. `PageTextures` decodes pages at the size they are shown, off the main thread. `PageStage` puts each on the GPU before its turn.

## Covers from Drive

Google takes one to two seconds to answer any request, however small, and no longer for twenty at once. So nothing may wait in line: `RarIndex.fast` looks for pages from several points of a file side by side, `Engine.indexAhead` finds the pages of the whole library in the background, and a page somebody is waiting for arrives in parts. Measure with `./gradlew :desktopApp:run -Pmeasure=/some/folder`, which uses your own Drive.

A cover means downloading the first page. `firstPicture` does it in one request, reading from the start of the file until the picture is complete, if that is page 0. Files can be stored in any order, so otherwise the page list decides. The page is kept, which is why an issue whose cover has been seen opens at once. `RequestGate` lets six run side by side, and they stop and resume later when a page on screen needs the connection (`MakeWay`). `Engine.makeCovers` prepares one per title and series, and `coversAhead` the next ones in an open list; on mobile data only the latter, and fewer. The splash shows three covers that are already on the device, or doesn't appear.

## The curl

`Curl.kt` holds one shader for both platforms (SkSL on the Mac, AGSL on Android 13+). `curlPose` turns "held here, now there" into a fold line and a roll radius, and keeps the paper attached to the spine. The shader then decides, per pixel, whether you see the sheet's back, its rising front, or the page below. `Turn.held` is the only state, which is why a page can be caught in mid-air.

`ReaderState.turns` holds every sheet in the air, in book order. A new turn joins the others instead of cutting them short, and a page that is turned back before it lands just changes direction. Two things keep a page from ever jumping: `frames` counts a late frame as a short one, and `fall` limits how fast a flick can throw a page.

## Rules worth keeping

- **Screens:** the reader must not observe the library. Saving your position changes the library after every turn.
- **The main thread only draws.** Unpacking, decoding and shrinking pictures belongs on `Platform.quiet` (low priority on Android) or `Dispatchers.Default`. `Comics.cover` switches by itself.
- **Moving bars** are read while drawing (`ReaderState.marginNow`), never while composing. Springs swing past their target, so clamp anything that can't be negative.
- **Lists:** pass `row = true` to `Cover` for small ones. Covers that fly between screens use `Modifier.hero`, not Compose's shared elements, which measure every row twice.
- **Files** stay open while they are in use. Opening one through Android's document provider is slow.
- **Text** goes through `Label` and `Display`, which share one layout cache.
- **Database writes** go through `LibraryStore.tx`, one at a time.
- **Positions:** each device writes only its own file in Drive. The newest entry per issue wins.

## Smooth on Android

Android compiles an app ahead of time only if it finds a profile of what to compile. `androidApp/src/main/baseline-prof.txt` lists everything, and the `installProfile` task in `androidApp/build.gradle.kts` also puts it at `assets/art-profile/`, where recent versions of Android look while installing a file. Check it with `adb shell cmd package art dump saro.app.fukreader`: it should say `speed-profile`, not `verify`.

Settings → Speed test scrolls and turns pages by itself and reports late frames. Run it on a real phone after touching the reader or a list.
