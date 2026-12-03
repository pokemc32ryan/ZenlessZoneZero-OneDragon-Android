#include "zzz_input_engine.h"

#include "il2cpp_resolver.h"
#include "memory_utils.h"

#include <algorithm>
#include <android/log.h>
#include <cctype>
#include <cstring>
#include <ctime>
#include <mutex>
#include <pthread.h>
#include <unistd.h>
#include <unordered_map>

#define LOG_TAG "ZZZDesktopMode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace zzz {

namespace {

#pragma pack(push, 1)
struct UnityMouseState {
    float position_x;
    float position_y;
    float delta_x;
    float delta_y;
    float scroll_x;
    float scroll_y;
    uint16_t buttons;
    uint16_t display_index;
    uint16_t click_count;
    uint16_t padding;
};
static_assert(sizeof(UnityMouseState) == 32, "UnityMouseState must be 32 bytes");

struct InputEventHeader {
    uint32_t type;       // FourCC e.g. 'STAT'
    uint16_t sizeInBytes;
    uint16_t deviceId;
    double time;
    uint32_t eventId;
};

struct StateEventHeader {
    InputEventHeader baseEvent;
    uint32_t stateFormat; // 'KEYS' (0x4b455953) or 'MOUS' (0x4d4f5553)
    uint8_t stateData[1];
};
#pragma pack(pop)

constexpr uint32_t kFourCC_KEYS = 0x4b455953u;
constexpr uint32_t kFourCC_MOUS = 0x4d4f5553u;

// UnityEngine.InputSystem.Key enum values (0..111)
enum UnityKey : int {
    Key_None = 0,
    Key_Space = 1,
    Key_Enter = 2,
    Key_Tab = 3,
    Key_Backquote = 4,
    Key_Quote = 5,
    Key_Semicolon = 6,
    Key_Comma = 7,
    Key_Period = 8,
    Key_Slash = 9,
    Key_Backslash = 10,
    Key_LeftBracket = 11,
    Key_RightBracket = 12,
    Key_Minus = 13,
    Key_Equals = 14,
    Key_A = 15, Key_B = 16, Key_C = 17, Key_D = 18, Key_E = 19,
    Key_F = 20, Key_G = 21, Key_H = 22, Key_I = 23, Key_J = 24,
    Key_K = 25, Key_L = 26, Key_M = 27, Key_N = 28, Key_O = 29,
    Key_P = 30, Key_Q = 31, Key_R = 32, Key_S = 33, Key_T = 34,
    Key_U = 35, Key_V = 36, Key_W = 37, Key_X = 38, Key_Y = 39,
    Key_Z = 40,
    Key_Digit1 = 41, Key_Digit2 = 42, Key_Digit3 = 43, Key_Digit4 = 44,
    Key_Digit5 = 45, Key_Digit6 = 46, Key_Digit7 = 47, Key_Digit8 = 48,
    Key_Digit9 = 49, Key_Digit0 = 50,
    Key_LeftShift = 51,
    Key_RightShift = 52,
    Key_LeftAlt = 53,
    Key_RightAlt = 54,
    Key_LeftCtrl = 55,
    Key_RightCtrl = 56,
    Key_LeftMeta = 57,
    Key_RightMeta = 58,
    Key_Escape = 60,
    Key_LeftArrow = 61,
    Key_RightArrow = 62,
    Key_UpArrow = 63,
    Key_DownArrow = 64,
    Key_Backspace = 65,
    Key_PageDown = 66,
    Key_PageUp = 67,
    Key_Home = 68,
    Key_End = 69,
    Key_Insert = 70,
    Key_Delete = 71,
    Key_CapsLock = 72,
    Key_F1 = 94, Key_F2 = 95, Key_F3 = 96, Key_F4 = 97,
    Key_F5 = 98, Key_F6 = 99, Key_F7 = 100, Key_F8 = 101,
    Key_F9 = 102, Key_F10 = 103, Key_F11 = 104, Key_F12 = 105,
};

// Shared engine state protected by g_state_mutex
std::mutex g_state_mutex;

// Mouse & button state
float g_mouse_x = 960.0f;
float g_mouse_y = 540.0f;
float g_pending_dx = 0.0f;
float g_pending_dy = 0.0f;
float g_pending_scroll_x = 0.0f;
float g_pending_scroll_y = 0.0f;
float g_frame_axis_dx = 0.0f;
float g_frame_axis_dy = 0.0f;
float g_frame_scroll_x = 0.0f;
float g_frame_scroll_y = 0.0f;
uint16_t g_mouse_buttons_mask = 0;

// ZZZInputHandler 1-frame state machine:
// 0 = Released, 1 = DownThisFrame, 2 = Held, 3 = UpThisFrame
uint8_t g_button_states[5] = {0, 0, 0, 0, 0};
bool g_pending_button_release[5] = {false, false, false, false, false};

// 14-byte Keyboard bitmask (112 keys)
uint8_t g_keys_bitmask[14] = {0};
bool g_keys_dirty = false;
bool g_mouse_dirty = false;

// Cursor state
bool g_cursor_visible = true;
bool g_lock_cursor_when_hidden = true;
int g_cursor_lock_state = 0; // 0 = None, 1 = Locked, 2 = Confined

// Screen resolution cache
int g_screen_width = 1920;
int g_screen_height = 1080;
uint64_t g_frame_counter = 0;
bool g_spoof_windows_platform = false;
bool g_spoof_auto_enabled = false;
std::time_t g_hooks_installed_at = 0;

// Original Unity internal function pointers
using fn_get_mouse_btn = bool (*)(int);
using fn_get_mouse_present = bool (*)();
using fn_get_mouse_pos = void (*)(float*);
using fn_get_mouse_scroll = void (*)(float*);
using fn_get_axis = float (*)(void*);
using fn_cursor_get_visible = bool (*)();
using fn_cursor_set_visible = void (*)(bool);
using fn_cursor_get_lock_state = int (*)();
using fn_cursor_set_lock_state = void (*)(int);
using fn_time_get_delta_time = float (*)();
using fn_time_get_frame_count = int (*)();
using fn_screen_get_dim = int (*)();
using fn_app_get_platform = int (*)();

fn_get_mouse_btn orig_get_mouse_button = nullptr;
fn_get_mouse_btn orig_get_mouse_button_down = nullptr;
fn_get_mouse_btn orig_get_mouse_button_up = nullptr;
fn_get_mouse_present orig_get_mouse_present = nullptr;
fn_get_mouse_pos orig_get_mouse_pos = nullptr;
fn_get_mouse_scroll orig_get_mouse_scroll = nullptr;
fn_get_axis orig_get_axis = nullptr;
fn_get_axis orig_get_axis_raw = nullptr;
fn_cursor_get_visible orig_cursor_get_visible = nullptr;
fn_cursor_set_visible orig_cursor_set_visible = nullptr;
fn_cursor_get_lock_state orig_cursor_get_lock_state = nullptr;
fn_cursor_set_lock_state orig_cursor_set_lock_state = nullptr;
fn_time_get_delta_time orig_time_get_delta_time = nullptr;
fn_time_get_frame_count p_time_get_frame_count = nullptr;
fn_screen_get_dim p_screen_get_width = nullptr;
fn_screen_get_dim p_screen_get_height = nullptr;
fn_app_get_platform orig_app_get_platform = nullptr;

// InputSystem managed objects & method pointers
void* g_keyboard_device = nullptr;
void* g_mouse_device = nullptr;
using fn_add_device_1 = void* (*)(Il2CppString*);
using fn_add_device_3 = void* (*)(Il2CppString*, Il2CppString*, Il2CppString*);
using fn_state_event_from_2 = void* (*)(void*, void**);
using fn_state_event_from_3 = void* (*)(void*, void**, int32_t);
using fn_queue_event = void (*)(void*);

fn_add_device_1 p_add_device_1 = nullptr;
fn_add_device_3 p_add_device_3 = nullptr;
fn_state_event_from_2 p_state_event_from_2 = nullptr;
fn_state_event_from_3 p_state_event_from_3 = nullptr;
fn_queue_event p_queue_event = nullptr;

// Helper to convert Il2CppString (UTF-16) to ASCII std::string for axis name checks
std::string Il2CppStringToAscii(void* str_ptr) {
    if (!str_ptr) return {};
    // Standard Unity Il2CppString layout on 64-bit:
    // +0x00: klass, +0x08: monitor, +0x10: int32 length, +0x14: uint16 chars[]
    const auto* base = reinterpret_cast<const uint8_t*>(str_ptr);
    int32_t len = *reinterpret_cast<const int32_t*>(base + 0x10);
    if (len <= 0 || len > 256) return {};
    const auto* chars = reinterpret_cast<const uint16_t*>(base + 0x14);
    std::string out;
    out.reserve(static_cast<size_t>(len));
    for (int32_t i = 0; i < len; ++i) {
        out.push_back(static_cast<char>(chars[i] & 0x7Fu));
    }
    return out;
}

int MapAndroidKeyToUnityKey(int kc) {
    // Android KeyEvent keycodes -> UnityEngine.InputSystem.Key
    if (kc >= 29 && kc <= 54) { // KEYCODE_A (29) .. KEYCODE_Z (54)
        return Key_A + (kc - 29);
    }
    if (kc >= 8 && kc <= 16) { // KEYCODE_1 (8) .. KEYCODE_9 (16)
        return Key_Digit1 + (kc - 8);
    }
    if (kc == 7) return Key_Digit0; // KEYCODE_0
    if (kc >= 131 && kc <= 142) { // KEYCODE_F1 (131) .. KEYCODE_F12 (142)
        return Key_F1 + (kc - 131);
    }
    switch (kc) {
        case 62: return Key_Space;
        case 66: return Key_Enter;
        case 61: return Key_Tab;
        case 111: return Key_Escape;
        case 67: return Key_Backspace;
        case 112: return Key_Delete;
        case 59: return Key_LeftShift;
        case 60: return Key_RightShift;
        case 57: return Key_LeftAlt;
        case 58: return Key_RightAlt;
        case 113: return Key_LeftCtrl;
        case 114: return Key_RightCtrl;
        case 19: return Key_UpArrow;
        case 20: return Key_DownArrow;
        case 21: return Key_LeftArrow;
        case 22: return Key_RightArrow;
        case 68: return Key_Backquote;
        case 75: return Key_Quote;
        case 74: return Key_Semicolon;
        case 55: return Key_Comma;
        case 56: return Key_Period;
        case 76: return Key_Slash;
        case 73: return Key_Backslash;
        case 71: return Key_LeftBracket;
        case 72: return Key_RightBracket;
        case 69: return Key_Minus;
        case 70: return Key_Equals;
        case 92: return Key_PageUp;
        case 93: return Key_PageDown;
        case 122: return Key_Home;
        case 123: return Key_End;
        case 124: return Key_Insert;
        case 115: return Key_CapsLock;
        default: return Key_None;
    }
}

int MapNameToUnityKey(const std::string& raw) {
    std::string s;
    s.reserve(raw.size());
    for (char c : raw) s.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));

    if (s.size() == 1) {
        char c = s[0];
        if (c >= 'a' && c <= 'z') return Key_A + (c - 'a');
        if (c >= '1' && c <= '9') return Key_Digit1 + (c - '1');
        if (c == '0') return Key_Digit0;
    }
    static const std::unordered_map<std::string, int> kKeyMap = {
        {"space", Key_Space}, {"enter", Key_Enter}, {"return", Key_Enter},
        {"tab", Key_Tab}, {"esc", Key_Escape}, {"escape", Key_Escape},
        {"backspace", Key_Backspace}, {"delete", Key_Delete}, {"del", Key_Delete},
        {"shift", Key_LeftShift}, {"lshift", Key_LeftShift}, {"rshift", Key_RightShift},
        {"alt", Key_LeftAlt}, {"lalt", Key_LeftAlt}, {"ralt", Key_RightAlt}, {"option", Key_LeftAlt},
        {"ctrl", Key_LeftCtrl}, {"lctrl", Key_LeftCtrl}, {"rctrl", Key_RightCtrl}, {"control", Key_LeftCtrl},
        {"meta", Key_LeftMeta}, {"lmeta", Key_LeftMeta}, {"win", Key_LeftMeta}, {"cmd", Key_LeftMeta},
        {"up", Key_UpArrow}, {"down", Key_DownArrow}, {"left", Key_LeftArrow}, {"right", Key_RightArrow},
        {"`", Key_Backquote}, {"backquote", Key_Backquote}, {"tilde", Key_Backquote},
        {"'", Key_Quote}, {"quote", Key_Quote}, {";", Key_Semicolon}, {"semicolon", Key_Semicolon},
        {",", Key_Comma}, {"comma", Key_Comma}, {".", Key_Period}, {"period", Key_Period},
        {"/", Key_Slash}, {"slash", Key_Slash}, {"\\", Key_Backslash}, {"backslash", Key_Backslash},
        {"[", Key_LeftBracket}, {"]", Key_RightBracket}, {"-", Key_Minus}, {"=", Key_Equals},
        {"capslock", Key_CapsLock}, {"caps", Key_CapsLock},
        {"insert", Key_Insert}, {"ins", Key_Insert}, {"home", Key_Home}, {"end", Key_End},
        {"pageup", Key_PageUp}, {"pgup", Key_PageUp}, {"pagedown", Key_PageDown}, {"pgdn", Key_PageDown},
        {"f1", Key_F1}, {"f2", Key_F2}, {"f3", Key_F3}, {"f4", Key_F4},
        {"f5", Key_F5}, {"f6", Key_F6}, {"f7", Key_F7}, {"f8", Key_F8},
        {"f9", Key_F9}, {"f10", Key_F10}, {"f11", Key_F11}, {"f12", Key_F12},
    };
    auto it = kKeyMap.find(s);
    return it != kKeyMap.end() ? it->second : Key_None;
}

