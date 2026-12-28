#include "test_support.hpp"

#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>

namespace {

class TemporaryRepository {
public:
    TemporaryRepository() {
        char template_path[] = "/tmp/libreluoka-hidden-api-XXXXXX";
        if (const char* path = mkdtemp(template_path); path != nullptr) {
            root_ = path;
        }
        if (root_.empty()) {
            return;
        }
        std::filesystem::create_directories(root_ / "scripts");
    }

    ~TemporaryRepository() {
        std::error_code error;
        std::filesystem::remove_all(root_, error);
    }

    const std::filesystem::path& root() const {
        return root_;
    }

    bool is_valid() const {
        return !root_.empty();
    }

private:
    std::filesystem::path root_;
};

std::filesystem::path repo_root() {
    auto path = std::filesystem::current_path();
    for (int i = 0; i < 6; ++i) {
        if (std::filesystem::exists(path / "scripts/check-hidden-api.sh")) {
            return path;
        }
        path = path.parent_path();
    }
    return std::filesystem::current_path();
}

std::string shell_quote(const std::filesystem::path& path) {
    std::string quoted = "'";
    for (const char character : path.string()) {
        if (character == '\'') {
            quoted += "'\\\"'\\\"'";
        } else {
            quoted += character;
        }
    }
    return quoted + "'";
}

std::string read_file(const std::filesystem::path& path) {
    std::ifstream input(path);
    std::ostringstream contents;
    contents << input.rdbuf();
    return contents.str();
}

bool contains(const std::string& haystack, const std::string& needle) {
    return haystack.find(needle) != std::string::npos;
}

struct GateResult {
    bool passed;
    std::string output;
};

GateResult run_gate(const std::filesystem::path& source_path, const std::string& source,
        bool include_privileged_inventory = true) {
    TemporaryRepository repository;
    if (!repository.is_valid()) {
        EXPECT_TRUE(false);
        return {false, "mkdtemp failed"};
    }
    const auto& root = repository.root();
    std::filesystem::create_directories(root / source_path.parent_path());
    std::ofstream(root / source_path) << source;
    const auto source_is_privileged = source_path.string().starts_with("src/server/java/");
    if (include_privileged_inventory && !source_is_privileged) {
        const auto inventory_path = root / "src/server/java/Inventory.java";
        std::filesystem::create_directories(inventory_path.parent_path());
        std::ofstream(inventory_path)
                << "class Inventory {\n"
                << "  String activity = \"android.app.IActivityManager$Stub\";\n"
                << "  String packages = \"android.content.pm.IPackageManager$Stub\";\n"
                << "  String users = \"android.os.IUserManager$Stub\";\n"
                << "  String services = \"android.os.ServiceManager\";\n"
                << "  String carrier = \"com.android.internal.telephony.ICarrierConfigLoader$Stub\";\n"
                << "  String subs = \"com.android.internal.telephony.ISub\";\n"
                << "}\n";
    }
    std::filesystem::copy_file(repo_root() / "scripts/check-hidden-api.sh",
            root / "scripts/check-hidden-api.sh");

    const auto setup = "git -C " + shell_quote(root) + " init -q && git -C " +
            shell_quote(root) + " add .";
    if (const int setup_status = std::system(setup.c_str()); setup_status != 0) {
        EXPECT_EQ(setup_status, 0);
        return {false, "fixture Git setup failed"};
    }

    const auto output_path = root / "gate-output.txt";
    const auto command = "cd " + shell_quote(root) + " && bash scripts/check-hidden-api.sh > " +
            shell_quote(output_path) + " 2>&1";
    const int status = std::system(command.c_str());
    return {status == 0, read_file(output_path)};
}

void expect_passes(const GateResult& result) {
    EXPECT_TRUE(result.passed);
    EXPECT_TRUE(contains(result.output, "Hidden API check passed."));
}

void expect_fails(const GateResult& result) {
    EXPECT_FALSE(result.passed);
    EXPECT_TRUE(contains(result.output, "Hidden API check failed."));
}

} // namespace

