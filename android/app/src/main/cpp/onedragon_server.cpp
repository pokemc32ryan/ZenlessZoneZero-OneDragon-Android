#include "onedragon_server.h"

#include "zzz_input_engine.h"

#include <android/log.h>
#include <arpa/inet.h>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <sstream>
#include <string>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

#define LOG_TAG "ZZZDesktopMode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace zzz {

namespace {

int ParseButtonName(const std::string& name) {
    if (name == "left" || name == "0") return 0;
    if (name == "right" || name == "1") return 1;
    if (name == "middle" || name == "2") return 2;
    if (name == "forward" || name == "3") return 3;
    if (name == "back" || name == "4") return 4;
    return -1;
}

bool SendLine(int fd, const std::string& msg) {
    std::string data = msg + "\n";
    size_t sent = 0;
    while (sent < data.size()) {
        ssize_t n = send(fd, data.data() + sent, data.size() - sent, MSG_NOSIGNAL);
        if (n <= 0) return false;
        sent += static_cast<size_t>(n);
    }
    return true;
}

std::vector<std::string> SplitWhitespace(const std::string& line) {
    std::istringstream iss(line);
    std::vector<std::string> tokens;
    std::string tok;
    while (iss >> tok) tokens.push_back(tok);
    return tokens;
}

} // namespace

OneDragonServer& OneDragonServer::Instance() {
    static OneDragonServer instance;
    return instance;
}

void OneDragonServer::Start(uint16_t port) {
    if (started_) return;
    started_ = true;
    port_ = port;

    pthread_t tid;
    pthread_create(&tid, nullptr, &OneDragonServer::ServerThreadEntry, this);
    pthread_detach(tid);
}

void* OneDragonServer::ServerThreadEntry(void* arg) {
    static_cast<OneDragonServer*>(arg)->RunServer();
    return nullptr;
}

void OneDragonServer::RunServer() {
    int listen_fd = socket(AF_INET, SOCK_STREAM, 0);
    if (listen_fd < 0) {
        LOGE("OneDragonServer: socket() failed: %s", std::strerror(errno));
        return;
    }

    int opt = 1;
    setsockopt(listen_fd, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port_);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK); // 127.0.0.1 only

    if (bind(listen_fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0) {
        LOGE("OneDragonServer: bind(127.0.0.1:%u) failed: %s", port_, std::strerror(errno));
        close(listen_fd);
        return;
    }

    if (listen(listen_fd, 8) < 0) {
        LOGE("OneDragonServer: listen() failed: %s", std::strerror(errno));
        close(listen_fd);
        return;
    }

    LOGI("OneDragonServer listening on 127.0.0.1:%u", port_);

    while (true) {
        int client_fd = accept(listen_fd, nullptr, nullptr);
        if (client_fd < 0) {
            if (errno == EINTR) continue;
            LOGE("OneDragonServer: accept() failed: %s", std::strerror(errno));
            break;
        }
        int nodelay = 1;
        setsockopt(client_fd, IPPROTO_TCP, TCP_NODELAY, &nodelay, sizeof(nodelay));

        auto* args = new std::pair<OneDragonServer*, int>(this, client_fd);
        pthread_t ctid;
        pthread_create(&ctid, nullptr, &OneDragonServer::ClientThreadEntry, args);
        pthread_detach(ctid);
    }

    close(listen_fd);
}

void* OneDragonServer::ClientThreadEntry(void* arg) {
    auto* pair = static_cast<std::pair<OneDragonServer*, int>*>(arg);
    OneDragonServer* self = pair->first;
    int client_fd = pair->second;
    delete pair;
    self->HandleClient(client_fd);
    return nullptr;
}

void OneDragonServer::HandleClient(int client_fd) {
    if (!SendLine(client_fd, "READY")) {
        close(client_fd);
        return;
    }

    std::string buffer;
    char chunk[1024];
    while (true) {
        ssize_t n = recv(client_fd, chunk, sizeof(chunk), 0);
        if (n <= 0) break;
        buffer.append(chunk, static_cast<size_t>(n));

        size_t pos = 0;
        while ((pos = buffer.find('\n')) != std::string::npos) {
            std::string line = buffer.substr(0, pos);
            buffer.erase(0, pos + 1);
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (line.empty()) continue;

            if (line == "quit" || line == "exit") {
                SendLine(client_fd, "OK");
                close(client_fd);
                return;
            }
            std::string reply = ProcessCommand(line);
            if (!SendLine(client_fd, reply)) {
                close(client_fd);
                return;
            }
        }
    }

    close(client_fd);
}

