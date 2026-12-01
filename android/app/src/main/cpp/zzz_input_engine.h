#pragma once

#include <cstdint>
#include <string>

namespace zzz {

// Callback invoked on the native side when Unity's Cursor.set_visible changes state.
using CursorVisibilityCallback = void (*)(bool visible);

class ZZZInputEngine {
public:
    static ZZZInputEngine& Instance();

    // Starts the background bootstrap thread that waits for libil2cpp.so and hooks ZZZ.
    void Start(const std::string& package_name, CursorVisibilityCallback cursor_cb);

    bool IsInitialized() const { return hooks_installed_; }
    bool IsCursorVisible() const;
    bool IsCursorLocked() const;
    int GetScreenWidth() const;
    int GetScreenHeight() const;

    // Input injection APIs (thread-safe, called from JNI or OneDragon TCP server)
    // Sets absolute cursor position in Unity screen pixels (origin = bottom-left).
    void SetCursorPositionPx(float x_px, float y_px);
    // Sets absolute cursor position in normalized 1920x1080 top-left coordinates (OneDragon style).
    void SetCursorPosition1080p(float x_1080, float y_1080);

    // Adds relative mouse delta (dx, dy where +dy is up in Unity).
    void AddMouseDelta(float dx, float dy);

    // Sets mouse button state (0=left, 1=right, 2=middle, 3=forward, 4=back).
    void SetMouseButton(int button, bool pressed);

    // Adds scroll wheel delta.
    void AddMouseScroll(float dx, float dy);

    // Sets key state by Android KeyEvent keycode.
    void SetAndroidKey(int android_keycode, bool pressed);

    // Sets key state by OneDragon key name (e.g. "w", "space", "e", "esc", "f", "1").
    bool SetNamedKey(const std::string& key_name, bool pressed);

    // Resets all held keys and buttons (e.g. on focus loss).
    void ResetAllInputs();

    // Controls whether Application.get_platform() returns WindowsPlayer(2) for PC UI.
    void SetSpoofWindowsPlatform(bool enabled);
    bool IsSpoofingWindowsPlatform() const;

    // Called on the Unity main thread each frame to advance 1-frame button states & flush InputSystem.
    void OnUnityFrameTick();

    // Internal hook handlers (public for C-linkage trampoline access)
    bool Hook_GetMouseButton(int button);
    bool Hook_GetMouseButtonDown(int button);
    bool Hook_GetMouseButtonUp(int button);
    bool Hook_GetMousePresent();
    void Hook_GetMousePositionInjected(float* out_vec3);
    void Hook_GetMouseScrollDeltaInjected(float* out_vec2);
    float Hook_GetAxis(void* il2cpp_str);
    float Hook_GetAxisRaw(void* il2cpp_str);
    bool Hook_CursorGetVisible();
    void Hook_CursorSetVisible(bool visible);
    int Hook_CursorGetLockState();
    void Hook_CursorSetLockState(int lock_state);
    float Hook_TimeGetDeltaTime();

private:
    ZZZInputEngine() = default;

    static void* BootstrapThreadEntry(void* arg);
    void RunBootstrap();
    bool InstallHooks();
    bool SetupZZZInputHandler();
    bool SetupLegacyInputHandler();
    bool SetupCursorHooks();
    bool SetupFrameTickHook();
    bool SetupInputSystem();
    void SetupZZZDesktopUI();
    void QueueInputSystemEvents();

    std::string package_name_;
    CursorVisibilityCallback cursor_cb_ = nullptr;
    bool started_ = false;
    volatile bool hooks_installed_ = false;
};

} // namespace zzz