void SetUnityKeyBit(int unity_key, bool pressed) {
    if (unity_key <= 0 || unity_key >= 112) return;
    int byte_idx = unity_key >> 3;
    uint8_t bit = static_cast<uint8_t>(1u << (unity_key & 7));
    if (pressed) {
        g_keys_bitmask[byte_idx] |= bit;
    } else {
        g_keys_bitmask[byte_idx] &= static_cast<uint8_t>(~bit);
    }
    g_keys_dirty = true;
}

// C-linkage hook trampolines
bool Trampoline_GetMouseButton(int button) {
    return ZZZInputEngine::Instance().Hook_GetMouseButton(button);
}
bool Trampoline_GetMouseButtonDown(int button) {
    return ZZZInputEngine::Instance().Hook_GetMouseButtonDown(button);
}
bool Trampoline_GetMouseButtonUp(int button) {
    return ZZZInputEngine::Instance().Hook_GetMouseButtonUp(button);
}
bool Trampoline_GetMousePresent() {
    return ZZZInputEngine::Instance().Hook_GetMousePresent();
}
void Trampoline_GetMousePositionInjected(float* out_vec3) {
    ZZZInputEngine::Instance().Hook_GetMousePositionInjected(out_vec3);
}
void Trampoline_GetMouseScrollDeltaInjected(float* out_vec2) {
    ZZZInputEngine::Instance().Hook_GetMouseScrollDeltaInjected(out_vec2);
}
float Trampoline_GetAxis(void* il2cpp_str) {
    return ZZZInputEngine::Instance().Hook_GetAxis(il2cpp_str);
}
float Trampoline_GetAxisRaw(void* il2cpp_str) {
    return ZZZInputEngine::Instance().Hook_GetAxisRaw(il2cpp_str);
}
bool Trampoline_CursorGetVisible() {
    return ZZZInputEngine::Instance().Hook_CursorGetVisible();
}
void Trampoline_CursorSetVisible(bool visible) {
    ZZZInputEngine::Instance().Hook_CursorSetVisible(visible);
}
int Trampoline_CursorGetLockState() {
    return ZZZInputEngine::Instance().Hook_CursorGetLockState();
}
void Trampoline_CursorSetLockState(int lock_state) {
    ZZZInputEngine::Instance().Hook_CursorSetLockState(lock_state);
}
float Trampoline_TimeGetDeltaTime() {
    return ZZZInputEngine::Instance().Hook_TimeGetDeltaTime();
}
int Trampoline_AppGetPlatform() {
    if (ZZZInputEngine::Instance().IsSpoofingWindowsPlatform()) {
        return 2; // RuntimePlatform.WindowsPlayer
    }
    return orig_app_get_platform ? orig_app_get_platform() : 11; // 11 = Android
}

