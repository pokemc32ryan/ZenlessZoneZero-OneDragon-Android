#pragma once

#include <cstdint>
#include <string>

namespace zzz {

class OneDragonServer {
public:
    static OneDragonServer& Instance();
    void Start(uint16_t port = 27015);

private:
    OneDragonServer() = default;
    static void* ServerThreadEntry(void* arg);
    static void* ClientThreadEntry(void* arg);
    void RunServer();
    void HandleClient(int client_fd);
    std::string ProcessCommand(const std::string& line);

    uint16_t port_ = 27015;
    bool started_ = false;
};

} // namespace zzz
