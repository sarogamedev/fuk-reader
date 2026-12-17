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

## From tap to page

1. `ComicArchive.open` reads the last 64 KB of the file, which lists every page and where it is.
2. `PageLoader.focus` is told where the reader is. It fetches the visible page first, alone, then the next 4 and the previous 1, then further ahead when idle. Neighbouring pages share one request. Pages left behind are cancelled.
3. `RequestGate` allows 4 requests at once and starts nothing else while a visible page is loading.
4. `PageTextures` decodes pages at the size they are shown, off the main thread. `PageStage` puts each on the GPU before its turn.

## The curl

`Curl.kt` holds one shader for both platforms (SkSL on the Mac, AGSL on Android 13+). `curlPose` turns "held here, now there" into a fold line and a roll radius, and keeps the paper attached to the spine. The shader then decides, per pixel, whether you see the sheet's back, its rising front, or the page below. `Turn.held` is the only state, which is why a page can be caught in mid-air.

## Rules worth keeping

- **Screens:** the reader must not observe the library. Saving your position changes the library after every turn.
- **Text** goes through `Label` and `Display`, which share one layout cache.
- **Database writes** go through `LibraryStore.tx`, one at a time.
- **Positions:** each device writes only its own file in Drive. The newest entry per issue wins.
