# 贡献指南

## 代码来源

不得查看、引用或复制`RikkaApps/Shizuku`及其任何源码。实现时，可以参考`Shizuku-API (MIT)`和`Sui (GPLv3)`。

## 开始之前

- 环境准备、构建命令和测试入口见[构建与测试](docs/build.md)。
- 修改`naruru`的布局、样式、动画或用户界面文本前，先阅读[界面设计规范](docs/design.md)。
- 增删改文档时，可能需要同步更新[README](README.md)。
- 设计界面文本或文档，在一处详细描写后，再在其他地方使用链接引用。

## 代码风格

- 原生代码使用C++20、4空格缩进和`#pragma once`。命名空间为`libreluoka`或`naruru`。常量用小写`inline constexpr`，类型和枚举用`PascalCase`，函数和文件名用`snake_case`。构建启用`-Wall -Wextra -Werror`。
- Shell脚本使用`#!/usr/bin/env bash`和`set -euo pipefail`。
- 注释保持简短、陈述事实，用来解释不显然的协议细节、平台差异或并发约束，不复述代码。

## 测试

- 提交前运行与改动相关的[测试](docs/build.md#运行测试)。
- 主机端C++测试放在`tests/host/test_<area>.cpp`，并在根目录`CMakeLists.txt`中通过`add_libreluoka_host_test`注册。
- 优先编写验证行为的单元测试，避免用源码文本子串匹配代替测试。

## 提交

提交信息使用Conventional Commits（`feat:`、`fix:`、`refactor:`、`test:`、`docs:`、`build:`、`chore:`），摘要清晰简短。

[反馈问题](https://github.com/MiRinChan/Luoka/issues)时，请注明设备、Android版本、Luoka版本、启动方式、复现步骤和去除个人信息后的日志。

## 文档

中文与英文间，不要留有空格，交给软件渲染时自动排版。
