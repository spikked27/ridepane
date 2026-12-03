# Ridepane Mirror for Android

Ridepane Mirror sends your phone screen directly to the Tesla browser over your phone’s hotspot. Android’s hardware H.264 encoder compresses the screen. The browser decodes the video in a worker and draws it on a canvas using WebGL when available. The mirror works without Docker, Unraid, public DNS, or a certificate. Plex and YouTube use the accounts already signed in on the phone. Streaming either service still requires access to the media source.

## Install and test

1. [Download Ridepane Mirror 0.2.2-test for Android](./RidepaneMirror-0.2.2-test.apk?raw=true) on the phone and install the update. The start buttons in this version say **H.264**.
2. With the Tesla in Park, connect the car to the phone’s password-protected Wi-Fi hotspot. For audio, select the phone as the car’s Bluetooth source.
3. In Ridepane Mirror, tap **Start H.264 · 1080p / 30 fps** and approve the local VPN and screen-sharing prompts. Android’s VPN permission gives the phone a local address for the car to reach. The app serves the receiver itself.
4. In the Tesla browser, open the address shown on the phone (normally `http://100.99.9.10:8080`) and enter the six-digit code. Play a moving clip for 10 seconds. **Phone** shows the encoder rate, **Received** shows frames reaching the browser, and **Screen** shows frames drawn. The 30 fps setting is a target. Static screens can produce fewer frames. The **720p / 30 fps** button provides a lower-bandwidth option.
5. To control the phone from the car, tap **Open Accessibility settings** on the phone, open **Installed apps → Ridepane Mirror**, and enable the service. If Android marks it restricted, open **Ridepane Mirror app info → ⋮ → Allow restricted settings**, then return to Accessibility. The app’s **Test touch on phone** button tests Home before pairing.

The default local connection uses HTTP. Use a hotspot whose password you control. Existing installations with an imported valid certificate continue to use local HTTPS at the address displayed on the phone. Stop sharing from the phone when finished. Apps that protect their video from Android screen capture may show a black picture.

## Development

Build with JDK 17, Android SDK 35, and Gradle 8.13. From this directory run `gradle :app:assembleDebug :app:lintDebug`. The test APK above uses the same signing certificate as earlier locally distributed Ridepane Mirror test builds.

The browser player uses [wasm-h26x 0.1.1](https://github.com/safewords/wasm-h26x) at revision `c27bfa57f0f2d05a3826b5c8ab0c6ac13323704a`. Its [Apache license](./app/src/main/assets/h26x/LICENSE), [dependency notices](./app/src/main/assets/h26x/NOTICE), and [source-available decoder license](./app/src/main/assets/h26x/LICENSE-OEAL.md) ship in the APK. The Android launcher and receiver use the [Ridepane artwork](../public/brand/).
