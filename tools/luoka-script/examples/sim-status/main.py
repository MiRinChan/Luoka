from luoka import log, radio, ui

def on_start():
    if radio.default_data_sub_id() not in radio.active_sub_ids():
        log.warn("默认数据订阅当前不可用")

def on_user_open(view: ui.Session):
    while view.running():
        current = radio.default_data_sub_id()
        active = radio.active_sub_ids()
        rows = [ui.Section("当前可用的订阅")]
        for sub in active:
            rows.append(ui.ListItem("sim" + str(sub), "订阅 " + str(sub),
                                    trailing="默认数据卡" if sub == current else ""))
        if current not in active:
            rows.append(ui.StatusBanner("默认数据订阅当前不可用", is_error=True))
        rows.append(ui.Button("refresh", "重新读取", icon="refresh"))
        view.render(rows)
        view.wait_event()
