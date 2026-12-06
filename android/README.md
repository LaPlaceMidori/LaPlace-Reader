# LaPlace Reader · Android 客户端

基于 **Kotlin + Jetpack Compose + Material 3** 的原生 Android 阅读器（零 WebView），依赖同级仓库 `../../LaPlace-DesignSystem/android/laplace-ui`（`:laplace-ui`）。

## 环境要求

- **JDK**：OpenJDK 17
- **Android SDK**：`compileSdk = 35`、`buildToolsVersion = 35.0.0`、`minSdk = 26`、`targetSdk = 35`
- **同级依赖仓库**：确保 `LaPlace-DesignSystem` 与 `LaPlace-Reader` 位于同一父目录下。

```bash
export JAVA_HOME="/path/to/jdk-17"
export ANDROID_HOME="/path/to/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
```

## 运行单元测试、架构审计与编译

```bash
cd LaPlace-Reader/android

# 运行四模块全部 JVM 单元测试
./gradlew testDebugUnitTest --no-daemon

# 运行静态零 WebView 与 UI 规范审计
python3 scripts/audit_android.py

# 编译 Release APK（默认未提供自定义 Keystore 时回退至 debug 签名便于直接侧载）
./gradlew assembleRelease --no-daemon
```

如需使用正式 Release Keystore 签名，请通过环境变量注入（切勿将 `.jks` 或密码提交到仓库）：

```bash
export LAPLACE_KEYSTORE_PATH="/path/to/release.jks"
export LAPLACE_KEY_ALIAS="your-alias"
export LAPLACE_STORE_PASSWORD="your-store-password"
export LAPLACE_KEY_PASSWORD="your-key-password"
./gradlew assembleRelease --no-daemon
```

编译产物位于 `app/build/outputs/apk/release/app-release.apk`，可通过 `adb install -r` 安装至真机。
