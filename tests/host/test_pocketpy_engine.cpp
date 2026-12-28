#include "pocketpy_engine.hpp"
#include <pocketpy.h>
#include <ctime>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <future>
#include <iostream>
#include <vector>
#include <unistd.h>

using namespace libreluoka::scripting;
namespace fs = std::filesystem;

int main() {
    auto root = fs::temp_directory_path() / ("luoka-" + std::to_string(getpid()));
    auto dir = root / "pkg";
    fs::create_directories(dir);
    std::ofstream(root / "outside.py") << "secret = 1";
    fs::create_symlink(root / "outside.py", dir / "escape.py");
    std::ofstream(dir / "helper.py") << "value = 42";
    std::ofstream(dir / "main.py") << R"(
import helper
from luoka import log, shell, radio, java
def on_start():
    print(helper.value)
    log.notify('hello')
    radio.override_carrier_config(1, {'flag':True})
    shell.run('true')
    java.class_('java.lang.String').valueOf(42)
def on_user_open(session):
    assert session.running()
def check_json():
    from luoka import storage
    assert storage.get('text') == 'a\n你好🚀\\u000a'
    storage.set('text', '\x01')
def stop():
    exit(0)
def background():
    log.info('waiting')
    print('resumed')
def fail():
    raise RuntimeError('oops')
def escape():
    import escape
def loop():
    while True:
        log.info('test')
)";
    std::vector<std::string> calls;
    HostCallbacks host{
        [&](auto method, auto) {
            calls.push_back(method);
            return R"({"ok":true,"result":{"handle":1}})";
        }, [&] { return calls.size() >= 6; }};
    auto run = [&](auto hook) { return run_hook(dir, "main.py", hook, "{}", host); };
    for (int i = 0; i < 5; ++i) {
        calls.clear();
        auto result = run("on_start");
        if (!result.ok || result.stdout_text != "42\n" ||
            calls != std::vector<std::string>{"log.notify", "radio.override_carrier_config",
                "shell.run", "java.class", "java.invoke"}) {
            std::cerr << result.error << result.stdout_text;
            return 1;
        }
        auto opened = run("on_user_open");
        if (!opened.ok) std::cerr << opened.error;
        if (!run("on_unlock").ok || !opened.ok || run("escape").ok ||
            run("fail").error.find("oops") == std::string::npos ||
            run("loop").error.find("InterruptedError") == std::string::npos ||
            run_hook(dir, "../outside.py", "", "{}", host).ok) return 2;
    }
    if (run("stop").error.find("requested exit") == std::string::npos) return 3;
    bool escaped = false;
    HostCallbacks json_host{[&](auto method, auto payload) {
        if (method == "storage.set") escaped = payload.find("\\u0001") != std::string::npos;
        return R"({"ok":true,"result":"a\u000a\u4f60\u597d\ud83d\ude80\\u000a"})";
    }, {}};
    auto json = run_hook(dir, "main.py", "check_json", "{}", json_host);
    if (!json.ok || !escaped) {
        std::cerr << json.error;
        return 6;
    }
    std::promise<void> ready;
    std::promise<void> resume;
    auto worker = std::async(std::launch::async, [&] {
        HostCallbacks blocking{[&](auto, auto) {
            ready.set_value();
            resume.get_future().wait_for(std::chrono::seconds(3));
            return R"({"ok":true,"result":null})";
        }, {}};
        return run_hook(dir, "main.py", "background", "{}", blocking);
    });
    if (ready.get_future().wait_for(std::chrono::seconds(3)) != std::future_status::ready) return 4;
    calls.clear();
    auto foreground = run("on_start");
    bool blocked = worker.wait_for(std::chrono::seconds(0)) == std::future_status::ready;
    resume.set_value();
    auto resumed = worker.get();
    if (blocked || !foreground.ok || !resumed.ok || resumed.stdout_text != "resumed\n") return 5;
    std::ofstream(dir / "ui.py") << R"(
from luoka import ui
def on_user_close():
    print('closed')
