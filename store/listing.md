# Google Play listing (draft)

**App name (max 30)**
Quick Tile Screen Recorder

**Package name**
com.japheth.screenrecorder

**Price**
US$5.00 (paid app)

**Short description (max 80)**
Record your screen from a Quick Settings tile. No account, no internet needed.

**Full description (max 4000)**
Record your screen from Quick Settings. Tap the tile to start, tap it again to stop, and your video is saved to your gallery.

HOW TO SET IT UP
There's no app icon, so nothing gets in your way. It works from a Quick Settings tile:
• Android 13 or later: open alvistech.vercel.app/quick-tile on your phone and tap "Add tile".
• Any version: swipe down twice, tap Edit, then add the "Screen record" tile.

FEATURES
• Start and stop from one tile
• No floating bubble or countdown while you record
• Sound: none, device audio, microphone, or both
• Resolution: native, 1080p, 720p or 480p
• 30 or 60 fps
• Share or delete a recording as soon as you stop
• Press and hold the tile to change settings

PRIVATE BY DESIGN
The app has no internet permission, no ads, no analytics and no account. Recordings stay on your device unless you share them.

GOOD TO KNOW
Android asks for your permission before each recording. Some apps block screen recording or the capture of their audio. Requires Android 10 or later.

## Foreground service declaration

- **mediaProjection:** the user taps the Quick Settings tile and approves Android's screen capture prompt. The service records the screen to a video file, with an ongoing notification and Stop button, until the user stops it.
- **microphone:** used only when the user has selected a sound option and granted the audio permission, to add sound to that recording.

## Data safety

No data collected or shared by the developer. Recordings are stored on the device; sharing happens only when the user starts it.

## Contact details and links

- Website: https://alvistech.vercel.app/quick-tile (Google Play shows this under App support, so buyers can reach the one-tap button)
- Support email: princejaphethjj@gmail.com
- Privacy policy: https://alvistech.vercel.app/quick-tile/privacy

## Graphics

- Icon: store/graphics/icon.png (512 x 512)
- Feature graphic: store/graphics/feature.png (1024 x 500)
- Phone screenshots: store/graphics/screens/1.png to 5.png (1080 x 1920)
- Source: store/art/art.html, rendered by store/art/render.sh
