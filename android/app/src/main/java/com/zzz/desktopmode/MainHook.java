package com.zzz.desktopmode;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "ZZZDesktopMode";
    private static final Set<String> TARGET_PACKAGES = new HashSet<>(Arrays.asList(
            "com.HoYoverse.Nap",
            "com.miHoYo.Nap"
    ));

    private static volatile boolean sInitialized = false;
    private static WeakReference<Activity> sActivityRef = new WeakReference<>(null);

    private static float sLastHoverX = -1f;
    private static float sLastHoverY = -1f;
    private static boolean sHasLastHover = false;
    private static boolean sAltHeld = false;
    private static int sLastButtons = 0;
    private static WeakReference<View> sCaptureViewRef = new WeakReference<>(null);

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGES.contains(lpparam.packageName)) {
            return;
        }
        if (!lpparam.isFirstApplication || sInitialized) {
            return;
        }
        sInitialized = true;

        XposedBridge.log(TAG + ": Loaded in target package " + lpparam.packageName);
        try {
            System.loadLibrary("zzz_desktop_mode");
            NativeBridge.nativeInit(lpparam.packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Failed to load native library: " + t.getMessage());
            return;
        }

        hookUnityPlayerActivity(lpparam.classLoader);
    }

    private void hookUnityPlayerActivity(ClassLoader cl) {
        Class<?> comboCls = XposedHelpers.findClassIfExists("com.mihoyo.combosdk.ComboSDKActivity", cl);
        Class<?> unityCls = XposedHelpers.findClassIfExists("com.unity3d.player.UnityPlayerActivity", cl);

        // Hook Activity.class (covers inherited methods) AND any overrides on ComboSDKActivity / UnityPlayerActivity
        hookActivityMethods(Activity.class);
        if (unityCls != null && unityCls != Activity.class) {
            hookActivityMethods(unityCls);
        }
        if (comboCls != null && comboCls != unityCls && comboCls != Activity.class) {
            hookActivityMethods(comboCls);
        }

        Class<?> unityPlayerCls = XposedHelpers.findClassIfExists("com.unity3d.player.UnityPlayer", cl);
        if (unityPlayerCls != null) {
            XposedBridge.hookAllMethods(unityPlayerCls, "windowFocusChanged", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && isOnVirtualDisplay(sActivityRef.get())) {
                        param.args[0] = true;
                    }
                }
            });
        }
    }

    private static boolean isOnVirtualDisplay(Activity act) {
        if (act == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        Display d = act.getDisplay();
        return d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY;
    }

    private void hookActivityMethods(Class<?> cls) {
        XposedBridge.hookAllMethods(cls, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (isUnityActivity(act)) {
                    sActivityRef = new WeakReference<>(act);
                    setupPointerCaptureListener(act);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "onWindowFocusChanged", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (isUnityActivity(act) && isOnVirtualDisplay(act) && param.args.length > 0) {
                    param.args[0] = true;
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (!isUnityActivity(act) || param.args.length == 0) return;
                boolean hasFocus = (boolean) param.args[0];
                if (!hasFocus && !isOnVirtualDisplay(act)) {
                    NativeBridge.nativeResetAllInputs();
                    sHasLastHover = false;
                    sAltHeld = false;
                    releasePointerCapture(act);
                } else if (hasFocus) {
                    sActivityRef = new WeakReference<>(act);
                    updatePointerCaptureForCursorState(act, NativeBridge.nativeIsCursorVisible());
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "dispatchGenericMotionEvent", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (!isUnityActivity(act) || param.args.length == 0) return;
                MotionEvent ev = (MotionEvent) param.args[0];
                if (handleGenericMotionEvent(act, ev)) {
                    param.setResult(true);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "dispatchTouchEvent", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (!isUnityActivity(act) || param.args.length == 0) return;
                MotionEvent ev = (MotionEvent) param.args[0];
                if (handleTouchEvent(act, ev)) {
                    param.setResult(true);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "dispatchKeyEvent", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (!isUnityActivity(act) || param.args.length == 0) return;
                KeyEvent ev = (KeyEvent) param.args[0];
                if (handleKeyEvent(act, ev)) {
                    param.setResult(true);
                }
            }
        });
    }

    private static boolean isUnityActivity(Activity act) {
        if (act == null) return false;
        String name = act.getClass().getName();
        return name.contains("ComboSDKActivity")
                || name.contains("UnityPlayer")
                || name.contains("GameActivity")
                || name.contains("MainActivity");
    }

    private static View getCaptureTargetView(Activity act) {
        if (act == null) return null;
        View focused = act.getCurrentFocus();
        if (focused != null) return focused;
        Window w = act.getWindow();
        return w != null ? w.getDecorView() : null;
    }

    private static void setupPointerCaptureListener(Activity act) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act == null) return;
        View target = getCaptureTargetView(act);
        if (target == null) return;
        if (sCaptureViewRef.get() == target) return;
        sCaptureViewRef = new WeakReference<>(target);

        target.setFocusable(true);
        target.setFocusableInTouchMode(true);
        target.setOnCapturedPointerListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float dx = event.getX();
                float dy = event.getY();
                NativeBridge.nativeOnMouseMove(-1f, -1f, dx, dy, 0f, 0f);
            }
            syncMouseButtons(event);
            float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            if (vScroll != 0f || hScroll != 0f) {
                NativeBridge.nativeOnMouseScroll(hScroll, vScroll);
            }
            return true;
        });
    }

    public static void onNativeCursorVisibilityChanged(boolean visible) {
        Activity act = sActivityRef.get();
        if (act != null && !act.isFinishing()) {
            act.runOnUiThread(() -> updatePointerCaptureForCursorState(act, visible));
        }
    }

    private static void updatePointerCaptureForCursorState(Activity act, boolean cursorVisible) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act == null) return;
        setupPointerCaptureListener(act);
        View target = getCaptureTargetView(act);
        if (target == null) return;

        if (!cursorVisible && !sAltHeld) {
            if (!target.hasPointerCapture()) {
                if (!target.hasFocus()) {
                    target.requestFocus();
                }
                target.requestPointerCapture();
                android.util.Log.i(TAG, "PointerCapture requested on " + target.getClass().getSimpleName());
            }
        } else {
            releasePointerCapture(act);
        }
    }

    private static void releasePointerCapture(Activity act) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act == null) return;
        View target = sCaptureViewRef.get();
        if (target != null && target.hasPointerCapture()) {
            target.releasePointerCapture();
            android.util.Log.i(TAG, "PointerCapture released");
        }
        Window w = act.getWindow();
        if (w != null && w.getDecorView().hasPointerCapture()) {
            w.getDecorView().releasePointerCapture();
        }
    }

    private static boolean handleGenericMotionEvent(Activity act, MotionEvent ev) {
        int src = ev.getSource();
        if ((src & InputDevice.SOURCE_MOUSE) == 0 &&
            (src & InputDevice.SOURCE_MOUSE_RELATIVE) == 0) {
            return false;
        }

        if (!NativeBridge.nativeIsCursorVisible() && !sAltHeld) {
            updatePointerCaptureForCursorState(act, false);
        }

        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL) {
            float vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float hScroll = ev.getAxisValue(MotionEvent.AXIS_HSCROLL);
            NativeBridge.nativeOnMouseScroll(hScroll, vScroll);
            return true;
        }

        if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_MOVE) {
            if ((src & InputDevice.SOURCE_MOUSE_RELATIVE) != 0) {
                float dx = ev.getAxisValue(MotionEvent.AXIS_RELATIVE_X);
                float dy = ev.getAxisValue(MotionEvent.AXIS_RELATIVE_Y);
                NativeBridge.nativeOnMouseMove(-1f, -1f, dx, dy, 0f, 0f);
            } else {
                float x = ev.getX();
                float y = ev.getY();
                float dx = 0f;
                float dy = 0f;
                if (sHasLastHover) {
                    dx = x - sLastHoverX;
                    dy = y - sLastHoverY;
                }
                sLastHoverX = x;
                sLastHoverY = y;
                sHasLastHover = true;
                View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                float vw = decor != null ? decor.getWidth() : 0f;
                float vh = decor != null ? decor.getHeight() : 0f;
                NativeBridge.nativeOnMouseMove(x, y, dx, dy, vw, vh);
            }
            syncMouseButtons(ev);
            return true;
        }

        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
            float vw = decor != null ? decor.getWidth() : 0f;
            float vh = decor != null ? decor.getHeight() : 0f;
            if ((src & InputDevice.SOURCE_MOUSE_RELATIVE) == 0) {
                NativeBridge.nativeOnMouseMove(ev.getX(), ev.getY(), 0f, 0f, vw, vh);
            }
            if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                android.util.Log.i(TAG, String.format("MouseClick x=%.1f y=%.1f view=%.0fx%.0f btn=%d",
                        ev.getX(), ev.getY(), vw, vh, ev.getButtonState()));
            }
            syncMouseButtons(ev);
            return true;
        }

        return false;
    }

    private static boolean handleTouchEvent(Activity act, MotionEvent ev) {
        // Allow normal finger touch on mobile screen when cursor is visible (menus/login),
        // while always converting mouse-as-touch (emulators/scrcpy) to mouse clicks.
        boolean isMouseTool = (ev.getPointerCount() > 0 &&
                ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE);
        if (!isMouseTool && NativeBridge.nativeIsCursorVisible()) {
            return false;
        }

        if (isMouseTool) {
            if (!NativeBridge.nativeIsCursorVisible() && !sAltHeld) {
                updatePointerCaptureForCursorState(act, false);
            }
            // Physical mouse clicks are handled cleanly by handleGenericMotionEvent (ACTION_BUTTON_PRESS/RELEASE).
            // Swallow TOOL_TYPE_MOUSE touch events here so they don't duplicate button state or trigger mobile UI.
            return true;
        }

        int action = ev.getActionMasked();
        float x = ev.getX();
        float y = ev.getY();
        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        float vw = decor != null ? decor.getWidth() : 0f;
        float vh = decor != null ? decor.getHeight() : 0f;

        if (action == MotionEvent.ACTION_DOWN) {
            sLastHoverX = x;
            sLastHoverY = y;
            sHasLastHover = true;
            NativeBridge.nativeOnMouseMove(x, y, 0f, 0f, vw, vh);
            NativeBridge.nativeOnMouseButton(0, true);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = sHasLastHover ? (x - sLastHoverX) : 0f;
            float dy = sHasLastHover ? (y - sLastHoverY) : 0f;
            sLastHoverX = x;
            sLastHoverY = y;
            sHasLastHover = true;
            NativeBridge.nativeOnMouseMove(x, y, dx, dy, vw, vh);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            NativeBridge.nativeOnMouseMove(x, y, 0f, 0f, vw, vh);
            NativeBridge.nativeOnMouseButton(0, false);
            return true;
        }
        return true;
    }

    private static boolean handleKeyEvent(Activity act, KeyEvent ev) {
        int kc = ev.getKeyCode();
        int action = ev.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false;
        }
        boolean pressed = (action == KeyEvent.ACTION_DOWN);

        // Ignore repeats
        if (pressed && ev.getRepeatCount() > 0) {
            return true;
        }

        // Android maps mouse right-click to KEYCODE_BACK on many devices/emulators
        if (kc == KeyEvent.KEYCODE_BACK &&
            (ev.getSource() & InputDevice.SOURCE_MOUSE) != 0) {
            NativeBridge.nativeOnMouseButton(1, pressed);
            return true;
        }

        // Hold Left Alt to temporarily unlock cursor for UI interaction
        if (kc == KeyEvent.KEYCODE_ALT_LEFT) {
            sAltHeld = pressed;
            updatePointerCaptureForCursorState(act, NativeBridge.nativeIsCursorVisible());
        }

        NativeBridge.nativeOnKeyEvent(kc, pressed);
        return true;
    }

    private static void syncMouseButtons(MotionEvent ev) {
        int buttons = ev.getButtonState();
        int changed = buttons ^ sLastButtons;
        if (changed == 0) return;

        checkButtonBit(changed, buttons, MotionEvent.BUTTON_PRIMARY, 0);
        checkButtonBit(changed, buttons, MotionEvent.BUTTON_SECONDARY, 1);
        checkButtonBit(changed, buttons, MotionEvent.BUTTON_TERTIARY, 2);
        checkButtonBit(changed, buttons, MotionEvent.BUTTON_FORWARD, 3);
        checkButtonBit(changed, buttons, MotionEvent.BUTTON_BACK, 4);
        sLastButtons = buttons;
    }

    private static void checkButtonBit(int changed, int current, int androidBit, int unityBtn) {
        if ((changed & androidBit) != 0) {
            NativeBridge.nativeOnMouseButton(unityBtn, (current & androidBit) != 0);
        }
    }
}
