#pragma once

#include <openssl/aead.h>
#include <openssl/curve25519.h>
#include <openssl/digest.h>
#include <openssl/hkdf.h>
#include <openssl/mem.h>
#include <openssl/sha.h>

#include <array>
#include <cstdint>
#include <cstring>
#include <span>
#include <vector>

namespace libreluoka::pairing {

inline constexpr std::size_t peer_info_size = 8192;
inline constexpr std::size_t max_payload = 16384;

template <std::size_t N> struct Secret {
    std::array<std::uint8_t, N> bytes{};
    ~Secret() { OPENSSL_cleanse(bytes.data(), bytes.size()); }
};

inline std::array<std::uint8_t, 6> packet_header(std::uint8_t type, std::size_t size) {
    return {1, type, static_cast<std::uint8_t>(size >> 24),
            static_cast<std::uint8_t>(size >> 16), static_cast<std::uint8_t>(size >> 8),
            static_cast<std::uint8_t>(size)};
}

inline std::size_t payload_size(const std::array<std::uint8_t, 6>& header,
                                std::uint8_t expected_type) {
    if (header[0] != 1 || header[1] != expected_type) return 0;
    std::size_t size = (std::size_t(header[2]) << 24) | (std::size_t(header[3]) << 16)
                       | (std::size_t(header[4]) << 8) | header[5];
    return size > 0 && size <= max_payload ? size : 0;
}

// One SPAKE exchange and one authenticated peer-info message per direction.
class Authentication {
public:
    bool start(std::span<const std::uint8_t> password, bool client = true) {
        if (spake_ || password.empty()) return false;
        constexpr std::uint8_t client_name[] = "adb pair client";
        constexpr std::uint8_t server_name[] = "adb pair server";
        spake_.reset(SPAKE2_CTX_new(client ? spake2_role_alice : spake2_role_bob,
            client ? client_name : server_name, client ? sizeof(client_name) : sizeof(server_name),
            client ? server_name : client_name, client ? sizeof(server_name) : sizeof(client_name)));
        std::array<std::uint8_t, SPAKE2_MAX_MSG_SIZE> message{};
        std::size_t size = 0;
        if (!spake_ || !SPAKE2_generate_msg(spake_.get(), message.data(), &size,
                message.size(), password.data(), password.size()) || size == 0) return false;
        message_.assign(message.begin(), message.begin() + size);
        return true;
    }

    const std::vector<std::uint8_t>& message() const { return message_; }

    bool finish(std::span<const std::uint8_t> peer_message) {
        if (!spake_ || finished_) return false;
        finished_ = true;
        if (peer_message.empty() || peer_message.size() > SPAKE2_MAX_MSG_SIZE) return false;
        Secret<SPAKE2_MAX_KEY_SIZE> material;
        std::size_t size = 0;
        Secret<16> key;
        constexpr std::uint8_t info[] = "adb pairing_auth aes-128-gcm key";
        if (!SPAKE2_process_msg(spake_.get(), material.bytes.data(), &size,
                material.bytes.size(), peer_message.data(), peer_message.size()) || size == 0
            || !HKDF(key.bytes.data(), key.bytes.size(), EVP_sha256(), material.bytes.data(),
                size, nullptr, 0, info, sizeof(info) - 1)) return false;
        cipher_.reset(EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), key.bytes.data(), key.bytes.size(),
                                      EVP_AEAD_DEFAULT_TAG_LENGTH));
        return bool(cipher_);
    }

    bool seal(std::span<const std::uint8_t> plain, std::vector<std::uint8_t>& output) {
        if (!cipher_ || sent_ || plain.size() != peer_info_size) return false;
        sent_ = true;
        output.resize(plain.size() + EVP_AEAD_max_overhead(EVP_aead_aes_128_gcm()));
        std::size_t size = 0;
        const std::array<std::uint8_t, 12> nonce{};
        if (!EVP_AEAD_CTX_seal(cipher_.get(), output.data(), &size, output.size(), nonce.data(),
                nonce.size(), plain.data(), plain.size(), nullptr, 0)) {
            output.clear();
            return false;
        }
        output.resize(size);
        return true;
    }

    bool open(std::span<const std::uint8_t> encrypted,
              std::array<std::uint8_t, peer_info_size>& output) {
        if (!cipher_ || received_) return false;
        received_ = true;
        std::size_t size = 0;
        const std::array<std::uint8_t, 12> nonce{};
        bool valid = EVP_AEAD_CTX_open(cipher_.get(), output.data(), &size, output.size(),
            nonce.data(), nonce.size(), encrypted.data(), encrypted.size(), nullptr, 0)
            && size == output.size();
        if (!valid) OPENSSL_cleanse(output.data(), output.size());
        return valid;
    }

private:
    bssl::UniquePtr<SPAKE2_CTX> spake_;
    bssl::UniquePtr<EVP_AEAD_CTX> cipher_;
    std::vector<std::uint8_t> message_;
    bool finished_ = false;
    bool sent_ = false;
    bool received_ = false;
};

} // namespace libreluoka::pairing
