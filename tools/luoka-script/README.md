# Luoka script

在VS Code里写Python脚本，预览它在Luoka里的界面。脚本可以读取Android设置、执行命令，也可以在设备解锁时自动运行。

[API参考](API.md) · [第一个脚本](#第一个脚本) · [实时预览](#边写边看) · [脚本何时运行](#脚本何时运行) · [命令行](#命令行) · [构建扩展](#构建扩展)

## 第一个脚本

打开[动画时长示例](examples/animation-scale)。它只读取开发者选项里的“动画程序时长缩放”，不会修改系统设置。

1. 在VS Code里打开示例目录，点击活动栏的Luoka script图标。
2. 选择 **Open preview**。编辑器右边会显示“动画时长缩放：1.0×”。
3. 展开 **Simulation**，选择 **Edit mocks → settings**。把`global`里的`animator_duration_scale`改成`"0.5"`。按回车后，预览会显示“动画时长缩放：0.5×”。
4. 选择 **Export ZIP**。把ZIP传到设备上，在Luoka里点“+”导入。

> 预览中的Shell操作均为模拟行为而非真实表现，仅供界面参考

## 实时浏览界面

入口文件、导入的Python模块和`manifest.json`都支持实时预览。其他编辑器或Agent修改这些文件后，预览也会跟着更新。错误内容将暂停浏览。

每次刷新都会重新运行`on_user_open`。局部变量会重置，模拟存储和设置会保留。修改 **Simulation** 里的数据并确认，也会刷新预览。要暂停运行，选择 **Stop preview**。再次选择 **Open preview** 即可继续。

注意：
- 关闭`luokaStudio.livePreview`后，只在保存时自动刷新。开启`luokaStudio.allowRealHttp`也会暂停草稿预览，以免输入过程中发出真实请求。
- 关闭`luokaStudio.autoReloadOnSave`后，手动选择 **Restart preview** 才会加载已保存的改动。
- **Export ZIP** 和 **Triggers** 使用磁盘上的版本，运行前请先保存。

## 还有哪些例子？

在命令面板运行 **Luoka script: New Script from Template...**，选择脚本并指定新目录。扩展会复制源码和类型声明。要在手机上使用，先检查代码，再导出ZIP。

| 示例 | 试一试 | 用到的接口 |
| --- | --- | --- |
| [喝水记录](examples/water-log) | 记一杯，重启预览，再撤销或清零。计数保留到手动清零。 | `storage`、`ui.Row` |
| [内核报告](examples/kernel-report) | 查看版本，选择复制、保存文本或分享ZIP。 | `shell`、`files`、`ui.CopyButton` |
| [数据卡状态](examples/sim-status) | 查看默认数据订阅。把模拟的默认ID改为99，再触发`on_start`，查看警告。 | `radio`、`log.warn` |
| [HTTP响应检查](examples/http-status) | 点击检查。把模拟规则的状态码改为503，再试一次。手机会请求`https://example.com/`。 | `http`、`ui.StatusBanner` |
| [整理文本](examples/line-cleaner) | 粘贴多行文字，切换去重开关。点工具栏的语言按钮会重启脚本。 | `host.locale`、`ui.Input`、`ui.Switch` |

预览里的复制、导出和分享只做模拟。模拟结果不会写入电脑剪贴板或在电脑上创建文件。侧栏的 **Export ZIP** 会实际写出脚本安装包。

## 一个脚本需要哪些文件？

[manifest.json](examples/animation-scale/manifest.json)告诉Luoka脚本叫什么、从哪个文件开始执行。复制示例开发新脚本时，请换一个`id`。更新原脚本时保留它。

[main.py](examples/animation-scale/main.py)决定打开脚本后显示什么。

```python
from luoka import settings, ui

def on_user_open(view: ui.Session):
    def build():
        scale = settings.get("global", "animator_duration_scale")
        label = "系统默认值" if scale in (None, "null") else str(scale) + "×"
        return [ui.Text("动画时长缩放：" + label)]

    view.loop(build)
```

`view.loop`先调用`build`，再等待用户操作。处理完一次操作，它会再次调用`build`。如果要修改设置，把写入放进按钮的`on_click`回调。放在`build`里的写入会随界面刷新重复执行。

想看输入框和按钮怎么配合，运行 **Luoka script: New Script from Template...**，选择 **Interactive Tool**。在手机上运行这个模板会真的修改设置。

## 脚本何时运行？

只在打开界面时执行的脚本可以保留空的`triggers`。如果希望解锁时运行，请在清单中写`"triggers": ["onUnlock"]`，并在入口文件中定义`on_unlock()`。

| 事件 | 清单中的名称 | 入口函数 |
| --- | --- | --- |
| 打开脚本 | 无需声明 | `on_user_open(view)` |
| 关闭界面 | 无需声明 | `on_user_close()` |
| 启用或停用 | 无需声明 | `on_activate()`、`on_deactivate()` |
| 服务启动 | `onStart` | `on_start()` |
| 设备解锁 | `onUnlock` | `on_unlock()` |
| 开机后首次满足运行条件 | `onBoot` | `on_boot()` |
| 后台运行 | `background` | `background()` |

在侧栏展开 **Triggers** 可以手动调用函数。用 **Show logs** 查看脚本输出。要检查脚本向系统请求了什么，打开 **Simulation → Show RPC calls**。在手机上还需要启用脚本和相应的触发器。

## 命令行

开发者和Agent可以在[构建扩展](#构建扩展)后直接检查和打包脚本。以下命令在`tools/luoka-script`目录执行。

```sh
node scripts/script.mjs check examples/animation-scale
node scripts/script.mjs pack examples/animation-scale animation-scale.zip
```

两个命令都先校验清单和文件。成功时输出一行JSON，包含脚本ID、文件数和大小。失败时向标准错误写入原因，并返回非零退出码。`pack`保留已有的同名文件。命令不会执行脚本。

ZIP根目录必须包含`manifest.json`和入口文件。ZIP最多1 MiB，解压后最多4 MiB，单个Python文件最多2 MiB，最多128个条目。用 **Package contents** 确认包里没有本地日志或密钥。

## 为什么编辑器找不到luoka？

Luoka在运行脚本时提供这个模块。新模板自带`luoka.pyi`。旧项目可以在命令面板运行 **Luoka script: Add Python Type Hints**。扩展保留已有的同名文件，导出时跳过根目录的`luoka.pyi`。

若编辑器仍提示参数类型未知，给界面入口加上`view: ui.Session`，给文本输入回调加上`val: str`。可查阅[类型声明](luoka.pyi)和[脚本接口](../../src/scripting/sdk.inc)。

## 构建扩展

需要VS Code 1.88或更新版本。从LibreLuoka仓库根目录执行下列命令。VSIX包含本机编译的预览程序，请在目标平台上构建。

```sh
nix develop
cd tools/luoka-script
npm ci
bash scripts/build.sh
node scripts/package-vsix.mjs
code --install-extension ./luoka-script-0.1.0.vsix
```

如果已安装Luoka Studio，请先禁用旧扩展。两个扩展共用原有的命令和设置名称。如果设置过`luokaStudio.runnerPath`，请换用新版运行器或清空该设置，旧版运行器只能读取已保存的文件。

- [清单格式](schemas/manifest.schema.json)
- [运行时测试](tests/studio.test.mjs)
