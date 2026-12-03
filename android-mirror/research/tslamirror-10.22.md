# TslaMirror 10.22 for Android

Technical teardown of Matt’s supplied XAPK, build 511. Reviewed December 2, 2026.

**The strongest source attribution is inside the APK.** Hustmobile identifies two modified copies of the Android helper from scrcpy 4.1, names their upstream commit, and bundles them under Single-app Casting. Classic Mirroring has a different capture and control implementation. The APK also contains substantial evidence of ScreenStream and Web Screen ancestry. I found public source for those components and no verified public repository for the complete Hustmobile app. [Pinned scrcpy revision](https://github.com/Genymobile/scrcpy/commit/2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0)

## What is in the download

The outer XAPK is a ZIP containing a base APK, an ARM64 split APK, and packaging metadata. The base Android manifest identifies `com.hustmobile.teslamirror`, version `10.22`, version code `511`, minimum SDK 32 and target SDK 37. Those SDK values describe this specific download. The base contains the app and browser interfaces. The split supplies the phone’s native libraries.

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| Original XAPK | 20,906,597 | `ab276055e7b359627b3b77d0d758d6e6a0539248e7931845eeeff81e6fa7eaf8` |
| Base APK | 15,557,808 | `a0c746442d775a11ebeb6c64062eb4a131c45bc722c753a347908abd15b5a8a9` |
| ARM64 split APK | 5,346,268 | `528ebb50125a7bc3241b32a20f99e2a20b647cd5d310f4806b92ec48fea0e601` |

Android’s signature verifier accepted both inner APKs under APK Signature Scheme v3. Both carry signer SHA-256 fingerprint `a6349228e01e313e5398d0839f8ed32311a4c487462a28ff737d2647f99292d2`. This establishes that the two files form a consistently signed set. A copy independently obtained from Google Play would be needed to verify the signer against that distribution.

The two top-level DEX files contain 7,914 class definitions, including dependencies. The manifest declares 25 activities, 16 services, nine receivers and three providers. The 225 packaged assets include nine HTML files, 78 JavaScript files and a 2,673,966-byte WebAssembly module. The ARM64 split contains 11 native libraries. The browser interface therefore ships with the Android package and can be served by the phone. The developer documents local hotspot delivery for the mirror itself. Plex or YouTube can still use the internet to supply the media playing on the phone. [Publisher FAQ](https://teslamirror.com/faq)

## Three distinct casting modes

| Mode | Android side | What appears in the browser |
| --- | --- | --- |
| Classic Mirroring | The capture helper invokes Android’s MediaProjection manager, registers lifecycle callbacks, and releases the projection. A separate Accessibility service dispatches supported gestures. | The phone’s current screen. Signing in to Plex or YouTube happens in the phone app. Source apps and Android can restrict capture. |
| Single-app Casting | A dedicated service, runtime JAR and two modified scrcpy helpers support a separate display, app task management and recovery. The package also declares an optional notification listener. | One chosen app can occupy the casting display while a different task occupies the physical phone. The APK includes both helper variants. A particular session’s choice requires runtime observation. |
| Android Auto Casting | A distinct activity, settings screen and foreground service integrate with Android Auto’s head-unit functionality. The browser assets have their own Android Auto player, audio handling and controls. | Android Auto’s supported interface and apps. A test of this mode exercises different code from a full-screen mirror of the phone. |

The mode matters when comparing the apps. Ridepane 0.2.1 mirrors the whole phone, making **Classic Mirroring** the closest comparison for signed-in Plex and YouTube. Copying the Single-app helper alone would leave out the Classic receiver, sound and controls. [Publisher’s Android overview](https://teslamirror.com/teslamirror-android) · [Android FAQ](https://teslamirror.com/faq-android)

## Video, delivery and frame timing

**Phone.** The APK references Android MediaCodec configuration, encoder input surfaces, output buffers, asynchronous callbacks and encoder parameters. It contains AVC and HEVC media types. It also references ImageReader capture and bitmap compression, consistent with the separately advertised MJPEG mode. H.264/H.265 compress successive frames as video. MJPEG compresses individual images, which makes bandwidth and processing costs behave differently. The archive establishes the available implementations. It does not identify the encoder or mode selected on Matt’s S26 Ultra. [Publisher’s format list](https://play.google.com/store/apps/details?id=com.hustmobile.teslamirror)

**Connection.** The phone hosts the browser page, maintains the local casting connection and receives controls. The manifest declares a local VPN service and a browser-availability service. The publisher documents HTTPS for the casting page. Reconnection support is present in the receiver assets. Unraid, a public reverse proxy and a remote Chromium session are unnecessary for that architecture. Local transport does not establish that the phone app never contacts outside services. [Publisher’s connection FAQ](https://teslamirror.com/faq)

**Browser.** The receiver includes hardware-assisted decoding, a bundled software decoder and its own graphics renderer. Its English UI offers Automatic, Hardware and Software decoding and distinguishes the saved preference from the decoder currently in use. Consequently, a user remembering the Hardware option does not establish which decoder actually displayed a particular session. Ridepane packages H.264 for a native browser video element and delegates decoding and presentation to the browser. Matching the phone codec alone does not establish equivalent playback behavior. [Ridepane receiver](../app/src/main/assets/receiver.js)

**Freeze diagnosis.** TslaMirror exposes decoded, queued, buffered, presented and dropped frames as distinct diagnostics. Their movement over the same interval can distinguish a growing playback queue from a decoder that has stopped producing frames. Ridepane reports the phone’s last encoder-rate estimate and the browser’s displayed-frame rate. Its status requests can still succeed when fresh video stops arriving. In the earlier desktop test, a deliberate four-second feed interruption produced Phone 30 / Screen 0, then playback recovered. The same readings in the Tesla establish the symptom, not its cause. Matt’s front-screen warning and out-of-Park test make the documented vehicle restriction a strong explanation. There is no session trace of the successful TslaMirror drive to identify its active decoder or quantify why it appeared smoother. [Ridepane encoder](../app/src/main/java/com/ridepane/mirror/HardwareAvcEncoder.java) · [Tesla owner’s manual](https://www.tesla.com/ownersmanual/modely/en_us/GUID-79A49D40-A028-435B-A7F6-8E48846AB9E9.html)

## Audio and the surround question

The APK has distinct PCM and FLAC browser audio paths. Its Android bytecode references playback capture and AudioRecord. ELF dependency inspection shows the native FLAC bridge links to FFmpeg codec, format, filter, utility and resampling libraries. The native PCM bridge has a different dependency set. Browser assets handle audio buffering, sample rate, channel count and session recovery. Ridepane 0.2.1 sends picture over the hotspot and uses the phone’s Bluetooth connection for sound. That gives audio and video separate timing paths. The earlier report that audio led video has no accompanying timing trace. [Android playback capture](https://developer.android.com/media/platform/av-capture) · [Ridepane Android guide](../README.md)

I ran the **actual Android Auto FLAC format validator from the supplied APK** in an isolated local JavaScript process using synthetic audio-format descriptions. Each case changed one field from the accepted baseline.

| Input | Result |
| --- | --- |
| 48 kHz, 16-bit, 2 channels | Accepted |
| Same baseline with 1, 6 or 8 channels | Rejected in all three cases |
| Same baseline at 44.1 or 96 kHz | Rejected in both cases |
| Same baseline at 24 bits | Rejected |

This particular path requires **48 kHz, 16-bit stereo**. Separately, an Android playback recorder in the Web Screen service configures the input mask `CHANNEL_IN_STEREO`. A shared PCM component accepts a wider range of channel-count metadata. Accepting a format description at that stage does not establish that the phone captures six channels or the Tesla routes them to six speakers. Matt’s own Tesla browser test reported a maximum of two. I found no end-to-end evidence for discrete 5.1 or 7.1 in this setup.

## Touch, sessions and permissions

The Classic receiver handles input in the browser, and Android’s Accessibility service dispatches gestures on the phone. The service’s bytecode calls Android’s gesture-dispatch API. A tap reaching the page, Android accepting the gesture, and the target app acting on it are three separate events. Ridepane’s command acknowledgments measure the second. Single-app and Android Auto maintain separate control sessions. The publisher describes mode-switch and reconnection fixes for Home and Recents in its subsequent release summary. [Publisher’s Android release notes](https://teslamirror.com/release-notes-android)

Permissions and services cover screen projection, audio recording, network and Bluetooth state, foreground sessions, wake locks, notifications and optional control features. There are receivers for Bluetooth connection changes and boot events, consistent with configurable autostart. The optional notification listener can supply track information when the relevant mode and permission are active. A manifest declaration describes capability. It does not establish that the permission was granted or that the feature ran on Matt’s phone. [Publisher’s Android FAQ](https://teslamirror.com/faq-android)

The base includes Google Play Billing 9.1.0, Firebase Analytics 24.0.0 and Crashlytics-related code. Two manifest settings explicitly disable advertising-ID collection by Analytics and default ad-personalization signals. Hustmobile’s privacy notice says it collects no user analytics. A dependency inventory alone cannot establish which events were transmitted. This review did not capture app traffic or access a Google account. [Publisher privacy notice](https://teslamirror.com/privacy-policy-android-teslamirror)

## What the GitHub evidence supports

| Public project | Evidence in or around build 511 | Attribution |
| --- | --- | --- |
| Genymobile scrcpy | The bundled Single-app notice names upstream 4.1, revision `2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0`, describes Hustmobile’s modifications, and includes Apache 2.0 terms for those helpers. Both embedded helpers contain Android bytecode. GitHub resolves the pinned revision. | Confirmed upstream for two modified helpers. [Exact revision](https://github.com/Genymobile/scrcpy/commit/2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0) |
| ScreenStream | The APK has 619 class definitions under `info.dvkr.screenstream`, including capture lifecycle and MJPEG components. The public Android project uses that application ID. | Strong evidence of shared code ancestry. Exact upstream revision and local modifications are undetermined. [ScreenStream](https://github.com/dkrivoruchko/ScreenStream) |
| Web Screen | The APK has 48 class definitions under `com.bbogush.web_screen`. The public project uses that application ID and contains the matching mouse Accessibility service. | Strong evidence of shared code ancestry. Upstream’s use of WebRTC does not establish that every commercial mode uses WebRTC. [Web Screen](https://github.com/bbogush/web_screen) |
| Reconnecting WebSocket and vConsole | The corresponding GitHub project URLs and browser scripts are present in the package. | Utility components for connection handling and browser debugging. [Reconnecting WebSocket](https://github.com/pladaria/reconnecting-websocket) · [vConsole](https://github.com/Tencent/vConsole) |

I checked the developer’s product, Android and release pages, the GitHub links embedded in the package, public GitHub account and repository searches, and the application IDs in similarly named repositories. Three Android projects called TeslaMirror use `com.teslacast.app`, `com.teslamirror.app`, and `com.example.teslamirror`. Another same-name project is a Raspberry Pi smart mirror. The developer’s Android FAQ links to a separate third-party networking utility. None of those checks identified a public repository containing the complete Hustmobile application. A private repository or one published under a different identity remains possible. [Hustmobile’s Play listing](https://play.google.com/store/apps/details?id=com.hustmobile.teslamirror) · [Publisher FAQ](https://teslamirror.com/faq-android)

## Version and verification limits

The publisher groups changes from 10.10 through 10.24 in its public release history. It attributes a blank-picture fix for software decoding to **10.24, build 517**. I found no standalone 10.22 entry there. The APK’s manifest, bytecode, bundled notice, browser assets and audio test above are evidence specific to **10.22, build 511**. The 10.24 default settings and fixes cannot be assumed to apply to this APK. [Publisher’s release history](https://teslamirror.com/release-notes-android)

The review covered archive contents, both signatures, decoded manifests, selected Android bytecode and framework calls, nested helpers, native library dependencies, browser assets and the isolated audio test. I did not run the Android application on Matt’s phone, read his Plex or YouTube sessions, or measure the physical Tesla display and speakers. Reproducing the user experience remains a separate measurement from identifying the software inside the APK.
