# 遥指 · FarPad

[English](README.md)

用 Android 手机当触控板和键盘，操作外屏上的 Android 桌面。应用开在显示器、电视或 Mac 窗口里，手机留在手上移动光标、滚动和输入文字。

<p>
  <img src="docs/images/controller.png" width="154" alt="手机上的遥指触控板和文字输入区">
  <img src="docs/images/desktop.png" width="490" alt="外屏上的独立应用列表、搜索框和光标">
</p>

## 构建与安装

请安装 JDK 21、Android SDK Platform 35、Build Tools 34.0.0 和 Android SDK Platform-Tools。将 `JAVA_HOME` 指向 JDK 21，`ANDROID_HOME` 指向 SDK 目录（也可在 Android Studio 中选择 SDK），并将 SDK 下的 `platform-tools` 目录加入终端的 `PATH`，以便运行 `adb`。

在运行 Android 11 或更高版本的手机上打开 USB 调试，连接 USB 线并接受授权。执行以下命令时，先确认 `adb devices -l` 已列出状态为 `device` 的手机，再安装应用。

```sh
git clone https://github.com/soulteary/farpad.git
cd farpad
./gradlew :app:assembleDebug
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

在 Windows PowerShell 中，将 `./gradlew` 换为 `.\gradlew.bat`。如果 adb 列出多条连接，请用 `adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk` 安装，将 `SERIAL` 替换为目标手机的序列号。遥指的包名为 `io.github.soulteary.farpad`。如果曾安装早期的 DeskPad，两个应用可以并存。首次使用遥指时，需要重新开启它的无障碍服务并选择自己的偏好。

## 连接显示器或电视

1. 通过支持视频输出的 USB-C 接口，或手机系统支持的无线投屏接入外屏。Android 需要能让应用在这块屏上独立显示。仅支持手机画面镜像的连接无法打开独立桌面。
2. 在手机上打开 **遥指**，点 **启用控制**，在 Android 无障碍设置中开启 **遥指输入**，然后回到遥指。若系统语言为英文，服务名显示为 **FarPad Input**。
3. 展开 **连接设置**，选中目标显示器，点 **打开外屏桌面**。在外屏的应用列表中搜索并打开应用。可在哪块屏运行，由手机系统和目标应用共同决定。
4. 单指移动光标，轻点单击，按住后移动即可拖动。双指滑动可以滚动。需要打字时，先点选外屏输入框，再用手机输入文字并点 **发送**。

在 **指针与滚动** 中可以调整指针速度、加速强度、双指滚动速度、自然滚动方向和惯性强度。**外屏分辨率** 只列出当前设备上报的模式。默认优先较高刷新率，同频时优先较高分辨率，实际输出由 Android 决定。

遥指使用无障碍服务读取交互窗口，向选中的外屏发送手势，并编辑当前选中的文本框。密码框会跳过。Android 应用不申请联网权限。如果外屏已出现却没有光标，并收到重新启用服务的提示，请保持外屏连接，在无障碍设置中关闭再开启 **遥指输入**。

## 把 Mac 当作外屏

Mac 启动器通过 scrcpy 打开可调整大小的 Android 桌面窗口。手机可通过 USB 连接，也可先与 Mac 配对 Android 无线调试。使用 Homebrew 安装工具后，在仓库根目录运行启动器。如果已有 `adb`，可跳过 Platform-Tools 的安装步骤。[scrcpy 的 macOS 安装说明](https://github.com/Genymobile/scrcpy/blob/v5.0.1/doc/macos.md)

```sh
brew install scrcpy
brew install --cask android-platform-tools
adb devices
./macos/farpad.command
```

在手机上选择 **scrcpy** 外屏，再点 **打开外屏桌面**。拖动 Mac 窗口边缘可调整桌面尺寸，声音留在手机。连接多部手机时，可在命令后传入 `adb devices` 列出的目标序列号。也可以在 Finder 中双击启动器。安装的 scrcpy 需要支持 `--new-display` 和 `--flex-display`。[Mac 启动器](macos/farpad.command) · [虚拟屏参数](https://github.com/Genymobile/scrcpy/blob/v5.0.1/doc/virtual-display.md)

使用无线调试时，先在手机点「使用配对码配对设备」，用该页面的地址执行 `adb pair IP:PAIRING_PORT`。若配对后 `adb devices` 仍未列出手机，用「无线调试」主页面显示的地址执行 `adb connect IP:CONNECTION_PORT`，再启动投屏。[Android 无线调试说明](https://developer.android.com/tools/adb#wireless-connection)

投屏意外中断后，启动器最多等 20 秒，确认原手机重新连上后重开一次窗口。若手机已重启或无法核对设备身份，请用 `adb devices -l` 确认目标，再运行启动器。

## 开发与测试

Android 应用使用 Kotlin 开发。Java 回归测试重放触摸事件，以 v0.7.5 记录的数值核对指针位移、拖动和滚动惯性。

运行 `./gradlew :app:lintDebug :app:testDebugUnitTest` 执行 Android 静态检查和单元测试。在 macOS 上运行 `python3 macos/tests/transports.py`，可用模拟的 ADB 连接验证启动器。对于支持按外屏保存偏好的 Android 系统，仓库还提供可选脚本，为指定物理显示器保存首选输出模式。[外屏模式工具](tools/apply-external-mode.sh)

### 在 Android 模拟器中试用双屏

启动一个支持多屏的全新 Android 15 手机 AVD。要在 macOS 或 Linux 上显式开启多屏，可执行 `"$ANDROID_HOME/emulator/emulator" -avd AVD_NAME -feature MultiDisplay`，将 `AVD_NAME` 换成模拟器名称。另开终端，用 `adb devices` 查到模拟器序列号，替换下文的 `EMULATOR_SERIAL`。

```sh
adb -s EMULATOR_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s EMULATOR_SERIAL emu multidisplay add 1 1200 800 160 0
adb -s EMULATOR_SERIAL shell am start --display 0 -n io.github.soulteary.farpad/.MainActivity
```

启用 **遥指输入**，选择 **Emulator 2D Display** 并点 **打开外屏桌面**。主屏应显示触控板，副屏应显示应用列表和光标。让桌面保持可见，执行 `adb -s EMULATOR_SERIAL emu multidisplay del 1`，再执行一次上面的 `multidisplay add` 命令。桌面和光标应重新出现。Android 在每次重建时都可能分配新的逻辑显示器编号。

遥指采用 GNU 通用公共许可证第 2 版（GPLv2）。[许可证全文](LICENSE)
