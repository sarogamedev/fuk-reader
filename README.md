# FU#K READER

A `.cbz` and `.cbr` reader for macOS, Windows and Android. It streams from Google Drive and reads folders on the device. One Kotlin codebase.

First time? Follow [docs/GOOGLE_SETUP.md](docs/GOOGLE_SETUP.md). The code is explained in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

Everything needs JDK 17:

```
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
```

| To | Run |
|---|---|
| Start the Mac app | `./gradlew :desktopApp:run` |
| Install on a connected phone | `./gradlew :androidApp:installRelease` |
| Make the `.apk` | `./gradlew :androidApp:assembleRelease` |
| Make the `.dmg` | `./gradlew :desktopApp:packageDmg` |
| Make the Windows installer | GitHub → Actions → **Windows** → Run workflow |
| Run the tests | `./gradlew :engine:desktopTest :ui:desktopTest` |
| Measure smoothness | `./gradlew :desktopApp:run -Psimulate -Pperf=200` |

The `.dmg` is packaged with the Amazon Corretto 17 in `.tools/` (ignored by git; its path is `packaging.jdk` in `local.properties`). It runs on Apple silicon Macs with macOS 11 or later. Don't package with Homebrew's Java: the result only runs on this Mac.

The Google client ID is built into the app, so make the `.dmg` again after changing it. The app isn't notarised: on each Mac, open it once, then allow it in System Settings → Privacy & Security → **Open Anyway**.

**Windows:** the installer can only be made on Windows, so GitHub does it (`.github/workflows/windows.yml`), and then installs and opens it as a check. It needs the repository secrets `GOOGLE_DESKTOP_CLIENT_ID` and `GOOGLE_DESKTOP_CLIENT_SECRET`, with the values from `local.properties`. On a PC with JDK 17, `gradlew.bat :desktopApp:packageExe` works too. The installer isn't signed: Windows shows a blue "Windows protected your PC" window, where people choose **More info → Run anyway**.

**Without Google:** draw sample comics and serve them as a simulated Drive (80 ms delay, 20 Mbps), then add `-Psimulate` to the run or install command. The UI tests and `-Pperf` need the samples too.

```
./gradlew :devtools:installDist
devtools/build/install/devtools/bin/devtools samples samples ui/src/commonMain/composeResources/font/ArchivoBlack.ttf
devtools/build/install/devtools/bin/devtools serve samples
```

**Folders:** every folder you add becomes a title, or one title per subfolder. Folders are checked for new issues each time the app opens. Removing a title or issue only takes it off the shelf; files are never deleted.

**Testing with your own comics:** `FUK_COMICS=/path/to/folder ./gradlew :engine:desktopTest :ui:desktopTest --tests '*RealFolder*'`

**Mac shortcuts:** ← → turn pages · Space next · F full screen · B bookmark · + − 0 zoom · ⌘F search · ⌘O add comics · ⌘R sync · Esc back. On Windows, Ctrl takes the place of ⌘.

Reading `.cbr` uses [junrar](https://github.com/junrar/junrar), under the UnRar licence: it may not be used to make a RAR-compatible archiver.

Fonts: Archivo Black and Inter, both under the SIL Open Font License.
