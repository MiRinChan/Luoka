#include "test_support.hpp"

#include <libreluoka/permission_gate.hpp>

namespace {

using namespace libreluoka;

void test_server_mode_encodings() {
    EXPECT_EQ(server_mode_to_int(ServerMode::Shell), server_mode_shell_int);
    EXPECT_EQ(server_mode_to_int(ServerMode::Root), server_mode_root_int);
    EXPECT_EQ(server_mode_to_int(ServerMode::Module), server_mode_module_int);
}

void test_grant_flags_round_trip() {
    EXPECT_EQ(grant_flags_to_int(GrantFlags::Allowed), grant_flag_allowed_int);
    EXPECT_EQ(grant_flags_to_int(GrantFlags::Denied), grant_flag_denied_int);
    EXPECT_EQ(grant_flags_to_int(GrantFlags::Hidden), grant_flag_hidden_int);
    EXPECT_EQ(grant_flags_to_int(GrantFlags::OneTime), grant_flag_one_time_int);

    EXPECT_EQ(grant_flags_from_int(grant_flag_allowed_int), GrantFlags::Allowed);
    EXPECT_EQ(grant_flags_from_int(grant_flag_denied_int), GrantFlags::Denied);
    EXPECT_EQ(grant_flags_from_int(grant_flag_hidden_int), GrantFlags::Hidden);
    EXPECT_EQ(grant_flags_from_int(grant_flag_one_time_int), GrantFlags::OneTime);
    EXPECT_EQ(grant_flags_from_int(99), GrantFlags::Denied);
}

void test_grant_decision_encodings() {
    EXPECT_TRUE(is_allowed(GrantDecision::Allowed));
    EXPECT_TRUE(is_allowed(GrantDecision::AllowedOneTime));
    EXPECT_FALSE(is_allowed(GrantDecision::Denied));
    EXPECT_FALSE(is_allowed(GrantDecision::Hidden));
    EXPECT_FALSE(is_allowed(GrantDecision::UnknownDenied));

    EXPECT_EQ(grant_decision_to_int(GrantDecision::Allowed), grant_decision_allowed_int);
    EXPECT_EQ(grant_decision_to_int(GrantDecision::Denied), grant_decision_denied_int);
    EXPECT_EQ(grant_decision_to_int(GrantDecision::Hidden), grant_decision_hidden_int);
    EXPECT_EQ(grant_decision_to_int(GrantDecision::AllowedOneTime),
              grant_decision_allowed_one_time_int);
    EXPECT_EQ(grant_decision_to_int(GrantDecision::UnknownDenied),
              grant_decision_unknown_denied_int);
}

void test_manager_wire_flag_mappings() {
    EXPECT_EQ(grant_flags_from_manager_wire(manager_wire_flag_allowed_bit), GrantFlags::Allowed);
    EXPECT_EQ(grant_flags_from_manager_wire(manager_wire_flag_denied_bit), GrantFlags::Denied);
    EXPECT_EQ(grant_flags_from_manager_wire(manager_wire_flag_hidden_bit), GrantFlags::Hidden);
    EXPECT_EQ(grant_flags_from_manager_wire(0), GrantFlags::Denied);
    EXPECT_EQ(grant_flags_from_manager_wire(
                  manager_wire_flag_allowed_bit | manager_wire_flag_denied_bit),
              GrantFlags::Denied);
    EXPECT_EQ(grant_flags_from_manager_wire(
                  manager_wire_flag_allowed_bit | manager_wire_flag_denied_bit |
                  manager_wire_flag_hidden_bit),
              GrantFlags::Hidden);

    EXPECT_EQ(grant_flags_to_manager_wire(GrantFlags::Allowed), manager_wire_flag_allowed_bit);
    EXPECT_EQ(grant_flags_to_manager_wire(GrantFlags::Denied), manager_wire_flag_denied_bit);
    EXPECT_EQ(grant_flags_to_manager_wire(GrantFlags::Hidden), manager_wire_flag_hidden_bit);
    EXPECT_EQ(grant_flags_to_manager_wire(GrantFlags::OneTime), manager_wire_flag_allowed_bit);

    EXPECT_EQ(grant_decision_to_manager_wire(GrantDecision::Allowed),
              manager_wire_flag_allowed_bit);
    EXPECT_EQ(grant_decision_to_manager_wire(GrantDecision::AllowedOneTime),
              manager_wire_flag_allowed_bit);
    EXPECT_EQ(grant_decision_to_manager_wire(GrantDecision::Denied),
              manager_wire_flag_denied_bit);
    EXPECT_EQ(grant_decision_to_manager_wire(GrantDecision::Hidden),
              manager_wire_flag_hidden_bit);
    EXPECT_EQ(grant_decision_to_manager_wire(GrantDecision::UnknownDenied),
              manager_wire_flag_unknown);
}

}  // namespace

int main() {
    test_server_mode_encodings();
    test_grant_flags_round_trip();
    test_grant_decision_encodings();
    test_manager_wire_flag_mappings();
    return test::finish();
}