int main() {
    expect_passes(run_gate("naruru/src/main/java/Safe.java", "class Safe {}\n"));
    expect_passes(run_gate("naruru/src/main/java/OrdinarySetter.java",
            "class OrdinarySetter { void setValue(Object value) {} void use(Object value) { setValue(value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/HiddenInterface.java",
            "class HiddenInterface { String name = \"android.app.IActivityManager\"; }\n"));
    expect_fails(run_gate("naruru/src/main/java/Accessible.java",
            "class Accessible { void use(java.lang.reflect.Field field) { field.setAccessible(true); } }\n"));
    expect_fails(run_gate("testclient/src/main/java/Accessible.java",
            "class Accessible { void use(java.lang.reflect.Field field) { field.setAccessible(true); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/FieldWrite.java",
            "class FieldWrite { void use(java.lang.reflect.Field field, Object target, Object value) "
            "throws Exception { field.set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/ChainedFieldWrite.java",
            "class ChainedFieldWrite { void use(Class<?> type, Object target, int value) "
            "throws Exception { type.getDeclaredField(\"value\").setInt(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/PublicChainedFieldWrite.java",
            "class PublicChainedFieldWrite { void use(Class<?> type, Object target, Object value) "
            "throws Exception { type.getField(\"value\").set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/MultipleFieldWrite.java",
            "import java.lang.reflect.Field; class MultipleFieldWrite { void use(Object target, "
            "Object value) throws Exception { Field first, second; second.set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/InitializedMultipleFieldWrite.java",
            "import java.lang.reflect.Field; class InitializedMultipleFieldWrite { void use(Class<?> type, "
            "Object target, Object value) throws Exception { Field first = type.getDeclaredField(\"first\"), "
            "second = type.getDeclaredField(\"second\"); second.set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/FieldArrayWrite.java",
            "class FieldArrayWrite { void use(java.lang.reflect.Field[] fields, Object target, Object value) "
            "throws Exception { fields[0].set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/cpp/ModifierHack.cpp",
            "void use() { getDeclaredField(\"modifiers\"); }\n"));
    expect_fails(run_gate("naruru/src/main/cpp/AccessFlagsHack.cpp",
            "void use() { getDeclaredField(\"accessFlags\"); }\n"));
    expect_fails(run_gate("naruru/src/main/java/UnsafeUse.java",
            "class UnsafeUse { sun.misc.Unsafe unsafe; }\n"));
    expect_fails(run_gate("naruru/src/main/java/InternalUnsafeUse.java",
            "class InternalUnsafeUse { jdk.internal.misc.Unsafe unsafe; }\n"));
    expect_fails(run_gate("naruru/src/main/java/ImportedUnsafeUse.java",
            "import sun.misc.Unsafe; class ImportedUnsafeUse { Object unsafe() { return Unsafe.getUnsafe(); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/ImportedUnsafeDeclaration.java",
            "import sun.misc.Unsafe; class ImportedUnsafeDeclaration { Unsafe unsafe; }\n"));
    expect_fails(run_gate("naruru/src/main/java/ImportedInternalUnsafeUse.java",
            "import jdk.internal.misc.Unsafe; class ImportedInternalUnsafeUse "
            "{ Object unsafe() { return Unsafe.getUnsafe(); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/PostNameFieldArrayWrite.java",
            "class PostNameFieldArrayWrite { void use(java.lang.reflect.Field values[], Object target, "
            "Object value) throws Exception { values[0].set(target, value); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/TrySetAccessible.java",
            "class TrySetAccessible { void use(java.lang.reflect.Field field) { field.trySetAccessible(); } }\n"));
    expect_fails(run_gate("naruru/src/main/java/HiddenInterfaceReflection.java",
            "class HiddenInterfaceReflection { Class<?> type() throws Exception { "
            "return Class.forName(\"android.os.IClipboard$Stub\"); } }\n"));
    expect_passes(run_gate("naruru/src/main/java/PublicInterfaceReflection.java",
            "class PublicInterfaceReflection { Class<?> binder() throws Exception { "
            "return Class.forName(\"android.os.IBinder\"); } Class<?> interfaceType() throws Exception { "
            "return Class.forName(\"android.os.IInterface\"); } }\n"));
    expect_passes(run_gate("src/server/java/Allowed.java",
            "class Allowed {\n"
            "  String activity = \"android.app.IActivityManager$Stub\";\n"
            "  String packages = \"android.content.pm.IPackageManager$Stub\";\n"
            "  String users = \"android.os.IUserManager$Stub\";\n"
            "  String services = \"android.os.ServiceManager\";\n"
            "  String carrier = \"com.android.internal.telephony.ICarrierConfigLoader$Stub\";\n"
            "  String subs = \"com.android.internal.telephony.ISub\";\n"
            "}\n"));
    expect_fails(run_gate("src/server/java/Unlisted.java",
            "class Unlisted { String name = \"android.os.IClipboard\"; }\n"));
    expect_fails(run_gate("src/server/java/StaleInventory.java",
            "class StaleInventory { String name = \"android.os.ServiceManager\"; }\n"));
    expect_fails(run_gate("naruru/src/main/java/NoPrivilegedSources.java",
            "class NoPrivilegedSources {}\n", false));
    return test::finish();
}
