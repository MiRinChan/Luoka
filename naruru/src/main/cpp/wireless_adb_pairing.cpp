#include <jni.h>
#include "pairing_crypto.hpp"
#include <openssl/pem.h>
#include <openssl/ssl.h>
#include <arpa/inet.h>
#include <fcntl.h>
#include <netdb.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <string>

namespace {
    constexpr int kConnectTimeoutMs = 10000;
    constexpr int kPairTimeoutMs = 25000;
    using Clock = std::chrono::steady_clock;
    using namespace libreluoka::pairing;

    class UtfChars
    {
    public:
        UtfChars(JNIEnv *env, jstring value) : env_(env), value_(value)
        {
            if (value_) chars_ = env_->GetStringUTFChars(value_, nullptr);
        }

        ~UtfChars()
        {
            if (chars_) env_->ReleaseStringUTFChars(value_, chars_);
        }

        const char *get() const { return chars_; }

    private:
        JNIEnv *env_;
        jstring value_;
        const char *chars_ = nullptr;
    };

    void throw_io(JNIEnv *env, const std::string &message) {
        jclass type = env->FindClass("java/io/IOException");
        if (type) env->ThrowNew(type, message.c_str());
    }

    struct Socket {
        int fd;
        ~Socket() { if (fd >= 0) close(fd); }
    };

