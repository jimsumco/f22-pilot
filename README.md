# F22 Pilot

A simpler Android app for the Contixo F22 drone, in plain English. It replaces the video and startup parts of the original app. You still fly with the remote.

**Status:** 1.0 passes its tests against a simulated F22. It has not yet been tested on a real phone with the real drone.

## Install

Download `F22-Pilot.apk` from Releases and open it on your phone. It needs Android 10 or newer.

## What it does

- **Startup:** step-by-step guide or quick checklist, connecting from inside the app, GPS wait timer
- **Video:** live view, photos, recording, save the last 30 seconds, full screen, corner video
- **Flying:** flight timer with spoken warnings, flight log per battery, flying weather, Find my drone by WiFi signal

It does not show battery, height or position, because the F22 was never seen sending them. It does not send any flight commands.

## How the F22 talks

Worked out from logs of one real drone.

| What | Details |
|---|---|
| Drone address | `172.16.10.1` |
| Video | TCP 8888, H.264, 1280x720 at 25 fps |
| Start and keep video going | `01 02 03 04 05 06 07 08 09 28 28`, once a second |
| Frame header | 44 bytes, starts `00 00 01 A0`. Counting from 0: frame size at byte 12 (32-bit), microseconds since power-on at byte 32 (64-bit), both little-endian |
| Control port | UDP 8080. Hello is `09` plus your IP address, and it answers `ok` |
| Ask for a full picture | `27` to UDP 8080, and it answers `forceI` |

## Building

`kc.sh` compiles, `t.sh` runs the tests and `build.sh` makes the APK. They expect the compiler and libraries to already be in `build/` (`kc`, `t`, `tl` and `dep`), which are not in this repo. `gradle fetch` downloads the `t` part only, so a fresh copy will not build without setting up the rest.

`build.sh` creates a new signing key if `key.p12` is missing. An APK signed with a different key won't install over an existing copy.
