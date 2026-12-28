#include "libreluoka/pty.hpp"
#include "test_support.hpp"

#include <poll.h>
#include <termios.h>

int main() {
    int master = -1;
    int slave = -1;
    {
        libreluoka::Pty pty;
        master = pty.master();
        slave = pty.slave();
        EXPECT_EQ(isatty(slave), 1);
        EXPECT_TRUE((fcntl(master, F_GETFD) & FD_CLOEXEC) != 0);
        EXPECT_TRUE((fcntl(slave, F_GETFD) & FD_CLOEXEC) != 0);
        winsize requested {43, 132, 800, 600};
        std::uint64_t packed = 0;
        std::memcpy(&packed, &requested, sizeof(packed));
        pty.resize(packed);
        winsize actual {};
        EXPECT_EQ(ioctl(slave, TIOCGWINSZ, &actual), 0);
        EXPECT_EQ(actual.ws_row, 43);
        EXPECT_EQ(actual.ws_col, 132);
        EXPECT_EQ(actual.ws_xpixel, 800);
        EXPECT_EQ(actual.ws_ypixel, 600);
        termios attributes {};
        EXPECT_EQ(tcgetattr(slave, &attributes), 0);
        cfmakeraw(&attributes);
        EXPECT_EQ(tcsetattr(slave, TCSANOW, &attributes), 0);
        for (int direction = 0; direction < 2; ++direction) {
            const int input = direction == 0 ? master : slave;
            const int output = direction == 0 ? slave : master;
            const char sent[] = {'a', '\0', '\3', '\4'};
            EXPECT_EQ(write(input, sent, sizeof(sent)), static_cast<ssize_t>(sizeof(sent)));
            pollfd ready {output, POLLIN, 0};
            const int available = poll(&ready, 1, 1000);
            EXPECT_EQ(available, 1);
            if (available != 1) continue;
            char received[sizeof(sent)] {};
            EXPECT_EQ(read(output, received, sizeof(received)), static_cast<ssize_t>(sizeof(sent)));
            EXPECT_EQ(std::memcmp(sent, received, sizeof(sent)), 0);
        }
    }
    EXPECT_EQ(fcntl(master, F_GETFD), -1);
    EXPECT_EQ(errno, EBADF);
    EXPECT_EQ(fcntl(slave, F_GETFD), -1);
    EXPECT_EQ(errno, EBADF);
    return test::finish();
}