std::string OneDragonServer::ProcessCommand(const std::string& line) {
    auto tokens = SplitWhitespace(line);
    if (tokens.empty()) return "ERROR empty";

    const std::string& cmd = tokens[0];
    auto& engine = ZZZInputEngine::Instance();

    if (cmd == "ping") {
        return "OK pong";
    }

    if (cmd == "state") {
        char buf[160];
        std::snprintf(buf, sizeof(buf), "OK visible=%d locked=%d width=%d height=%d pc_ui=%d",
                      engine.IsCursorVisible() ? 1 : 0,
                      engine.IsCursorLocked() ? 1 : 0,
                      engine.GetScreenWidth(),
                      engine.GetScreenHeight(),
                      engine.IsSpoofingWindowsPlatform() ? 1 : 0);
        return std::string(buf);
    }

    if (cmd == "ui") {
        if (tokens.size() < 2) return "ERROR usage: ui <pc|android>";
        if (tokens[1] == "pc") {
            engine.SetSpoofWindowsPlatform(true);
            return "OK";
        }
        if (tokens[1] == "android") {
            engine.SetSpoofWindowsPlatform(false);
            return "OK";
        }
        return "ERROR usage: ui <pc|android>";
    }

    if (cmd == "pos") {
        if (tokens.size() < 3) return "ERROR usage: pos <x_1080> <y_1080>";
        float x = std::strtof(tokens[1].c_str(), nullptr);
        float y = std::strtof(tokens[2].c_str(), nullptr);
        engine.SetCursorPosition1080p(x, y);
        return "OK";
    }

    if (cmd == "move") {
        if (tokens.size() < 3) return "ERROR usage: move <dx> <dy>";
        float dx = std::strtof(tokens[1].c_str(), nullptr);
        float dy = std::strtof(tokens[2].c_str(), nullptr);
        // OneDragon / screen coordinates have +y downward, Unity delta has +y upward
        engine.AddMouseDelta(dx, -dy);
        return "OK";
    }

    if (cmd == "wheel") {
        if (tokens.size() < 3) return "ERROR usage: wheel <v> <h>";
        float v = std::strtof(tokens[1].c_str(), nullptr);
        float h = std::strtof(tokens[2].c_str(), nullptr);
        engine.AddMouseScroll(h, v);
        return "OK";
    }

    if (cmd == "press" || cmd == "release") {
        if (tokens.size() < 2) return "ERROR usage: press|release <left|right|middle>";
        int btn = ParseButtonName(tokens[1]);
        if (btn < 0) return "ERROR unknown button";
        engine.SetMouseButton(btn, cmd == "press");
        return "OK";
    }

    if (cmd == "click") {
        if (tokens.size() < 2) return "ERROR usage: click <left|right|middle> [duration_ms]";
        int btn = ParseButtonName(tokens[1]);
        if (btn < 0) return "ERROR unknown button";
        int ms = (tokens.size() >= 3) ? std::atoi(tokens[2].c_str()) : 40;
        if (ms < 18) ms = 18; // Ensure at least 1 frame at 60fps
        if (ms > 5000) ms = 5000;

        engine.SetMouseButton(btn, true);
        usleep(static_cast<useconds_t>(ms) * 1000);
        engine.SetMouseButton(btn, false);
        return "OK";
    }

    if (cmd == "key") {
        if (tokens.size() < 3) return "ERROR usage: key <name> <tap|press|release> [duration_ms]";
        const std::string& key_name = tokens[1];
        const std::string& mode = tokens[2];
        if (mode == "press") {
            return engine.SetNamedKey(key_name, true) ? "OK" : "ERROR unknown key";
        }
        if (mode == "release") {
            return engine.SetNamedKey(key_name, false) ? "OK" : "ERROR unknown key";
        }
        if (mode == "tap") {
            int ms = (tokens.size() >= 4) ? std::atoi(tokens[3].c_str()) : 40;
            if (ms < 18) ms = 18;
            if (ms > 5000) ms = 5000;
            if (!engine.SetNamedKey(key_name, true)) return "ERROR unknown key";
            usleep(static_cast<useconds_t>(ms) * 1000);
            engine.SetNamedKey(key_name, false);
            return "OK";
        }
        return "ERROR unknown key mode";
    }

    return "ERROR unknown command";
}

} // namespace zzz
