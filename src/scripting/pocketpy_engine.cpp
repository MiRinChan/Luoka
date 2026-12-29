#include "pocketpy_engine.hpp"

#include <algorithm>
#include <bitset>
#include <charconv>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <string_view>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <optional>
#include <pocketpy.h>

namespace libreluoka::scripting {
namespace {
namespace fs = std::filesystem;
constexpr char sdk[] =
#include "sdk.inc"
;

struct Runtime {
    Runtime() { py_initialize(); }
    ~Runtime() { py_finalize(); }
};
struct Execution {
    fs::path root;
    const HostCallbacks& host;
    RunResult result;
    py_Type interrupted;
    std::unique_lock<std::mutex>& lock;
    int slot;
    bool stdout_full = false;
};
std::mutex vm_mutex;
std::bitset<16> occupied;
thread_local Execution* active;

std::optional<std::string> read_source_from(const fs::path& root,
                                           const HostCallbacks& host,
                                           const fs::path& relative) {
    if (relative.is_absolute() || relative.extension() != ".py") return {};
    std::error_code ec;
    auto path = fs::canonical(root / relative, ec);
    if (ec || !fs::is_regular_file(path, ec)) return {};
    auto local = path.lexically_relative(root);
    if (local.empty() || *local.begin() == "..") return {};
    constexpr size_t limit = 2 * 1024 * 1024;
    // Editor buffers may replace the contents of existing, in-package Python files only.
    if (const auto* sources = host.source_overrides) {
        auto it = sources->find(local.generic_string());
        if (it != sources->end()) {
            if (it->second.size() > limit || it->second.find('\0') != std::string::npos) return {};
            return it->second;
        }
    }
    std::ifstream stream(path);
    if (!stream) return {};
    std::string source;
    char buffer[8192];
    while (stream) {
        stream.read(buffer, std::min(sizeof(buffer), limit + 1 - source.size()));
        source.append(buffer, stream.gcount());
        if (source.size() > limit) return {};
    }
    if (stream.bad() || !stream.eof() || source.find('\0') != std::string::npos) return {};
    return source;
}

std::optional<std::string> read_source(const fs::path& relative) {
    return read_source_from(active->root, active->host, relative);
}

char* import_file(const char* path, int* size) {
    auto source = read_source(path);
    if (!source) return nullptr;
    auto data = static_cast<char*>(py_malloc(source->size() + 1));
    if (!data) return nullptr;
    if (size) *size = static_cast<int>(source->size());
    return static_cast<char*>(std::memcpy(data, source->c_str(), source->size() + 1));
}

// Only the host callback runs outside the lock. Restore the suspended VM
// before touching any PocketPy value, including the return register.
struct HostScope {
    HostScope() { active->lock.unlock(); }
    ~HostScope() {
        active->lock.lock();
        py_switchvm(active->slot);
        py_watchdog_begin(30000);
    }
};

bool cancelled() {
    try {
        HostScope scope;
        return active->host.is_cancelled && active->host.is_cancelled();
    } catch (...) {
        return true;
    }
}

// Root partial containers and children on the VM stack during allocation.
struct Temporary {
    py_Ref ref = py_pushtmp();
    Temporary() { py_newnil(ref); }
    ~Temporary() { py_pop(); }
};

struct JsonReader {
    std::string_view input;

