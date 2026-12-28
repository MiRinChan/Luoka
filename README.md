# LibreLuoka

Luoka让Android应用通过Shizuku API使用ADB或Root权限。你可以逐个授权，随时撤销，也可以在Luoka里运行自己的Python脚本。

[下载APK](https://github.com/MiRinChan/Luoka/releases) · [安装与使用](docs/usage.md) · [应用兼容性](docs/compatibility.md) · [编写脚本](tools/luoka-script/README.md)

## 开始使用

当前预览版0.2.1支持Android 16和17。无线调试需要Wi-Fi，无需电脑。也可以用电脑上的ADB启动服务，或在已取得Root权限的设备上直接启动。

1. 安装`naruru-release.apk`，打开Luoka。
2. 选择启动方式，按屏幕提示启动服务。
3. 打开支持Shizuku API的应用。当Luoka询问是否允许访问时，确认请求来自你信任的应用。

授权后，应用可以用服务的权限执行命令。请只导入你信任的脚本。

## 已经安装了Shizuku？

Luoka是独立实现的兼容项目，与Shizuku使用相同的应用ID。两者无法同时安装，签名不同也无法覆盖安装。切换前请保存需要的数据。卸载应用会删除它的本地数据。

部分应用依靠固定的管理器包名或权限名发现服务。Luoka保留这些标识以兼容现有客户端。支持的接口版本是Shizuku-API 13.1.5，目前不支持32位UserService。

## 开发

- [Luoka script](tools/luoka-script/README.md)提供VS Code预览和命令行打包工具。[示例脚本](tools/luoka-script/examples/animation-scale)演示如何读取Android设置。
- [构建与测试](docs/build.md)介绍如何编译管理器、服务端和测试客户端。
- [贡献指南](CONTRIBUTING.md)说明代码来源规则、风格约定和提交要求。
- [反馈问题](https://github.com/MiRinChan/Luoka/issues)时，请注明系统版本、启动方式和复现步骤。

## 许可

项目代码使用[GPLv3](LICENSE)（[非官方中文译本](LICENSE.SC)）。图标等美术作品的使用条件见[美术作品许可](LICENSE.artwork)。

第三方组件保留各自的许可声明，包括[Shizuku-API](naruru/src/main/assets/licenses/Shizuku-API.txt)、[PocketPy](third_party/pocketpy/LICENSE)和[BoringSSL](naruru/src/main/assets/licenses/BoringSSL.txt)。
