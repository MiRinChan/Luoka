#include "test_support.hpp"

#include <libreluoka/protocol.hpp>

namespace {

void test_protocol_constants_match_wire_format() {
    using namespace libreluoka;

    EXPECT_EQ(protocol::service_descriptor, "moe.shizuku.server.IShizukuService");
    EXPECT_EQ(protocol::server_version, 13);
    EXPECT_EQ(protocol::server_patch_version, 6);
    EXPECT_EQ(protocol::legacy_server_version, 12);
    EXPECT_EQ(protocol::remote_transact_code, 1);
    EXPECT_EQ(protocol::get_version_transaction_code, 3);
    EXPECT_EQ(protocol::get_uid_transaction_code, 4);
    EXPECT_EQ(protocol::check_permission_code, 5);
    EXPECT_EQ(protocol::get_selinux_context_transaction_code, 9);
    EXPECT_EQ(protocol::get_system_property_code, 10);
    EXPECT_EQ(protocol::set_system_property_code, 11);
    EXPECT_EQ(protocol::add_user_service_code, 12);
    EXPECT_EQ(protocol::remove_user_service_code, 13);
    EXPECT_EQ(protocol::new_process_code, 8);
    EXPECT_EQ(protocol::legacy_attach_code, 14);
    EXPECT_EQ(protocol::request_permission_code, 15);
    EXPECT_EQ(protocol::check_self_permission_code, 16);
    EXPECT_EQ(protocol::should_show_request_permission_rationale_code, 17);
    EXPECT_EQ(protocol::client_attach_code, 18);
    EXPECT_EQ(protocol::manager_exit_code, 101);
    EXPECT_EQ(protocol::attach_user_service_code, 102);
    EXPECT_EQ(protocol::dispatch_package_changed_code, 103);
    EXPECT_EQ(protocol::is_hidden_code, 104);
    EXPECT_EQ(protocol::dispatch_permission_result_code, 105);
    EXPECT_EQ(protocol::get_flags_for_uid_code, 106);
    EXPECT_EQ(protocol::update_flags_for_uid_code, 107);
    EXPECT_EQ(protocol::get_diagnostics_code, 109);
    EXPECT_EQ(protocol::get_grant_snapshots_code, 110);
    EXPECT_EQ(protocol::update_grant_snapshot_code, 111);
    EXPECT_EQ(protocol::user_service_destroy_transaction, 16777115);
    EXPECT_EQ(protocol::dispatch_request_permission_result_transaction_code, 3);
    EXPECT_EQ(protocol::request_permission_reply_allowed_key,
              "shizuku:request-permission-reply-allowed");
    EXPECT_EQ(protocol::request_permission_reply_is_onetime_key,
              "shizuku:request-permission-reply-is-onetime");
    EXPECT_EQ(protocol::request_token_key, "libreluoka:request-token");
    EXPECT_EQ(protocol::attach_package_name_key, "shizuku:attach-package-name");
    EXPECT_EQ(protocol::attach_api_version_key, "shizuku:attach-api-version");
}

void test_transaction_classification_separates_client_and_manager_paths() {
    using libreluoka::protocol::TransactionKind;
    using libreluoka::protocol::classify_transaction;

    EXPECT_EQ(classify_transaction(1), TransactionKind::RemoteTransact);
    EXPECT_EQ(classify_transaction(3), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(4), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(9), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(5), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(10), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(11), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(14), TransactionKind::LegacyAttach);
    EXPECT_EQ(classify_transaction(15), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(16), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(17), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(18), TransactionKind::ClientAttach);
    EXPECT_EQ(classify_transaction(101), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(105), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(106), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(107), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(108), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(109), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(110), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(111), TransactionKind::ManagerOnly);
    EXPECT_EQ(classify_transaction(42), TransactionKind::GeneratedAidl);
}

// authority <-> package mapping used by the multi-user delivery + dead-
// provider retry path. authority_for_package and package_from_authority must be
// exact inverses for a valid "<pkg>.shizuku" authority.
void test_authority_package_round_trip() {
    using libreluoka::protocol::authority_for_package;
    using libreluoka::protocol::package_from_authority;

    EXPECT_EQ(authority_for_package("com.example.app"), "com.example.app.shizuku");
    EXPECT_EQ(package_from_authority("com.example.app.shizuku"), "com.example.app");
    EXPECT_EQ(package_from_authority(authority_for_package("io.github.libreluoka")),
              "io.github.libreluoka");
}

void test_package_from_authority_rejects_bad_input() {
    using libreluoka::protocol::package_from_authority;

    // Missing the .shizuku suffix -> empty (cannot derive a package to retry).
    EXPECT_EQ(package_from_authority("com.example.app.other"), "");
    // Exactly the suffix with no package part -> empty.
    EXPECT_EQ(package_from_authority(".shizuku"), "");
    EXPECT_EQ(package_from_authority("shizuku"), "");
    EXPECT_EQ(package_from_authority(""), "");
}

void test_manager_range_boundaries_exclude_just_outside_codes() {
    using libreluoka::protocol::TransactionKind;
    using libreluoka::protocol::classify_transaction;
    using libreluoka::protocol::get_diagnostics_code;
    using libreluoka::protocol::get_grant_snapshots_code;
    using libreluoka::protocol::update_grant_snapshot_code;
    using libreluoka::protocol::is_manager_transaction;
    using libreluoka::protocol::manager_exit_code;
    using libreluoka::protocol::update_flags_for_uid_code;
    using libreluoka::protocol::user_service_destroy_transaction;

    EXPECT_TRUE(is_manager_transaction(manager_exit_code));
    EXPECT_TRUE(is_manager_transaction(update_flags_for_uid_code));
    EXPECT_FALSE(is_manager_transaction(update_flags_for_uid_code + 1));
    EXPECT_TRUE(is_manager_transaction(get_diagnostics_code));
    EXPECT_TRUE(is_manager_transaction(get_grant_snapshots_code));
    EXPECT_FALSE(is_manager_transaction(manager_exit_code - 1));
    EXPECT_FALSE(is_manager_transaction(update_grant_snapshot_code + 1));

    EXPECT_EQ(classify_transaction(manager_exit_code - 1), TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(update_grant_snapshot_code + 1),
              TransactionKind::GeneratedAidl);
    EXPECT_EQ(classify_transaction(user_service_destroy_transaction), TransactionKind::GeneratedAidl);
}

// newProcess wire code must be 8 and IRemoteProcess descriptor/transaction
// codes must match the public aar (javap-verified).
void test_new_process_and_remote_process_constants() {
    using libreluoka::protocol::new_process_code;
    using libreluoka::protocol::remote_process_descriptor;
    using libreluoka::protocol::rp_get_input_stream_code;
    using libreluoka::protocol::rp_get_output_stream_code;
    using libreluoka::protocol::rp_get_error_stream_code;
    using libreluoka::protocol::rp_wait_for_code;
    using libreluoka::protocol::rp_exit_value_code;
    using libreluoka::protocol::rp_destroy_code;
    using libreluoka::protocol::rp_alive_code;
    using libreluoka::protocol::rp_wait_for_timeout_code;
    using libreluoka::protocol::TransactionKind;
    using libreluoka::protocol::classify_transaction;

    EXPECT_EQ(new_process_code, 8);
    EXPECT_EQ(remote_process_descriptor, "moe.shizuku.server.IRemoteProcess");
    EXPECT_EQ(rp_get_output_stream_code, 1);
    EXPECT_EQ(rp_get_input_stream_code, 2);
    EXPECT_EQ(rp_get_error_stream_code, 3);
    EXPECT_EQ(rp_wait_for_code, 4);
    EXPECT_EQ(rp_exit_value_code, 5);
    EXPECT_EQ(rp_destroy_code, 6);
    EXPECT_EQ(rp_alive_code, 7);
    EXPECT_EQ(rp_wait_for_timeout_code, 8);
    // Code 8 is in the client/AIDL range, not the manager range.
    EXPECT_EQ(classify_transaction(8), TransactionKind::GeneratedAidl);
}

} // namespace

int main() {
    test_protocol_constants_match_wire_format();
    test_transaction_classification_separates_client_and_manager_paths();
    test_authority_package_round_trip();
    test_package_from_authority_rejects_bad_input();
    test_new_process_and_remote_process_constants();
    test_manager_range_boundaries_exclude_just_outside_codes();
    return test::finish();
}
