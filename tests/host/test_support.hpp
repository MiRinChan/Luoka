#pragma once

#include <cstdlib>
#include <iostream>
#include <string_view>

namespace test {

inline int failures = 0;

inline void expect(bool condition, std::string_view expression, std::string_view file, int line) {
    if (condition) {
        return;
    }
    ++failures;
    std::cerr << file << ':' << line << ": expectation failed: " << expression << '\n';
}

inline int finish() {
    if (failures == 0) {
        std::cout << "all host tests passed\n";
        return EXIT_SUCCESS;
    }
    std::cerr << failures << " host test expectation(s) failed\n";
    return EXIT_FAILURE;
}

} // namespace test

#define EXPECT_TRUE(expr) ::test::expect(static_cast<bool>(expr), #expr, __FILE__, __LINE__)
#define EXPECT_FALSE(expr) ::test::expect(!static_cast<bool>(expr), "!(" #expr ")", __FILE__, __LINE__)
#define EXPECT_EQ(lhs, rhs) ::test::expect(((lhs) == (rhs)), #lhs " == " #rhs, __FILE__, __LINE__)
