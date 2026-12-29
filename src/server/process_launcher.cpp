// LibreLuoka native process-group launcher and supervisor (libreluoka_process_launcher).
//
// Ensures every spawned child command (RemoteProcess, UserService, or rish session) runs
// in its own POSIX session and process group (setsid()), optionally attached to a controlling
// PTY slave (--pty=<path> --tty-mask=<1..7>).
//
// Handshake and lifecycle protocol with Java ProcessGroup:
// 1. Forks child; child calls setsid(), configures PTY dup2 if requested, reports any setup
//    errno over ready_pipe, and blocks on start_pipe before calling execvp().
// 2. Parent emits "LIBRELUOKA_PROCESS_GROUP <pgid>\n" on stderr so ProcessGroup can record
//    the PGID before the child executes user code.
// 3. If LIBRELUOKA_REQUIRE_READY=1 is set (used by UserService), parent waits for a 1-byte
//    confirmation on stdin before releasing the child via start_pipe.
// 4. Parent waits on the group leader with waitid(..., WEXITED | WNOWAIT) so the leader's
//    PID remains reserved in the kernel while descendants in -pgid are terminated, preventing
//    PID-reuse races during teardown.

#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <sys/types.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

namespace {

volatile sig_atomic_t process_group = -1;

bool write_all(int fd, const void* data, std::size_t size) {
    const auto* bytes = static_cast<const unsigned char*>(data);
    while (size > 0) {
        const ssize_t written = write(fd, bytes, size);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return false;
        bytes += written;
        size -= static_cast<std::size_t>(written);
    }
    return true;
}

bool read_all(int fd, void* data, std::size_t size) {
    auto* bytes = static_cast<unsigned char*>(data);
    while (size > 0) {
        const ssize_t count = read(fd, bytes, size);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        bytes += count;
        size -= static_cast<std::size_t>(count);
    }
    return true;
}

void forward_termination(int signal_number) {
    const pid_t group = static_cast<pid_t>(process_group);
    if (group > 0) kill(-group, signal_number == SIGINT ? SIGINT : SIGTERM);
}

void set_signal_action(int signal_number, void (*handler)(int)) {
    struct sigaction action {};
    action.sa_handler = handler;
    sigemptyset(&action.sa_mask);
    action.sa_flags = 0;
    sigaction(signal_number, &action, nullptr);
}

bool group_exists(pid_t group) {
    if (kill(-group, 0) == 0) return true;
    return errno == EPERM;
}

void terminate_group(pid_t group) {
    if (group <= 0 || !group_exists(group)) return;
    kill(-group, SIGTERM);
    const struct timespec pause = {0, 10 * 1000 * 1000};
    for (int attempt = 0; attempt < 100 && group_exists(group); ++attempt) {
        nanosleep(&pause, nullptr);
    }
    if (group_exists(group)) kill(-group, SIGKILL);
}

bool has_other_children(pid_t leader) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/%d/task/%d/children",
            static_cast<int>(getpid()), static_cast<int>(getpid()));
    FILE* f = std::fopen(path, "r");
    if (!f) return true;  // Conservative fallback when proc children file is unavailable.
    int pid = 0;
    bool found_other = false;
    while (std::fscanf(f, "%d", &pid) == 1) {
        if (pid != static_cast<int>(leader)) {
            found_other = true;
            break;
        }
    }
    std::fclose(f);
    return found_other;
}

void terminate_group_with_reserved_leader(pid_t group) {
    if (!has_other_children(group)) return;
    kill(-group, SIGTERM);
    const struct timespec grace = {0, 100 * 1000 * 1000};
    nanosleep(&grace, nullptr);
    kill(-group, SIGKILL);
}

