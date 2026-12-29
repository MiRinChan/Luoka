# LibreLuoka

[简体中文](README.md)

Luoka is an independent implementation of the Shizuku API. Apps use it to call system APIs with ADB or root privileges.

Download: [GitHub Releases](https://github.com/MiRinChan/Luoka/releases)

Feedback: [GitHub Issues](https://github.com/MiRinChan/Luoka/issues)

## User guide

You can start Luoka with wireless debugging, ADB, or root.

Luoka cannot be installed alongside Shizuku because both use the same package name. Android 7 (API 24) or later is required.

## Scripts

Luoka scripts are written in Python.

- [Luoka script](tools/luoka-script/README.md): VS Code preview and packaging tools
- [Script API](tools/luoka-script/API.md)

## Compatibility

- Shizuku-API 13.1.5
- 64-bit `UserService` only

Tested apps:

- Droid-ify 0.7.9
- Hail 1.11.0
- Language Selector 1.04
- LibChecker 2.5.5.1
- LogFox 2.1.10
- Material Files 1.7.5
- Mihon 0.21.3
- SD Maid SE 2.3.0-rc0

## Developer guide

- [Build and test](docs/build.md)
- [Contributing](CONTRIBUTING.md)
- [UI design and review guidelines](docs/design.md)

These documents are written in Chinese.

## License

The code is licensed under [GPLv3](LICENSE). Artwork is covered by the [artwork license](LICENSE.artwork).

Third-party components: [Shizuku-API](naruru/src/main/assets/licenses/Shizuku-API.txt), [PocketPy](third_party/pocketpy/LICENSE), [BoringSSL](naruru/src/main/assets/licenses/BoringSSL.txt).
