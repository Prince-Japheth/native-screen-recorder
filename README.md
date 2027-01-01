# Native Screen Recorder

A minimal, headless Android Quick Panel screen recorder designed to feel built into Samsung One UI 7.

- **No app icon / no app UI** — no `LAUNCHER` activity in the app drawer. Lives strictly inside the Quick Panel.
- **One button workflow** — tap the **Screen record** Quick Panel tile to start recording (tile switches to active **Recording** state). Tap it again to stop and save directly to Gallery (`Movies/Screen recordings`).
- **Zero recording UI** — no floating bubble, no countdown, no overlay toolbar while recording.
- **In-QuickPanel settings** — long-press the tile (or trigger `QS_TILE_PREFERENCES`) for a translucent One UI–style settings overlay with On/Off toggle, Audio (`No audio` / `Microphone`), Resolution (`Native` / `1080p` / `720p` / `480p`), and Frame rate (`30 fps` / `60 fps`).

## Build & Install

```bash
./gradlew assembleDebug
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb shell cmd statusbar add-tile com.japheth.screenrecorder/.ScreenRecordTileService
```

## Auto-Sync Watcher

`scripts/auto_git_sync.py` watches the repo and automatically commits and pushes each file change individually (with secret scanning) to `origin/main`.

## License & All Rights Reserved

**Copyright © 2026 Japheth Jerry ([Prince-Japheth](https://github.com/Prince-Japheth)). All Rights Reserved.**

> Required Notice: Copyright (c) 2026 Japheth Jerry (https://github.com/Prince-Japheth). All Rights Reserved.

This software is licensed for **noncommercial use only** under the [PolyForm Noncommercial License 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0). See [LICENSE](./LICENSE) for the full terms.

All commercial rights are expressly reserved by the copyright holder. For commercial licensing inquiries, contact [princejaphethjj@gmail.com](mailto:princejaphethjj@gmail.com).
