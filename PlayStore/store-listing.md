# Video Looper: Play Store drafts

Nothing here has been submitted. Check the declarations before you use them: you are the one making them.

## Store listing

**App name:** Video Looper

**Short description (80 characters at most):**

Loop a short clip into a video up to 12 hours long, ready for YouTube.

**Full description:**

Turn a short clip into a long video. Choose a video, set exactly how long it should run, and Video Looper repeats it to fill the time.

It suits rain sounds, fireplaces, ambient scenes, study backgrounds and event screens.

• Set any length from 1 second to 12 hours
• See how many times your clip will repeat, and roughly how big the file will be
• Choose original, 1080p or 720p
• Keep the sound or leave it out
• Export while you use other apps
• Save to your gallery, then open YouTube to upload

Videos are saved as MP4 files with H.264 video and AAC sound, using YouTube's recommended settings. Your clip keeps its shape and is never enlarged.

Your clip is encoded once and then repeated, so the app does not have to convert every repeat. Make the same clip at another length and it can skip that step.

Your videos are processed on your phone and are not uploaded to us.

Long videos are large: about 3.8 GB per hour at 1080p. YouTube requires a verified account for videos over 15 minutes.

This app contains ads. It is not affiliated with or endorsed by YouTube or Google.

**Category:** Video Players & Editors

**Graphics:** `icon-512.png`, `feature-1024x500.png`, `screenshot-1.png` to `screenshot-3.png`

## App content answers

| Question | Draft answer |
|---|---|
| Contains ads | Yes |
| Uses an advertising ID | Yes, for advertising, analytics and fraud prevention |
| Sign-in needed to review the app | No |
| Target age | 18 and over (keeps the app outside the rules for children's apps) |
| News, health, finance or government app | No |

## Data safety

Based on Google's published disclosure for the ad library in the app. All of it is collected automatically by that library.

- **Collects or shares user data:** Yes
- **Encrypted in transit:** Yes
- **Account creation:** None

| Data type | Collected | Shared | Purposes |
|---|---|---|---|
| Approximate location (from IP address) | Yes | Yes | Advertising, analytics, fraud prevention |
| App interactions | Yes | Yes | Advertising, analytics, fraud prevention |
| Crash logs | Yes | Yes | Advertising, analytics, fraud prevention |
| Diagnostics | Yes | Yes | Advertising, analytics, fraud prevention |
| Device or other IDs | Yes | Yes | Advertising, analytics, fraud prevention |

**Photos and videos:** not collected. They are processed only on the device.

## Foreground service declaration

**Type:** Data sync

**Use case:** Local processing: Other

**Description:** When the user taps "Create looped video", the app converts their chosen clip and writes the looped video to their gallery. This can take several minutes for long videos. A notification shows progress and has a Cancel button. The service stops when the video is saved, cancelled or fails.

**If the task is deferred:** The user is waiting for a video they just asked for, so a delay would look as if the app had failed.

**If the task is interrupted:** The unfinished file cannot be played, so the app deletes it and the user has to start again.

**Video link:** needed. Record the phone's screen while you choose a clip, tap "Create looped video", leave the app and open the progress notification. Upload it to YouTube as unlisted.

## Release

- **App ID:** `app.videolooper` (permanent after the first upload)
- **Version:** 1.1 (2)
- **File:** `VideoLooper-1.1.aab`

**Release notes:**

First release of Video Looper.
