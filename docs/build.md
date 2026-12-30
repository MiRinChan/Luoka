# 构建与测试

## 准备环境

开发环境使用Nix管理，提供JDK 21、CMake、Ninja和Gradle 9.9.4。下文命令均在仓库根目录执行。

Android SDK需要安装平台`android-37.2`、Build Tools `37.0.0`、NDK `30.0.16248370`和CMake `4.4.5`。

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

运行全部主机测试前，先用`nix develop -c npm --prefix tools/luoka-script ci`安装扩展依赖。然后运行`nix develop -c scripts/test-all-host.sh`。脚本会重新构建本机运行器和TypeScript扩展，再执行测试。

在空白的API 37模拟器上，用`scripts/device-test-remote-process-api37.sh <序列号> x86_64`验证远程进程。串行测试检查1000次启动后的资源回收。并发测试让16个进程各接受两个等待请求，同时检查超时、退出码和其他进程能否启动。服务端必须记录到至少33个同时等待的调用，结束后等待数必须归零。

`scripts/device-test-start-api37.sh`和`scripts/device-test-offline-grants-api37.sh`使用相同参数，仅在专用的`LibreLuoka_R1_Debug`模拟器上运行。前者检查APK中的原生启动器，后者在管理器中模拟离线写入失败并检查重试结果。自动操作前先获取AAVM屏幕锁。

提交前运行与改动相关的项目。测试的编写约定见[贡献指南](../CONTRIBUTING.md#测试)。

### Android 38兼容性测试

默认构建使用Android 37.2，目标API为37，最低API为24。测试Android 38时，额外安装`platforms;android-38.0-beta2`，保留正式版构建工具和依赖。以下命令将管理器和测试客户端的编译平台切换到Android 38 Beta 2，目标API设为38。服务端和rish仍使用正式版SDK编译。

```bash
nix develop -c ./gradlew -Pluoka.android38=true assembleAllDebug :naruru:testDebugUnitTest
adb install -r -t naruru/build/outputs/apk/debug/naruru-debug.apk
```

预览平台生成的APK仅用于测试。正式构建请省略`-Pluoka.android38=true`。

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
