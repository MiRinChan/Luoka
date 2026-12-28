#include "test_support.hpp"

#include <libreluoka/protocol.hpp>

namespace {

void test_attach_reply_key_constants_match_wire_format() {
    using namespace libreluoka::protocol;

    EXPECT_EQ(attach_reply_uid_key, "shizuku:attach-reply-uid");
    EXPECT_EQ(attach_reply_version_key, "shizuku:attach-reply-version");
    EXPECT_EQ(attach_reply_patch_version_key, "shizuku:attach-reply-patch-version");
    EXPECT_EQ(attach_reply_secontext_key, "shizuku:attach-reply-secontext");
    EXPECT_EQ(attach_reply_permission_granted_key, "shizuku:attach-reply-permission-granted");
    EXPECT_EQ(attach_reply_should_show_rationale_key,
              "shizuku:attach-reply-should-show-request-permission-rationale");
}

void test_application_callback_descriptor_and_code() {
    using namespace libreluoka::protocol;

    EXPECT_EQ(application_callback_descriptor, "moe.shizuku.server.IShizukuApplication");
    EXPECT_EQ(bind_application_transaction_code, 2);
}

void test_client_attach_code_classification() {
    using libreluoka::protocol::TransactionKind;
    using libreluoka::protocol::classify_transaction;
    using libreluoka::protocol::client_attach_code;

    EXPECT_EQ(client_attach_code, 18);
    EXPECT_EQ(classify_transaction(client_attach_code), TransactionKind::ClientAttach);
}

void test_attach_reply_version_values_match_server() {
    using namespace libreluoka::protocol;

    EXPECT_EQ(server_version, 13);
    EXPECT_EQ(server_patch_version, 6);
}

} // namespace

int main() {
    test_attach_reply_key_constants_match_wire_format();
    test_application_callback_descriptor_and_code();
    test_client_attach_code_classification();
    test_attach_reply_version_values_match_server();
    return test::finish();
}