    char peek() const { return input.empty() ? '\0' : input.front(); }
    bool take(char c) {
        if (peek() != c) return false;
        input.remove_prefix(1);
        return true;
    }
    void space() {
        while (take(' ') || take('\t') || take('\r') || take('\n')) {}
    }
    bool hex(unsigned& cp) {
        if (input.size() < 4) return false;
        auto end = input.data() + 4;
        if (std::from_chars(input.data(), end, cp, 16).ptr != end) return false;
        input.remove_prefix(4);
        return true;
    }
    bool raw_character(std::string& out) {
        unsigned char lead = peek();
        if (lead < 32 || (lead >= 0x80 && lead < 0xc2) || lead > 0xf4) return false;
        size_t length = lead < 0x80 ? 1 : lead < 0xe0 ? 2 : lead < 0xf0 ? 3 : 4;
        if (input.size() < length) return false;
        for (size_t i = 1; i < length; ++i) {
            unsigned char byte = input[i];
            if ((byte & 0xc0) != 0x80) return false;
            // Exclude overlong encodings, surrogates and values above U+10FFFF.
            if (i == 1 && ((lead == 0xe0 && byte < 0xa0) || (lead == 0xed && byte >= 0xa0)
                    || (lead == 0xf0 && byte < 0x90) || (lead == 0xf4 && byte >= 0x90))) return false;
        }
        out += input.substr(0, length);
        input.remove_prefix(length);
        return true;
    }
    bool string(py_Ref dest) {
        if (!take('"')) return false;
        std::string out;
        while (!take('"')) {
            if (!take('\\')) {
                if (!raw_character(out)) return false;
                continue;
            }
            if (!take('u')) {
                constexpr std::string_view escapes = "\"\\/bfnrt";
                auto i = escapes.find(peek());
                if (i == escapes.npos) return false;
                out += "\"\\/\b\f\n\r\t"[i];
                input.remove_prefix(1);
                continue;
            }
            unsigned cp;
            if (!hex(cp)) return false;
            if (cp < 128) {
                out += static_cast<char>(cp);
                continue;
            }
            if (cp >= 0xd800 && cp <= 0xdbff && input.starts_with("\\u")) {
                auto saved = input;
                input.remove_prefix(2);
                unsigned low;
                if (!hex(low)) return false;
                if (low >= 0xdc00 && low <= 0xdfff)
                    cp = 0x10000 + ((cp - 0xd800) << 10) + low - 0xdc00;
                else input = saved;
            }
            if (cp >= 0xd800 && cp <= 0xdfff) cp = 0xfffd;
            if (cp >= 0x10000) {
                out += static_cast<char>(0xf0 | (cp >> 18));
                out += static_cast<char>(0x80 | ((cp >> 12) & 63));
            } else if (cp >= 0x800) {
                out += static_cast<char>(0xe0 | (cp >> 12));
            }
            out += static_cast<char>((cp < 0x800 ? 0xc0 : 0x80) | ((cp >> 6) & 63));
            out += static_cast<char>(0x80 | (cp & 63));
        }
        std::memcpy(py_newstrn(dest, out.size()), out.data(), out.size());
        return true;
    }
    bool digits() {
        auto before = input.size();
        while (peek() >= '0' && peek() <= '9') input.remove_prefix(1);
        return before != input.size();
    }
    bool number(py_Ref dest) {
        auto start = input.data();
        take('-');
        if (!take('0') && !digits()) return false;
        bool real = take('.');
        if (real && !digits()) return false;
        if (take('e') || take('E')) {
            real = true;
            if (!take('-')) take('+');
            if (!digits()) return false;
        }
        if (real) {
            std::string token(start, static_cast<size_t>(input.data() - start));
            char* end = nullptr;
            double n = std::strtod(token.c_str(), &end);
            if (end != token.c_str() + token.size() || !std::isfinite(n)) return false;
            py_newfloat(dest, n);
        } else {
            int64_t n;
            if (std::from_chars(start, input.data(), n).ec != std::errc{}) return false;
            py_newint(dest, n);
        }
        return true;
    }
    bool value(py_Ref dest, int depth = 0) {
        space();
        if (peek() == '"') return string(dest);
        if (input.starts_with("null")) {
            input.remove_prefix(4);
            py_newnone(dest);
            return true;
        }
        if (input.starts_with("true") || input.starts_with("false")) {
            bool b = peek() == 't';
            input.remove_prefix(b ? 4 : 5);
            py_newbool(dest, b);
            return true;
        }
        bool object = take('{');
        if (!object && !take('[')) return number(dest);
        if (depth >= 48) return false;
        if (object) py_newdict(dest);
        else py_newlist(dest);
        char close = object ? '}' : ']';
        space();
        if (take(close)) return true;
        do {
            Temporary key, child;
            space();
            if (object) {
                if (!string(key.ref)) return false;
                space();
                if (!take(':')) return false;
            }
            if (!value(child.ref, depth + 1)) return false;
            if (object) {
                if (!py_dict_setitem(dest, key.ref, child.ref)) return false;
            } else py_list_append(dest, child.ref);
            space();
        } while (take(','));
        return take(close);
    }
};

// PocketPy dumps control characters using Python hex escapes.
std::string encode_json(std::string_view text) {
    std::string out;
    for (size_t i = 0; i < text.size(); ++i) {
        if (text[i] == '\\' && i + 1 < text.size()) {
            if (text[++i] == 'x') out += "\\u00";
            else out += text.substr(i - 1, 2);
        } else out += text[i];
    }
    return out;
}

bool call_host(int, py_Ref argv) {
    if (!py_checkstr(py_arg(0)) || !py_checkstr(py_arg(1))) return false;
    if (cancelled()) return py_exception(active->interrupted, "Script cancelled");
    try {
        int method_len = 0;
        const char* method_ptr = py_tostrn(py_arg(0), &method_len);
        int payload_len = 0;
        const char* payload_ptr = py_tostrn(py_arg(1), &payload_len);
        if (!method_ptr || !payload_ptr
                || std::memchr(method_ptr, '\0', static_cast<size_t>(method_len)) != nullptr
                || std::memchr(payload_ptr, '\0', static_cast<size_t>(payload_len)) != nullptr) {
            return py_exception(tp_ValueError, "RPC strings must not contain NUL bytes");
        }
        std::string method(method_ptr, static_cast<size_t>(method_len));
        auto payload = encode_json(std::string_view(payload_ptr, static_cast<size_t>(payload_len)));
        std::string response;
        {
            HostScope scope;
            response = active->host.rpc_call(method, payload);
        }
        std::memcpy(py_newstrn(py_retval(), response.size()), response.data(), response.size());
        return true;
    } catch (...) {
        return RuntimeError("Host RPC failed");
    }
}

bool execute(const std::string& source, const std::string& entry, const std::string& hook,
             const std::string& context) {
    py_callbacks()->importfile = import_file;
    py_callbacks()->print = [](const char* text) {
        auto& output = active->result.stdout_text;
        if (active->stdout_full) return;
        size_t count = std::strlen(text);
        if (count > 65536 - output.size()) {
            active->stdout_full = true;
            count = 65536 - output.size();
            while (count && (text[count] & 0xc0) == 0x80) --count;
        }
        output.append(text, count);
    };
    py_newnativefunc(py_getbuiltin(py_name("input")), [](int, py_Ref) {
        return RuntimeError("Interactive input unavailable");
    });
    py_newnativefunc(py_getbuiltin(py_name("exit")), [](int, py_Ref) {
        return RuntimeError("Script requested exit");
    });
    py_watchdog_begin(30000);
    auto host = py_newmodule("_luoka_host");
    active->interrupted = py_newtype("InterruptedError", tp_Exception, host, nullptr);
    py_bind(host, "call(method, payload_json)", call_host);
    py_bind(host, "decode_json(text)", [](int, py_Ref argv) {
        if (!py_checkstr(argv)) return false;
        int length;
        auto text = py_tostrn(argv, &length);
        JsonReader reader{{text, static_cast<size_t>(length)}};
        Temporary root;
        if (!reader.value(root.ref)) return ValueError("Invalid JSON");
        reader.space();
        if (!reader.input.empty()) return ValueError("Trailing JSON data");
        py_assign(py_retval(), root.ref);
        return true;
    });
    py_bind(host, "is_cancelled()", [](int, py_Ref) {
        py_newbool(py_retval(), cancelled());
        return true;
    });
    auto module = py_newmodule("luoka");
    if (!py_exec(sdk, "luoka.py", EXEC_MODE, module)) return false;
    py_newstr(py_r0(), context.c_str());
    py_setglobal(py_name("context_json"), py_r0());
    if (!py_exec(source.c_str(), entry.c_str(), EXEC_MODE, nullptr)) return false;
    if (hook.empty() || !py_getglobal(py_name(hook.c_str()))) return true;
    if (hook == "on_user_open") {
        // PocketPy rejects finally clauses. Clean up on both exit paths.
        return py_exec(R"(
import luoka
def _luoka_cleanup():
    cleanup = globals().get('on_user_close', None)
    if callable(cleanup):
        cleanup()
try:
    on_user_open(luoka.ui.Session())
except BaseException:
    _luoka_cleanup()
    raise
_luoka_cleanup()
)", "<hook>", EXEC_MODE, nullptr);
    }
    return py_call(py_getglobal(py_name(hook.c_str())), 0, nullptr);
}
}

RunResult run_hook(const std::string& dir, const std::string& entry, const std::string& hook,
                   const std::string& context, const HostCallbacks& callbacks) {
    if (active) return {false, "Recursive script execution", {}};
    std::error_code ec;
    fs::path canonical_dir = fs::canonical(dir, ec);
    if (ec) return {false, "Invalid script directory", {}};
    auto source = read_source_from(canonical_dir, callbacks, entry);
    std::unique_lock lock(vm_mutex);
    static Runtime runtime;
    if (occupied.all()) return {false, "No free script VM", {}};
    int slot = 0;
    while (occupied[slot]) ++slot;
    Execution run{std::move(canonical_dir), callbacks, {}, {}, lock, slot};
    occupied.set(slot);
    py_switchvm(slot);
    active = &run;
    struct Cleanup {
        Execution& run;
        ~Cleanup() {
            if (!run.lock.owns_lock()) run.lock.lock();
            py_switchvm(run.slot);
            py_watchdog_end();
            py_resetvm();
            occupied.reset(run.slot);
            active = nullptr;
        }
    } cleanup{run};
    if (!source) {
        run.result.error = "Invalid script entry";
    } else if (!(run.result.ok = execute(*source, entry, hook, context))) {
        auto error = py_formatexc();
        run.result.error = error ? error : "Script execution failed";
        py_free(error);
    }
    return run.result;
}
}
