#include <jni.h>

#include <cerrno>
#include <csignal>
#include <cstdint>
#include <sys/ioctl.h>
#include <termios.h>
#include <unistd.h>

namespace
{

termios saved_terminal{};
bool terminal_saved = false;
volatile sig_atomic_t window_changed = 0;

void mark_window_changed(int)
{
    window_changed = 1;
}

jlong window_size()
{
    int fd = isatty(STDOUT_FILENO) ? STDOUT_FILENO
        : (isatty(STDIN_FILENO) ? STDIN_FILENO : STDERR_FILENO);
    if (!isatty(fd))
        return 0;
    winsize size{};
    if (ioctl(fd, TIOCGWINSZ, &size) != 0)
        return -1;
    std::uint64_t packed = static_cast<std::uint64_t>(size.ws_row)
        | (static_cast<std::uint64_t>(size.ws_col) << 16)
        | (static_cast<std::uint64_t>(size.ws_xpixel) << 32)
        | (static_cast<std::uint64_t>(size.ws_ypixel) << 48);
    return static_cast<jlong>(packed);
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_io_github_libreluoka_rish_RishMain_nativelyGetTtyMask(JNIEnv *, jclass)
{
    return (isatty(STDIN_FILENO) ? 1 : 0)
        | (isatty(STDOUT_FILENO) ? 2 : 0)
        | (isatty(STDERR_FILENO) ? 4 : 0);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_libreluoka_rish_RishMain_nativelyEnterRawMode(JNIEnv *, jclass)
{
    if (!isatty(STDIN_FILENO))
        return JNI_FALSE;
    if (tcgetattr(STDIN_FILENO, &saved_terminal) != 0)
        return JNI_FALSE;
    termios raw = saved_terminal;
    cfmakeraw(&raw);
    if (tcsetattr(STDIN_FILENO, TCSANOW, &raw) != 0)
        return JNI_FALSE;
    terminal_saved = true;
    window_changed = 0;
    struct sigaction action{};
    action.sa_handler = mark_window_changed;
    sigemptyset(&action.sa_mask);
    action.sa_flags = 0;
    sigaction(SIGWINCH, &action, nullptr);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_libreluoka_rish_RishMain_nativelyRestoreTerminal(JNIEnv *, jclass)
{
    if (!terminal_saved)
        return;
    tcsetattr(STDIN_FILENO, TCSANOW, &saved_terminal);
    terminal_saved = false;
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_libreluoka_rish_RishMain_nativelyGetWindowSize(JNIEnv *, jclass)
{
    return window_size();
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_libreluoka_rish_RishMain_nativelyConsumeWindowChange(JNIEnv *, jclass)
{
    if (!window_changed)
        return -1;
    window_changed = 0;
    return window_size();
}