    int connect_endpoint(const char *host, int port, std::string &error)
    {
        addrinfo hints{};
        hints.ai_family = AF_UNSPEC;
        hints.ai_socktype = SOCK_STREAM;
        hints.ai_protocol = IPPROTO_TCP;
        char service[6]{};
        std::snprintf(service, sizeof(service), "%d", port);
        addrinfo *addresses = nullptr;
        int resolved = getaddrinfo(host, service, &hints, &addresses);
        if (resolved != 0)
        {
            error = std::string("Cannot resolve pairing endpoint: ") + gai_strerror(resolved);
            return -1;
        }

        int connected = -1;
        for (addrinfo *address = addresses; address; address = address->ai_next)
        {
            int fd = socket(address->ai_family, address->ai_socktype | SOCK_CLOEXEC,
                            address->ai_protocol);
            if (fd < 0) continue;
            int original_flags = fcntl(fd, F_GETFL, 0);
            if (original_flags < 0 || fcntl(fd, F_SETFL, original_flags | O_NONBLOCK) < 0)
            {
                close(fd);
                continue;
            }
            int result = connect(fd, address->ai_addr, address->ai_addrlen);
            if (result < 0 && errno == EINPROGRESS)
            {
                pollfd descriptor{fd, POLLOUT, 0};
                result = poll(&descriptor, 1, kConnectTimeoutMs);
                if (result > 0)
                {
                    int socket_error = 0;
                    socklen_t size = sizeof(socket_error);
                    if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &socket_error, &size) < 0
                        || socket_error != 0)
                        result = -1;
                    else
                        result = 0;
                }
                else
                {
                    result = -1;
                }
            }
            if (result == 0)
            {
                connected = fd;
                break;
            }
            close(fd);
        }
        freeaddrinfo(addresses);
        if (connected < 0) error = "Cannot connect to Wireless ADB pairing endpoint";
        return connected;
    }

    class TlsChannel {
    public:
        bool connect(int fd, const char* certificate, const char* private_key) {
            context_.reset(SSL_CTX_new(TLS_method()));
            bssl::UniquePtr<BIO> cert_bio(BIO_new_mem_buf(certificate, -1));
            bssl::UniquePtr<BIO> key_bio(BIO_new_mem_buf(private_key, -1));
            bssl::UniquePtr<X509> cert(cert_bio ? PEM_read_bio_X509(cert_bio.get(), nullptr,
                                                                  nullptr, nullptr) : nullptr);
            bssl::UniquePtr<EVP_PKEY> key(key_bio ? PEM_read_bio_PrivateKey(key_bio.get(), nullptr,
                                                                         nullptr, nullptr) : nullptr);
            if (!context_ || !cert || !key
                || !SSL_CTX_set_min_proto_version(context_.get(), TLS1_3_VERSION)
                || !SSL_CTX_set_max_proto_version(context_.get(), TLS1_3_VERSION)
                || !SSL_CTX_use_certificate(context_.get(), cert.get())
                || !SSL_CTX_use_PrivateKey(context_.get(), key.get())
                || !SSL_CTX_check_private_key(context_.get())) return false;
            // SPAKE2 with the TLS exporter authenticates this pairing connection.
            SSL_CTX_set_verify(context_.get(), SSL_VERIFY_PEER,
                               [](int, X509_STORE_CTX*) { return 1; });
            ssl_.reset(SSL_new(context_.get()));
            if (!ssl_ || !SSL_set_fd(ssl_.get(), fd)) return false;
            fd_ = fd;
            deadline_ = Clock::now() + std::chrono::milliseconds(kPairTimeoutMs);
            for (;;) {
                int result = SSL_connect(ssl_.get());
                if (result == 1) return true;
                if (!wait(result)) return false;
            }
        }

        bool exporter(std::span<std::uint8_t> out) {
            constexpr char label[] = "adb-label";
            return SSL_export_keying_material(ssl_.get(), out.data(), out.size(),
                                              label, sizeof(label), nullptr, 0, 0) == 1;
        }

        bool packet(std::uint8_t type, std::span<const std::uint8_t> payload) {
            if (payload.empty() || payload.size() > max_payload) return false;
            auto header = packet_header(type, payload.size());
            return transfer(header.data(), header.size(), true)
                && transfer(const_cast<std::uint8_t*>(payload.data()), payload.size(), true);
        }

        bool packet(std::uint8_t type, std::vector<std::uint8_t>& payload) {
            std::array<std::uint8_t, 6> header{};
            if (!transfer(header.data(), header.size(), false)) return false;
            std::size_t size = payload_size(header, type);
            if (!size) return false;
            payload.resize(size);
            return transfer(payload.data(), payload.size(), false);
        }

    private:
        bool wait(int result) {
            int error = SSL_get_error(ssl_.get(), result);
            if (error != SSL_ERROR_WANT_READ && error != SSL_ERROR_WANT_WRITE) return false;
            for (;;) {
                auto remaining = std::chrono::duration_cast<std::chrono::milliseconds>(
                    deadline_ - Clock::now()).count();
                if (remaining <= 0) return false;
                pollfd descriptor{fd_, static_cast<short>(error == SSL_ERROR_WANT_READ
                                                           ? POLLIN : POLLOUT), 0};
                int ready = poll(&descriptor, 1, static_cast<int>(remaining));
                if (ready < 0 && errno == EINTR) continue;
                return ready > 0 && !(descriptor.revents & (POLLERR | POLLNVAL));
            }
        }

        bool transfer(std::uint8_t* bytes, std::size_t size, bool write) {
            while (size) {
                if (Clock::now() >= deadline_) return false;
                int result = write ? SSL_write(ssl_.get(), bytes, static_cast<int>(size))
                                   : SSL_read(ssl_.get(), bytes, static_cast<int>(size));
                if (result <= 0) {
                    if (!wait(result)) return false;
                    continue;
                }
                bytes += result;
                size -= result;
            }
            return true;
        }

        bssl::UniquePtr<SSL_CTX> context_;
        bssl::UniquePtr<SSL> ssl_;
        int fd_ = -1;
        Clock::time_point deadline_;
    };

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_libreluoka_naruru_WirelessAdbPairing_nativePair(
    JNIEnv *env, jclass, jstring host_value, jint port, jstring password_value,
    jstring public_key_value, jstring certificate_value, jstring private_key_value)
{
    UtfChars host(env, host_value);
    UtfChars password(env, password_value);
    UtfChars public_key(env, public_key_value);
    UtfChars certificate(env, certificate_value);
    UtfChars private_key(env, private_key_value);
    if (!host.get() || !password.get() || !public_key.get() || !certificate.get()
        || !private_key.get()) {
        if (!env->ExceptionCheck()) throw_io(env, "Cannot read Wireless ADB pairing parameters");
        return nullptr;
    }
    std::size_t password_size = std::strlen(password.get());
    std::size_t public_key_size = std::strlen(public_key.get());
    if (password_size != 6 || public_key_size == 0 || public_key_size >= peer_info_size - 1
        || !certificate.get()[0] || !private_key.get()[0] || port < 1 || port > 65535) {
        throw_io(env, "Invalid Wireless ADB pairing parameters");
        return nullptr;
    }
    for (std::size_t i = 0; i < password_size; ++i) {
        if (password.get()[i] < '0' || password.get()[i] > '9') {
            throw_io(env, "Pairing code must contain six digits");
            return nullptr;
        }
    }
    std::string error;
    Socket socket{connect_endpoint(host.get(), port, error)};
    if (socket.fd < 0) { throw_io(env, error); return nullptr; }
    TlsChannel tls;
    if (!tls.connect(socket.fd, certificate.get(), private_key.get())) {
        throw_io(env, "Wireless ADB pairing TLS connection failed");
        return nullptr;
    }
    Secret<70> bound_password;
    std::memcpy(bound_password.bytes.data(), password.get(), password_size);
    if (!tls.exporter(std::span(bound_password.bytes).subspan(6))) {
        throw_io(env, "Wireless ADB pairing TLS binding failed");
        return nullptr;
    }
    Authentication auth;
    std::vector<std::uint8_t> received;
    if (!auth.start(bound_password.bytes)
        || !tls.packet(0, std::span<const std::uint8_t>(auth.message()))
        || !tls.packet(0, received) || !auth.finish(received)) {
        throw_io(env, "Wireless ADB pairing authentication exchange failed");
        return nullptr;
    }
    std::array<std::uint8_t, peer_info_size> own_info{};
    std::memcpy(own_info.data() + 1, public_key.get(), public_key_size);
    std::vector<std::uint8_t> encrypted;
    std::array<std::uint8_t, peer_info_size> peer{};
    if (!auth.seal(own_info, encrypted)
        || !tls.packet(1, std::span<const std::uint8_t>(encrypted))
        || !tls.packet(1, received) || !auth.open(received, peer)) {
        throw_io(env, "Wireless ADB pairing failed. Check the code and endpoint");
        return nullptr;
    }
    const auto* end = static_cast<const std::uint8_t*>(std::memchr(peer.data() + 1, 0,
                                                                peer.size() - 1));
    if (peer[0] != 1 || !end || end == peer.data() + 1 || end - peer.data() - 1 > 255) {
        throw_io(env, "Wireless ADB pairing returned invalid device identity");
        return nullptr;
    }
    std::string guid(reinterpret_cast<const char*>(peer.data() + 1), end - peer.data() - 1);
    for (unsigned char character : guid) {
        if (character < 0x21 || character > 0x7e) {
            throw_io(env, "Wireless ADB pairing returned invalid device identity");
            return nullptr;
        }
    }
    return env->NewStringUTF(guid.c_str());
}
