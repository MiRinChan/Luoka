#pragma once

// RAII wrapper around a POSIX pseudo-terminal (PTY) master/slave pair.
// Used by server-side rish interactive shell sessions to allocate a controlling terminal
// and apply TIOCSWINSZ window size updates packed into a 64-bit integer.

#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <system_error>
#include <string>
#include <unistd.h>

namespace libreluoka {

class Pty final {
public:
    Pty() {
        master_ = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
        if (master_ < 0) fail("posix_openpt");
        if (grantpt(master_) != 0 || unlockpt(master_) != 0) fail("prepare PTY");
        char name[256];
        const int result = ptsname_r(master_, name, sizeof(name));
        if (result != 0) { errno = result; fail("ptsname_r"); }
        slave_path_ = name;
        slave_ = open(name, O_RDWR | O_NOCTTY | O_CLOEXEC);
        if (slave_ < 0) fail("open PTY slave");
    }

    ~Pty() { release(); }
    Pty(const Pty&) = delete;
    Pty& operator=(const Pty&) = delete;
    Pty(Pty&&) = delete;
    Pty& operator=(Pty&&) = delete;

    int master() const { return master_; }
    int slave() const { return slave_; }
    const std::string& slave_path() const { return slave_path_; }

    int release_master() noexcept {
        const int result = master_;
        master_ = -1;
        return result;
    }

    void resize(std::uint64_t packed) const {
        winsize size {};
        static_assert(sizeof(size) == sizeof(packed));
        std::memcpy(&size, &packed, sizeof(size));
        if (ioctl(master_, TIOCSWINSZ, &size) != 0)
            throw std::system_error(errno, std::generic_category(), "resize PTY");
    }

private:
    int master_ = -1;
    int slave_ = -1;
    std::string slave_path_;

    void release() noexcept {
        if (slave_ >= 0) close(slave_);
        if (master_ >= 0) close(master_);
        slave_ = master_ = -1;
    }

    [[noreturn]] void fail(const char* operation) {
        const int error = errno;
        release();
        throw std::system_error(error, std::generic_category(), operation);
    }
};

} // namespace libreluoka
