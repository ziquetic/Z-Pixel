# Z Pixel

Offline video editor for Android by ZIQUETIC. No login, no server: projects stay on the phone.

## APK download

1. Open the **Actions** tab of this repository.
2. Open the latest **Build APK** run.
3. Download **Z-Pixel-apk** at the bottom, unzip it and install `Z-Pixel.apk`.

This APK is signed with a test key. A Play Store release needs its own private key.

## Features

- Multi-clip magnetic timeline with pinch zoom, frame stepping, undo and redo
- Trim, split, merge, duplicate, reorder, crop, rotate, flip, canvas ratio
- Speed 0.1x to 10x, reverse, freeze frame
- Overlay and picture-in-picture tracks, keyframes, transitions, green screen
- Filters, adjustment layers, `.cube` LUT import, custom presets
- Text, `.srt` subtitle import, custom fonts, music with fades
- Autosaved drafts, project duplication, proxy editing
- Export to 720p, 1080p and 4K (when the phone's encoder supports it) at 24, 30 or 60 fps

## Known limits

- A reversed clip has no sound.
- Changing speed also changes the pitch of the audio.
- Volume above 100% is heard only in the exported video.
- The preview runs up to four video layers at once; export has no such limit.
- Export needs the app to stay open.

## Code

| Folder | Contents |
| --- | --- |
| `model` | Project data and editing operations |
| `engine` | OpenGL compositor, preview player, MP4 export, audio mixing |
| `ui` | Jetpack Compose screens and the timeline |
