#include <cctype>
#include <cerrno>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <string>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#include <vector>
#include <zlib.h>

#ifndef LIBRELUOKA_ABI
#if defined(__aarch64__)
#define LIBRELUOKA_ABI "arm64-v8a"
#elif defined(__x86_64__)
#define LIBRELUOKA_ABI "x86_64"
#else
#define LIBRELUOKA_ABI ""
#endif
#endif

namespace {

constexpr const char* kHybridServerClass = "io.github.libreluoka.server.LibreLuokaHybridServer";
constexpr const char* kHybridServerLegacyClass = "LibreLuokaHybridServer";
constexpr const char* kDefaultHybridDex = "/data/local/tmp/libreluoka_hybrid.dex";
constexpr const char* kDefaultHybridSo = "/data/local/tmp/liblibreluoka_server_jni.so";
constexpr const char* kDefaultProcessLauncher = "/data/local/tmp/libreluoka_process_launcher";
constexpr const char* kDefaultLogFile = "/data/local/tmp/libreluoka_server.log";
constexpr const char* kDefaultPidFile = "/data/local/tmp/libreluoka_server.pid";
constexpr const char* kDefaultLockDir = "/data/local/tmp/libreluoka_server.lock";
constexpr const char* kDefaultGrantsFile = "/data/local/tmp/libreluoka_grants_persist.txt";
constexpr const char* kDefaultProcRoot = "/proc";

constexpr size_t kMaxArtifactBytes = 64 * 1024 * 1024;
constexpr size_t kMaxZipEocdSearch = 65536 + 22;

struct Options {
    bool background = true;
    bool stop_only = false;
    bool handoff_shell = false;
    bool if_stopped = false;
    std::string apk_path;
    std::string app_files;
    std::string grants_file = kDefaultGrantsFile;
    std::string server_grants_arg;
    std::string server_authority_arg;
    std::string server_redeliver_arg;
    std::string version_code_arg;
    std::string hybrid_dex = kDefaultHybridDex;
    std::string hybrid_so = kDefaultHybridSo;
    std::string process_launcher = kDefaultProcessLauncher;
    std::string log_file = kDefaultLogFile;
    std::string pid_file = kDefaultPidFile;
    std::string lock_dir = kDefaultLockDir;
    std::string proc_root = kDefaultProcRoot;
    int start_timeout_ticks = 200;
};

struct ExistingServer {
    pid_t pid = -1;
    std::string start_time;
    uid_t uid = 0;
};

std::string g_lock_dir;
std::string g_pid_file;
bool g_owns_lock = false;

void sleep_ms(int ms) {
    struct timespec req{};
    req.tv_sec = ms / 1000;
    req.tv_nsec = static_cast<long>(ms % 1000) * 1000000L;
    while (nanosleep(&req, &req) == -1 && errno == EINTR) {}
}

bool is_all_digits(const std::string& s) {
    if (s.empty()) return false;
    for (unsigned char c : s) {
        if (!std::isdigit(c)) return false;
    }
    return true;
}

bool is_allowed_abi(const std::string& abi) {
    return abi == "arm64-v8a" || abi == "x86_64";
}

bool starts_with(const char* str, const char* prefix) {
    return std::strncmp(str, prefix, std::strlen(prefix)) == 0;
}

bool read_file_bytes(const std::string& path, std::string& out, size_t max_bytes, bool nofollow) {
    int flags = O_RDONLY | O_CLOEXEC | (nofollow ? O_NOFOLLOW : 0);
    int fd = open(path.c_str(), flags);
    if (fd < 0) return false;
    out.clear();
    char buf[8192];
    while (true) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        if (n == 0) break;
        if (out.size() + static_cast<size_t>(n) > max_bytes) {
            close(fd);
            return false;
        }
        out.append(buf, static_cast<size_t>(n));
    }
    close(fd);
    return true;
}

