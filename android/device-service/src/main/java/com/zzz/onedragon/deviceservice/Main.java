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
            startSocketServer();
            System.out.println("ZZZ_DEVICE_SERVICE_READY displayId=" + sDisplayId + " port=" + sPort);
            System.out.flush();
            Looper.loop();
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        } finally {
            cleanup();
        }
    }

    private static void parseArgs(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            switch (args[i]) {
                case "--width" -> sWidth = Integer.parseInt(args[++i]);
                case "--height" -> sHeight = Integer.parseInt(args[++i]);
                case "--dpi" -> sDpi = Integer.parseInt(args[++i]);
                case "--port" -> sPort = Integer.parseInt(args[++i]);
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
                            Process tp = new ProcessBuilder(
                                    "input", "-d", String.valueOf(sDisplayId),
                                    "tap", String.valueOf(tx), String.valueOf(ty)
                            ).redirectErrorStream(true).start();
                            int code = tp.waitFor();
                            resp = code == 0 ? ("OK tapped " + tx + " " + ty + "\n") : ("ERR tap exit=" + code + "\n");
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid TAP or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("QUIT")) {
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
