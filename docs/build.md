# 构建与测试

项目使用Nix管理开发环境（JDK 21、CMake、Ninja、Gradle 9.4.1）。Android SDK路径默认读取 `ANDROID_HOME` / `ANDROID_SDK_ROOT`，未设置时使用 `$HOME/Android/Sdk`（需安装Android SDK 37与NDK `29.0.14206865`）。也可以复制 `local.properties.example` 为 `local.properties` 并填写 `sdk.dir`。

```bash
# 检查本地工具链环境
nix develop -c scripts/check-env.sh

# 运行C++ 主机测试、服务端Java测试与配对加密测试
nix develop -c scripts/test-host.sh
nix develop -c scripts/test-java.sh
nix develop -c scripts/test-pairing.sh

# 运行管理器JVM单元测试
nix develop -c ./gradlew :naruru:testDebugUnitTest

# 检查Android隐藏API使用情况
nix develop -c scripts/check-hidden-api.sh

# 单独编译指定架构的服务端产物（DEX + JNI + process_launcher）
nix develop -c scripts/build-hybrid.sh x86_64
nix develop -c scripts/build-hybrid.sh arm64-v8a

# 构建Debug APK（默认仅编x86_64；可用LUOKA_ABIS或-Pluoka.abis指定arm64-v8a / x86_64）
nix develop -c scripts/build-apk.sh
LUOKA_ABIS=arm64-v8a nix develop -c scripts/build-apk.sh
nix develop -c ./gradlew :naruru:assembleDebug -Pluoka.abis=arm64-v8a

# 构建Release APK（固定包含arm64-v8a和x86_64，需在仓库外准备keystore，并设置以下环境变量）
export LIBRELUOKA_RELEASE_KEYSTORE=/path/outside/repo/release.keystore
export LIBRELUOKA_RELEASE_STORE_PASSWORD='...'
export LIBRELUOKA_RELEASE_KEY_ALIAS='...'
export LIBRELUOKA_RELEASE_KEY_PASSWORD='...'
nix develop -c scripts/build-apk.sh release
```

GitHub Actions的Release工作流使用 `release` 环境中的四个Secrets：`LIBRELUOKA_RELEASE_KEYSTORE_BASE64`、`LIBRELUOKA_RELEASE_STORE_PASSWORD`、`LIBRELUOKA_RELEASE_KEY_ALIAS`、`LIBRELUOKA_RELEASE_KEY_PASSWORD`。