int exit_code_from_status(int status) {
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 125;
}

}  // namespace

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "libreluoka process launcher: command is required\n");
        return 64;
    }

    const char* pty_path = nullptr;
    int tty_mask = 0;
    int command_index = 1;
    if (argc >= 4 && std::strncmp(argv[1], "--pty=", 6) == 0
            && std::strncmp(argv[2], "--tty-mask=", 11) == 0) {
        pty_path = argv[1] + 6;
        char* end = nullptr;
        const long parsed = std::strtol(argv[2] + 11, &end, 10);
        if (pty_path[0] == '\0' || end == nullptr || *end != '\0' || parsed < 1 || parsed > 7) {
            std::fprintf(stderr, "libreluoka process launcher: invalid PTY options\n");
            return 64;
        }
        tty_mask = static_cast<int>(parsed);
        command_index = 3;
    }
    if (command_index >= argc) {
        std::fprintf(stderr, "libreluoka process launcher: command is required\n");
        return 64;
    }

    int ready_pipe[2];
    int start_pipe[2];
    if (pipe(ready_pipe) != 0 || pipe(start_pipe) != 0) {
        std::fprintf(stderr, "libreluoka process launcher: pipe failed: %s\n",
                     std::strerror(errno));
        return 71;
    }

    set_signal_action(SIGTERM, forward_termination);
    set_signal_action(SIGINT, forward_termination);
    set_signal_action(SIGPIPE, SIG_IGN);

    // Adopt orphaned grandchildren so the supervisor can reap the group before exit.
    if (prctl(PR_SET_CHILD_SUBREAPER, 1L, 0L, 0L, 0L) < 0) {
        std::fprintf(stderr, "libreluoka process launcher: subreaper setup failed: %s\n",
                     std::strerror(errno));
        return 71;
    }
    const pid_t child = fork();
    if (child < 0) {
        std::fprintf(stderr, "libreluoka process launcher: fork failed: %s\n",
                     std::strerror(errno));
        return 71;
    }
    if (child == 0) {
        unsetenv("LIBRELUOKA_REQUIRE_READY");
        close(ready_pipe[0]);
        close(start_pipe[1]);
        set_signal_action(SIGTERM, SIG_DFL);
        set_signal_action(SIGINT, SIG_DFL);
        set_signal_action(SIGPIPE, SIG_DFL);

        int launch_error = 0;
        if (setsid() < 0) launch_error = errno;
        int tty_fd = -1;
        if (launch_error == 0 && pty_path != nullptr) {
            tty_fd = open(pty_path, O_RDWR | O_CLOEXEC);
            if (tty_fd < 0 || ioctl(tty_fd, TIOCSCTTY, 0) != 0) {
                launch_error = errno;
            }
            for (int target = STDIN_FILENO; launch_error == 0 && target <= STDERR_FILENO;
                    ++target) {
                if ((tty_mask & (1 << target)) != 0 && dup2(tty_fd, target) < 0) {
                    launch_error = errno;
                }
            }
            if (tty_fd >= 0) close(tty_fd);
        }
        if (!write_all(ready_pipe[1], &launch_error, sizeof(launch_error))) _exit(126);
        close(ready_pipe[1]);
        if (launch_error != 0) _exit(126);

        unsigned char start = 0;
        if (!read_all(start_pipe[0], &start, sizeof(start))) _exit(126);
        close(start_pipe[0]);
        execvp(argv[command_index], argv + command_index);
        std::fprintf(stderr, "libreluoka process launcher: exec failed: %s\n",
                     std::strerror(errno));
        _exit(127);
    }

    close(ready_pipe[1]);
    close(start_pipe[0]);
    int launch_error = 0;
    if (!read_all(ready_pipe[0], &launch_error, sizeof(launch_error))) launch_error = EIO;
    close(ready_pipe[0]);
    if (launch_error != 0) {
        close(start_pipe[1]);
        int ignored = 0;
        waitpid(child, &ignored, 0);
        std::fprintf(stderr, "libreluoka process launcher: setsid failed: %s\n",
                     std::strerror(launch_error));
        return 71;
    }

    process_group = child;
    if (dprintf(STDERR_FILENO, "LIBRELUOKA_PROCESS_GROUP %d\n", child) < 0) {
        terminate_group(child);
        close(start_pipe[1]);
        int ignored = 0;
        waitpid(child, &ignored, 0);
        return 74;
    }
    const char* require_ready_value = std::getenv("LIBRELUOKA_REQUIRE_READY");
    const bool require_ready = require_ready_value != nullptr
            && std::strcmp(require_ready_value, "1") == 0;
    unsetenv("LIBRELUOKA_REQUIRE_READY");
    if (require_ready) {
        unsigned char ready = 0;
        if (!read_all(STDIN_FILENO, &ready, sizeof(ready)) || ready != 1) {
            terminate_group(child);
            close(start_pipe[1]);
            int ignored = 0;
            waitpid(child, &ignored, 0);
            return 74;
        }
    }

    const unsigned char start = 1;
    if (!write_all(start_pipe[1], &start, sizeof(start))) {
        terminate_group(child);
    }
    close(start_pipe[1]);

    siginfo_t child_info {};
    while (waitid(P_PID, static_cast<id_t>(child), &child_info, WEXITED | WNOWAIT) != 0) {
        if (errno == EINTR) continue;
        terminate_group(child);
        break;
    }
    // WNOWAIT keeps the group leader PID reserved while descendants are terminated, so a
    // freshly created unrelated process group cannot reuse the owned id during cleanup.
    terminate_group_with_reserved_leader(child);
    int status = 0;
    while (waitpid(child, &status, 0) < 0) {
        if (errno == EINTR) continue;
        status = 125 << 8;
        break;
    }
    process_group = -1;
    while (waitpid(-child, nullptr, 0) > 0 || errno == EINTR) {
        // Wait only for adopted children in this command's process group.
    }
    return exit_code_from_status(status);
}
