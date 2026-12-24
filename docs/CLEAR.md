# HyperMagic Clear

A small, separate app (`com.hypermagic.clear`, module `:clear`) that installs beside HyperMagic. It
shows websites and the phone's own videos as large windows in the room, in a phone headset. It is
made for phones with about 4 GB of memory, including phones without a real gyroscope.

- One drawing pass at the full resolution of the screen; the lens correction is in the vertex shader.
- The resolution never drops. If the phone cannot keep up, sharpening goes first, then extra samples.
- Without a real gyroscope the head is followed with the camera picture (`Head.kt`).
- 👍 or 👌 in front of the camera presses what you look at (`Signs.kt`, `Hands.kt`, MediaPipe hand landmarks on the phone).
- An open palm moves the window; it stays where the hand leaves it. After a quick turn, or after leaving the app, the
  room is recognised again so the window is still in its place (`VisualGyro.robust`).
- Auto press (looking presses) is off at first and has a switch in the AR view; Type mic turns speech into text in the page.
- While the camera is on, windows cover at most about 70% of its picture, so the room stays in sight.
- No assistant, emulators, app patching or installing, Shizuku, notification access or file access.

Test builds take typed commands: `adb shell am start -n com.hypermagic.clear/.ArActivity --es say "'open youtube'"`.

## For Google Play

The app targets API 36 and asks for three permissions: camera, microphone and internet. Publishing
still needs a developer account, a private signing key (see `clear/build.gradle.kts`), the Data
safety form and a review by Google, which can say no.

## Privacy policy

HyperMagic Clear has no account, no ads and no tracking, and its makers receive nothing.

- **Camera:** shows your room and follows your head and hand signs, on the phone itself. Pictures are used at once and never saved or sent.
- **Microphone:** used only after you press Voice, Type mic or Search mic. The phone's own speech service (usually Google's)
  turns speech into text and may send the sound to its servers under its own privacy policy.
- **Websites:** open in Android System WebView and follow their own privacy policies. Cookies stay on
  the phone; clearing the app's data deletes them.
- **Videos:** only those you pick. They are played on the phone and not copied or sent.
- **Settings:** kept on the phone and removed when the app is uninstalled.

Questions: open an issue in this repository.