template <typename FnPtr>
bool HookIcallWrapper(const char* namespaze, const char* klass, const char* method,
                      int args, void* replacement, FnPtr* out_orig) {
    uintptr_t wrapper = Il2CppResolver::FindMethodPointer(namespaze, klass, method, args);
    if (!wrapper) {
        LOGW("Method not found: %s.%s::%s(%d)", namespaze, klass, method, args);
        return false;
    }
    void** slot = FindUnityInternalFunctionPointer(wrapper);
    if (!slot) {
        const auto* insns = reinterpret_cast<const uint32_t*>(wrapper);
        LOGW("Could not locate icall slot for %s.%s::%s (wrapper=0x%lx i=[%08x,%08x,%08x,%08x,%08x,%08x,%08x,%08x])",
             namespaze, klass, method, static_cast<unsigned long>(wrapper),
             insns[0], insns[1], insns[2], insns[3],
             insns[4], insns[5], insns[6], insns[7]);
        return false;
    }
    if (*slot == nullptr) {
        // Trigger icall resolution or resolve via il2cpp_resolve_icall
        std::string full = std::string(namespaze) + "." + klass + "::" + method;
        void* resolved = Il2CppResolver::ResolveIcall(full.c_str());
        if (resolved) *slot = resolved;
    }
    if (out_orig) {
        *out_orig = reinterpret_cast<FnPtr>(*slot);
    }
    *slot = replacement;
    LOGI("Hooked %s.%s::%s (slot=%p)", namespaze, klass, method, slot);
    return true;
}

} // namespace

