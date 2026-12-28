# Building

Windows and Python 3.12 or newer. Nothing of the game or of GameMaker is needed.

1. Download the Android NDK r27d, the Android SDK parts, Gradle 8.9 and JDK 17 into `toolchain\`. By running this you accept their licences:

   ```powershell
   powershell -ExecutionPolicy Bypass -File tools\get_toolchain.ps1
   ```

2. Put these into `toolchain\android-host\dl\`. The checksums are in `tools\host_files.txt` and the build checks them.
   - the `.deb` files, from https://packages.termux.dev/apt/termux-main/pool/main/ (Termux keeps only recent versions there; with newer ones, update the list)
   - `python-3.14.11-aarch64-linux-android.tar.gz`, from https://www.python.org/ftp/python/3.14.11/
   - `capstone-5.0.7.tar.gz`, the source package from https://pypi.org/project/capstone/5.0.7/

3. Build:

   ```powershell
   python build.py --public --online
   ```

   The APK is `build\apk\recomp_public.apk`. The first build makes a signing key, `build\release.keystore`. Keep it, or your next build will not install over this one. Never publish it.

Options: `--test` makes a second app that installs next to the real one, `--repo=owner/name` sets where the app looks for new versions, `--online` lets Gradle download the libraries, which the first build needs. Without `--public` the APK allows debugging.
