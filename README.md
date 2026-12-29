# Islets Recomp

An unofficial Android launcher for **Islets**. It downloads the Windows version of the game that you own on Steam, translates it to ARM64 on your device and runs it natively, without emulation.

**This project contains no files of the game and no files of the GameMaker engine.** You need your own copy of both, see below. It is not affiliated with or endorsed by the makers of Islets, GameMaker or Valve.

## What you need

- An Android 11 or newer device with a 64-bit ARM processor and at least 3 GB of free space.
- Islets on your Steam account.
- The file `libyoyo.a` for arm64-v8a from GameMaker runtime **2022.6.1.40**. No other version fits. Install that runtime with its Android support in GameMaker on Windows, then look for the file inside this folder:

  ```
  C:\ProgramData\GameMakerStudio2\Cache\runtimes\runtime-2022.6.1.40
  ```

  The runtime has several files of this name, for different processors. The right one is 19,578,424 bytes; the app checks it. GameMaker's own terms apply to it: https://gamemaker.io/legal. Please do not ask for this file here and do not post it.

## Installing

1. Install the APK from the [latest release](https://github.com/Ma73r1ck/Islets-DS-Recomp/releases/latest).
2. Copy `libyoyo.a` to the device and give it to the app when it asks for the engine.
3. Sign in by scanning the QR code with the Steam app on your phone and let it download the game (about 525 MB). The app never sees your password.
4. Let it prepare the game. This took about 2.5 minutes on an AYN Thor. Keep the app open; the device gets warm.
5. Press Play.

After preparing the game the app removes the Windows files. If a new version of the app has to prepare the game again, it downloads them again.

## What it can do

- The island's map with your place, the portals and your marks on the second screen of two-screen devices, and a page with the character's statistics and upgrades.
- Steam Cloud saves. Nothing is sent or replaced without asking you.
- A 4:3 picture, chosen in the game itself: Options, resolution, `1440x1080 (4:3)` or `1280x960 (4:3)`. It shows more of the world above and below instead of cutting the sides.
- The game shows the buttons of the controller in use: Xbox, PlayStation or Nintendo. With several connected, it listens to the one touched last.
- On-screen controls for devices without a gamepad.
- Performance numbers, hours in Steam.
- Once a day the launcher looks here for a new version and offers to open its page. This can be turned off in Settings.

## The second screen

| Map | Stats |
|---|---|
| ![Map](screens/map.png) | ![Stats](screens/stats.png) |

The first screen at `1280x960 (4:3)`:

![The game in 4:3](screens/picture43.png)

The pictures show the game's own art and texts, which belong to its makers.

## Known limits

- Tested on one device only, the AYN Thor. Others may work or not.
- Taking saves from Steam Cloud is tested. Sending them there is new and little tested, so keep a copy of what matters to you.
- Only the build of the game known to the translator is supported (Steam manifest 6320121424922803719). After an update of the game this project has to be updated too.
- Uninstalling the app deletes its saves.

## How it works

The game was built with GameMaker's native compiler, so its scripts are 32-bit x86 machine code inside the exe. The translator (`translator/build_obj32.py` and its neighbours, run by a Python inside the app) turns that code into an ARM64 object file. LLD links it with the engine library that you provide and with the code in `runtime/`. The game's data files are used as they are, except for one shader that Android's compiler does not accept.

`port/port32.json` and the constants in the translator say at which address of the exe each engine function is, and what it is called. They were found by comparing the exe with GameMaker's own libraries. They hold no code, text or art of the game. The only art here is in the screenshots above.

See [BUILDING.md](BUILDING.md) to build the APK yourself. [WD Recomp](https://github.com/Ma73r1ck/WD-DS-Recomp) does the same for Well Dweller.

## Thanks

To the people who bring Hollow Knight and Silksong to Android. The layout of the second screen and of the launcher follows the ideas of their apps:

- [Dual Souls](https://github.com/Darkaxt/HollowKnightAndroid) by Darkaxt, Hollow Knight and Silksong in one app.
- [SilksongAndroid](https://github.com/jakobkhansen/SilksongAndroid) by jakobkhansen, which Dual Souls is based on.

None of their code or pictures are used here, and they have no part in this project.

## Licence

The code in this repository is under the [MIT licence](LICENSE). The APK also contains libraries of others; their licences are listed in the app under Settings, About. All names belong to their owners.