ZZZInputEngine& ZZZInputEngine::Instance() {
    static ZZZInputEngine instance;
    return instance;
}

void ZZZInputEngine::Start(const std::string& package_name, CursorVisibilityCallback cursor_cb) {
    if (started_) return;
    started_ = true;
    package_name_ = package_name;
    cursor_cb_ = cursor_cb;

    pthread_t tid;
    pthread_create(&tid, nullptr, &ZZZInputEngine::BootstrapThreadEntry, this);
    pthread_detach(tid);
}

void* ZZZInputEngine::BootstrapThreadEntry(void* arg) {
    auto* self = static_cast<ZZZInputEngine*>(arg);
    self->RunBootstrap();
    return nullptr;
}

void ZZZInputEngine::RunBootstrap() {
    LOGI("Bootstrap thread started for %s", package_name_.c_str());

    // Wait up to 60 seconds for libil2cpp.so and IL2CPP VM initialization
    for (int attempt = 0; attempt < 300; ++attempt) {
        if (Il2CppResolver::Initialize()) {
            break;
        }
        usleep(200000); // 200ms
    }

    if (!Il2CppResolver::IsReady()) {
        LOGE("Timed out waiting for libil2cpp.so initialization");
        return;
    }

    // Wait briefly for Unity assemblies (UnityEngine.InputSystem, MoleMole) to finish loading
    sleep(2);

    auto* domain = Il2CppResolver::DomainGet();
    auto* thread = Il2CppResolver::ThreadAttach(domain);

    if (InstallHooks()) {
        hooks_installed_ = true;
        LOGI("All ZZZ Desktop Mode hooks installed successfully!");
    } else {
        LOGW("ZZZ Desktop Mode hooks partially installed; check logs above");
    }

    if (thread) {
        Il2CppResolver::ThreadDetach(thread);
    }
}

