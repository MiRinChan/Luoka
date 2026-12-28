from luoka import settings, ui

def on_user_open(view: ui.Session):
    def build():
        scale = settings.get("global", "animator_duration_scale")
        label = "系统默认值" if scale in (None, "null") else str(scale) + "×"
        return [ui.Text("动画时长缩放：" + label)]

    view.loop(build)
