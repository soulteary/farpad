# FarPad · 遥指

[简体中文](README.zh-CN.md)

Use your Android phone as a trackpad and keyboard for its own desktop on an external display. Apps open on the monitor, TV, or Mac window. Your phone stays in your hand for pointing, scrolling, and typing.

<p>
  <img src="docs/images/controller.png" width="154" alt="Phone with the FarPad trackpad and text controls">
  <img src="docs/images/desktop.png" width="490" alt="External display with its own app launcher, search field, and pointer">
</p>

## Build and install

Install JDK 21, Android SDK Platform 35, Build Tools 34.0.0, and Android SDK Platform-Tools. Point `JAVA_HOME` at JDK 21 and `ANDROID_HOME` at the SDK (or select that SDK in Android Studio). Add the SDK’s `platform-tools` directory to your terminal’s `PATH` so it can find `adb`.

On a phone running Android 11 or later, turn on USB debugging, connect the USB cable, and accept the authorization prompt. In the following commands, `adb devices -l` should show the phone as `device` before you install.

```sh
git clone https://github.com/soulteary/farpad.git
cd farpad
./gradlew :app:assembleDebug
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows PowerShell, use `.\gradlew.bat` in place of `./gradlew`. If adb lists multiple connections, use `adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk` with the serial of your phone. FarPad’s application ID is `io.github.soulteary.farpad`. If you used the earlier DeskPad build, Android installs FarPad alongside it. Enable FarPad’s own accessibility service and reselect your preferences.

## Use a monitor or TV

1. Connect your phone to a display using USB-C video output or a system-supported wireless display. Android must expose a separate display for apps. A connection that only mirrors the phone screen cannot host a separate desktop.
2. Open **FarPad** on the phone. Tap **启用控制** (Enable control), turn on **FarPad Input** in Android’s Accessibility settings, then return to FarPad. Most in-app controls currently use Chinese labels.
3. Under **连接设置** (Connection settings), select your external display. Tap **打开外屏桌面** (Open desktop) to show a searchable app list on that screen. Android and each app determine which apps can run there.
4. Move one finger to point, tap to click, or hold and move to drag. Scroll with two fingers. To type, click an editable field on the external screen, type on the phone, and tap **发送** (Send).

Open **指针与滚动** (Pointer and scrolling) to adjust pointer speed, acceleration, scroll speed, natural scrolling, and inertia. **外屏分辨率** (Display modes) lists the modes reported by the connected display. The default prefers a higher refresh rate, then a higher resolution. Android chooses the actual output mode.

FarPad uses Android’s accessibility service to read interactive windows, send gestures, and edit the focused text field on the selected display. Password fields are excluded. The Android app requests no Internet permission. If the display appears without a cursor and FarPad prompts you to reconnect the service, leave the display connected and switch **FarPad Input** off and back on.

## Use a Mac as the display

The Mac launcher uses scrcpy to create a resizable Android display in a window. Connect the phone over USB or pair it with Android Wireless debugging. With Homebrew, install the tools and run the launcher from the repository root. If `adb` is already installed, skip the Platform-Tools installation. [scrcpy on macOS](https://github.com/Genymobile/scrcpy/blob/v5.0.1/doc/macos.md)

```sh
brew install scrcpy
brew install --cask android-platform-tools
adb devices
./macos/farpad.command
```

Select **scrcpy** on the phone and tap **打开外屏桌面**. Drag a window edge to resize the desktop. Audio stays on the phone. If several phones are connected, pass a serial from `adb devices` as the launcher's only argument. You can also double-click the launcher in Finder. It requires scrcpy with `--new-display` and `--flex-display`. [Launcher](macos/farpad.command) · [Virtual display options](https://github.com/Genymobile/scrcpy/blob/v5.0.1/doc/virtual-display.md)

For wireless debugging, run `adb pair IP:PAIRING_PORT` with the address shown under **Pair device with pairing code** on the phone. If the paired phone is missing from `adb devices`, run `adb connect IP:CONNECTION_PORT` with the address on the main **Wireless debugging** screen, then start FarPad. [Android wireless debugging](https://developer.android.com/tools/adb#wireless-connection)

After an unexpected disconnect, the launcher waits up to 20 seconds for the same phone and reopens the window once. If the phone rebooted or its identity cannot be confirmed, check `adb devices -l` and run the launcher again.

## Development

The Android app is written in Kotlin. Its Java regression tests replay touch events and check pointer movement, dragging and scroll momentum against values recorded from v0.7.5.

Run `./gradlew :app:lintDebug :app:testDebugUnitTest` for Android checks. On macOS, run `python3 macos/tests/transports.py` to test the launcher with simulated ADB connections. For compatible Android systems, the optional shell tool can save a preferred output mode for one physical display. [Display mode tool](tools/apply-external-mode.sh)

### Try two displays in the Android Emulator

Start a fresh Android 15 phone AVD with multi-display support. To enable the feature explicitly on macOS or Linux, run `"$ANDROID_HOME/emulator/emulator" -avd AVD_NAME -feature MultiDisplay` with your AVD’s name. In another terminal, use `adb devices` to identify its serial and replace `EMULATOR_SERIAL` below.

```sh
adb -s EMULATOR_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s EMULATOR_SERIAL emu multidisplay add 1 1200 800 160 0
adb -s EMULATOR_SERIAL shell am start --display 0 -n io.github.soulteary.farpad/.MainActivity
```

Enable **FarPad Input**, select **Emulator 2D Display**, and tap **打开外屏桌面**. The phone should show the trackpad and the second screen should show the app list and cursor. With the desktop visible, run `adb -s EMULATOR_SERIAL emu multidisplay del 1`, then repeat the `multidisplay add` command. The desktop and cursor should return. Android can assign a new logical display ID each time.

FarPad is licensed under the GNU General Public License, version 2. [License](LICENSE)
