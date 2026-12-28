from luoka import storage, ui

def on_user_open(view: ui.Session):
    while view.running():
        cups = storage.get("cups", 0)
        view.render([
            ui.Card([
                ui.Text(str(cups) + " 杯", style="title_large"),
                ui.Text("新的一天开始时，点下方的清零按钮。", style="muted"),
                ui.Row([
                    ui.Button("undo", "撤销一杯", enabled=cups > 0),
                    ui.Button("add", "记一杯", primary=True),
                ]),
            ]),
            ui.Button("clear", "清零", enabled=cups > 0),
        ])
        event = view.wait_event()
        if event.type != "click":
            continue
        if event.id == "add":
            storage.set("cups", cups + 1)
        elif event.id == "undo":
            storage.set("cups", max(0, cups - 1))
        elif event.id == "clear":
            storage.delete("cups")