bool ZZZInputEngine::InstallHooks() {
    bool ok = true;
    ok &= SetupFrameTickHook();
    ok &= SetupZZZInputHandler();
    ok &= SetupLegacyInputHandler();
    ok &= SetupCursorHooks();
    SetupInputSystem();
    SetupZZZDesktopUI();
    return ok;
}

bool ZZZInputEngine::SetupFrameTickHook() {
    p_time_get_frame_count = reinterpret_cast<fn_time_get_frame_count>(
        Il2CppResolver::FindMethodPointer("UnityEngine", "Time", "get_frameCount", 0));
    p_screen_get_width = reinterpret_cast<fn_screen_get_dim>(
        Il2CppResolver::FindMethodPointer("UnityEngine", "Screen", "get_width", 0));
    p_screen_get_height = reinterpret_cast<fn_screen_get_dim>(
        Il2CppResolver::FindMethodPointer("UnityEngine", "Screen", "get_height", 0));

    return HookIcallWrapper("UnityEngine", "Time", "get_deltaTime", 0,
                            reinterpret_cast<void*>(&Trampoline_TimeGetDeltaTime),
                            &orig_time_get_delta_time);
}

bool ZZZInputEngine::SetupZZZInputHandler() {
    bool ok = true;
    ok &= HookIcallWrapper("UnityEngine", "Input", "GetMouseButton", 1,
                           reinterpret_cast<void*>(&Trampoline_GetMouseButton),
                           &orig_get_mouse_button);
    ok &= HookIcallWrapper("UnityEngine", "Input", "GetMouseButtonDown", 1,
                           reinterpret_cast<void*>(&Trampoline_GetMouseButtonDown),
                           &orig_get_mouse_button_down);
    ok &= HookIcallWrapper("UnityEngine", "Input", "GetMouseButtonUp", 1,
                           reinterpret_cast<void*>(&Trampoline_GetMouseButtonUp),
                           &orig_get_mouse_button_up);
    return ok;
}

bool ZZZInputEngine::SetupLegacyInputHandler() {
    bool ok = true;
    ok &= HookIcallWrapper("UnityEngine", "Input", "get_mousePresent", 0,
                           reinterpret_cast<void*>(&Trampoline_GetMousePresent),
                           &orig_get_mouse_present);
    ok &= HookIcallWrapper("UnityEngine", "Input", "get_mousePosition_Injected", 1,
                           reinterpret_cast<void*>(&Trampoline_GetMousePositionInjected),
                           &orig_get_mouse_pos);
    ok &= HookIcallWrapper("UnityEngine", "Input", "get_mouseScrollDelta_Injected", 1,
                           reinterpret_cast<void*>(&Trampoline_GetMouseScrollDeltaInjected),
                           &orig_get_mouse_scroll);
    ok &= HookIcallWrapper("UnityEngine", "Input", "GetAxis", 1,
                           reinterpret_cast<void*>(&Trampoline_GetAxis),
                           &orig_get_axis);
    ok &= HookIcallWrapper("UnityEngine", "Input", "GetAxisRaw", 1,
                           reinterpret_cast<void*>(&Trampoline_GetAxisRaw),
                           &orig_get_axis_raw);
    return ok;
}

bool ZZZInputEngine::SetupCursorHooks() {
    bool ok = true;
    ok &= HookIcallWrapper("UnityEngine", "Cursor", "get_visible", 0,
                           reinterpret_cast<void*>(&Trampoline_CursorGetVisible),
                           &orig_cursor_get_visible);
    ok &= HookIcallWrapper("UnityEngine", "Cursor", "set_visible", 1,
                           reinterpret_cast<void*>(&Trampoline_CursorSetVisible),
                           &orig_cursor_set_visible);
    ok &= HookIcallWrapper("UnityEngine", "Cursor", "get_lockState", 0,
                           reinterpret_cast<void*>(&Trampoline_CursorGetLockState),
                           &orig_cursor_get_lock_state);
    ok &= HookIcallWrapper("UnityEngine", "Cursor", "set_lockState", 1,
                           reinterpret_cast<void*>(&Trampoline_CursorSetLockState),
                           &orig_cursor_set_lock_state);
    return ok;
}

bool ZZZInputEngine::SetupInputSystem() {
    p_add_device_3 = reinterpret_cast<fn_add_device_3>(
        Il2CppResolver::FindMethodPointer("UnityEngine.InputSystem", "InputSystem", "AddDevice", 3));
    if (!p_add_device_3) {
        p_add_device_1 = reinterpret_cast<fn_add_device_1>(
            Il2CppResolver::FindMethodPointer("UnityEngine.InputSystem", "InputSystem", "AddDevice", 1));
    }
    p_state_event_from_2 = reinterpret_cast<fn_state_event_from_2>(
        Il2CppResolver::FindMethodPointer("UnityEngine.InputSystem.LowLevel", "StateEvent", "From", 2));
    if (!p_state_event_from_2) {
        p_state_event_from_3 = reinterpret_cast<fn_state_event_from_3>(
            Il2CppResolver::FindMethodPointer("UnityEngine.InputSystem.LowLevel", "StateEvent", "From", 3));
    }
    p_queue_event = reinterpret_cast<fn_queue_event>(
        Il2CppResolver::FindMethodPointer("UnityEngine.InputSystem", "InputSystem", "QueueEvent", 1));

    if ((!p_add_device_3 && !p_add_device_1) || (!p_state_event_from_2 && !p_state_event_from_3) || !p_queue_event) {
        LOGW("InputSystem methods not fully resolved (add3=%p, add1=%p, from2=%p, from3=%p, queue=%p)",
             p_add_device_3, p_add_device_1, p_state_event_from_2, p_state_event_from_3, p_queue_event);
        return false;
    }

    // Virtual devices will be registered lazily on the Unity main thread inside OnUnityFrameTick
    LOGI("InputSystem methods resolved successfully (add3=%p, add1=%p, from2=%p, from3=%p, queue=%p)",
         p_add_device_3, p_add_device_1, p_state_event_from_2, p_state_event_from_3, p_queue_event);
    return true;
}

