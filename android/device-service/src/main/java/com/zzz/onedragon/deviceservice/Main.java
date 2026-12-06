package com.zzz.onedragon.deviceservice;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Root 虛擬螢幕常駐服務（透過 app_process 執行）。
 * 建立 1920x1080 VirtualDisplay 並透過 127.0.0.1:27016 提供 RGBA 幀與背景啟動指令。
 */
public final class Main {
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    private static final int FLAG_OWN_FOCUS = 1 << 14;
    private static final int FLAG_DEVICE_DISPLAY_GROUP = 1 << 15;

    private static int sWidth = 1920;
    private static int sHeight = 1080;
    private static int sDpi = 320;
    private static int sPort = 27016;

    private static final Object sFrameLock = new Object();
    private static Image sLatestImage = null;
    private static byte[] sFrameBuffer = null;
    private static VirtualDisplay sVirtualDisplay = null;
    private static ImageReader sImageReader = null;
    private static int sDisplayId = -1;
    private static volatile boolean sRunning = true;
    private static ServerSocket sServerSocket = null;

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        parseArgs(args);
        Looper.prepareMainLooper();

        try {
            initVirtualDisplay();
            initGamepad();
            startSocketServer();
            System.out.println("ZZZ_DEVICE_SERVICE_READY displayId=" + sDisplayId + " port=" + sPort + " gamepad=" + sGamepadReady);
            System.out.flush();
            Looper.loop();
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        } finally {
            if (sGamepadReady) {
                try {
                    nativeGamepadDestroy();
                } catch (Throwable ignored) {
                }
            }
            cleanup();
        }
    }

    private static Object sInputManager = null;
    private static Method sInjectInputEvent = null;
    private static Method sSetDisplayId = null;
    private static Object sWindowManager = null;
    private static Method sGetTopFocusedDisplayId = null;
    private static boolean sWmChecked = false;

    private static int getTopFocusedDisplayId() {
        try {
            if (!sWmChecked) {
                sWmChecked = true;
                Class<?> smClass = Class.forName("android.os.ServiceManager");
                Method getService = smClass.getDeclaredMethod("getService", String.class);
                Object binder = getService.invoke(null, "window");
                if (binder != null) {
                    Class<?> stubClass = Class.forName("android.view.IWindowManager$Stub");
                    Method asInterface = stubClass.getDeclaredMethod("asInterface", android.os.IBinder.class);
                    sWindowManager = asInterface.invoke(null, binder);
                    if (sWindowManager != null) {
                        sGetTopFocusedDisplayId = sWindowManager.getClass().getMethod("getTopFocusedDisplayId");
                    }
                }
            }
            if (sWindowManager != null && sGetTopFocusedDisplayId != null) {
                Object res = sGetTopFocusedDisplayId.invoke(sWindowManager);
                if (res instanceof Integer) {
                    return (Integer) res;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    @SuppressLint("PrivateApi")
    private static void ensureInputInjector() throws Exception {
        if (sInjectInputEvent != null && sInputManager != null) return;
        Class<?> imClass = Class.forName("android.hardware.input.InputManager");
        Method getInstance = imClass.getDeclaredMethod("getInstance");
        sInputManager = getInstance.invoke(null);
        sInjectInputEvent = imClass.getDeclaredMethod("injectInputEvent", InputEvent.class, int.class);
        sInjectInputEvent.setAccessible(true);
        sSetDisplayId = MotionEvent.class.getMethod("setDisplayId", int.class);
    }

    private static long sLastFocusTouchMs = 0L;

    private static void ensureVirtualDisplayFocus() {
        if (sDisplayId > 0 && getTopFocusedDisplayId() == sDisplayId) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - sLastFocusTouchMs < 400L) return;
        sLastFocusTouchMs = now;
        try {
            injectTouchTap(2f, 2f, 2);
            Thread.sleep(25L);
        } catch (Throwable ignored) {
        }
    }

    private static void injectMotion(MotionEvent ev) throws Exception {
        ensureInputInjector();
        sSetDisplayId.invoke(ev, sDisplayId);
        sInjectInputEvent.invoke(sInputManager, ev, 2);
    }

    private static void injectTouchTap(float x, float y, int holdMs) throws Exception {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1.0f;
        coords[0].size = 1.0f;
        coords[0].touchMajor = 12.0f;
        coords[0].touchMinor = 12.0f;

        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(down);
        } finally {
            down.recycle();
        }
        int half = Math.max(20, holdMs / 2);
        Thread.sleep(half);
        long moveTime = SystemClock.uptimeMillis();
        MotionEvent move = MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(move);
        } finally {
            move.recycle();
        }
        Thread.sleep(half);
        long upTime = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(up);
        } finally {
            up.recycle();
        }
    }

    private static void injectMouseClick(float x, float y, int holdMs) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1.0f;
        coords[0].size = 1.0f;

        MotionEvent hover = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(hover);
        } finally {
            hover.recycle();
        }
        Thread.sleep(30);
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 1, props, coords,
                0, MotionEvent.BUTTON_PRIMARY, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(down);
        } finally {
            down.recycle();
        }
        Method setActionButton = MotionEvent.class.getMethod("setActionButton", int.class);
        MotionEvent press = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_BUTTON_PRESS, 1, props, coords,
                0, MotionEvent.BUTTON_PRIMARY, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            setActionButton.invoke(press, MotionEvent.BUTTON_PRIMARY);
            injectMotion(press);
        } finally {
            press.recycle();
        }
        if (holdMs > 0) {
            Thread.sleep(holdMs);
        }
        long upTime = SystemClock.uptimeMillis();
        MotionEvent release = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_BUTTON_RELEASE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            setActionButton.invoke(release, MotionEvent.BUTTON_PRIMARY);
            injectMotion(release);
        } finally {
            release.recycle();
        }
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(up);
        } finally {
            up.recycle();
        }
    }

    private static String sLibDir = "";
    private static volatile boolean sGamepadReady = false;
    private static volatile String sGamepadError = "not initialized";

    private static native int nativeGamepadInit();
    private static native int nativeGamepadSetState(int buttons, int lx, int ly, int rx, int ry, int lt, int rt, int hatx, int haty);
    private static native void nativeGamepadDestroy();

    private static void initGamepad() {
        if (sLibDir == null || sLibDir.isEmpty()) {
            sGamepadError = "missing --lib-dir";
            return;
        }
        try {
            System.load(sLibDir + "/libuinput_gamepad.so");
            int rc = nativeGamepadInit();
            if (rc == 0) {
                sGamepadReady = true;
                sGamepadError = "";
            } else {
                sGamepadReady = false;
                sGamepadError = "nativeGamepadInit rc=" + rc;
            }
        } catch (Throwable t) {
            sGamepadReady = false;
            sGamepadError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static void parseArgs(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            switch (args[i]) {
                case "--width" -> sWidth = Integer.parseInt(args[++i]);
                case "--height" -> sHeight = Integer.parseInt(args[++i]);
                case "--dpi" -> sDpi = Integer.parseInt(args[++i]);
                case "--port" -> sPort = Integer.parseInt(args[++i]);
                case "--lib-dir" -> sLibDir = args[++i];
            }
        }
    }

    @SuppressLint("PrivateApi")
    private static Context getSystemContext() throws Exception {
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Method systemMain = atClass.getDeclaredMethod("systemMain");
        systemMain.setAccessible(true);
        Object at = systemMain.invoke(null);
        Method getSystemContext = atClass.getDeclaredMethod("getSystemContext");
        getSystemContext.setAccessible(true);
        return (Context) getSystemContext.invoke(at);
    }

    private static int buildDisplayFlags() {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | FLAG_SUPPORTS_TOUCH
                | FLAG_ROTATES_WITH_CONTENT
                | FLAG_DESTROY_CONTENT_ON_REMOVAL
                | FLAG_TRUSTED
                | FLAG_OWN_DISPLAY_GROUP
                | FLAG_ALWAYS_UNLOCKED;
        if (Build.VERSION.SDK_INT >= 33) {
            flags |= FLAG_OWN_FOCUS;
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags |= FLAG_DEVICE_DISPLAY_GROUP;
        }
        return flags;
    }

    private static void initVirtualDisplay() throws Exception {
        Context ctx = getSystemContext();
        Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        DisplayManager dm = ctor.newInstance(ctx);

        HandlerThread ht = new HandlerThread("ZZZVirtualCapture");
        ht.start();
        Handler handler = new Handler(ht.getLooper());

        sImageReader = ImageReader.newInstance(sWidth, sHeight, PixelFormat.RGBA_8888, 4);
        sImageReader.setOnImageAvailableListener(reader -> {
            Image img = null;
            try {
                img = reader.acquireLatestImage();
                if (img == null) return;
                synchronized (sFrameLock) {
                    if (sLatestImage != null) {
                        sLatestImage.close();
                    }
                    sLatestImage = img;
                    img = null;
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) {
                    img.close();
                }
            }
        }, handler);

        Surface surface = sImageReader.getSurface();
        int flags = buildDisplayFlags();
        sVirtualDisplay = dm.createVirtualDisplay(
                "ZZZ-OneDragon",
                sWidth,
                sHeight,
                sDpi,
                surface,
                flags
        );
        if (sVirtualDisplay == null) {
            throw new IllegalStateException("createVirtualDisplay returned null");
        }
        sDisplayId = sVirtualDisplay.getDisplay().getDisplayId();
        sFrameBuffer = new byte[sWidth * sHeight * 4];
    }

    private static byte[] copyLatestFrameRgba() {
        synchronized (sFrameLock) {
            if (sLatestImage == null) {
                return null;
            }
            Image.Plane[] planes = sLatestImage.getPlanes();
            if (planes == null || planes.length == 0) {
                return null;
            }
            Image.Plane plane = planes[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            int rowBytes = sWidth * 4;
            if (pixelStride == 4 && rowStride == rowBytes) {
                buf.get(sFrameBuffer, 0, sFrameBuffer.length);
            } else {
                for (int y = 0; y < sHeight; y++) {
                    buf.position(y * rowStride);
                    buf.get(sFrameBuffer, y * rowBytes, rowBytes);
                }
            }
            return sFrameBuffer;
        }
    }

    private static String launchOnVirtualDisplay(String target) {
        if (sDisplayId <= 0) {
            return "ERR no_virtual_display";
        }
        try {
            String component = target.trim();
            if (!component.contains("/")) {
                Process p = new ProcessBuilder(
                        "sh", "-c",
                        "cmd package resolve-activity --brief " + component + " | tail -n 1"
                ).redirectErrorStream(true).start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line = br.readLine();
                    if (line != null && line.contains("/")) {
                        component = line.trim();
                    }
                }
                p.waitFor();
            }
            if (!component.contains("/")) {
                return "ERR cannot_resolve_activity " + target;
            }
            Process start = new ProcessBuilder(
                    "am", "start",
                    "--display", String.valueOf(sDisplayId),
                    "-n", component
            ).redirectErrorStream(true).start();
            int code = start.waitFor();
            return code == 0 ? ("OK launched " + component + " display=" + sDisplayId)
                             : ("ERR am_start_exit=" + code);
        } catch (Exception e) {
            return "ERR " + e.getMessage();
        }
    }

    private static void startSocketServer() throws IOException {
        sServerSocket = new ServerSocket(sPort, 16, InetAddress.getByName("127.0.0.1"));
        ExecutorService pool = Executors.newCachedThreadPool();
        Thread acceptThread = new Thread(() -> {
            while (sRunning) {
                try {
                    Socket client = sServerSocket.accept();
                    client.setTcpNoDelay(true);
                    pool.submit(() -> handleClient(client));
                } catch (IOException e) {
                    if (sRunning) {
                        e.printStackTrace(System.err);
                    }
                }
            }
        }, "ZZZDeviceServiceAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private static void handleClient(Socket client) {
        try (Socket s = client;
             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             DataOutputStream out = new DataOutputStream(s.getOutputStream())) {
            String line;
            while ((line = in.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty()) continue;

                if (cmd.equals("PING")) {
                    boolean hasFrame;
                    synchronized (sFrameLock) {
                        hasFrame = sLatestImage != null;
                    }
                    String resp = "OK displayId=" + sDisplayId + " width=" + sWidth + " height=" + sHeight + " hasFrame=" + (hasFrame ? 1 : 0) + "\n";
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("FRAME")) {
                    byte[] rgba = copyLatestFrameRgba();
                    if (rgba == null) {
                        ByteBuffer hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                        hdr.putInt(0).putInt(0).putInt(0);
                        out.write(hdr.array());
                        out.flush();
                    } else {
                        ByteBuffer hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                        hdr.putInt(sWidth).putInt(sHeight).putInt(rgba.length);
                        out.write(hdr.array());
                        out.write(rgba);
                        out.flush();
                    }
                } else if (cmd.startsWith("LAUNCH ")) {
                    String resp = launchOnVirtualDisplay(cmd.substring(7)) + "\n";
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("TAP ")) {
                    String[] parts = cmd.substring(4).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 2 && sDisplayId > 0) {
                        try {
                            int tx = Integer.parseInt(parts[0]);
                            int ty = Integer.parseInt(parts[1]);
                            injectTouchTap(tx, ty, 50);
                            resp = "OK tapped " + tx + " " + ty + "\n";
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid TAP or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("MCLICK ")) {
                    String[] parts = cmd.substring(7).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 2 && sDisplayId > 0) {
                        try {
                            int tx = Integer.parseInt(parts[0]);
                            int ty = Integer.parseInt(parts[1]);
                            injectMouseClick(tx, ty, 50);
                            resp = "OK mclicked " + tx + " " + ty + "\n";
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid MCLICK or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("SWIPE ")) {
                    String[] parts = cmd.substring(6).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 4 && sDisplayId > 0) {
                        try {
                            int x1 = Integer.parseInt(parts[0]);
                            int y1 = Integer.parseInt(parts[1]);
                            int x2 = Integer.parseInt(parts[2]);
                            int y2 = Integer.parseInt(parts[3]);
                            int ms = parts.length >= 5 ? Integer.parseInt(parts[4]) : 300;
                            Process sp = new ProcessBuilder(
                                    "input", "-d", String.valueOf(sDisplayId),
                                    "swipe", String.valueOf(x1), String.valueOf(y1),
                                    String.valueOf(x2), String.valueOf(y2), String.valueOf(ms)
                            ).redirectErrorStream(true).start();
                            int code = sp.waitFor();
                            resp = code == 0 ? ("OK swiped\n") : ("ERR swipe exit=" + code + "\n");
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid SWIPE or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("GP_PING")) {
                    String resp = sGamepadReady ? "OK gamepad=1\n" : ("ERR " + sGamepadError + "\n");
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("GP_TAP ")) {
                    String[] parts = cmd.substring(7).trim().split("\\s+");
                    String resp;
                    if (!sGamepadReady) {
                        resp = "ERR " + sGamepadError + "\n";
                    } else if (parts.length >= 10) {
                        try {
                            int btns = Integer.parseInt(parts[0]);
                            int hx = Integer.parseInt(parts[1]);
                            int hy = Integer.parseInt(parts[2]);
                            int lx = Integer.parseInt(parts[3]);
                            int ly = Integer.parseInt(parts[4]);
                            int rx = Integer.parseInt(parts[5]);
                            int ry = Integer.parseInt(parts[6]);
                            int lt = Integer.parseInt(parts[7]);
                            int rt = Integer.parseInt(parts[8]);
                            int ms = Math.max(1, Math.min(500, Integer.parseInt(parts[9])));
                            int rBtns = parts.length >= 19 ? Integer.parseInt(parts[10]) : 0;
                            int rHx = parts.length >= 19 ? Integer.parseInt(parts[11]) : 0;
                            int rHy = parts.length >= 19 ? Integer.parseInt(parts[12]) : 0;
                            int rLx = parts.length >= 19 ? Integer.parseInt(parts[13]) : 0;
                            int rLy = parts.length >= 19 ? Integer.parseInt(parts[14]) : 0;
                            int rRx = parts.length >= 19 ? Integer.parseInt(parts[15]) : 0;
                            int rRy = parts.length >= 19 ? Integer.parseInt(parts[16]) : 0;
                            int rLt = parts.length >= 19 ? Integer.parseInt(parts[17]) : 0;
                            int rRt = parts.length >= 19 ? Integer.parseInt(parts[18]) : 0;
                            if (sDisplayId > 0) {
                                ensureVirtualDisplayFocus();
                            }
                            int rc = nativeGamepadSetState(btns, lx, ly, rx, ry, lt, rt, hx, hy);
                            if (rc == 0) {
                                Thread.sleep(ms);
                                rc = nativeGamepadSetState(rBtns, rLx, rLy, rRx, rRy, rLt, rRt, rHx, rHy);
                            }
                            resp = rc == 0 ? "OK\n" : ("ERR gp rc=" + rc + "\n");
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid GP_TAP args\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("GP ")) {
                    String[] parts = cmd.substring(3).trim().split("\\s+");
                    String resp;
                    if (!sGamepadReady) {
                        resp = "ERR " + sGamepadError + "\n";
                    } else if (parts.length >= 9) {
                        try {
                            int btns = Integer.parseInt(parts[0]);
                            int hx = Integer.parseInt(parts[1]);
                            int hy = Integer.parseInt(parts[2]);
                            int lx = Integer.parseInt(parts[3]);
                            int ly = Integer.parseInt(parts[4]);
                            int rx = Integer.parseInt(parts[5]);
                            int ry = Integer.parseInt(parts[6]);
                            int lt = Integer.parseInt(parts[7]);
                            int rt = Integer.parseInt(parts[8]);
                            boolean anyActive = (btns != 0 || hx != 0 || hy != 0 || lx != 0 || ly != 0 || rx != 0 || ry != 0 || lt != 0 || rt != 0);
                            if (anyActive && sDisplayId > 0) {
                                ensureVirtualDisplayFocus();
                            }
                            int rc = nativeGamepadSetState(btns, lx, ly, rx, ry, lt, rt, hx, hy);
                            resp = rc == 0 ? "OK\n" : ("ERR gp rc=" + rc + "\n");
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid GP args\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("QUIT")) {
                    if (sGamepadReady) {
                        try {
                            nativeGamepadDestroy();
                        } catch (Throwable ignored) {
                        }
                    }
                    out.write("OK bye\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    sRunning = false;
                    cleanup();
                    System.exit(0);
                    return;
                } else {
                    out.write(("ERR unknown " + cmd + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void cleanup() {
        synchronized (sFrameLock) {
            if (sLatestImage != null) {
                sLatestImage.close();
                sLatestImage = null;
            }
        }
        if (sVirtualDisplay != null) {
            sVirtualDisplay.release();
            sVirtualDisplay = null;
        }
        if (sImageReader != null) {
            sImageReader.close();
            sImageReader = null;
        }
        if (sServerSocket != null) {
            try {
                sServerSocket.close();
            } catch (IOException ignored) {
            }
            sServerSocket = null;
        }
    }
}
