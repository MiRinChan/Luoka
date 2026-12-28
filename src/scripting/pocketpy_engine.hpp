#pragma once

#include <functional>
#include <string>
#include <unordered_map>

namespace libreluoka::scripting {
struct HostCallbacks {
    std::function<std::string(const std::string&, const std::string&)> rpc_call;
    std::function<bool()> is_cancelled;
    const std::unordered_map<std::string, std::string>* source_overrides = nullptr;
};

struct RunResult {
    bool ok = false;
    std::string error;
    std::string stdout_text;
};

RunResult run_hook(const std::string& script_dir, const std::string& entry_rel_path,
                   const std::string& hook_name, const std::string& context_json,
                   const HostCallbacks& callbacks);
}