void ZZZInputEngine::SetupZZZDesktopUI() {
    // NEVER hook Application.get_platform() globally: ZZZ's resource/patcher system
    // checks Application.platform and will attempt to download 78GB of PC assets if it sees WindowsPlayer(2).
    uintptr_t is_show_fn = Il2CppResolver::FindMethodPointer(
        "MoleMole", "LayoutPlatformSettingContext", "IsShowOnUIInner", -1);
    if (!is_show_fn) {
        is_show_fn = Il2CppResolver::FindMethodPointer(
            "", "LayoutPlatformSettingContext", "IsShowOnUIInner", -1);
    }
    uintptr_t app_get_platform = Il2CppResolver::FindMethodPointer(
        "UnityEngine", "Application", "get_platform", 0);
    LOGI("ZZZDesktopUI probe: IsShowOnUIInner=0x%lx, Application.get_platform=0x%lx",
         static_cast<unsigned long>(is_show_fn),
         static_cast<unsigned long>(app_get_platform));
    if (is_show_fn) {
        // Patch LayoutPlatformSettingContext.IsShowOnUIInner to return true (1),
        // exposing the PC Keyboard/Mouse layout option in ZZZ Settings without touching Application.get_platform().
        bool ok1 = WriteInstruction(is_show_fn, 0x52800020u);     // mov w0, #1
        bool ok2 = WriteInstruction(is_show_fn + 4, 0xd65f03c0u); // ret
        LOGI("ZZZDesktopUI: Patched IsShowOnUIInner at 0x%lx -> return true (%s)",
             static_cast<unsigned long>(is_show_fn), (ok1 && ok2) ? "OK" : "FAILED");
    }
}

void ZZZInputEngine::QueueInputSystemEvents() {
    if ((!p_add_device_3 && !p_add_device_1) || (!p_state_event_from_2 && !p_state_event_from_3) || !p_queue_event) return;

    auto call_add_device = [](Il2CppString* layout) -> void* {
        if (p_add_device_3) return p_add_device_3(layout, nullptr, nullptr);
        if (p_add_device_1) return p_add_device_1(layout);
        return nullptr;
    };

    auto call_state_event_from = [](void* dev, void** out_evt) {
        if (p_state_event_from_2) {
            p_state_event_from_2(dev, out_evt);
        } else if (p_state_event_from_3) {
            p_state_event_from_3(dev, out_evt, 2); // Allocator.Temp = 2
        }
    };

    static bool s_tried_add_devices = false;
    if (!s_tried_add_devices) {
        s_tried_add_devices = true;
        if (!g_keyboard_device) {
            if (auto* s = Il2CppResolver::StringNew("Keyboard")) {
                g_keyboard_device = call_add_device(s);
                if (g_keyboard_device) LOGI("Registered InputSystem virtual Keyboard: %p", g_keyboard_device);
            }
        }
        if (!g_mouse_device) {
            if (auto* s = Il2CppResolver::StringNew("Mouse")) {
                g_mouse_device = call_add_device(s);
                if (g_mouse_device) LOGI("Registered InputSystem virtual Mouse: %p", g_mouse_device);
            }
        }
    }

    if (g_keyboard_device && g_keys_dirty) {
        void* event_ptr = nullptr;
        call_state_event_from(g_keyboard_device, &event_ptr);
        if (event_ptr) {
            auto* evt = reinterpret_cast<StateEventHeader*>(event_ptr);
            if (evt->stateFormat == kFourCC_KEYS) {
                std::memcpy(evt->stateData, g_keys_bitmask, sizeof(g_keys_bitmask));
                p_queue_event(event_ptr);
            }
        }
        g_keys_dirty = false;
    }

    if (g_mouse_device && g_mouse_dirty) {
        void* event_ptr = nullptr;
        call_state_event_from(g_mouse_device, &event_ptr);
        if (event_ptr) {
            auto* evt = reinterpret_cast<StateEventHeader*>(event_ptr);
            if (evt->stateFormat == kFourCC_MOUS) {
                UnityMouseState ms{};
                ms.position_x = g_mouse_x;
                ms.position_y = g_mouse_y;
                ms.delta_x = g_pending_dx;
                ms.delta_y = g_pending_dy;
                ms.scroll_x = g_pending_scroll_x;
                ms.scroll_y = g_pending_scroll_y;
                ms.buttons = g_mouse_buttons_mask;
                std::memcpy(evt->stateData, &ms, sizeof(ms));
                p_queue_event(event_ptr);
            }
        }
        g_mouse_dirty = false;
    }
}

