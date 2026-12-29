# 构建与测试

## 准备环境

开发环境使用Nix管理，提供JDK 21、CMake、Ninja和Gradle 9.4.1。下文命令均在仓库根目录执行。

Android SDK需要安装SDK 37和NDK `29.0.14206865`。

脚本读取`ANDROID_HOME`或`ANDROID_SDK_ROOT`，未设置时使用`$HOME/Android/Sdk`。

直接运行Gradle时，也可以复制`local.properties.example`为`local.properties`并填写`sdk.dir`。

检查工具链：

```bash
nix develop -c scripts/check-env.sh
```

## 运行测试

| 范围 | 命令 |
| --- | --- |
| C++主机测试 | `nix develop -c scripts/test-host.sh` |
| 服务端Java测试 | `nix develop -c scripts/test-java.sh` |
| 配对加密测试 | `nix develop -c scripts/test-pairing.sh` |
| 管理器JVM单元测试 | `nix develop -c ./gradlew :naruru:testDebugUnitTest` |
| 隐藏API使用检查 | `nix develop -c scripts/check-hidden-api.sh` |

提交前运行与改动相关的项目。测试的编写约定见[贡献指南](../CONTRIBUTING.md#测试)。

## 构建Debug APK

Debug构建默认只包含x86_64。用`LUOKA_ABIS`或`-Pluoka.abis`指定`arm64-v8a`或`x86_64`。

```bash
nix develop -c scripts/build-apk.sh
LUOKA_ABIS=arm64-v8a nix develop -c scripts/build-apk.sh
nix develop -c ./gradlew :naruru:assembleDebug -Pluoka.abis=arm64-v8a
```

只编译某个架构的服务端产物（DEX、JNI库和`process_launcher`）：

```bash
nix develop -c scripts/build-hybrid.sh x86_64
nix develop -c scripts/build-hybrid.sh arm64-v8a
```

## 构建Release APK

Release构建固定包含arm64-v8a和x86_64。keystore必须放在仓库外，并设置以下环境变量：

```bash
export LIBRELUOKA_RELEASE_KEYSTORE=/path/outside/repo/release.keystore
export LIBRELUOKA_RELEASE_STORE_PASSWORD='...'
export LIBRELUOKA_RELEASE_KEY_ALIAS='...'
export LIBRELUOKA_RELEASE_KEY_PASSWORD='...'
nix develop -c scripts/build-apk.sh release
```

GitHub Actions的Release工作流从`release`环境读取四个Secrets：`LIBRELUOKA_RELEASE_KEYSTORE_BASE64`、`LIBRELUOKA_RELEASE_STORE_PASSWORD`、`LIBRELUOKA_RELEASE_KEY_ALIAS`和`LIBRELUOKA_RELEASE_KEY_PASSWORD`。

## 脚本开发工具

VS Code扩展和命令行打包工具的构建方法见[Luoka script](../tools/luoka-script/README.md#构建扩展)。
