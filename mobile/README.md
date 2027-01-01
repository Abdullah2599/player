# BOOB Player for Android

Offline video and DCP player for Android 8 and later. It is a separate app: nothing in the desktop player depends on it.
It reuses the desktop's `shaders/` folder at build time.

## Install

`app/build/outputs/apk/release/app-arm64-v8a-release.apk` is the one for phones and 64-bit TVs;
`app-armeabi-v7a-release.apk` is for 32-bit ARM TVs, and `app-x86_64-release.apk` for the emulator. Copy it to the
device and open it, or:

    adb install -r app-arm64-v8a-release.apk

On first start it asks for access to all files, because a DCP is a folder and the usual pickers only hand over single files.

## What it does

- Files: anything FFmpeg reads, with hardware decoding where the phone has it and software otherwise.
- DCP: unencrypted 2D packages, as a proxy. The JPEG 2000 picture is decoded at 1K or below. Picture > DCP sharpness offers 1.5K, which is the 2K picture without its finest detail. If the phone cannot keep up, pictures are skipped so that it stays with the sound. Reels, entry points and captions are respected, and cinema sound is mapped to 5.1.
- Colour: the desktop presets, tone curve, target peak, picture controls, 3D LUT, A/B wipe, HDR pass-through.
- Dolby Vision P5 and P20: the app reads the RPU of every frame itself, also with hardware decoding.
- Fill: one tap enlarges the picture to the whole screen, for films with black bars inside the frame.
- Zoom from 50% to 400%: pinch, and move two fingers to look around. Also under Picture.
- Gestures: tap for the controls, double-tap the left or right third to jump 10 seconds and the middle to pause, slide up or down for brightness (left) and volume (right).
- Screenshots: the whole picture with its captions, at the size it is decoded at, whatever the zoom and the screen.
- Subtitle position and size, under Tracks. Kept for every film.
- 1.43:1 unsqueeze, automatic for DCPs marked as laser-squeezed and manual for everything else.
- Tracks, external audio and subtitles, delays (sound up to 10 minutes either way), speed, frame step, A-B repeat, Go To, queue, history, resume, screenshots, statistics.
- Audio pass-through, off by default: under Tracks, choose AC-3, E-AC-3, DTS, DTS-HD or TrueHD to send them to the TV or receiver without decoding. Optical S/PDIF carries only AC-3, E-AC-3 and DTS; the TV's own digital audio output must also be set to bitstream, not PCM.

## Languages

The app is in English, and anyone can add a language. It needs no programming:

1. In the app, tap Language, then "Save the template". It writes `BOOB Player/Languages/template-<version>.json` to the phone's storage.
2. Put the language's own name after `"language":`, and translate the text to the right of each colon. The left side must stay as it is. `{1}` and `{2}` stand for a number or name, and can be moved.
3. Rename the file as you like and keep it in that folder, or share it: "Add a language file" takes one from anywhere.

Whatever is missing or blank stays in English. A file with a mistake is listed with the reason. The template is `app/src/main/assets/en.json`.

Not included: IPTV and other network playback, 3D, encrypted DCPs, the DCP inspector, the DVis converter, plugins.

## Not proven yet

Tested on an emulator only. These need a real phone:

- 10-bit hardware decoding. The emulator has none, so HDR and Dolby Vision ran in software there.
- HDR pass-through on an HDR screen.
- Audio pass-through to a TV or receiver; E-AC-3, DTS-HD and TrueHD also need the engine rebuilt with the 192 kHz IEC 61937 rate fix.
- 32-bit ARM TVs; the `armeabi-v7a` engine and APK are built from the same sources as `arm64-v8a`.
- Speed, above all DCP playback, which dropped frames on the emulator.

If the picture is black or broken, turn off More > Vulkan renderer. That falls back to OpenGL, which has no pass-through and
may not be able to measure scene brightness, so HDR colours can differ.

## Build

App (JDK 21, Android SDK 37):

    ./gradlew testDebugUnitTest assembleRelease

Set `BOOB_DCP` to a DCP folder (or several, separated by `;` on Windows) to make the tests parse a real package too. Release builds are signed with the local debug
key, so an APK built on another computer will not install over this one.

The engine's libraries are not in git. To build them, on Linux or WSL:

1. Install git, wget, pkg-config, meson, ninja, nasm, autoconf, automake, libtool, gettext, gperf, cmake and Python 3 with jinja2.
2. Unpack the Android NDK r30 as `~/boobmobile/ndk`.
3. Run `engine/build.sh`, then `engine/package.sh`. They build `arm64-v8a`, `armeabi-v7a` and `x86_64` and copy the
   libraries into `app/src/main/jniLibs/`.

`engine/patches/` holds the changes to FFmpeg (10-bit MediaCodec output, RPU per frame, stalled decoder detection) and
mpv (untouched DVis code values, RPU trim, screenshots with the colours on screen, 14 and 16 channel cinema sound, and
keeping 192 kHz for IEC 61937 pass-through).

## GitHub Actions

`.github/workflows/release.yml` builds the engine and APKs on GitHub's Linux runners:

- Run the workflow by hand from the repository's Actions tab ("Release APKs" > Run workflow). The APKs are attached to
  the run as `apk-armeabi-v7a` and `apk-arm64-v8a`.
- Or push a tag such as `git tag v0.5 && git push origin v0.5`. The workflow then also creates a GitHub Release with
  both APKs attached.

Only `armeabi-v7a` and `arm64-v8a` are built by default; add `x86_64` to the `abi:` matrix in the workflow for the
emulator APK. The Linux build takes tens of minutes the first time; the NDK is cached afterwards. Public repositories
use free Actions minutes; private repositories spend the minutes included with the account (GitHub Education includes
extra minutes).

## DCP speed test

`speedtest/` is a separate small app that times the slow step of DCP decoding on the phone's CPU, with the player's own code, and on its GPU, with a Vulkan shader. The player does not use the shader. Its test pictures are synthetic, at the 250 Mbit/s limit of cinema. Build with `speedtest/native/build.sh` (needs a built engine), then `gradlew :speedtest:assembleRelease`.
