from luoka import http, ui

URL = "https://example.com/"

def on_user_open(view: ui.Session):
    result = [ui.Text("点击检查后才会向示例站点发送请求。")]
    while view.running():
        view.render([
            ui.Text(URL, mono=True),
            ui.Button("get", "检查响应", primary=True),
        ] + result)
        event = view.wait_event()
        if event.id == "get":
            try:
                response = http.get(URL, timeout_ms=5000)
                code = response["status"]
                result = [
                    ui.StatusBanner("HTTP " + str(code), is_error=code >= 400),
                    ui.Section("正文前 240 个字符"),
                    ui.Output(response["body"][:240] or "（空）"),
                ]
            except RuntimeError as error:
                result = [ui.StatusBanner(str(error), is_error=True)]
