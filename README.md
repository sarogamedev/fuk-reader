# FU#K READER

A `.cbz` reader for macOS and Android that streams from Google Drive. One Kotlin codebase.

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
| Run the tests | `./gradlew :engine:desktopTest :ui:desktopTest` |
| Measure smoothness | `./gradlew :desktopApp:run -Psimulate -Pperf=200` |

The `.dmg` is packaged with the Amazon Corretto 17 in `.tools/` (ignored by git; its path is `packaging.jdk` in `local.properties`). It runs on Apple silicon Macs with macOS 11 or later. Don't package with Homebrew's Java: the result only runs on this Mac.

The Google client ID is built into the app, so make the `.dmg` again after changing it. The app isn't notarised: on each Mac, open it once, then allow it in System Settings → Privacy & Security → **Open Anyway**.

**Without Google:** draw sample comics and serve them as a simulated Drive (80 ms delay, 20 Mbps), then add `-Psimulate` to the run or install command. The UI tests and `-Pperf` need the samples too.

```
./gradlew :devtools:installDist
devtools/build/install/devtools/bin/devtools samples samples ui/src/commonMain/composeResources/font/ArchivoBlack.ttf
devtools/build/install/devtools/bin/devtools serve samples
```

**Mac shortcuts:** ← → turn pages · Space next · F full screen · B bookmark · + − 0 zoom · ⌘F search · ⌘O open files · ⌘R sync · Esc back.

Fonts: Archivo Black and Inter, both under the SIL Open Font License.
