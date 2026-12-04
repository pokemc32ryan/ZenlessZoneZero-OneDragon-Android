package com.zzz.onedragon

import android.content.Context
import android.graphics.Bitmap
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

object RootVirtualDisplayManager {
    private const val HOST = "127.0.0.1"
    private const val FRAME_PORT = 27016
    private const val INPUT_PORT = 27015
    private const val TMP_JAR = "/data/local/tmp/zzz-device-service.jar"

    fun checkRoot(): Boolean {
        return try {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor() == 0 && out.contains("uid=0")
        } catch (_: Exception) {
            false
        }
    }

    fun startService(context: Context): String {
        val localJar = File(context.filesDir, "zzz-device-service.jar")
        context.assets.open("zzz-device-service.jar").use { inp ->
            FileOutputStream(localJar).use { out -> inp.copyTo(out) }
        }

        // 若已啟動就直接回傳 PING 結果
        pingFrameService()?.let { return "已運行：$it" }

        val localSo = File(context.filesDir, "libuinput_gamepad.so")
        val nativeSo = File(context.applicationInfo.nativeLibraryDir, "libuinput_gamepad.so")
        if (nativeSo.exists()) {
            nativeSo.copyTo(localSo, overwrite = true)
        } else {
            java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { zip ->
                val entry = zip.getEntry("lib/arm64-v8a/libuinput_gamepad.so")
                    ?: zip.getEntry("lib/armeabi-v7a/libuinput_gamepad.so")
                if (entry != null) {
                    zip.getInputStream(entry).use { inp ->
                        FileOutputStream(localSo).use { out -> inp.copyTo(out) }
                    }
                }
            }
        }

        val cmd = """
            cp '${localJar.absolutePath}' '$TMP_JAR' &&
            chmod 644 '$TMP_JAR' &&
            ( [ -f '${localSo.absolutePath}' ] && cp '${localSo.absolutePath}' '/data/local/tmp/libuinput_gamepad.so' && chmod 755 '/data/local/tmp/libuinput_gamepad.so' || true ) &&
            nohup env CLASSPATH='$TMP_JAR' app_process / com.zzz.onedragon.deviceservice.Main --width 1920 --height 1080 --dpi 320 --port $FRAME_PORT --lib-dir '/data/local/tmp' >/data/local/tmp/zzz_ds.log 2>&1 </dev/null &
        """.trimIndent()

        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        p.waitFor()

        repeat(25) {
            Thread.sleep(200)
            pingFrameService()?.let { return it }
        }
        val logTail = try {
            ProcessBuilder("su", "-c", "cat /data/local/tmp/zzz_ds.log 2>/dev/null | tail -n 10")
                .redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        } catch (_: Exception) { "" }
        return "ERR timeout: $logTail"
    }

    fun stopService(): String {
        return sendLine(FRAME_PORT, "QUIT") ?: "已停止"
    }

    fun pingFrameService(): String? {
        val resp = sendLine(FRAME_PORT, "PING") ?: return null
        return if (resp.startsWith("OK")) resp else null
    }

    fun pingGamepad(): String? {
        return sendLine(FRAME_PORT, "GP_PING")
    }

    fun pingInputServer(): String? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, INPUT_PORT), 1200)
                s.soTimeout = 1500
                val br = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val greeting = br.readLine() ?: return null
                if (!greeting.startsWith("READY")) return "異常握手: $greeting"
                s.getOutputStream().write("state\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()
                br.readLine()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun launchGame(packageName: String): String {
        return sendLine(FRAME_PORT, "LAUNCH $packageName") ?: "ERR 虛擬螢幕服務未連線"
    }

    fun sendClick(x1920: Int, y1080: Int): Boolean {
        // 若 pc_ui=0（例如啟動/登入畫面），使用 VirtualDisplay 原生觸控 TAP；否則使用 27015 滑鼠點擊
        val inpState = pingInputServer()
        if (inpState == null || inpState.contains("pc_ui=0")) {
            val tapResp = sendLine(FRAME_PORT, "TAP $x1920 $y1080")
            if (tapResp != null && tapResp.startsWith("OK")) return true
        }
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, INPUT_PORT), 1000)
                s.soTimeout = 1500
                val br = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val greeting = br.readLine() ?: return false
                if (!greeting.startsWith("READY")) return false
                val out = s.getOutputStream()
                out.write("pos $x1920 $y1080\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
                br.readLine()
                out.write("click left 100\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
                br.readLine()?.startsWith("OK") == true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchPreviewBitmap(): Bitmap? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, FRAME_PORT), 1500)
                s.soTimeout = 3000
                s.getOutputStream().write("FRAME\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()

                val dis = DataInputStream(s.getInputStream())
                val hdr = ByteArray(12)
                dis.readFully(hdr)
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                val w = bb.int
                val h = bb.int
                val len = bb.int
                if (w <= 0 || h <= 0 || len < w * h * 4) return null

                val rgba = ByteArray(len)
                dis.readFully(rgba)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
                Bitmap.createScaledBitmap(bmp, 640, 360, true).also {
                    if (it !== bmp) bmp.recycle()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private val gpExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var gpSocket: Socket? = null
    private var gpOut: java.io.OutputStream? = null
    private var gpIn: BufferedReader? = null
    private var gpLastActiveMs: Long = 0L

    fun sendGamepadState(
        buttons: Int,
        hatX: Int,
        hatY: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
    ) {
        val anyActive = (buttons != 0 || hatX != 0 || hatY != 0 || lx != 0 || ly != 0 || rx != 0 || ry != 0 || lt != 0 || rt != 0)
        val cmd = "GP $buttons $hatX $hatY $lx $ly $rx $ry $lt $rt\n"
        gpExecutor.execute {
            val now = android.os.SystemClock.uptimeMillis()
            if (!anyActive && gpLastActiveMs > 0L) {
                val elapsed = now - gpLastActiveMs
                if (elapsed in 0L..99L) {
                    try { Thread.sleep(100L - elapsed) } catch (_: InterruptedException) {}
                }
            }
            repeat(2) { attempt ->
                try {
                    val s = gpSocket?.takeIf { !it.isClosed && it.isConnected } ?: Socket().also { sock ->
                        sock.connect(InetSocketAddress(HOST, FRAME_PORT), 1000)
                        sock.soTimeout = 1500
                        sock.tcpNoDelay = true
                        gpSocket = sock
                        gpOut = sock.getOutputStream()
                        gpIn = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    }
                    gpOut!!.write(cmd.toByteArray(StandardCharsets.UTF_8))
                    gpOut!!.flush()
                    gpIn!!.readLine()
                    if (anyActive) gpLastActiveMs = android.os.SystemClock.uptimeMillis()
                    return@execute
                } catch (e: Exception) {
                    android.util.Log.e("ZZZ_VGP", "gp err attempt=$attempt: ${e.message}", e)
                    try { gpSocket?.close() } catch (_: Exception) {}
                    gpSocket = null
                    gpOut = null
                    gpIn = null
                    if (attempt == 1) return@execute
                }
            }
        }
    }

    private fun sendLine(port: Int, line: String): String? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, port), 1500)
                s.soTimeout = 3000
                s.getOutputStream().write("$line\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()
                BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine()
            }
        } catch (_: Exception) {
            null
        }
    }
}
