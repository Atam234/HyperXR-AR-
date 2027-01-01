# HyperMagic Clear

A small, separate app (`com.hypermagic.clear`, module `:clear`) that installs beside HyperMagic. It
shows websites and the phone's own videos as large windows in the room, in a phone headset. It is
made for phones with about 4 GB of memory, including phones without a real gyroscope.

- One drawing pass at the full resolution of the screen; the lens correction is in the vertex shader.
- The resolution never drops. If the phone cannot keep up, sharpening goes first, then extra samples.
- Without a real gyroscope the head is followed with the camera picture (`Head.kt`).
- Windows are drawn with the rotation of the very camera picture that is shown (`PoseTrail.kt`), so they stay on the room.
- The camera picture decides how the head turned. The motion sensors only hold the windows still when the picture tells nothing (`StillHold.kt`): a "virtual" gyroscope reports rest in the middle of a turn, and windows held by it stick to the head and jump.
- The open palm carries the window, whichever way the fingers point (`Hands.kt`, `Signs.kt`, Google's MediaPipe model, Apache 2.0, on the
  phone). Holding the headset's button while looking at the window, or Move, makes it go with the look until the next press. The model runs only while something with the colour of skin is in sight.
- Hand control (`Touch.kt`) can be switched on and off, on the first screen and in the AR view. One stretched finger works like on a touch screen (`Touchscreen`): a tap (the tip leaves where it was held and comes straight back) presses, a swipe scrolls. **Pointing alone must never press**, however long. A pinch counts only from an open hand, because a pointing finger hides the thumb. Between two looks of the model `TipTrack` follows the fingertip in every camera picture.
  The distance of the hand is measured by its size (`HandDepth`), not by a time-of-flight or LiDAR sensor, which most phones do not have; hands out of reach are ignored.
  The hand is drawn over the windows, see "The hand that is seen".
  Off, no hand is looked for. The code is our own; ideas came from AR-Touch (github.com/erfansn/AR-Touch, Apache 2.0: two fingertips together as a touch, smoothing)
  and SpatialTouch (github.com/Qharny/spartial_touch, MIT: gesture history and hold times). Both use the same MediaPipe hand model.
- The same colour (`SkinMask.kt`) keeps the hand out of head tracking: on a bare wall it would be nearly all there is to follow.
- One drawing for each camera picture, once its own rotation is measured, and shown a fixed time after it was taken (`Pacer.kt`), so steps are even. Phones with 4 GB or less start with a 960x720 camera and without extra samples.
- Earphones: once press, twice down, three times up, hold for the mic; or taught per side on the first screen (`Taps.kt`), since
  Bluetooth does not tell which side was tapped.
- A finger tap on the headset presses what is looked at (`Knock.kt`): a short jolt in the accelerometer with quiet around it.
- The first screen shows what reached the app the last time (taps, headset keys, hands), to find what fails on a phone.
- Volume up, and the button of Bluetooth earphones or a small remote presses what is looked at; their next and previous scroll (`Headset.kt`).
  Silence is played while the AR view is open, or Android would give the button to another app.
- Nothing is pressed by looking alone.
- The page's display never changes its size (`Page.kt`): up to Android 11 its Presentation would close itself, and every page would be black after a full screen video.
- Zoom magnifies what is in the window up to 5 times (`Zoom.kt`); looking towards an edge moves the part that is shown.
- A hand in the picture is left out of the head tracking, so windows do not follow it. After a quick turn, or after leaving
  the app, the room is recognised again (`VisualGyro.robust`).
- Type mic turns speech into text in the page.
- Up to five windows around the user (`Desk.kt`). Only the one in use works; the others stop their videos, draw nothing and keep their last picture. A phone with 4 GB keeps three pages loaded, the others load again when they are used.
- While the camera is on, windows cover at most about 70% of its picture, so the room stays in sight.
- No assistant, emulators, app patching or installing, notification access or file access.

Test what is shipped: `./gradlew :clear:assembleRelease -PclearX86` is shrunk and optimised exactly like the release, and only adds the emulator's
processor and the test commands. Up to 1.17.0 the hand model never ran in the release, because shrinking broke a library it logs with, and debug builds did not show it.

Test builds take typed commands: `adb shell am start -n com.hypermagic.clear/.ArActivity --es say "'open youtube'"`.

## For Google Play

