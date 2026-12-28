#include "pocketpy_engine.hpp"

#include <atomic>
#include <charconv>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <iostream>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>

namespace {

std::string json_escape(std::string_view input) {
    std::string out;
    out.reserve(input.size() + 8);
    out.push_back('"');
    for (unsigned char c : input) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    static constexpr char hex[] = "0123456789abcdef";
                    out += "\\u00";
                    out.push_back(hex[(c >> 4) & 0x0f]);
                    out.push_back(hex[c & 0x0f]);
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    out.push_back('"');
    return out;
}

// Minimal parser for host-to-runner NDJSON control messages:
//   {"kind":"cancel"}
//   {"kind":"rpc_reply","id":1,"response":"{\"ok\":true,\"result\":null}"}
struct ControlMessage {
    std::string kind;
    int64_t id = 0;
    std::string response;
};

struct LineParser {
    std::string_view s;

    void space() {
        while (!s.empty() && (s.front() == ' ' || s.front() == '\t' || s.front() == '\r' || s.front() == '\n')) {
            s.remove_prefix(1);
        }
    }

    bool take(char c) {
        space();
        if (s.empty() || s.front() != c) return false;
        s.remove_prefix(1);
        return true;
    }

    bool hex4(unsigned& cp) {
        if (s.size() < 4) return false;
        auto res = std::from_chars(s.data(), s.data() + 4, cp, 16);
        if (res.ptr != s.data() + 4) return false;
        s.remove_prefix(4);
        return true;
    }

    std::optional<std::string> parse_string() {
        if (!take('"')) return std::nullopt;
        std::string out;
        while (!s.empty()) {
            char c = s.front();
            s.remove_prefix(1);
            if (c == '"') return out;
            if (c != '\\') {
                out.push_back(c);
                continue;
            }
            if (s.empty()) return std::nullopt;
            char esc = s.front();
            s.remove_prefix(1);
            switch (esc) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    unsigned cp = 0;
                    if (!hex4(cp)) return std::nullopt;
                    if (cp >= 0xd800 && cp <= 0xdbff && s.starts_with("\\u")) {
                        auto saved = s;
                        s.remove_prefix(2);
                        unsigned low = 0;
                        if (hex4(low) && low >= 0xdc00 && low <= 0xdfff) {
                            cp = 0x10000 + ((cp - 0xd800) << 10) + (low - 0xdc00);
                        } else {
                            s = saved;
                        }
                    }
                    if (cp < 0x80) {
                        out.push_back(static_cast<char>(cp));
                    } else if (cp < 0x800) {
                        out.push_back(static_cast<char>(0xc0 | (cp >> 6)));
                        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
                    } else if (cp < 0x10000) {
                        out.push_back(static_cast<char>(0xe0 | (cp >> 12)));
                        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
                        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
                    } else {
                        out.push_back(static_cast<char>(0xf0 | (cp >> 18)));
                        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
                        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
                        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
                    }
                    break;
                }
                default:
                    return std::nullopt;
            }
        }
        return std::nullopt;
    }

    std::optional<int64_t> parse_int() {
        space();
        int64_t v = 0;
        auto res = std::from_chars(s.data(), s.data() + s.size(), v);
        if (res.ec != std::errc{}) return std::nullopt;
        s.remove_prefix(static_cast<size_t>(res.ptr - s.data()));
        return v;
    }

    std::optional<ControlMessage> parse_message() {
        if (!take('{')) return std::nullopt;
        ControlMessage msg;
        if (take('}')) return msg;
        do {
            auto key = parse_string();
            if (!key || !take(':')) return std::nullopt;
            if (*key == "kind") {
                auto v = parse_string();
                if (!v) return std::nullopt;
                msg.kind = std::move(*v);
            } else if (*key == "id") {
                auto v = parse_int();
                if (!v) return std::nullopt;
                msg.id = *v;
            } else if (*key == "response") {
                auto v = parse_string();
                if (!v) return std::nullopt;
                msg.response = std::move(*v);
            } else {
                return std::nullopt;
            }
        } while (take(','));
        if (!take('}')) return std::nullopt;
        return msg;
    }
};

