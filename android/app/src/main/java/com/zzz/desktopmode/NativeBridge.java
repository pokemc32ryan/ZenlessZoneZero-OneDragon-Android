package com.zzz.desktopmode;

public final class NativeBridge {
    private NativeBridge() {}

    public static native void nativeInit(String packageName);
    public static native boolean nativeIsCursorVisible();
    public static native void nativeOnMouseMove(float x, float y, float dx, float dy, float viewW, float viewH);
    public static native void nativeOnMouseButton(int button, boolean pressed);
    public static native void nativeOnMouseScroll(float dx, float dy);
    public static native void nativeOnKeyEvent(int androidKeyCode, boolean pressed);
    public static native void nativeResetAllInputs();

    // Called from C++ when Unity's Cursor.set_visible changes state
    public static void onCursorVisibilityChanged(boolean visible) {
        MainHook.onNativeCursorVisibilityChanged(visible);
    }
}
