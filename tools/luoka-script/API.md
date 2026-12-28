# Luoka脚本API 1

脚本由PocketPy执行。`luoka`由宿主提供，可以直接导入。把辅助模块的`.py`文件放进脚本包，不能假设手机上装有电脑里的Python库。

| 想做什么 | 从这里开始 |
| --- | --- |
| 决定脚本何时运行 | [清单和入口](#清单和入口) |
| 显示界面、处理点击 | [会话与事件](#会话与事件) · [全部17个控件](#界面控件) |
| 保留状态、发通知 | [存储与日志](#存储与日志) |
| 获取语言、复制、导出文件 | [宿主与文件](#宿主与文件) |
| 请求网页或接口 | [HTTP](#http) |
| 执行命令、读写系统设置 | [命令与设置](#命令与设置) |
| 模拟输入、读取界面 | [输入](#输入) |
| 查看订阅或调整运营商配置 | [移动网络](#移动网络) |
| 调用Android服务或Java方法 | [Binder与Java](#binder与java) |
| 判断哪些结果要在手机上复查 | [预览与设备](#预览与设备) |

## 清单和入口

每个ZIP只放一个脚本。`manifest.json`放在根目录，路径相对于这个目录。可直接复制[示例清单](examples/animation-scale/manifest.json)。

| 字段 | 类型与默认值 | 用途 |
| --- | --- | --- |
| `manifest_version` | 必填整数，当前为`1` | 清单格式版本。 |
| `id` | 必填字符串 | 脚本身份和存储空间。2–128个字符，以英文字母或数字开头，其余允许字母、数字、点、下划线和连字符。不能包含连续两个点。 |
| `name` | 必填字符串 | 显示名称。去掉首尾空白后为1–80个字符。 |
| `version` | 字符串，`"1.0.0"` | 脚本自己的版本。 |
| `description`、`author` | 字符串，默认为空 | 用途和作者。 |
| `entry` | 字符串，`"main.py"` | 包内存在的Python入口文件。 |
| `icon` | 可选字符串 | 包内图标路径，例如`assets/icon.png`。不用图标时省略。 |
| `min_luoka_api` | 整数，`1` | 需要的最低脚本API版本。当前仅支持1。 |
| `triggers` | 字符串数组，`[]` | 允许用户启用的自动触发器。注意下表中的大小写。 |

文件路径使用`/`分隔，不能有绝对路径、反斜杠、空段、`.`或`..`路径段。ZIP最多1 MiB、128个条目，解压后总计最多4 MiB。每个Python文件最多2 MiB，不能含NUL字节。

每次调用入口函数前，运行时先执行入口文件的顶层代码。把有副作用的操作放进函数，避免每次加载都执行。跨次调用要保留的数据用`storage`保存。全局字符串`context_json`可用`json.loads(context_json)`解析，包含脚本`id`和本次`hook`。

| 函数 | 触发条件 |
| --- | --- |
| `on_user_open(view)` | 用户打开脚本。只有这个入口收到界面会话。 |
| `on_user_close()` | 界面入口返回或抛出异常时调用。强制终止可能中断清理，请及时保存数据。 |
| `on_activate()`、`on_deactivate()` | 用户启用或停用脚本。无需在清单中声明。 |
| `on_start()` | `onStart`开启后，管理器连接到新的服务会话时调用。手动运行也调用它。 |
| `on_unlock()` | `onUnlock`开启且管理器收到设备解锁事件。 |
| `on_boot()` | `onBoot`开启，连接服务时可取得本次开机计数。按开机计数去重。 |
| `background()` | `background`开启时启动后台任务。最多同时运行8个后台脚本。停用或服务断开会取消任务。 |

同一脚本的普通事件按顺序处理。未定义的入口会直接返回。看到“运行完成”时，还要检查函数是否真的写出了预期的日志或结果。

## 会话与事件

`view`是`ui.Session`实例。简单页面使用`view.loop`。需要控制何时刷新、是否等待下一次输入时，使用`render`和`wait_event`。

```python
from luoka import ui

def on_user_open(view: ui.Session):
    count = 0
    while view.running():
        view.render([
            ui.Text(str(count), style="title_large"),
            ui.Button("add", "加一", primary=True),
        ], title="计数器")
        event = view.wait_event()
        if event.type == "click" and event.id == "add":
            count += 1
```

| 调用 | 行为和返回值 |
| --- | --- |
| `view.running()` | 会话可继续时返回`True`。关闭或取消后返回`False`。 |
| `view.close()` | 标记会话已关闭。当前函数仍会继续执行，必要时再写`return`。 |
| `view.render(nodes, title=None)` | 用控件列表替换当前页面，更新回调表。非空标题最多80个字符。返回`None`。 |
| `view.wait_event(timeout=None)` | 等待并返回`ui.UiEvent`。不传超时则一直等待，传数字时单位为秒，限制在0.05–30秒。 |
| `view.loop(builder, timeout=None, title=None)` | 重复调用无参的`builder()`，渲染它返回的列表，等待事件，再重绘。关闭后返回`None`。 |

`ui.UiEvent(type, id="", value=None)`有三个同名字段。点击产生`click`，值通常为`None`。开关和输入框产生`change`，值分别为布尔值和当前文本。输入框的提交按钮产生`submit`，值为提交的文本。`timeout`和`close`事件在布尔判断中为假，只有后者会关闭会话。

`wait_event`在返回前已经调用匹配的回调。不要在回调和事件分支里重复做同一件事。`on_click`通常写成无参函数，`on_change`和`on_submit`接收一个值。每个交互控件使用稳定且唯一的ID，长度为1–128个字符。

## 界面控件

下列函数都返回控件描述。把它们放进列表交给`view.render`或从`builder`返回。Android每次最多解析200个节点，根列表为第1层，最多6层。缺少必要标题、标签或ID的控件可能被跳过。

### 布局和文字

| 调用 | 显示内容 |
| --- | --- |
| `ui.Card(children)` | 把一组控件放在同一张卡片里。 |
| `ui.CardHeader(title, icon=None)` | 卡片标题和可选的内置图标。 |
| `ui.Row(children)` | 等宽排列，空间不足时换行。 |
| `ui.Section(title)` | 一组设置上方的小标题。 |
| `ui.Divider()` | 分隔线。 |
| `ui.Text(text, style="body", mono=False)` | 普通文本。样式可用`title_large`、`title`、`title_small`、`caption`、`muted`、`error`。`mono=True`使用等宽字体。 |
| `ui.Banner(title, subtitle="", icon=None)` | 标题、说明和可选的包内图片路径。 |
| `ui.StatusBanner(text, is_error=False, title="")` | 显示结果或错误。正文不能为空。 |
| `ui.Image(src, caption="", height_dp=160)` | 显示包内图片。高度限制在32–480dp。图片路径最多256个字符。 |
| `ui.CodeBlock(text)` | 等宽代码或命令，适合搭配复制按钮。 |
| `ui.Output(lines)` | 可选中的多行输出。传字符串或字符串列表，最多128项，每项最多1024个字符。 |

### 操作和输入

| 调用 | 行为 |
| --- | --- |
| `ui.Button(id, label, primary=False, destructive=False, enabled=True, icon=None, on_click=None)` | 点击产生`click`。危险操作的颜色不会代替确认步骤。 |
| `ui.CopyButton(id, label, text, on_click=None)` | 在手机上先复制文本，再发出`click`。文本长度1–4096。 |
| `ui.Switch(id, title, checked=False, subtitle="", enabled=True, on_change=None)` | 把新布尔值传给回调。下次绘制时把更新后的值传给`checked`。 |
| `ui.Input(id, label, value="", placeholder="", submit_label=None, on_change=None, on_submit=None)` | 文本变化产生`change`。填写`submit_label`才显示提交按钮。输入最多4096个字符。 |
| `ui.ListItem(id, title, subtitle="", trailing="", clickable=False, on_click=None)` | 列表项，右侧可放摘要。传入回调后自动允许点击。 |
| `ui.Link(label, url)` | 由宿主打开HTTP或HTTPS链接。URL需要主机名，最长2048个字符。 |

`CardHeader`和`Button`支持的图标为`terminal`、`folder_open`、`share`、`copy`、`play`、`refresh`、`delete`、`download`、`upload`、`check`、`info`、`settings`。完整用法见[内核报告](examples/kernel-report/main.py)和[整理文本](examples/line-cleaner/main.py)。

## 存储与日志

```python
from luoka import log, storage

def on_unlock():
    count = storage.get("unlocks", 0) + 1
    storage.set("unlocks", count)
    log.info("解锁次数 " + str(count))
```

- `storage.get(key, default=None)`返回已有值。键不存在时返回默认值。
- `storage.set(key, value)`写入可用JSON表示的值。`storage.delete(key)`删除一个键。两者都返回`None`。键为字符串，每个脚本ID的完整存储文件最多256 KiB。删除脚本会清理其存储。
- `log.info(msg)`、`log.warn(msg)`、`log.error(msg)`分别记录普通信息、警告和错误。`log.notify(msg)`还请求显示通知。参数会转换成字符串，返回值均为`None`。请勿记录口令或完整的私人数据。

## 宿主与文件

`host.locale()`返回宿主语言标签，例如`zh-CN`。可以用`host.locale().startswith("zh")`选择文案。以下三个操作需要活动中的脚本界面。

| 调用 | 行为和返回值 |
| --- | --- |
| `clipboard.set(text)` | 将文本写入剪贴板，保留前65536个字符，返回`None`。 |
| `files.export_dir(files)` | 让用户选择目录。返回`{"exported": ["report.txt"], "cancelled": False}`。取消时列表为空且`cancelled`为真。 |
| `files.share_zip(archive_name, files, title="")` | 打开系统分享界面。文件名以`.zip`结尾，标题最多120个字符。`{"shared": True}`表示已发起分享，无法确认对方已收到。 |

```python
from luoka import files

def export_report():
    entries = [{"name": "report.txt", "mime": "text/plain", "text": "OK\n"}]
    return files.export_dir(entries)
```

每次传入1–16项，总计最多8 MiB。每项必须有唯一的`name`，长度1–128，不能含路径分隔符。内容二选一，`text`为UTF-8文本，`asset`为包内文件路径。省略`mime`时使用`application/octet-stream`。

## HTTP

- `http.get(url, headers=None, timeout_ms=10000)`读取资源。
- `http.post(url, body=None, headers=None, timeout_ms=10000)`发送文本。
- `http.request(method, url, headers=None, body=None, timeout_ms=10000)`指定方法。注意它的`headers`在`body`前面。

只接受HTTP或HTTPS。请求头是字符串到字符串的字典，正文是字符串。连接和读取超时分别限制在1–30000毫秒。响应正文最多256 KiB，按UTF-8解码。

三种调用均返回包含`status`、`headers`、`body`的字典。先检查状态码。服务器返回503仍可能有正文，连接超时等调用失败则需处理异常。见[HTTP响应检查](examples/http-status/main.py)。

## 命令与设置

从这里开始的接口都需要Luoka服务。实际权限取决于服务以ADB还是Root启动。服务调用失败时，脚本通常会收到`RuntimeError`。请求与结果序列化后分别限制为262144和131072个字符。

```python
from luoka import shell

def kernel_version():
    result = shell.run("uname -sr", timeout_ms=3000)
    if result["exit_code"] != 0 or result["truncated"]:
        raise RuntimeError(result["stderr"] or "输出不完整")
    return result["stdout"].strip()
```

- `shell.run(cmd, timeout_ms=10000)`通过Android的`sh -c`执行命令，超时范围1–30000毫秒。返回`exit_code`、`stdout`、`stderr`和`truncated`。两路输出各保留最多64 KiB。非零退出码由脚本处理。避免把外部文本直接拼进命令。
- `settings.get(namespace, key)`返回去掉末尾换行的字符串。不存在的设置可能返回字符串`"null"`。
- `settings.put(namespace, key, value)`将值转换为字符串再写入，返回命令输出，成功时通常为空字符串。写入前保存原值，写入后再次读取确认。

`namespace`可以是`system`、`secure`或`global`。键不能为空或以连字符开头。见[动画时长](examples/animation-scale/main.py)。

## 输入

这些调用会操作手机当前的前台界面。先确认目标窗口。坐标为屏幕像素，原点在左上角。前四个调用返回系统命令的输出字符串，执行失败会抛出异常。

| 调用 | 参数和效果 |
| --- | --- |
| `input.tap(x, y)` | 点击给定坐标。 |
| `input.swipe(x1, y1, x2, y2, duration_ms=300)` | 从起点滑到终点。时长为0–30000毫秒的整数。 |
| `input.text(value)` | 输入文本，不支持字面量`%s`。 |
| `input.key(keycode)` | 发送整数键码或由字母、数字、下划线组成的键名。 |
| `input.dump_ui()` | 返回当前界面层次的XML字符串。界面过大或XML无效时会失败。 |

## 移动网络

只读查询示例见[数据卡状态](examples/sim-status/main.py)。订阅ID和卡槽序号是两个不同的值。

- `radio.default_data_sub_id()`返回默认数据订阅ID。使用前检查它是否在活动列表中。
- `radio.active_sub_ids()`返回活动订阅ID列表。没有可用订阅时可能为空。
- `radio.override_carrier_config(sub_id, overrides, persistent=False)`向系统提交配置字典。默认请求临时覆盖。系统可能拒绝请求，旧接口也可能忽略持久化参数。
- `radio.reset_carrier_config(sub_id)`请求清除该订阅的覆盖项。它会影响整个订阅，不能只撤销本脚本写入的某个键。两种写操作成功时返回`None`。

配置值可用布尔值、字符串、数字、整数数组或字符串数组。需要指定数值或数组类型时，传入形如`{"__type__": "long", "value": 1000}`的对象。支持`int`、`long`、`double`、`int_array`和`string_array`。

## Binder与Java

`binder.service(name)`按系统服务名获取Binder对象。`java.class_(name)`按完整类名加载Java类。两者返回`RemoteHandle`。这些对象只在当前服务进程中有效。

```python
from luoka import java

def android_version():
    version = java.class_("android.os.Build$VERSION")
    try:
        sdk = version.field("SDK_INT")
    except Exception:
        version.release()
        raise
    version.release()
    return sdk
```

| 调用 | 行为 |
| --- | --- |
| `handle.field(name)` | 读取公开字段。类句柄访问静态字段。 |
| `handle.call(method, *args)` | 调用匹配的公开方法。也可以写成`handle.method(*args)`。同名方法无法唯一匹配时会报错。 |
| `handle.release()` | 释放句柄，返回`None`。之后不要再使用它。 |

数字、布尔值、字符串和空值直接返回。其他Java对象会变成新句柄。句柄可作为方法参数传入。服务最多保留256个句柄，超过时淘汰最久未使用的对象。不要将句柄写入持久存储。

底层的`luoka.rpc(method, payload)`发送JSON对象，返回响应中的`result`。失败时抛出`RuntimeError`。参数里不能包含非有限浮点数。`luoka.wrap(value)`将含`handle`的字典转为`RemoteHandle`，其余值原样返回。通常直接使用上面的封装即可。

## 预览与设备

| 功能 | VS Code中能验证什么 |
| --- | --- |
| 界面 | PocketPy运行实际脚本，Webview绘制控件。语言按钮会重启会话。Android字体、触摸和系统弹窗仍需在设备上检查。 |
| 存储和通知 | 存储保存在预览进程内，切换脚本会清空。通知只在预览内显示。 |
| 文件和剪贴板 | 模拟成功返回和复制回调。不会打开系统分享界面或写入电脑剪贴板。文件存在性和实际导出需在手机上验证。 |
| 命令、设置、输入和订阅 | 使用模拟值。未匹配的命令也可能返回退出码0。检查 **Simulation → Show RPC calls** 中的请求和返回值。 |
| 网络 | 先匹配模拟规则。未匹配时默认返回模拟的200响应。开启`luokaStudio.allowRealHttp`后，未匹配的请求可能访问真实网络。 |
| Binder与Java | 返回模拟句柄和占位字符串，不解析手机上的方法和字段。 |
| 事件 | **Triggers**只调用选定函数。后台模拟最多3秒，其他单次触发最多15秒。是否自动触发需在设备上验证。 |

[返回开发指南](README.md) · [脚本接口源码](../../src/scripting/sdk.inc) · [Android运行时](../../naruru/src/main/java/io/github/libreluoka/naruru/scripts/ScriptRuntimeManager.kt)
