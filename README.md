# LibreLuoka

[English](README.en.md)

Luoka是Shizuku的净室实现，通过观察Shizuku API行为和其他App来重写。Luoka可以让其他应用使用Shell或Root的身份执行程序，也可以写一些简单的脚本来方便的完成事情。

## 用户指南

你可以在[`GitHub Release`](https://github.com/MiRinChan/Luoka/releases)下载到Luoka。

你不能与Shizuku同时安装，因为此应用使用相同的包名。最低支持Android 16。

## 为什么？

因为在Android 17发布破坏了Shizuku的行为。据我所知，Shizuku已经正在积极重写中，但仍未发布。因此，Luoka在这种背景诞生了。

我指导Agent全自动编写一款认真的Shizuku Clone，并因个人便利特此增设了脚本功能。这带来一些好处：尊重Shizuku的许可证也避免破坏兼容性。Luoka免受不能使用`moe.shizuku.privileged.api`包名及不能声明`moe.shizuku.manager.permission.*`的影响。但出于尊重原版Shizuku及生态，我们不会在任何界面标榜我们是Shizuku的继任者并实现与应用排他的API接口。Luoka将持续维护直到新Shizuku发布。

我在此推荐[Porter](https://github.com/d4rken-org/porter)，这是一个好的Shizuku Fork。我推荐如果没有使用Luoka的脚本功能的需求，你可以使用它。

与其他Shizuku Fork实现的模块不同的是，Luoka使用Python编写。它拥有一个声明式界面，可以做一些简单的设置而不用编写网页。



## 脚本

我们支持使用 Python 编写 Luoka 脚本。

- [Luoka script](tools/luoka-script/README.md) - 你可以使用Visual Studio Code来编写Luoka脚本。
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

## 许可

代码使用[GPLv3](LICENSE)（[非官方中文译本](LICENSE.SC)）。美术作品见[美术作品许可](LICENSE.artwork)。

第三方组件：[Shizuku-API](naruru/src/main/assets/licenses/Shizuku-API.txt)、[PocketPy](third_party/pocketpy/LICENSE)、[BoringSSL](naruru/src/main/assets/licenses/BoringSSL.txt)。