std::string trim_whitespace(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

bool write_all(int fd, const char* data, size_t len) {
    size_t written = 0;
    while (written < len) {
        ssize_t n = write(fd, data + written, len - written);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        written += static_cast<size_t>(n);
    }
    return true;
}

bool atomic_write_file(const std::string& target_path, const char* data, size_t len, mode_t mode) {
    std::string tmp_path = target_path + ".new." + std::to_string(getpid());
    unlink(tmp_path.c_str());
    int fd = open(tmp_path.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, mode);
    if (fd < 0) return false;
    bool ok = write_all(fd, data, len) && fchmod(fd, mode) == 0 && fsync(fd) == 0;
    if (close(fd) != 0) ok = false;
    if (!ok) {
        unlink(tmp_path.c_str());
        return false;
    }
    if (rename(tmp_path.c_str(), target_path.c_str()) != 0) {
        unlink(tmp_path.c_str());
        return false;
    }
    return true;
}

bool copy_file_atomic(const std::string& src_path, const std::string& target_path, mode_t mode) {
    std::string content;
    if (!read_file_bytes(src_path, content, kMaxArtifactBytes, true)) return false;
    return atomic_write_file(target_path, content.data(), content.size(), mode);
}

uint16_t read_le16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

uint32_t read_le32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8)
            | (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

bool read_exact_at(int fd, uint64_t offset, uint8_t* buf, size_t len) {
    size_t done = 0;
    while (done < len) {
        ssize_t n = pread(fd, buf + done, len - done, static_cast<off_t>(offset + done));
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        done += static_cast<size_t>(n);
    }
    return true;
}

bool extract_zip_entry(int zip_fd, uint64_t file_size, const std::string& entry_name,
        const std::string& target_path, mode_t mode) {
    size_t search_len = file_size < kMaxZipEocdSearch ? static_cast<size_t>(file_size) : kMaxZipEocdSearch;
    if (search_len < 22) return false;
    std::vector<uint8_t> tail(search_len);
    if (!read_exact_at(zip_fd, file_size - search_len, tail.data(), search_len)) return false;

    size_t eocd_pos = search_len;
    for (size_t i = search_len - 22;; --i) {
        if (tail[i] == 0x50 && tail[i + 1] == 0x4b && tail[i + 2] == 0x05 && tail[i + 3] == 0x06) {
            uint16_t comment_len = read_le16(&tail[i + 20]);
            if (i + 22 + comment_len == search_len) {
                eocd_pos = i;
                break;
            }
        }
        if (i == 0) break;
    }
    if (eocd_pos == search_len) return false;

    uint16_t entry_count = read_le16(&tail[eocd_pos + 10]);
    uint32_t cd_size = read_le32(&tail[eocd_pos + 12]);
    uint32_t cd_offset = read_le32(&tail[eocd_pos + 16]);
    if (cd_offset == 0xffffffffu || cd_size == 0xffffffffu || entry_count == 0xffffu) return false;
    if (static_cast<uint64_t>(cd_offset) + cd_size > file_size) return false;

    std::vector<uint8_t> cd(cd_size);
    if (!read_exact_at(zip_fd, cd_offset, cd.data(), cd_size)) return false;

    size_t pos = 0;
    for (uint16_t i = 0; i < entry_count; ++i) {
        if (pos + 46 > cd.size()) return false;
        if (read_le32(&cd[pos]) != 0x02014b50u) return false;
        uint16_t method = read_le16(&cd[pos + 10]);
        uint32_t expected_crc = read_le32(&cd[pos + 16]);
        uint32_t comp_size = read_le32(&cd[pos + 20]);
        uint32_t uncomp_size = read_le32(&cd[pos + 24]);
        uint16_t name_len = read_le16(&cd[pos + 28]);
        uint16_t extra_len = read_le16(&cd[pos + 30]);
        uint16_t comment_len = read_le16(&cd[pos + 32]);
        uint32_t local_offset = read_le32(&cd[pos + 42]);
        if (pos + 46 + name_len + extra_len + comment_len > cd.size()) return false;
        std::string name(reinterpret_cast<const char*>(&cd[pos + 46]), name_len);
        pos += 46 + name_len + extra_len + comment_len;

        if (name != entry_name) continue;
        if (uncomp_size > kMaxArtifactBytes || comp_size > kMaxArtifactBytes) return false;
        if (static_cast<uint64_t>(local_offset) + 30 > file_size) return false;

        uint8_t lfh[30];
        if (!read_exact_at(zip_fd, local_offset, lfh, sizeof(lfh))) return false;
        if (read_le32(lfh) != 0x04034b50u) return false;
        uint16_t lfh_name_len = read_le16(&lfh[26]);
        uint16_t lfh_extra_len = read_le16(&lfh[28]);
        uint64_t data_offset = static_cast<uint64_t>(local_offset) + 30 + lfh_name_len + lfh_extra_len;
        if (data_offset + comp_size > file_size) return false;

        std::vector<uint8_t> comp(comp_size);
        if (comp_size > 0 && !read_exact_at(zip_fd, data_offset, comp.data(), comp_size)) return false;

        std::vector<uint8_t> out(uncomp_size);
        if (method == 0) {
            if (comp_size != uncomp_size) return false;
            if (uncomp_size > 0) std::memcpy(out.data(), comp.data(), uncomp_size);
        } else if (method == 8) {
            z_stream zs{};
            if (inflateInit2(&zs, -MAX_WBITS) != Z_OK) return false;
            zs.next_in = comp.data();
            zs.avail_in = comp_size;
            zs.next_out = out.data();
            zs.avail_out = uncomp_size;
            int rc = inflate(&zs, Z_FINISH);
            inflateEnd(&zs);
            if (rc != Z_STREAM_END || zs.total_out != uncomp_size) return false;
        } else {
            return false;
        }
        uLong actual_crc = crc32(0L, Z_NULL, 0);
        if (!out.empty()) actual_crc = crc32(actual_crc, out.data(), static_cast<uInt>(out.size()));
        if (static_cast<uint32_t>(actual_crc) != expected_crc) return false;

        return atomic_write_file(target_path, reinterpret_cast<const char*>(out.data()), out.size(), mode);
    }
    return false;
}

bool deploy_from_apk(const Options& opt, const std::string& apk_path, const std::string& abi) {
    int fd = open(apk_path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    struct stat st{};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) {
        close(fd);
        return false;
    }
    uint64_t size = static_cast<uint64_t>(st.st_size);
    std::string prefix = "assets/server/" + abi + "/";
    bool ok = extract_zip_entry(fd, size, "assets/libreluoka_hybrid.dex", opt.hybrid_dex, 0444)
            && extract_zip_entry(fd, size, prefix + "liblibreluoka_server_jni.so", opt.hybrid_so, 0444)
            && extract_zip_entry(fd, size, prefix + "libreluoka_process_launcher", opt.process_launcher, 0555);
    close(fd);
    return ok;
}

std::string find_default_apk_path() {
    char self_buf[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", self_buf, sizeof(self_buf) - 1);
    if (len <= 0) return "";
    self_buf[len] = '\0';
    std::string path(self_buf);
    // Expected layout: <app_dir>/lib/<abi>/libluoka_starter.so -> <app_dir>/base.apk
    for (int i = 0; i < 3; ++i) {
        size_t slash = path.rfind('/');
        if (slash == std::string::npos) return "";
        path.resize(slash);
    }
    std::string candidate = path + "/base.apk";
    struct stat st{};
    if (stat(candidate.c_str(), &st) == 0 && S_ISREG(st.st_mode)) {
        return candidate;
    }
    return "";
}

bool process_start_time(const std::string& proc_root, pid_t pid, std::string& out) {
    std::string content;
    if (!read_file_bytes(proc_root + "/" + std::to_string(pid) + "/stat", content, 16384, false)) {
        return false;
    }
    size_t close_paren = content.rfind(") ");
    if (close_paren == std::string::npos) return false;
    size_t pos = close_paren + 2;
    int field = 0;
    while (pos < content.size()) {
        while (pos < content.size() && content[pos] == ' ') ++pos;
        size_t start = pos;
        while (pos < content.size() && content[pos] != ' ' && content[pos] != '\n') ++pos;
        if (start == pos) break;
        if (field == 19) {
            std::string val = content.substr(start, pos - start);
            if (!is_all_digits(val)) return false;
            out = val;
            return true;
        }
        ++field;
    }
    return false;
}

bool process_uid(const std::string& proc_root, pid_t pid, uid_t& out) {
    std::string content;
    if (!read_file_bytes(proc_root + "/" + std::to_string(pid) + "/status", content, 65536, false)) {
        return false;
    }
    size_t pos = 0;
    while (pos < content.size()) {
        size_t nl = content.find('\n', pos);
        size_t end = nl == std::string::npos ? content.size() : nl;
        std::string line = content.substr(pos, end - pos);
        pos = nl == std::string::npos ? content.size() : nl + 1;
        if (line.rfind("Uid:", 0) == 0) {
            size_t i = 4;
            while (i < line.size() && (line[i] == ' ' || line[i] == '\t')) ++i;
            size_t s = i;
            while (i < line.size() && std::isdigit(static_cast<unsigned char>(line[i]))) ++i;
            if (i == s) return false;
            out = static_cast<uid_t>(std::strtoul(line.substr(s, i - s).c_str(), nullptr, 10));
            return true;
        }
    }
    return false;
}

bool canonical_process_running(const Options& opt, ExistingServer& out) {
    std::string pid_content;
    if (!read_file_bytes(opt.pid_file, pid_content, 4096, true)) return false;
    std::vector<std::string> tokens;
    size_t i = 0;
    while (i < pid_content.size()) {
        while (i < pid_content.size() && std::isspace(static_cast<unsigned char>(pid_content[i]))) ++i;
        size_t s = i;
        while (i < pid_content.size() && !std::isspace(static_cast<unsigned char>(pid_content[i]))) ++i;
        if (i > s) tokens.push_back(pid_content.substr(s, i - s));
    }
    if (tokens.empty() || !is_all_digits(tokens[0])) return false;
    pid_t pid = static_cast<pid_t>(std::strtol(tokens[0].c_str(), nullptr, 10));
    if (pid <= 0) return false;

    std::string saved_start = tokens.size() >= 2 ? tokens[1] : "";
    std::string saved_uid = tokens.size() >= 3 ? tokens[2] : "";

    std::string cmdline;
    if (!read_file_bytes(opt.proc_root + "/" + std::to_string(pid) + "/cmdline", cmdline, 65536, false)) {
        return false;
    }
    for (char& c : cmdline) {
        if (c == '\0') c = ' ';
    }
    if (cmdline.find(kHybridServerClass) == std::string::npos
            && cmdline.find(kHybridServerLegacyClass) == std::string::npos) {
        return false;
    }
    std::string cur_start;
    uid_t cur_uid = 0;
    if (!process_start_time(opt.proc_root, pid, cur_start)) return false;
    if (!process_uid(opt.proc_root, pid, cur_uid)) return false;
    if (!saved_start.empty() && saved_start != cur_start) return false;
    if (!saved_uid.empty() && saved_uid != std::to_string(cur_uid)) return false;

    out.pid = pid;
    out.start_time = cur_start;
    out.uid = cur_uid;
    std::printf("[Luoka] Canonical server already running: pid=%d uid=%u\n",
            static_cast<int>(pid), static_cast<unsigned>(cur_uid));
    return true;
}

bool stop_existing_server(const Options& opt, const ExistingServer& srv, const std::string& reason) {
    std::printf("%s\n", reason.c_str());
    if (kill(srv.pid, SIGTERM) != 0) {
        std::printf("[Luoka] ERROR: cannot stop existing server pid=%d uid=%u\n",
                static_cast<int>(srv.pid), static_cast<unsigned>(srv.uid));
        return false;
    }
    for (int tick = 0; tick < 50; ++tick) {
        if (kill(srv.pid, 0) != 0 && errno == ESRCH) {
            unlink(opt.pid_file.c_str());
            return true;
        }
        sleep_ms(100);
    }
    std::printf("[Luoka] ERROR: existing server did not stop\n");
    return false;
}

bool prepare_shell_handoff(const Options& opt, uid_t current_uid) {
    if (!opt.handoff_shell) return true;
    if (current_uid != 0) {
        std::printf("[Luoka] ERROR: shell handoff requires uid=0\n");
        return false;
    }
    const char* files[] = {
        opt.hybrid_dex.c_str(),
        opt.hybrid_so.c_str(),
        opt.process_launcher.c_str(),
        opt.log_file.c_str(),
    };
    for (const char* path : files) {
        if (unlink(path) != 0 && errno != ENOENT) {
            std::printf("[Luoka] ERROR: could not clear root-owned deployment files\n");
            return false;
        }
    }
    struct stat st{};
    if (lstat(opt.grants_file.c_str(), &st) == 0) {
        if (!S_ISREG(st.st_mode)
                || chown(opt.grants_file.c_str(), 2000, 2000) != 0
                || chmod(opt.grants_file.c_str(), 0600) != 0) {
            std::printf("[Luoka] ERROR: could not hand grant state to uid=2000\n");
            return false;
        }
    }
    std::printf("[Luoka] Deployment state prepared for uid=2000\n");
    return true;
}

bool lock_dir_recent(const Options& opt) {
    struct stat st{};
    if (lstat(opt.lock_dir.c_str(), &st) != 0 || !S_ISDIR(st.st_mode)) return true;
    time_t now = time(nullptr);
    return (now - st.st_mtime) < 30;
}

bool lock_owner_active(const Options& opt) {
    struct stat st{};
    if (lstat(opt.lock_dir.c_str(), &st) != 0 || !S_ISDIR(st.st_mode)) return false;
    std::string owner;
    if (!read_file_bytes(opt.lock_dir + "/owner", owner, 1024, true)) {
        return lock_dir_recent(opt);
    }
    size_t sp = owner.find(' ');
    if (sp == std::string::npos) return lock_dir_recent(opt);
    std::string pid_s = trim_whitespace(owner.substr(0, sp));
    std::string start_s = trim_whitespace(owner.substr(sp + 1));
    if (!is_all_digits(pid_s) || !is_all_digits(start_s)) return lock_dir_recent(opt);
    pid_t lock_pid = static_cast<pid_t>(std::strtol(pid_s.c_str(), nullptr, 10));
    std::string cur_start;
    if (!process_start_time(opt.proc_root, lock_pid, cur_start)) return false;
    return cur_start == start_s;
}

bool write_lock_owner(const Options& opt) {
    std::string self_start;
    process_start_time(opt.proc_root, getpid(), self_start);
    std::string payload = std::to_string(getpid()) + " " + self_start + "\n";
    return atomic_write_file(opt.lock_dir + "/owner", payload.data(), payload.size(), 0600);
}

void cleanup_lock() {
    if (!g_owns_lock) return;
    g_owns_lock = false;
    std::string tmp_pid = g_pid_file + ".new." + std::to_string(getpid());
    unlink(tmp_pid.c_str());
    unlink((g_lock_dir + "/owner").c_str());
    rmdir(g_lock_dir.c_str());
}

void signal_exit_handler(int sig) {
    cleanup_lock();
    _exit(128 + sig);
}

bool acquire_lock(const Options& opt) {
    struct stat st{};
    if (lstat(opt.lock_dir.c_str(), &st) == 0 && S_ISLNK(st.st_mode)) {
        std::printf("[Luoka] ERROR: refusing symlink lock path\n");
        return false;
    }
    if (mkdir(opt.lock_dir.c_str(), 0700) == 0) {
        g_lock_dir = opt.lock_dir;
        g_pid_file = opt.pid_file;
        g_owns_lock = true;
        write_lock_owner(opt);
        return true;
    }
    if (lock_owner_active(opt)) return false;

    std::string stale = opt.lock_dir + ".stale." + std::to_string(getpid());
    if (rename(opt.lock_dir.c_str(), stale.c_str()) != 0) return false;
    unlink((stale + "/owner").c_str());
    if (rmdir(stale.c_str()) != 0) return false;
    if (mkdir(opt.lock_dir.c_str(), 0700) != 0) return false;
    g_lock_dir = opt.lock_dir;
    g_pid_file = opt.pid_file;
    g_owns_lock = true;
    write_lock_owner(opt);
    return true;
}

bool write_pid_metadata(const Options& opt, pid_t pid, uid_t fallback_uid) {
    std::string start_time;
    if (!process_start_time(opt.proc_root, pid, start_time)) return false;
    uid_t uid = fallback_uid;
    process_uid(opt.proc_root, pid, uid);
    std::string line = std::to_string(pid) + " " + start_time + " " + std::to_string(uid) + "\n";
    return atomic_write_file(opt.pid_file, line.data(), line.size(), 0644);
}

bool file_contains_substring(const std::string& path, const std::string& needle) {
    std::string content;
    if (!read_file_bytes(path, content, 2 * 1024 * 1024, true)) return false;
    return content.find(needle) != std::string::npos;
}

bool is_regular_nofollow(const std::string& path) {
    struct stat st{};
    return lstat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

void exec_server_process(const Options& opt, const std::string& build_version) {
    setenv("CLASSPATH", opt.hybrid_dex.c_str(), 1);
    setenv("LUOKA_SERVER_BUILD", build_version.c_str(), 1);
    std::vector<std::string> args = {
        "app_process", "/system/bin", kHybridServerClass, "--all",
    };
    if (!opt.server_grants_arg.empty()) args.push_back(opt.server_grants_arg);
    if (!opt.server_authority_arg.empty()) args.push_back(opt.server_authority_arg);
    if (!opt.server_redeliver_arg.empty()) args.push_back(opt.server_redeliver_arg);
    std::vector<char*> argv;
    argv.reserve(args.size() + 1);
    for (auto& a : args) argv.push_back(a.data());
    argv.push_back(nullptr);
    execvp("app_process", argv.data());
    _exit(127);
}

// The starter still owns this unreaped child. Bound the grace period even
// when app_process is stuck in a shutdown hook.
void stop_starting_child(pid_t pid) {
    kill(pid, SIGTERM);
    for (int tick = 0; tick < 20; ++tick) {
        pid_t result = waitpid(pid, nullptr, WNOHANG);
        if (result == pid || (result < 0 && errno == ECHILD)) return;
        sleep_ms(50);
    }
    kill(pid, SIGKILL);
    while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
}

int run_background(const Options& opt, uid_t current_uid, const std::string& build_version) {
    // Reject and remove any pre-existing symlink before creating the log file.
    if (unlink(opt.log_file.c_str()) != 0 && errno != ENOENT) {
        std::printf("[Luoka] ERROR: could not reset log file\n");
        return 3;
    }
    mode_t log_mode = current_uid == 0 ? 0600 : 0644;
    int log_fd = open(opt.log_file.c_str(),
            O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_APPEND | O_CLOEXEC, log_mode);
    if (log_fd < 0) {
        std::printf("[Luoka] ERROR: could not safely open log file\n");
        return 3;
    }

    pid_t pid = fork();
    if (pid < 0) {
        close(log_fd);
        std::printf("[Luoka] ERROR: fork failed\n");
        return 3;
    }
    if (pid == 0) {
        setsid();
        dup2(log_fd, STDOUT_FILENO);
        dup2(log_fd, STDERR_FILENO);
        int devnull = open("/dev/null", O_RDONLY);
        if (devnull >= 0) {
            dup2(devnull, STDIN_FILENO);
            if (devnull > STDERR_FILENO) close(devnull);
        }
        if (log_fd > STDERR_FILENO) close(log_fd);
        exec_server_process(opt, build_version);
    }
    close(log_fd);

    bool recorded = false;
    for (int tick = 0; tick < 20; ++tick) {
        if (write_pid_metadata(opt, pid, current_uid)) {
            recorded = true;
            break;
        }
        int status = 0;
        if (waitpid(pid, &status, WNOHANG) == pid) {
            unlink(opt.pid_file.c_str());
            int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128;
            std::printf("[Luoka] ERROR: server exited before startup (code=%d)\n", code);
            return 6;
        }
        sleep_ms(50);
    }

    if (!recorded) {
        stop_starting_child(pid);
        std::printf("[Luoka] ERROR: could not record background process identity\n");
        return 3;
    }

    std::string ready_needle = "server running; pid=" + std::to_string(pid);
    for (int tick = 0; tick < opt.start_timeout_ticks; ++tick) {
        int status = 0;
        if (waitpid(pid, &status, WNOHANG) == pid) {
            unlink(opt.pid_file.c_str());
            int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128;
            std::printf("[Luoka] ERROR: server exited before ready (code=%d)\n", code);
            return 6;
        }
        if (file_contains_substring(opt.log_file, ready_needle)) {
            std::printf("[Luoka] Server ready in background: pid=%d log=%s\n",
                    static_cast<int>(pid), opt.log_file.c_str());
            return 0;
        }
        sleep_ms(100);
    }
    stop_starting_child(pid);
    unlink(opt.pid_file.c_str());
    std::printf("[Luoka] ERROR: server readiness timed out; see %s\n", opt.log_file.c_str());
    return 7;
}

bool deploy_from_app_files(const Options& opt) {
    std::string abi_content;
    if (!read_file_bytes(opt.app_files + "/hybrid_abi", abi_content, 128, true)) {
        return true;  // Nothing staged.
    }
    std::string abi = trim_whitespace(abi_content);
    if (!is_allowed_abi(abi)) {
        std::printf("[Luoka] ERROR: invalid ABI marker\n");
        return false;
    }
    std::string app_dex = opt.app_files + "/libreluoka_hybrid.dex";
    std::string app_so = opt.app_files + "/server/" + abi + "/liblibreluoka_server_jni.so";
    std::string app_launcher = opt.app_files + "/server/" + abi + "/libreluoka_process_launcher";
    if (!is_regular_nofollow(app_dex) || !is_regular_nofollow(app_so)
            || !is_regular_nofollow(app_launcher)) {
        return true;
    }
    std::printf("[Luoka] Deploying hybrid artifacts from app files (abi=%s)...\n", abi.c_str());
    if (!copy_file_atomic(app_dex, opt.hybrid_dex, 0444)
            || !copy_file_atomic(app_so, opt.hybrid_so, 0444)
            || !copy_file_atomic(app_launcher, opt.process_launcher, 0555)) {
        std::printf("[Luoka] ERROR: atomic hybrid artifact deployment failed\n");
        return false;
    }
    return true;
}

bool parse_args(int argc, char** argv, Options& opt) {
    for (int i = 1; i < argc; ++i) {
        const char* arg = argv[i];
        if (std::strcmp(arg, "--foreground") == 0) {
            opt.background = false;
        } else if (std::strcmp(arg, "--background") == 0) {
            opt.background = true;
        } else if (std::strcmp(arg, "--stop") == 0) {
            opt.stop_only = true;
        } else if (std::strcmp(arg, "--handoff-shell") == 0) {
            opt.stop_only = true;
            opt.handoff_shell = true;
        } else if (std::strcmp(arg, "--all") == 0) {
            // Enabled by default.
        } else if (std::strcmp(arg, "--if-stopped") == 0) {
            opt.if_stopped = true;
        } else if (starts_with(arg, "--apk=")) {
            opt.apk_path = arg + 6;
            if (opt.apk_path.empty() || opt.apk_path[0] != '/') {
                std::printf("[Luoka] ERROR: apk path must be absolute\n");
                return false;
            }
        } else if (starts_with(arg, "--app-files=")) {
            opt.app_files = arg + 12;
            if (opt.app_files.empty() || opt.app_files[0] != '/') {
                std::printf("[Luoka] ERROR: app-files must be absolute\n");
                return false;
            }
        } else if (starts_with(arg, "--grants=")) {
            opt.grants_file = arg + 9;
            opt.server_grants_arg = arg;
        } else if (starts_with(arg, "--authority=")) {
            opt.server_authority_arg = arg;
        } else if (starts_with(arg, "--redeliver-ms=")) {
            opt.server_redeliver_arg = arg;
        } else if (starts_with(arg, "--version-code=")) {
            std::string raw = arg + 15;
            if (is_all_digits(raw)) opt.version_code_arg = raw;
        } else {
            std::printf("[Luoka] ERROR: Unknown option: %s\n", arg);
            return false;
        }
    }
    if (opt.if_stopped && opt.stop_only) {
        std::printf("[Luoka] ERROR: --if-stopped cannot be combined with a stop operation\n");
        return false;
    }
    // Optional overrides used only by host tests.
    if (const char* v = std::getenv("LUOKA_STARTER_HYBRID_DEX")) opt.hybrid_dex = v;
    if (const char* v = std::getenv("LUOKA_STARTER_HYBRID_SO")) opt.hybrid_so = v;
    if (const char* v = std::getenv("LUOKA_STARTER_PROCESS_LAUNCHER")) opt.process_launcher = v;
    if (const char* v = std::getenv("LUOKA_STARTER_LOG_FILE")) opt.log_file = v;
    if (const char* v = std::getenv("LUOKA_STARTER_PID_FILE")) opt.pid_file = v;
    if (const char* v = std::getenv("LUOKA_STARTER_LOCK_DIR")) opt.lock_dir = v;
    if (const char* v = std::getenv("LUOKA_STARTER_PROC_ROOT")) opt.proc_root = v;
    if (const char* v = std::getenv("LUOKA_STARTER_TIMEOUT_TICKS")) {
        if (is_all_digits(v)) opt.start_timeout_ticks = std::atoi(v);
    }
    return true;
}

}  // namespace

int main(int argc, char** argv) {
    setvbuf(stdout, nullptr, _IONBF, 0);
    setvbuf(stderr, nullptr, _IONBF, 0);
    std::printf("[Luoka] Starting server...\n");

    Options opt;
    if (!parse_args(argc, argv, opt)) return 1;

    uid_t current_uid = getuid();
    std::printf("[Luoka] UID: %u, PID: %d\n",
            static_cast<unsigned>(current_uid), static_cast<int>(getpid()));

    ExistingServer existing;
    if (canonical_process_running(opt, existing)) {
        if (opt.if_stopped) {
            std::printf("[Luoka] Automatic startup retained existing service\n");
            return 0;
        }
        if (opt.stop_only) {
            if (current_uid != 0 && current_uid != existing.uid) {
                std::printf("[Luoka] ERROR: uid=%u cannot stop server uid=%u\n",
                        static_cast<unsigned>(current_uid), static_cast<unsigned>(existing.uid));
                return 5;
            }
            if (!stop_existing_server(opt, existing,
                        "[Luoka] Stopping canonical server: pid=" + std::to_string(existing.pid)
                        + " uid=" + std::to_string(existing.uid))) {
                return 5;
            }
            if (!prepare_shell_handoff(opt, current_uid)) return 5;
            unlink((opt.lock_dir + "/owner").c_str());
            rmdir(opt.lock_dir.c_str());
            std::printf("[Luoka] Server stopped\n");
            return 0;
        }
    }

    if (!acquire_lock(opt)) {
        std::printf("[Luoka] ERROR: another startup is in progress\n");
        return 4;
    }
    std::atexit(cleanup_lock);
    std::signal(SIGINT, signal_exit_handler);
    std::signal(SIGTERM, signal_exit_handler);

    if (canonical_process_running(opt, existing)) {
        if (opt.if_stopped) {
            std::printf("[Luoka] Automatic startup retained existing service\n");
            return 0;
        }
        if (opt.stop_only) {
            if (current_uid != 0 && current_uid != existing.uid) {
                std::printf("[Luoka] ERROR: uid=%u cannot stop server uid=%u\n",
                        static_cast<unsigned>(current_uid), static_cast<unsigned>(existing.uid));
                return 5;
            }
            if (!stop_existing_server(opt, existing,
                        "[Luoka] Stopping canonical server: pid=" + std::to_string(existing.pid)
                        + " uid=" + std::to_string(existing.uid))) {
                return 5;
            }
            if (!prepare_shell_handoff(opt, current_uid)) return 5;
            std::printf("[Luoka] Server stopped\n");
            return 0;
        }
        std::string reason = existing.uid == current_uid
                ? "[Luoka] Restarting canonical server: pid=" + std::to_string(existing.pid)
                        + " uid=" + std::to_string(existing.uid)
                : "[Luoka] Switching server uid from " + std::to_string(existing.uid)
                        + " to " + std::to_string(current_uid);
        if (!stop_existing_server(opt, existing, reason)) return 5;
    }
    unlink(opt.pid_file.c_str());
    if (opt.stop_only) {
        if (!prepare_shell_handoff(opt, current_uid)) return 5;
        std::printf("[Luoka] No canonical server is running\n");
        return 0;
    }

    std::string abi = LIBRELUOKA_ABI;
    if (!opt.app_files.empty()) {
        if (!deploy_from_app_files(opt)) return 3;
    } else {
        std::string apk = opt.apk_path.empty() ? find_default_apk_path() : opt.apk_path;
        if (!apk.empty() && is_allowed_abi(abi)) {
            std::printf("[Luoka] Deploying hybrid artifacts from APK (abi=%s)...\n", abi.c_str());
            if (!deploy_from_apk(opt, apk, abi)) {
                std::printf("[Luoka] ERROR: APK hybrid artifact deployment failed\n");
                return 3;
            }
        }
    }

    if (!is_regular_nofollow(opt.hybrid_dex)
            || !is_regular_nofollow(opt.hybrid_so)
            || !is_regular_nofollow(opt.process_launcher)
            || access(opt.process_launcher.c_str(), X_OK) != 0) {
        std::printf("[Luoka] ERROR: canonical hybrid artifacts missing:\n");
        std::printf("[Luoka]   %s\n", opt.hybrid_dex.c_str());
        std::printf("[Luoka]   %s\n", opt.hybrid_so.c_str());
        std::printf("[Luoka]   %s\n", opt.process_launcher.c_str());
        return 2;
    }

    // Enforce read-only modes for Android 17 dynamic code loading.
    if (chmod(opt.hybrid_dex.c_str(), 0444) != 0
            || chmod(opt.hybrid_so.c_str(), 0444) != 0
            || chmod(opt.process_launcher.c_str(), 0555) != 0) {
        std::printf("[Luoka] ERROR: could not make hybrid artifacts read-only\n");
        return 3;
    }

    std::string server_build = opt.version_code_arg;
    if (server_build.empty() && !opt.app_files.empty()) {
        std::string raw;
        if (read_file_bytes(opt.app_files + "/hybrid_version", raw, 64, true)) {
            raw = trim_whitespace(raw);
            if (is_all_digits(raw)) server_build = raw;
        }
    }

    std::printf("[Luoka] Mode: canonical hybrid server\n");
    if (opt.background) {
        return run_background(opt, current_uid, server_build);
    }

    if (!write_pid_metadata(opt, getpid(), current_uid)) {
        std::printf("[Luoka] ERROR: could not record foreground process identity\n");
        return 3;
    }
    // Keep the startup lock across exec; a subsequent invocation recovers it if stale.
    g_owns_lock = false;
    std::signal(SIGINT, SIG_DFL);
    std::signal(SIGTERM, SIG_DFL);
    exec_server_process(opt, server_build);
    return 127;
}
