#include "pairing_crypto.hpp"
#include <cstdlib>
#include <iostream>

using namespace libreluoka::pairing;

void require(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}

void exchange(bool wrong_code, bool wrong_binding, bool corrupt) {
    Secret<70> password;
    std::memcpy(password.bytes.data(), "123456", 6);
    // Both peers receive the same 64-byte TLS exporter.
    for (std::size_t i = 6; i < 70; ++i) password.bytes[i] = static_cast<std::uint8_t>(i);
    Authentication client;
    Authentication server;
    require(client.start(password.bytes), "client SPAKE start");
    if (wrong_code) password.bytes[0] = '9';
    if (wrong_binding) password.bytes[69] ^= 1;
    require(server.start(password.bytes, false), "server SPAKE start");
    require(client.finish(server.message()), "client SPAKE finish");
    require(server.finish(client.message()), "server SPAKE finish");
    require(!client.finish(server.message()), "SPAKE reuse rejected");
    std::array<std::uint8_t, peer_info_size> client_info{};
    std::array<std::uint8_t, peer_info_size> server_info{};
    std::memcpy(client_info.data() + 1, "test RSA public key", 19);
    server_info[0] = 1;
    std::memcpy(server_info.data() + 1, "test-device-guid", 17);
    std::vector<std::uint8_t> client_encrypted;
    std::vector<std::uint8_t> server_encrypted;
    require(client.seal(client_info, client_encrypted), "client peer-info seal");
    require(server.seal(server_info, server_encrypted), "server peer-info seal");
    require(client_encrypted.size() == peer_info_size + 16, "GCM tag length");
    require(!client.seal(client_info, client_encrypted), "nonce reuse rejected");
    if (corrupt) client_encrypted[100] ^= 1;
    std::array<std::uint8_t, peer_info_size> decoded;
    decoded.fill(0xff);
    bool valid = server.open(client_encrypted, decoded);
    require(valid == !(wrong_code || wrong_binding || corrupt), "peer-info authentication");
    if (valid) require(decoded == client_info, "RSA public key preserved");
    else require(decoded == std::array<std::uint8_t, peer_info_size>{}, "failed plaintext cleared");
    require(!server.open(client_encrypted, decoded), "decrypt reuse rejected");
    if (!wrong_code && !wrong_binding) {
        require(client.open(server_encrypted, decoded), "independent receive nonce");
        require(decoded == server_info, "GUID preserved");
    }
}

int main() {
    exchange(false, false, false);
    exchange(true, false, false);
    exchange(false, true, false);
    exchange(false, false, true);
    auto header = packet_header(1, 8208);
    require(header == std::array<std::uint8_t, 6>{1, 1, 0, 0, 32, 16}, "network byte order");
    require(payload_size(header, 1) == 8208, "header size");
    require(payload_size(header, 0) == 0, "wrong packet type");
    header[0] = 2;
    require(payload_size(header, 1) == 0, "wrong protocol version");
    require(payload_size(packet_header(1, 0), 1) == 0, "empty payload rejected");
    require(payload_size(packet_header(1, max_payload + 1), 1) == 0, "oversize payload rejected");
    Authentication invalid;
    const std::array<std::uint8_t, 6> password{'1','2','3','4','5','6'};
    require(invalid.start(password), "invalid-peer fixture start");
    require(!invalid.finish({}), "empty SPAKE message rejected");
    std::cout << "PASS pairing authentication, channel binding, tamper, and packet bounds\n";
}
