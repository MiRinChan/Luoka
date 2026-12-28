#pragma once

// Protocol definitions and Binder transaction classification for LibreLuoka.

#include <cstdint>
#include <string>
#include <string_view>

namespace libreluoka::protocol {

// Primary Binder interface descriptor and reported server versions.
inline constexpr std::string_view service_descriptor = "moe.shizuku.server.IShizukuService";
inline constexpr std::int32_t server_version = 13;
inline constexpr std::int32_t server_patch_version = 6;
inline constexpr std::int32_t legacy_server_version = 12;

// Public IShizukuService client transaction codes (wire = AIDL ordinal + 1).
inline constexpr std::int32_t remote_transact_code = 1;
inline constexpr std::int32_t get_version_transaction_code = 3;
inline constexpr std::int32_t get_uid_transaction_code = 4;
inline constexpr std::int32_t check_permission_code = 5;
inline constexpr std::int32_t new_process_code = 8;
inline constexpr std::int32_t get_selinux_context_transaction_code = 9;
inline constexpr std::int32_t get_system_property_code = 10;
inline constexpr std::int32_t set_system_property_code = 11;
inline constexpr std::int32_t add_user_service_code = 12;
inline constexpr std::int32_t remove_user_service_code = 13;
inline constexpr std::int32_t legacy_attach_code = 14;
inline constexpr std::int32_t request_permission_code = 15;
inline constexpr std::int32_t check_self_permission_code = 16;
inline constexpr std::int32_t should_show_request_permission_rationale_code = 17;
inline constexpr std::int32_t client_attach_code = 18;

// Manager and internal User Service control transaction codes.
inline constexpr std::int32_t manager_exit_code = 101;
inline constexpr std::int32_t attach_user_service_code = 102;
inline constexpr std::int32_t dispatch_package_changed_code = 103;
inline constexpr std::int32_t is_hidden_code = 104;
inline constexpr std::int32_t dispatch_permission_result_code = 105;
inline constexpr std::int32_t get_flags_for_uid_code = 106;
inline constexpr std::int32_t update_flags_for_uid_code = 107;

// LibreLuoka-private manager extensions (codes 109..111).
// - 109: Bounded server diagnostic log and runtime memory snapshot.
// - 110: Multi-user exact-identity grant snapshots.
// - 111: Single exact-identity grant update.
inline constexpr std::int32_t get_diagnostics_code = 109;
inline constexpr std::int32_t get_grant_snapshots_code = 110;
inline constexpr std::int32_t update_grant_snapshot_code = 111;

// Standard AIDL reserved destroy transaction dispatched to User Service binders.
inline constexpr std::int32_t user_service_destroy_transaction = 16777115;

// attachApplication request Bundle keys.
inline constexpr std::string_view attach_package_name_key = "shizuku:attach-package-name";
inline constexpr std::string_view attach_api_version_key = "shizuku:attach-api-version";

// bindApplication reply Bundle keys (IShizukuApplication transaction 2).
inline constexpr std::string_view attach_reply_uid_key = "shizuku:attach-reply-uid";
inline constexpr std::string_view attach_reply_version_key = "shizuku:attach-reply-version";
inline constexpr std::string_view attach_reply_patch_version_key = "shizuku:attach-reply-patch-version";
inline constexpr std::string_view attach_reply_secontext_key = "shizuku:attach-reply-secontext";
inline constexpr std::string_view attach_reply_permission_granted_key = "shizuku:attach-reply-permission-granted";
inline constexpr std::string_view attach_reply_should_show_rationale_key = "shizuku:attach-reply-should-show-request-permission-rationale";

// IRemoteProcess binder descriptor and transaction codes returned by newProcess (code 8).
inline constexpr std::string_view remote_process_descriptor = "moe.shizuku.server.IRemoteProcess";
inline constexpr std::int32_t rp_get_output_stream_code = 1;
inline constexpr std::int32_t rp_get_input_stream_code = 2;
inline constexpr std::int32_t rp_get_error_stream_code = 3;
inline constexpr std::int32_t rp_wait_for_code = 4;
inline constexpr std::int32_t rp_exit_value_code = 5;
inline constexpr std::int32_t rp_destroy_code = 6;
inline constexpr std::int32_t rp_alive_code = 7;
inline constexpr std::int32_t rp_wait_for_timeout_code = 8;

// Client ContentProvider authority convention: "<packageName>.shizuku".
// Used during Binder delivery and dead-provider force-stop recovery.
inline constexpr std::string_view client_provider_authority_suffix = ".shizuku";

inline std::string authority_for_package(std::string_view package_name) {
    return std::string(package_name) + std::string(client_provider_authority_suffix);
}

// Extracts the owning package name from a "<packageName>.shizuku" authority,
// or returns an empty string if the authority does not match the expected suffix.
inline std::string package_from_authority(std::string_view authority) {
    const std::string_view suffix = client_provider_authority_suffix;
    if (authority.size() <= suffix.size()) {
        return {};
    }
    if (authority.substr(authority.size() - suffix.size()) != suffix) {
        return {};
    }
    return std::string(authority.substr(0, authority.size() - suffix.size()));
}

// IShizukuApplication callback descriptor and transaction codes.
inline constexpr std::string_view application_callback_descriptor = "moe.shizuku.server.IShizukuApplication";
inline constexpr std::int32_t bind_application_transaction_code = 2;
inline constexpr std::int32_t dispatch_request_permission_result_transaction_code = 3;

// dispatchRequestPermissionResult / dispatchPermissionConfirmationResult payload Bundle keys.
inline constexpr std::string_view request_permission_reply_allowed_key = "shizuku:request-permission-reply-allowed";
inline constexpr std::string_view request_permission_reply_is_onetime_key = "shizuku:request-permission-reply-is-onetime";
inline constexpr std::string_view request_token_key = "libreluoka:request-token";

enum class TransactionKind {
    RemoteTransact,
    LegacyAttach,
    ClientAttach,
    ManagerOnly,
    GeneratedAidl,
};

constexpr bool is_manager_transaction(std::int32_t code) {
    return (code >= manager_exit_code && code <= update_flags_for_uid_code)
        || (code >= get_diagnostics_code && code <= update_grant_snapshot_code);
}

constexpr TransactionKind classify_transaction(std::int32_t code) {
    if (code == remote_transact_code) {
        return TransactionKind::RemoteTransact;
    }
    if (code == legacy_attach_code) {
        return TransactionKind::LegacyAttach;
    }
    if (code == client_attach_code) {
        return TransactionKind::ClientAttach;
    }
    if (is_manager_transaction(code)) {
        return TransactionKind::ManagerOnly;
    }
    return TransactionKind::GeneratedAidl;
}

} // namespace libreluoka::protocol