void ZZZInputEngine::OnUnityFrameTick() {
    // Runs on Unity main thread strictly once per Unity frame (guarded by Time.frameCount)
    static int last_unity_frame = -1;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    if (p_time_get_frame_count) {
        int cur_frame = p_time_get_frame_count();
        if (cur_frame == last_unity_frame) return;
        last_unity_frame = cur_frame;
    }
    ++g_frame_counter;

    if (p_screen_get_width && p_screen_get_height) {
        int w = p_screen_get_width();
        int h = p_screen_get_height();
        if (w > 0 && h > 0) {
            g_screen_width = w;
            g_screen_height = h;
        }
    }

    // Advance 1-frame button states: DownThisFrame(1) -> Held(2), UpThisFrame(3) -> Released(0)
    for (int i = 0; i < 5; ++i) {
        if (g_button_states[i] == 1) {
            if (g_pending_button_release[i]) {
                g_button_states[i] = 3; // UpThisFrame on next frame
                g_pending_button_release[i] = false;
                g_mouse_buttons_mask &= static_cast<uint16_t>(~(1u << i));
                g_mouse_dirty = true;
            } else {
                g_button_states[i] = 2;
            }
        } else if (g_button_states[i] == 3) {
            g_button_states[i] = 0;
        }
    }

    // Transfer pending deltas into current frame's Legacy Input accumulators, then flush InputSystem
    g_frame_axis_dx = g_pending_dx;
    g_frame_axis_dy = g_pending_dy;
    g_frame_scroll_x = g_pending_scroll_x;
    g_frame_scroll_y = g_pending_scroll_y;

    QueueInputSystemEvents();

    // Zero pending deltas/scroll after QueueMouseEvent
    g_pending_dx = 0.0f;
    g_pending_dy = 0.0f;
    g_pending_scroll_x = 0.0f;
    g_pending_scroll_y = 0.0f;
}

bool ZZZInputEngine::IsCursorVisible() const {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_cursor_visible;
}

bool ZZZInputEngine::IsCursorLocked() const {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return (!g_cursor_visible && g_lock_cursor_when_hidden) || (g_cursor_lock_state == 1);
}

int ZZZInputEngine::GetScreenWidth() const {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_screen_width;
}

int ZZZInputEngine::GetScreenHeight() const {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_screen_height;
}

void ZZZInputEngine::SetCursorPositionPx(float x_px, float y_px) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_mouse_x = std::clamp(x_px, 0.0f, static_cast<float>(g_screen_width));
    g_mouse_y = std::clamp(y_px, 0.0f, static_cast<float>(g_screen_height));
    g_mouse_dirty = true;
}

void ZZZInputEngine::SetCursorPosition1080p(float x_1080, float y_1080) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    float sx = (x_1080 / 1920.0f) * static_cast<float>(g_screen_width);
    // Top-left (OneDragon) -> Bottom-left (Unity Screen)
    float sy = ((1080.0f - y_1080) / 1080.0f) * static_cast<float>(g_screen_height);
    g_mouse_x = std::clamp(sx, 0.0f, static_cast<float>(g_screen_width));
    g_mouse_y = std::clamp(sy, 0.0f, static_cast<float>(g_screen_height));
    g_mouse_dirty = true;
}

void ZZZInputEngine::AddMouseDelta(float dx, float dy) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_pending_dx += dx;
    g_pending_dy += dy;
    g_mouse_dirty = true;
}

void ZZZInputEngine::SetMouseButton(int button, bool pressed) {
    if (button < 0 || button >= 5) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    if (pressed) {
        g_pending_button_release[button] = false;
        if (g_button_states[button] == 0 || g_button_states[button] == 3) {
            g_button_states[button] = 1; // DownThisFrame
        }
        g_mouse_buttons_mask |= static_cast<uint16_t>(1u << button);
        g_mouse_dirty = true;
    } else {
        if (g_button_states[button] == 1) {
            // Delay release until next frame so sub-frame clicks are never lost
            g_pending_button_release[button] = true;
        } else if (g_button_states[button] == 2) {
            g_button_states[button] = 3; // UpThisFrame
            g_mouse_buttons_mask &= static_cast<uint16_t>(~(1u << button));
            g_mouse_dirty = true;
        }
    }
}

void ZZZInputEngine::AddMouseScroll(float dx, float dy) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_pending_scroll_x += dx;
    g_pending_scroll_y += dy;
    g_mouse_dirty = true;
}

void ZZZInputEngine::SetAndroidKey(int android_keycode, bool pressed) {
    int ukey = MapAndroidKeyToUnityKey(android_keycode);
    if (ukey == Key_None) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    SetUnityKeyBit(ukey, pressed);
}