The app targets API 36 and asks for three permissions: camera, microphone and internet (and Shizuku's own, used only after "Connect my apps"). Publishing
still needs a developer account, a private signing key (see `clear/build.gradle.kts`), the Data
safety form and a review by Google, which can say no.


## The hand that is seen

MediaPipe finds 21 points of the hand. `HandShape` bends the surface of a whole hand (1360 corners) to them, and `Matte` draws it with a white
outline. Inside, the camera shows the real skin; where its picture has no skin colour, the surface is lit in the measured colour of the hand. The outline
comes from the bones and not from colours, so there are no holes. Behind the wrist it fades out.

`assets/hand/right.bin` is `generic-hand/right.glb` of [@webxr-input-profiles/assets](https://github.com/immersive-web/webxr-input-profiles) 1.0.20
(MIT, copyright 2019 Amazon), rewritten as: "HND1", number of corners and of indices, 25 joints at rest, positions, normals, 4 bones and 4 weights for
each corner, triangles. The left hand is its mirror image. The licence is in `assets/hand/LICENSE.txt`.

## Heat

`Heat` reads the battery's temperature and Android's thermal status every ten seconds. From 39 degrees hands are looked for less often; from 42 they rest,
each pixel takes one sample and the screen is at most half bright; from 46 the user is told to stop. It goes back 1.5 degrees lower. On phones with 4 GB or less, backgrounds are drawn
30 times a second from the start, and a picture without a hand is searched less often after a while.

## Lying down

Windows stand on a cylinder around the user. While a window is moved (Move, or holding the headset's button) by someone who looks far up or
down or lies on a side, `Recline` turns that cylinder with the head, so the window is straight in front of the face; left there, it stays.
Center, the start, and an open palm do the same at once. Sitting up, Move or Center puts it upright again.

The hand is shown over a background (camera off) too; Hands off stops that and saves the work.

## Apps of the phone

Any installed app can be shown, with the user's accounts, in an AR window: All my apps lists them, and up to five chosen ones have a button on Home (at first Gemini, Claude and ChatGPT). Android allows
only its shell to open another app on a virtual screen, so this needs [Shizuku](https://shizuku.rikka.app), which the user installs, starts and
allows ("Connect my apps" on the first screen). `Shell` runs in Shizuku's process: it opens one app per window on a screen of
720x960, passes on taps, swipes and typed text, and turns the screen off while another window is in use. It also connects a
keyboard that never types (`/dev/uhid`), so that Android does not draw its own over the AR view. Without Shizuku everything else works as before.
To test without Shizuku: a `-PclearX86` build on Android 11 and `ShellTry`, started with `app_process` as the shell.

## Backgrounds

With the camera off, `Sky` shows a picture all around (4096x2048 WebP in `assets/sky`, drawn once onto a cube of 1280 pixels a side, one in memory at a time), or black. The head is still followed by the camera; `Behind` gives each frame the rotation of its own moment. No hand is looked for. Turning the camera off opens the choice; the Background button or "background forest" changes it.

| Pictures | Source |
|---|---|
| Starry night, forest, mountain, beach, lake, snow, meadow, sunrise, sunset sea, clouds, city at night | [Poly Haven](https://polyhaven.com), CC0: dikhololo_night, mossy_forest, table_mountain_1, umhlanga_sunrise, lakeside, snowy_park_01, lilienstein, spruit_sunrise, the_sky_is_on_fire, kloofendal_48d_partly_cloudy_puresky, shanghai_bund |
| Galaxy | Deep Star Maps 2020, NASA/Goddard Space Flight Center Scientific Visualization Studio; Gaia DR2: ESA/Gaia/DPAC. Turned and toned for this app |
| Earth | NASA Blue Marble (by way of three-globe, MIT) on a drawn sky |
| Nebula | drawn for this app |

## Privacy policy

HyperMagic Clear has no account, no ads and no tracking, and its makers receive nothing.

- **Camera:** shows your room and follows your head, and your hand while Hand control is on, on the phone itself. Pictures are used at once and never saved or sent.
- **Google account:** optional. Sign-in happens on Google's own page (`AccountActivity.kt`); the app does not read the password. Cookies stay on the phone.
- **Microphone:** used only after you press Voice, Type mic or Search mic. The phone's own speech service (usually Google's)
  turns speech into text and may send the sound to its servers under its own privacy policy.
- **Websites:** open in Android System WebView and follow their own privacy policies. Cookies stay on
  the phone; clearing the app's data deletes them.
- **Videos:** only those you pick. They are played on the phone and not copied or sent.
- **Settings:** kept on the phone and removed when the app is uninstalled.

Questions: open an issue in this repository.
