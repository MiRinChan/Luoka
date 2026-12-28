from luoka import files, shell, ui

def on_user_open(view: ui.Session):
    result = shell.run("uname -sr", timeout_ms=3000)
    if result["exit_code"] != 0 or result["truncated"]:
        view.loop(lambda: [ui.StatusBanner(result["stderr"] or "输出不完整", is_error=True)])
        return
    report = result["stdout"].strip()
    entries = [{"name": "kernel.txt", "mime": "text/plain", "text": report + "\n"}]
    status = "文件只包含上方显示的内容。"
    while view.running():
        view.render([
            ui.Card([
                ui.CardHeader("系统内核", icon="terminal"),
                ui.CodeBlock(report),
                ui.CopyButton("copy", "复制版本", report),
            ]),
            ui.Text(status, style="caption"),
            ui.Button("save", "保存到目录", icon="folder_open", primary=True),
            ui.Button("share", "分享压缩包", icon="share"),
        ])
        event = view.wait_event()
        if event.id == "save":
            result = files.export_dir(entries)
            status = "已取消" if result["cancelled"] else "已保存 kernel.txt"
        elif event.id == "share":
            files.share_zip("kernel.zip", entries, title="分享内核报告")
            status = "已请求分享 kernel.zip"