bool ZZZInputEngine::SetNamedKey(const std::string& key_name, bool pressed) {
    int ukey = MapNameToUnityKey(key_name);
    if (ukey == Key_None) return false;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    SetUnityKeyBit(ukey, pressed);
    return true;
}

void ZZZInputEngine::ResetAllInputs() {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    std::memset(g_keys_bitmask, 0, sizeof(g_keys_bitmask));
    std::memset(g_button_states, 0, sizeof(g_button_states));
    g_mouse_buttons_mask = 0;
    g_pending_dx = g_pending_dy = 0.0f;
    g_pending_scroll_x = g_pending_scroll_y = 0.0f;
    g_keys_dirty = true;
    g_mouse_dirty = true;
}

void ZZZInputEngine::SetSpoofWindowsPlatform(bool enabled) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_spoof_auto_enabled = true;
    g_spoof_windows_platform = enabled;
}

bool ZZZInputEngine::IsSpoofingWindowsPlatform() const {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_spoof_windows_platform;
}

// Hook implementations
bool ZZZInputEngine::Hook_GetMouseButton(int button) {
    if (button < 0 || button >= 5) return false;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_button_states[button] == 1 || g_button_states[button] == 2;
}

bool ZZZInputEngine::Hook_GetMouseButtonDown(int button) {
    if (button < 0 || button >= 5) return false;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_button_states[button] == 1;
}

bool ZZZInputEngine::Hook_GetMouseButtonUp(int button) {
    if (button < 0 || button >= 5) return false;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_button_states[button] == 3;
}

bool ZZZInputEngine::Hook_GetMousePresent() {
    return true;
}

void ZZZInputEngine::Hook_GetMousePositionInjected(float* out_vec3) {
    if (!out_vec3) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    out_vec3[0] = g_mouse_x;
    out_vec3[1] = g_mouse_y;
    out_vec3[2] = 0.0f;
}

void ZZZInputEngine::Hook_GetMouseScrollDeltaInjected(float* out_vec2) {
    if (!out_vec2) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    out_vec2[0] = g_frame_scroll_x;
    out_vec2[1] = g_frame_scroll_y;
}

float ZZZInputEngine::Hook_GetAxis(void* il2cpp_str) {
    std::string name = Il2CppStringToAscii(il2cpp_str);
    if (name.find("Mouse X") != std::string::npos) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        return g_frame_axis_dx;
    }
    if (name.find("Mouse Y") != std::string::npos) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        return g_frame_axis_dy;
    }
    return orig_get_axis ? orig_get_axis(il2cpp_str) : 0.0f;
}

float ZZZInputEngine::Hook_GetAxisRaw(void* il2cpp_str) {
    std::string name = Il2CppStringToAscii(il2cpp_str);
    if (name.find("Mouse X") != std::string::npos) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        return g_frame_axis_dx;
    }
    if (name.find("Mouse Y") != std::string::npos) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        return g_frame_axis_dy;
    }
    return orig_get_axis_raw ? orig_get_axis_raw(il2cpp_str) : 0.0f;
}

bool ZZZInputEngine::Hook_CursorGetVisible() {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_cursor_visible;
}

void ZZZInputEngine::Hook_CursorSetVisible(bool visible) {
    bool prev_locked = false;
    bool new_locked = false;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        prev_locked = (!g_cursor_visible && g_lock_cursor_when_hidden) || (g_cursor_lock_state == 1);
        g_cursor_visible = visible;
        if (visible) {
            g_cursor_lock_state = 0;
        } else if (g_lock_cursor_when_hidden) {
            g_cursor_lock_state = 1;
        }
        new_locked = (!g_cursor_visible && g_lock_cursor_when_hidden) || (g_cursor_lock_state == 1);
    }
    if (prev_locked != new_locked && cursor_cb_) {
        LOGI("Cursor.set_visible(%d) -> locked=%d", visible ? 1 : 0, new_locked ? 1 : 0);
        cursor_cb_(!new_locked);
    }
}

int ZZZInputEngine::Hook_CursorGetLockState() {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return (!g_cursor_visible && g_lock_cursor_when_hidden) ? 1 : g_cursor_lock_state;
}

void ZZZInputEngine::Hook_CursorSetLockState(int lock_state) {
    bool prev_locked = false;
    bool new_locked = false;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        prev_locked = (!g_cursor_visible && g_lock_cursor_when_hidden) || (g_cursor_lock_state == 1);
        g_cursor_lock_state = lock_state;
        if (lock_state == 0) {
            g_cursor_visible = true;
        } else if (lock_state == 1) {
            g_cursor_visible = false;
        }
        new_locked = (!g_cursor_visible && g_lock_cursor_when_hidden) || (g_cursor_lock_state == 1);
    }
    if (prev_locked != new_locked && cursor_cb_) {
        LOGI("Cursor.set_lockState(%d) -> locked=%d", lock_state, new_locked ? 1 : 0);
        cursor_cb_(!new_locked);
    }
}

float ZZZInputEngine::Hook_TimeGetDeltaTime() {
    OnUnityFrameTick();
    return orig_time_get_delta_time ? orig_time_get_delta_time() : 0.01666667f;
}

} // namespace zzz
