# LibreLuoka

[English](README.en.md)

Luoka是Shizuku API的独立实现。应用通过它以ADB或Root身份调用系统接口。

下载：[GitHub Releases](https://github.com/MiRinChan/Luoka/releases)

反馈：[GitHub Issues](https://github.com/MiRinChan/Luoka/issues)

## 用户指南

你可以使用无线调试、ADB授权或ROOT授权。

你不能与Shizuku同时安装，因为此应用使用相同的包名。最低支持Android 16。

## 脚本

我们支持使用 Python 编写 Luoka 脚本。

- [Luoka script](tools/luoka-script/README.md)：VS Code预览和打包工具
- [脚本API](tools/luoka-script/API.md)

## 兼容性

- Shizuku-API 13.1.5
- 仅支持64位`UserService`

已测试的软件：

- Droid-ify 0.7.9
- Hail 1.11.0
- Language Selector 1.04
- LibChecker 2.5.5.1
- LogFox 2.1.10
- Material Files 1.7.5
- Mihon 0.21.3
- SD Maid SE 2.3.0-rc0

## 开发者指南

- [构建与测试](docs/build.md)
- [贡献指南](CONTRIBUTING.md)
- [界面设计与验收规范](docs/design.md)

## 许可

代码使用[GPLv3](LICENSE)（[非官方中文译本](LICENSE.SC)）。美术作品见[美术作品许可](LICENSE.artwork)。

第三方组件：[Shizuku-API](naruru/src/main/assets/licenses/Shizuku-API.txt)、[PocketPy](third_party/pocketpy/LICENSE)、[BoringSSL](naruru/src/main/assets/licenses/BoringSSL.txt)。