def on_user_open(view):
    def build():
        return [ui.Row([ui.Switch('s', 'Switch', on_change=lambda v: print(v)),
                        ui.Button('b', 'Button', on_click=lambda: print('clicked'))])]
    while view.running():
        view.render(build())
        ev = view.wait_event(0.1)
        print(ev.type, bool(ev))
)";
    std::vector<std::string> events{
        R"({"type":"change","id":"s","value":true})", R"({"type":"click","id":"b"})",
        R"({"type":"timeout"})", R"({"type":"close"})"};
    size_t index = 0;
    int renders = 0;
    HostCallbacks ui{[&](auto method, auto payload) -> std::string {
        if (method == "ui.render" && payload.find("on_") == std::string::npos) ++renders;
        auto value = method == "ui.wait_event" ? events.at(index++) : "null";
        return R"({"ok":true,"result":)" + value + "}";
    }, {}};
    auto result = run_hook(dir, "ui.py", "on_user_open", "{}", ui);
    if (!result.ok || renders != 4 || result.stdout_text !=
        "True\nchange True\nclicked\nclick True\ntimeout False\nclose False\nclosed\n") {
        std::cerr << result.error << result.stdout_text;
        return 7;
    }
    std::ofstream(dir / "ui.py", std::ios::app) << R"(
def on_user_open(view):
    def done(value):
        print(value)
        view.close()
    def build():
        return [ui.Input('name', 'Name', on_submit=done)]
    view.loop(build)
)";
    events.push_back(R"({"type":"submit","id":"name","value":"Alice"})");
    result = run_hook(dir, "ui.py", "on_user_open", "{}", ui);
    if (!result.ok || result.stdout_text != "Alice\nclosed\n") {
        std::cerr << result.error << result.stdout_text;
        return 9;
    }
    std::ofstream(dir / "ui.py", std::ios::app) << "\ndef on_user_open(view):\n    raise RuntimeError('failed')\n";
    result = run_hook(dir, "ui.py", "on_user_open", "{}", ui);
    if (result.ok || result.error.find("failed") == std::string::npos || result.stdout_text != "closed\n") return 8;
    for (auto exception : {"SystemExit", "KeyboardInterrupt"}) {
        std::ofstream(dir / "ui.py", std::ios::app)
            << "\ndef on_user_open(view):\n    raise " << exception << "('stop')\n";
        result = run_hook(dir, "ui.py", "on_user_open", "{}", ui);
        if (result.ok || result.error.find(exception) == std::string::npos ||
            result.stdout_text != "closed\n") {
            std::cerr << result.error << result.stdout_text;
            return 10;
        }
    }
    std::ofstream(dir / "bad.py") << "x = 1" << '\0' << "x = 2";
    std::ofstream(dir / "load.py") << "import bad";
    std::ofstream(dir / "large.py") << '#' << std::string(2097152, 'a');
    for (auto entry : {"bad.py", "load.py", "large.py"})
        if (run_hook(dir, entry, "", "{}", host).ok) return 11;

    std::ofstream(dir / "rpc.py") << "from luoka import rpc\nrpc('test', {})";
    for (auto reply : {R"({"ok":true,"result":1+2})", R"({"ok":true,"result":"\uzzzz"})",
                       R"({"ok":true} null)", R"({"ok":true,"result":NaN})",
                       R"({"ok":true,"result":01})", R"({"ok":"false"})"}) {
        HostCallbacks invalid{[&](auto, auto) { return reply; }, {}};
        result = run_hook(dir, "rpc.py", "", "{}", invalid);
        auto expected = std::strstr(reply, "false") ? "Invalid RPC response" : "ValueError";
        if (result.ok || result.error.find(expected) == std::string::npos) {
            std::cerr << reply << result.error;
            return 12;
        }
    }
    std::ofstream(dir / "values.py") << R"(
from luoka import rpc
assert rpc('test', {}) == [None, False, -42, 125.0, 'é/你好🚀', '\x00']
)";
    HostCallbacks values{[](auto, auto) {
        return R"({"ok":true,"result":[null,false,-42,1.25e2,"\u00e9\/你好\ud83d\ude80","\u0000"]})";
    }, {}};
    result = run_hook(dir, "values.py", "", "{}", values);
    if (!result.ok) {
        std::cerr << result.error;
        return 16;
    }
    std::ofstream(dir / "numbers.py") << R"(
