# Video Looping App

The source for Video Looper, an Android app that turns a short clip into a video up to 12 hours long, saved as an MP4 ready for YouTube.

The clip is encoded once and cached. The app then writes the long video by copying the encoded clip as many times as needed, so it doesn't have to convert every repeat.

## Folders

- `VideoLooper`: the Android app (Kotlin, Jetpack Compose, Media3)
- `PlayStore`: draft store listing and graphics
- `website`: home page, privacy policy and `app-ads.txt`. The live copy is published from the [mjvapps2026-eng.github.io](https://github.com/mjvapps2026-eng/mjvapps2026-eng.github.io) repository, so change both

## Build

You need JDK 17, the Android SDK (platform 36, build tools 36.0.0) and Gradle 8.14.3. The Gradle wrapper scripts aren't included, so run your own Gradle from the `VideoLooper` folder:

```
gradle assembleDebug testDebugUnitTest
```

Debug builds show Google's test ads.

Signed release builds also need `upload-key.jks` and `keystore.properties` in the `VideoLooper` folder. They are private and are not in this repository.
