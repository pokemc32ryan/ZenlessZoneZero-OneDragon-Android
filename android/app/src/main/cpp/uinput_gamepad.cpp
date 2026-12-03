#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <mutex>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

namespace {

std::mutex g_mutex;
int g_uinput_fd = -1;
int g_last_buttons = 0;
int g_last_lt_btn = 0;
int g_last_rt_btn = 0;
int g_last_hatx = 0;
int g_last_haty = 0;

struct ButtonBit {
    int mask;
    int code;
};

constexpr ButtonBit kButtonMap[] = {
    {1 << 0, BTN_A},
    {1 << 1, BTN_B},
    {1 << 2, BTN_X},
    {1 << 3, BTN_Y},
    {1 << 4, BTN_TL},
    {1 << 5, BTN_TR},
    {1 << 6, BTN_SELECT},
    {1 << 7, BTN_START},
    {1 << 8, BTN_THUMBL},
    {1 << 9, BTN_THUMBR},
    {1 << 10, BTN_MODE},
};

void emit_event(int fd, uint16_t type, uint16_t code, int32_t value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = value;
    write(fd, &ev, sizeof(ev));
}

void set_abs_range(struct uinput_user_dev& uidev, int axis, int min_v, int max_v, int fuzz, int flat) {
    uidev.absmin[axis] = min_v;
    uidev.absmax[axis] = max_v;
    uidev.absfuzz[axis] = fuzz;
    uidev.absflat[axis] = flat;
}

int clamp_int(int v, int lo, int hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_zzz_onedragon_deviceservice_Main_nativeGamepadInit(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_uinput_fd >= 0) {
        return 0;
    }

    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        return -errno;
    }

    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_EVBIT, EV_SYN);

    for (const auto& btn : kButtonMap) {
        ioctl(fd, UI_SET_KEYBIT, btn.code);
    }
    ioctl(fd, UI_SET_KEYBIT, BTN_TL2);
    ioctl(fd, UI_SET_KEYBIT, BTN_TR2);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_UP);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_DOWN);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_LEFT);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_RIGHT);

    const int abs_axes[] = {
        ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_Z, ABS_RZ, ABS_HAT0X, ABS_HAT0Y
    };
    for (int axis : abs_axes) {
        ioctl(fd, UI_SET_ABSBIT, axis);
    }

    struct uinput_user_dev uidev;
    memset(&uidev, 0, sizeof(uidev));
    snprintf(uidev.name, UINPUT_MAX_NAME_SIZE, "Microsoft X-Box 360 pad");
    uidev.id.bustype = BUS_USB;
    uidev.id.vendor = 0x045e;
    uidev.id.product = 0x028e;
    uidev.id.version = 0x0110;

    set_abs_range(uidev, ABS_X, -32768, 32767, 16, 128);
    set_abs_range(uidev, ABS_Y, -32768, 32767, 16, 128);
    set_abs_range(uidev, ABS_RX, -32768, 32767, 16, 128);
    set_abs_range(uidev, ABS_RY, -32768, 32767, 16, 128);
    set_abs_range(uidev, ABS_Z, 0, 255, 0, 0);
    set_abs_range(uidev, ABS_RZ, 0, 255, 0, 0);
    set_abs_range(uidev, ABS_HAT0X, -1, 1, 0, 0);
    set_abs_range(uidev, ABS_HAT0Y, -1, 1, 0, 0);

    if (write(fd, &uidev, sizeof(uidev)) < 0) {
        int err = errno;
        close(fd);
        return -err;
    }

    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        int err = errno;
        close(fd);
        return -err;
    }

    g_uinput_fd = fd;
    g_last_buttons = 0;
    g_last_lt_btn = 0;
    g_last_rt_btn = 0;
    g_last_hatx = 0;
    g_last_haty = 0;

    // Emit neutral state
    emit_event(fd, EV_ABS, ABS_X, 0);
    emit_event(fd, EV_ABS, ABS_Y, 0);
    emit_event(fd, EV_ABS, ABS_RX, 0);
    emit_event(fd, EV_ABS, ABS_RY, 0);
    emit_event(fd, EV_ABS, ABS_Z, 0);
    emit_event(fd, EV_ABS, ABS_RZ, 0);
    emit_event(fd, EV_ABS, ABS_HAT0X, 0);
    emit_event(fd, EV_ABS, ABS_HAT0Y, 0);
    emit_event(fd, EV_SYN, SYN_REPORT, 0);

    return 0;
}

JNIEXPORT jint JNICALL
Java_com_zzz_onedragon_deviceservice_Main_nativeGamepadSetState(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint buttons,
    jint lx,
    jint ly,
    jint rx,
    jint ry,
    jint lt,
    jint rt,
    jint hatx,
    jint haty
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_uinput_fd < 0) {
        return -1;
    }

    for (const auto& btn : kButtonMap) {
        int cur = (buttons & btn.mask) ? 1 : 0;
        int prev = (g_last_buttons & btn.mask) ? 1 : 0;
        if (cur != prev) {
            emit_event(g_uinput_fd, EV_KEY, btn.code, cur);
        }
    }
    g_last_buttons = buttons;

    int lt_btn = (lt >= 128) ? 1 : 0;
    if (lt_btn != g_last_lt_btn) {
        emit_event(g_uinput_fd, EV_KEY, BTN_TL2, lt_btn);
        g_last_lt_btn = lt_btn;
    }
    int rt_btn = (rt >= 128) ? 1 : 0;
    if (rt_btn != g_last_rt_btn) {
        emit_event(g_uinput_fd, EV_KEY, BTN_TR2, rt_btn);
        g_last_rt_btn = rt_btn;
    }

    emit_event(g_uinput_fd, EV_ABS, ABS_X, clamp_int(lx, -32768, 32767));
    emit_event(g_uinput_fd, EV_ABS, ABS_Y, clamp_int(ly, -32768, 32767));
    emit_event(g_uinput_fd, EV_ABS, ABS_RX, clamp_int(rx, -32768, 32767));
    emit_event(g_uinput_fd, EV_ABS, ABS_RY, clamp_int(ry, -32768, 32767));
    emit_event(g_uinput_fd, EV_ABS, ABS_Z, clamp_int(lt, 0, 255));
    emit_event(g_uinput_fd, EV_ABS, ABS_RZ, clamp_int(rt, 0, 255));
    int hx = clamp_int(hatx, -1, 1);
    int hy = clamp_int(haty, -1, 1);
    if (hx != g_last_hatx) {
        if (g_last_hatx == -1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_LEFT, 0);
        if (g_last_hatx == 1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_RIGHT, 0);
        if (hx == -1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_LEFT, 1);
        if (hx == 1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_RIGHT, 1);
        g_last_hatx = hx;
    }
    if (hy != g_last_haty) {
        if (g_last_haty == -1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_UP, 0);
        if (g_last_haty == 1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_DOWN, 0);
        if (hy == -1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_UP, 1);
        if (hy == 1) emit_event(g_uinput_fd, EV_KEY, BTN_DPAD_DOWN, 1);
        g_last_haty = hy;
    }
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0X, hx);
    emit_event(g_uinput_fd, EV_ABS, ABS_HAT0Y, hy);
    emit_event(g_uinput_fd, EV_SYN, SYN_REPORT, 0);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_zzz_onedragon_deviceservice_Main_nativeGamepadDestroy(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_uinput_fd >= 0) {
        ioctl(g_uinput_fd, UI_DEV_DESTROY);
        close(g_uinput_fd);
        g_uinput_fd = -1;
        g_last_buttons = 0;
    }
}

}  // extern "C"
