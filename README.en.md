# LibreLuoka

[简体中文](README.md)

Luoka is a clean-room implementation of Shizuku, rewritten by observing Shizuku API behavior and other apps. It lets other apps run programs with Shell or Root privileges, and lets you write simple scripts to automate everyday tasks.

## User Guide

You can download Luoka from [GitHub Releases](https://github.com/MiRinChan/Luoka/releases).

Luoka cannot be installed alongside Shizuku because it uses the same package name. Android 7 (API 24) or later is required.

## Why?

Newer Android versions broke Shizuku's behavior. Rumors say Shizuku is being rewritten, but it has not been released yet, so Luoka was created in that context.

The project started in May 2026. It originally aimed to be an Android 17-only Shizuku implementation, which proved too difficult, so it switched to a simpler approach—with the added benefit of supporting older Android versions.

By guiding an agent, it wrote a faithful Shizuku-compatible implementation. This respects Shizuku's license while avoiding breaking compatibility.

Luoka is exempt from these restrictions:

- Being prohibited from using the `moe.shizuku.privileged.api` package name;
- Being unable to declare `moe.shizuku.manager.permission.*` permissions.

Out of respect for original Shizuku and its ecosystem, Luoka never claims in any UI to be Shizuku's successor and does not introduce exclusive APIs. It will be maintained until the new Shizuku is released.

I also added a scripting system to suit my personal preference. Unlike modules in other Shizuku forks, Luoka scripts are written in Python and provide a declarative UI so you can build simple settings without writing web pages.

I recommend [Porter](https://github.com/d4rken-org/porter), which is a great Shizuku fork. If you do not need Luoka's scripting features, I recommend using it instead.

## Scripts

Luoka supports writing scripts in Python.

- [Luoka script](tools/luoka-script/README.md) — write Luoka scripts with Visual Studio Code.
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

## Developer Guide

- [Build and Test](docs/build.md)
- [Contributing](CONTRIBUTING.md)

These documents are written in Chinese.

## License

The code is licensed under [GPLv3](LICENSE) ([unofficial Chinese translation](LICENSE.SC)). Artwork is covered by the [artwork license](LICENSE.artwork).

Third-party components: [Shizuku-API](naruru/src/main/assets/licenses/Shizuku-API.txt), [PocketPy](third_party/pocketpy/LICENSE), [BoringSSL](naruru/src/main/assets/licenses/BoringSSL.txt).
