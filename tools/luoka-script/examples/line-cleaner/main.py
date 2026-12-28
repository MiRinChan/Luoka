from luoka import host, ui

def on_user_open(view: ui.Session):
    english = host.locale().startswith("en")
    source = ""
    unique = True
    while view.running():
        lines: list[str] = []
        for raw in source.split("\n"):
            line = raw.strip()
            if line and (not unique or line not in lines):
                lines.append(line)
        result = "\n".join(lines)
        nodes = [
            ui.Input("source", "Lines" if english else "输入文本", value=source),
            ui.Switch("unique", "Remove duplicates" if english else "删除重复行", unique),
        ]
        if result:
            nodes.append(ui.CodeBlock(result))
            nodes.append(ui.CopyButton("copy", "Copy" if english else "复制结果", result))
        view.render(nodes, title="Clean lines" if english else "整理文本")
        event = view.wait_event()
        if event.type == "change":
            if event.id == "source":
                source = event.value
            elif event.id == "unique":
                unique = event.value
