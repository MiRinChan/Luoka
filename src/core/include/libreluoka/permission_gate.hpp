#pragma once

// Shared wire-flag and permission-decision encodings between C++ UI (naruru)
// and the Java server (io.github.libreluoka.server.GrantStore).

namespace libreluoka {

enum class ServerMode {
    Shell,
    Root,
    Module,
};

enum class GrantFlags {
    Allowed,
    Denied,
    Hidden,
    OneTime,
};

enum class GrantDecision {
    Allowed,
    Denied,
    Hidden,
    AllowedOneTime,
    UnknownDenied,
};

constexpr bool is_allowed(GrantDecision decision) {
    return decision == GrantDecision::Allowed || decision == GrantDecision::AllowedOneTime;
}

// Internal storage / IPC integer encodings.
inline constexpr int server_mode_shell_int = 0;
inline constexpr int server_mode_root_int = 1;
inline constexpr int server_mode_module_int = 2;

inline constexpr int grant_flag_allowed_int = 0;
inline constexpr int grant_flag_denied_int = 1;
inline constexpr int grant_flag_hidden_int = 2;
inline constexpr int grant_flag_one_time_int = 3;

// Manager Binder wire bitmask values used by getFlagsForUid (106), updateFlagsForUid (107),
// getGrantSnapshots (110), and updateGrantSnapshot (111). Unknown/zero fails closed to denied.
inline constexpr int manager_wire_flag_allowed_bit = 2;
inline constexpr int manager_wire_flag_denied_bit = 4;
inline constexpr int manager_wire_flag_hidden_bit = 8;
inline constexpr int manager_wire_flag_unknown = 0;

inline constexpr int grant_decision_allowed_int = 0;
inline constexpr int grant_decision_denied_int = 1;
inline constexpr int grant_decision_hidden_int = 2;
inline constexpr int grant_decision_allowed_one_time_int = 3;
inline constexpr int grant_decision_unknown_denied_int = 4;

constexpr int server_mode_to_int(ServerMode m) {
    switch (m) {
        case ServerMode::Shell: return server_mode_shell_int;
        case ServerMode::Root: return server_mode_root_int;
        case ServerMode::Module: return server_mode_module_int;
    }
    return server_mode_shell_int;
}

constexpr GrantFlags grant_flags_from_int(int v) {
    switch (v) {
        case grant_flag_allowed_int: return GrantFlags::Allowed;
        case grant_flag_denied_int: return GrantFlags::Denied;
        case grant_flag_hidden_int: return GrantFlags::Hidden;
        case grant_flag_one_time_int: return GrantFlags::OneTime;
        default: return GrantFlags::Denied;
    }
}

constexpr int grant_flags_to_int(GrantFlags f) {
    switch (f) {
        case GrantFlags::Allowed: return grant_flag_allowed_int;
        case GrantFlags::Denied: return grant_flag_denied_int;
        case GrantFlags::Hidden: return grant_flag_hidden_int;
        case GrantFlags::OneTime: return grant_flag_one_time_int;
    }
    return grant_flag_denied_int;
}

constexpr int grant_decision_to_int(GrantDecision d) {
    switch (d) {
        case GrantDecision::Allowed: return grant_decision_allowed_int;
        case GrantDecision::Denied: return grant_decision_denied_int;
        case GrantDecision::Hidden: return grant_decision_hidden_int;
        case GrantDecision::AllowedOneTime: return grant_decision_allowed_one_time_int;
        case GrantDecision::UnknownDenied: return grant_decision_unknown_denied_int;
    }
    return grant_decision_unknown_denied_int;
}

constexpr GrantFlags grant_flags_from_manager_wire(int wire) {
    if ((wire & manager_wire_flag_hidden_bit) != 0) return GrantFlags::Hidden;
    if ((wire & manager_wire_flag_denied_bit) != 0) return GrantFlags::Denied;
    if ((wire & manager_wire_flag_allowed_bit) != 0) return GrantFlags::Allowed;
    return GrantFlags::Denied;  // unknown / zero -> fail closed
}

constexpr int grant_flags_to_manager_wire(GrantFlags f) {
    switch (f) {
        case GrantFlags::Allowed: return manager_wire_flag_allowed_bit;
        case GrantFlags::Denied:  return manager_wire_flag_denied_bit;
        case GrantFlags::Hidden:  return manager_wire_flag_hidden_bit;
        case GrantFlags::OneTime: return manager_wire_flag_allowed_bit;
    }
    return manager_wire_flag_unknown;
}

constexpr int grant_decision_to_manager_wire(GrantDecision d) {
    switch (d) {
        case GrantDecision::Allowed:        return manager_wire_flag_allowed_bit;
        case GrantDecision::AllowedOneTime: return manager_wire_flag_allowed_bit;
        case GrantDecision::Denied:         return manager_wire_flag_denied_bit;
        case GrantDecision::Hidden:         return manager_wire_flag_hidden_bit;
        case GrantDecision::UnknownDenied:  return manager_wire_flag_unknown;
    }
    return manager_wire_flag_unknown;
}

}  // namespace libreluoka