// With --drafts, a blank line terminates the initial [relative path, source] records.
// Read them before the normal RPC reader takes ownership of stdin.
bool read_drafts(std::unordered_map<std::string, std::string>& drafts) {
    std::string line;
    size_t bytes = 0;
    while (std::getline(std::cin, line)) {
        if (line.empty()) return true;
        LineParser parser{line};
        if (!parser.take('[')) return false;
        auto name = parser.parse_string();
        if (!name || !name->ends_with(".py") || !parser.take(',')) return false;
        auto source = parser.parse_string();
        if (!source || !parser.take(']') || !parser.s.empty()) return false;
        bytes += source->size();
        if (bytes > 4 * 1024 * 1024 || drafts.size() >= 128) return false;
        if (!drafts.emplace(std::move(*name), std::move(*source)).second) return false;
    }
    return false;
}

struct Channel {
    std::mutex out_mutex;
    std::mutex state_mutex;
    std::condition_variable cv;
    std::unordered_map<int64_t, std::string> replies;
    std::atomic<bool> cancelled{false};
    bool eof = false;
    int64_t next_id = 1;

    void write_line(const std::string& line) {
        std::lock_guard<std::mutex> lock(out_mutex);
        std::cout << line << '\n';
        std::cout.flush();
    }

    std::string rpc_call(const std::string& method, const std::string& payload_json) {
        if (cancelled.load(std::memory_order_acquire)) {
            return R"({"ok":false,"error":"Script cancelled"})";
        }
        int64_t id = 0;
        {
            std::lock_guard<std::mutex> lock(state_mutex);
            if (eof || cancelled.load(std::memory_order_acquire)) {
                return R"({"ok":false,"error":"Script cancelled"})";
            }
            id = next_id++;
        }
        std::string msg = "{\"kind\":\"rpc\",\"id\":" + std::to_string(id)
            + ",\"method\":" + json_escape(method)
            + ",\"payload\":" + json_escape(payload_json) + "}";
        write_line(msg);

        std::unique_lock<std::mutex> lock(state_mutex);
        cv.wait(lock, [&] {
            return replies.find(id) != replies.end()
                || eof
                || cancelled.load(std::memory_order_acquire);
        });
        auto it = replies.find(id);
        if (it != replies.end()) {
            std::string response = std::move(it->second);
            replies.erase(it);
            return response;
        }
        return R"({"ok":false,"error":"Script cancelled"})";
    }

    void read_stdin_loop() {
        std::string line;
        while (std::getline(std::cin, line)) {
            if (line.empty()) continue;
            LineParser parser{line};
            auto parsed = parser.parse_message();
            if (!parsed) continue;
            if (parsed->kind == "cancel") {
                cancelled.store(true, std::memory_order_release);
                cv.notify_all();
            } else if (parsed->kind == "rpc_reply") {
                {
                    std::lock_guard<std::mutex> lock(state_mutex);
                    replies[parsed->id] = std::move(parsed->response);
                }
                cv.notify_all();
            }
        }
        {
            std::lock_guard<std::mutex> lock(state_mutex);
            eof = true;
            cancelled.store(true, std::memory_order_release);
        }
        cv.notify_all();
    }
};

} // namespace

int main(int argc, char** argv) {
    if (argc < 4) {
        std::cerr << "Usage: luoka_studio_runner <script_dir> <entry_rel_path> <hook_name> [context_json] [--drafts]\n";
        return 2;
    }
    const std::string script_dir = argv[1];
    const std::string entry = argv[2];
    const std::string hook = argv[3];
    const std::string context = argc >= 5 ? argv[4] : "{}";

    std::unordered_map<std::string, std::string> drafts;
    if (argc >= 6 && (std::string_view(argv[5]) != "--drafts" || !read_drafts(drafts))) {
        std::cerr << "Invalid preview sources\n";
        return 2;
    }

    Channel channel;
    std::thread reader([&] { channel.read_stdin_loop(); });
    reader.detach();

    libreluoka::scripting::HostCallbacks callbacks{
        [&](const std::string& method, const std::string& payload) {
            return channel.rpc_call(method, payload);
        },
        [&]() {
            return channel.cancelled.load(std::memory_order_acquire);
        },
        drafts.empty() ? nullptr : &drafts,
    };

    auto result = libreluoka::scripting::run_hook(script_dir, entry, hook, context, callbacks);
    std::string done = std::string("{\"kind\":\"done\",\"ok\":")
        + (result.ok ? "true" : "false")
        + ",\"error\":" + json_escape(result.error)
        + ",\"stdout\":" + json_escape(result.stdout_text) + "}";
    channel.write_line(done);
    // Avoid racing detached stdin getline thread against ~Channel(); stdout is flushed.
    std::_Exit(0);
}