from luoka import rpc
for v in [float('nan'), float('inf'), float('-inf')]:
    try:
        rpc('test', {'nested':[v]})
    except ValueError as e:
        print(e)
)";
    calls.clear();
    result = run_hook(dir, "numbers.py", "", "{}", host);
    if (!result.ok || !calls.empty() || result.stdout_text !=
        "Non-finite JSON number\nNon-finite JSON number\nNon-finite JSON number\n") {
        std::cerr << result.error << result.stdout_text;
        return 13;
    }
    std::ofstream(dir / "cap.py") << "print('a' * 65535 + '🚀')";
    result = run_hook(dir, "cap.py", "", "{}", host);
    if (!result.ok || result.stdout_text != std::string(65535, 'a')) return 14;

    std::ofstream(dir / "callbacks.py") << R"(
from luoka import ui
class Handler:
    def __call__(self):
        print('instance')
def keywords(**kw):
    print('keywords')
def on_user_open(view):
    view.render([ui.Row([ui.Button('a', 'A', on_click=Handler()),
                         ui.Button('b', 'B', on_click=keywords)])])
    try:
        view.render([])
    except RuntimeError:
        print('failed')
    view.wait_event()
    view.wait_event()
)";
    int step = 0;
    std::vector<std::string> replies{
        R"({"ok":true})", R"({"ok":false})",
        R"({"ok":true,"result":{"type":"click","id":"a"}})",
        R"({"ok":true,"result":{"type":"click","id":"b"}})"};
    HostCallbacks callbacks{[&](auto, auto) { return replies.at(step++); }, {}};
    result = run_hook(dir, "callbacks.py", "on_user_open", "{}", callbacks);
    if (!result.ok || result.stdout_text != "failed\ninstance\nkeywords\n") {
        std::cerr << result.error << result.stdout_text;
        return 15;
    }
    std::unordered_map<std::string, std::string> drafts{
        {"main.py", "import helper\nprint(helper.value)"},
        {"helper.py", "value = 75"},
        {"empty.py", "print('not on disk')"},
        {"escape.py", "print('outside')"},
        {"../outside.py", "print('outside')"},
    };
    HostCallbacks preview{{}, {}, &drafts};
    result = run_hook(dir, "main.py", "", "{}", preview);
    if (!result.ok || result.stdout_text != "75\n") return 19;
    for (const char* entry : {"empty.py", "escape.py", "../outside.py"}) {
        if (run_hook(dir, entry, "", "{}", preview).ok) return 20;
    }
    drafts["helper.py"] = std::string("value = 9\0", 10);
    if (run_hook(dir, "main.py", "", "{}", preview).ok) return 21;
    drafts["helper.py"] = std::string(2 * 1024 * 1024 + 1, ' ');
    if (run_hook(dir, "helper.py", "", "{}", preview).ok) return 22;
    drafts.erase("helper.py");
    result = run_hook(dir, "main.py", "", "{}", preview);
    if (!result.ok || result.stdout_text != "42\n") return 23;
    fs::remove_all(root);

    // run_hook leaves an initialized, reset VM after all workers have joined.
#if defined(__linux__)
    py_watchdog_begin(50);
    std::async(std::launch::async, [] {
        const auto start = std::clock();
        while (std::clock() - start < CLOCKS_PER_SEC / 10) {}
    }).get();
    if (!py_exec("pass", "isolation.py", EXEC_MODE, nullptr)) return 16;
    py_watchdog_end();
#endif
    py_watchdog_begin(10);
    if (py_exec("while True: pass", "timeout.py", EXEC_MODE, nullptr)) return 17;
    py_watchdog_end();
    auto error = py_formatexc();
    const bool timed_out = std::strstr(error, "watchdog timeout") != nullptr;
    py_free(error);
    py_clearexc(nullptr);
    if (!timed_out) return 18;
}
