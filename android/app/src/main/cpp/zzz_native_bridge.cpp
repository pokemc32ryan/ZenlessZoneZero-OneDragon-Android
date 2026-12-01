#include "onedragon_server.h"
#include "zzz_input_engine.h"

#include <android/log.h>
#include <jni.h>
#include <string>

#define LOG_TAG "ZZZDesktopMode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* g_jvm = nullptr;
jclass g_bridge_class = nullptr;
jmethodID g_on_cursor_vis_mid = nullptr;

void OnCursorVisibilityChangedNative(bool visible) {
    if (!g_jvm || !g_bridge_class || !g_on_cursor_vis_mid) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    int status = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    } else if (status != JNI_OK) {
        return;
    }

    env->CallStaticVoidMethod(g_bridge_class, g_on_cursor_vis_mid, visible ? JNI_TRUE : JNI_FALSE);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (attached) {
        g_jvm->DetachCurrentThread();
    }
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_jvm = vm;
    LOGI("libzzz_desktop_mode.so JNI_OnLoad");
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeInit(
    JNIEnv* env, jclass clazz, jstring package_name) {
    if (!g_bridge_class) {
        g_bridge_class = reinterpret_cast<jclass>(env->NewGlobalRef(clazz));
        g_on_cursor_vis_mid = env->GetStaticMethodID(
            g_bridge_class, "onCursorVisibilityChanged", "(Z)V");
    }

    const char* pkg = package_name ? env->GetStringUTFChars(package_name, nullptr) : nullptr;
    std::string pkg_str = pkg ? pkg : "com.HoYoverse.Nap";
    if (pkg) env->ReleaseStringUTFChars(package_name, pkg);

    LOGI("Initializing ZZZ Desktop Mode for %s", pkg_str.c_str());
    zzz::ZZZInputEngine::Instance().Start(pkg_str, &OnCursorVisibilityChangedNative);
    zzz::OneDragonServer::Instance().Start(27015);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeIsCursorVisible(
    JNIEnv* /*env*/, jclass /*clazz*/) {
    return zzz::ZZZInputEngine::Instance().IsCursorVisible() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeOnMouseMove(
    JNIEnv* /*env*/, jclass /*clazz*/, jfloat x, jfloat y, jfloat dx, jfloat dy, jfloat view_w, jfloat view_h) {
    auto& engine = zzz::ZZZInputEngine::Instance();
    int sw = engine.GetScreenWidth();
    int sh = engine.GetScreenHeight();
    if (x >= 0.0f && y >= 0.0f) {
        if (view_w > 0.0f && view_h > 0.0f) {
            float ux = (x / view_w) * static_cast<float>(sw);
            float uy = (1.0f - (y / view_h)) * static_cast<float>(sh);
            engine.SetCursorPositionPx(ux, uy);
        } else {
            engine.SetCursorPositionPx(x, static_cast<float>(sh) - y);
        }
    }
    if (dx != 0.0f || dy != 0.0f) {
        float scale_x = (view_w > 0.0f) ? (static_cast<float>(sw) / view_w) : 1.0f;
        float scale_y = (view_h > 0.0f) ? (static_cast<float>(sh) / view_h) : 1.0f;
        // Invert dy for Unity (+y up)
        engine.AddMouseDelta(dx * scale_x, -dy * scale_y);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeOnMouseButton(
    JNIEnv* /*env*/, jclass /*clazz*/, jint button, jboolean pressed) {
    zzz::ZZZInputEngine::Instance().SetMouseButton(button, pressed == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeOnMouseScroll(
    JNIEnv* /*env*/, jclass /*clazz*/, jfloat dx, jfloat dy) {
    zzz::ZZZInputEngine::Instance().AddMouseScroll(dx, dy);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeOnKeyEvent(
    JNIEnv* /*env*/, jclass /*clazz*/, jint android_key_code, jboolean pressed) {
    zzz::ZZZInputEngine::Instance().SetAndroidKey(android_key_code, pressed == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zzz_desktopmode_NativeBridge_nativeResetAllInputs(
    JNIEnv* /*env*/, jclass /*clazz*/) {
    zzz::ZZZInputEngine::Instance().ResetAllInputs();
}
