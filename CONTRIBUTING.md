# 贡献指南

## 代码来源

不得查看、引用或复制 `RikkaApps/Shizuku` 及其任何源码。实现兼容层时，可以参考 `Shizuku-API` 和 `Sui`。

## 构建与测试

环境要求、编译命令和测试入口见[构建与测试](docs/build.md)。

- 提交前至少运行与改动相关的检查：`scripts/test-host.sh`、`scripts/test-java.sh`、`scripts/test-pairing.sh`、`scripts/check-hidden-api.sh` 和 `./gradlew :naruru:testDebugUnitTest`。
- 修改 `naruru` 的界面、动效或用户可见文案前，先阅读[界面设计与验收规范](docs/design.md)。

## 代码风格

- 原生代码使用 C++20、4 空格缩进和 `#pragma once`，命名空间为 `libreluoka` / `naruru`，常量为小写 `inline constexpr`，类型和枚举用 `PascalCase`，函数和文件名用 `snake_case`。构建启用 `-Wall -Wextra -Werror`。
- Shell 脚本使用 `#!/usr/bin/env bash` 和 `set -euo pipefail`。
- 注释保持简短、陈述事实，用来解释不显然的协议细节、平台差异或并发约束，不复述代码。

## 测试

- 主机端 C++ 测试放在 `tests/host/test_<area>.cpp`，并在根目录 `CMakeLists.txt` 中通过 `add_libreluoka_host_test` 注册。
- 优先编写验证行为的单元测试，避免用源码文本子串匹配代替测试。

## 提交与反馈

- 提交信息使用 Conventional Commits（`feat:`、`fix:`、`refactor:`、`test:`、`docs:`、`build:`、`chore:`），摘要清晰简短。
- [反馈问题](https://github.com/MiRinChan/Luoka/issues)时，请附上系统版本、启动方式、复现步骤和脱敏后的日志。
