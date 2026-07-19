[English](ADB_DEVICE_WORKFLOW.md) | **简体中文**

# ADB 设备工作流（macOS）

## 前置环境

- JDK：优先使用 Android Studio 自带 JBR。
- Android SDK：`$HOME/Library/Android/sdk`。
- `local.properties` 的 `sdk.dir` 必须指向本机 SDK。
- 两台历史测试机 serial：K70 `BU9HLF59DETKY94H`、Mi 10 `e3613b9f`；每次以 `adb devices -l` 为准。

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

## 检查设备

```zsh
adb devices -l
```

- `unauthorized`：解锁手机并允许 USB 调试。
- 列表为空：检查数据线、USB 模式和授权，再重启 ADB。

## 构建与安装

```zsh
./gradlew assembleDebug
adb -s BU9HLF59DETKY94H install -r app/build/outputs/apk/debug/app-debug.apk
```

`-r` 会在签名一致时覆盖安装并保留应用数据。Mi 10 若禁止 ADB 安装，可推送后手动安装：

```zsh
adb -s e3613b9f push \
  app/build/outputs/apk/debug/app-debug.apk \
  /sdcard/Download/LocalConnect-debug.apk
```

## 文件传输

```zsh
adb push <本机文件> /sdcard/Download/
adb pull /sdcard/Download/<文件> <本机目录>
```

## 常见错误

- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：现有 App 使用了另一把签名密钥；统一 debug keystore，或卸载后重装（会清空数据）。
- `INSTALL_FAILED_USER_RESTRICTED`：在 MIUI 开启“通过 USB 安装”，或改用 Download 手动安装。
- `No connected devices`：重新检查 `adb devices -l`。
- `Unable to locate a Java Runtime`：当前 shell 未正确设置 `JAVA_HOME`。
