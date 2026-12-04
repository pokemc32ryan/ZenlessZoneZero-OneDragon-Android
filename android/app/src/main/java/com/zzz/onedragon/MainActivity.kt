package com.zzz.onedragon

import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chaquo.python.Python
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class OneDragonAppItem(
    val appId: String,
    val appName: String,
    val enabled: Boolean,
    val runStatus: Int = 0,
    val hasSettings: Boolean = false
)

data class SingleAppItem(
    val appId: String,
    val appName: String,
    val defaultGroup: Boolean,
    val hasSettings: Boolean = false
)

data class InstanceItem(
    val idx: Int,
    val name: String,
    val active: Boolean
)

class MainActivity : ComponentActivity() {
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val src = event.source
        if ((src and android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD
            || (src and android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK
            || android.view.KeyEvent.isGamepadButton(event.keyCode)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val autoSelfTest = intent?.getBooleanExtra("self_test", false) == true
        val auditEndpoints = intent?.getBooleanExtra("audit_endpoints", false) == true
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                OneDragonMainApp(this, autoSelfTest, auditEndpoints)
            }
        }
    }
}

private object TaskRuntimeState {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var isRunning by mutableStateOf(false)
    var isPaused by mutableStateOf(false)
    var runningLabel by mutableStateOf("")
    var logs by mutableStateOf("準備就緒。\n")
}

@Composable
fun OneDragonMainApp(
    activity: ComponentActivity,
    autoSelfTest: Boolean = false,
    auditEndpoints: Boolean = false
) {
    val scope = rememberCoroutineScope()
    var currentTab by remember { mutableIntStateOf(0) }

    var hasRoot by remember { mutableStateOf<Boolean?>(null) }
    var vdStatus by remember { mutableStateOf("未啟動") }
    var inputStatus by remember { mutableStateOf("未連線 (27015)") }
    var selectedPkg by remember { mutableStateOf("com.HoYoverse.Nap") }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    var workDirPath by remember { mutableStateOf<String?>(null) }
    var oneDragonApps by remember { mutableStateOf<List<OneDragonAppItem>>(emptyList()) }
    var standaloneApps by remember { mutableStateOf<List<SingleAppItem>>(emptyList()) }
    var dailyApps by remember { mutableStateOf<List<SingleAppItem>>(emptyList()) }

    var instances by remember { mutableStateOf<List<InstanceItem>>(emptyList()) }
    var gameRegion by remember { mutableStateOf("os") }
    var controlMode by remember { mutableStateOf("gamepad") }

    var isRunningTask by remember { mutableStateOf(TaskRuntimeState.isRunning) }
    var isPausedTask by remember { mutableStateOf(TaskRuntimeState.isPaused) }
    var runningLabel by remember { mutableStateOf(TaskRuntimeState.runningLabel) }
    var logs by remember { mutableStateOf(TaskRuntimeState.logs) }
    var snackMsg by remember { mutableStateOf<String?>(null) }

    var livePreviewEnabled by remember { mutableStateOf(true) }
    var singleAppLoop by remember { mutableStateOf(false) }
    var editingApp by remember { mutableStateOf<Pair<String, String>?>(null) }
    var gameSettings by remember { mutableStateOf<JSONArray>(JSONArray()) }

    fun appendLog(msg: String) {
        val next = TaskRuntimeState.logs + msg + "\n"
        val trimmed = if (next.length > 16000) next.takeLast(12000) else next
        TaskRuntimeState.logs = trimmed
        logs = trimmed
    }

    suspend fun loadPythonData(workDir: String) {
        val py = Python.getInstance()
        val mod = py.getModule("zzz_od.android_entry")

        val odJson = JSONArray(mod.callAttr("get_one_dragon_apps", workDir).toString())
        val odList = buildList {
            for (i in 0 until odJson.length()) {
                val o = odJson.getJSONObject(i)
                add(OneDragonAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("enabled"), o.optInt("run_status", 0), o.optBoolean("has_settings", false)))
            }
        }

        val allObj = JSONObject(mod.callAttr("get_all_apps", workDir).toString())
        val stArr = allObj.getJSONArray("standalone")
        val stList = buildList {
            for (i in 0 until stArr.length()) {
                val o = stArr.getJSONObject(i)
                add(SingleAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("default_group"), o.optBoolean("has_settings", false)))
            }
        }
        val dyArr = allObj.getJSONArray("daily")
        val dyList = buildList {
            for (i in 0 until dyArr.length()) {
                val o = dyArr.getJSONObject(i)
                add(SingleAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("default_group"), o.optBoolean("has_settings", false)))
            }
        }

        val cfgObj = JSONObject(mod.callAttr("get_settings", workDir).toString())
        val instArr = cfgObj.getJSONArray("instances")
        val instList = buildList {
            for (i in 0 until instArr.length()) {
                val o = instArr.getJSONObject(i)
                add(InstanceItem(o.getInt("idx"), o.getString("name"), o.getBoolean("active")))
            }
        }
        val region = cfgObj.optString("game_region", "os")
        val cMode = cfgObj.optString("control_mode", "gamepad")
        val gsArr = JSONArray(mod.callAttr("get_game_settings", workDir).toString())

        withContext(Dispatchers.Main) {
            oneDragonApps = odList
            standaloneApps = stList
            dailyApps = dyList
            instances = instList
            gameRegion = region
            controlMode = cMode
            gameSettings = gsArr
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val rootOk = RootVirtualDisplayManager.checkRoot()
            val vd = RootVirtualDisplayManager.pingFrameService()
            val gp = RootVirtualDisplayManager.pingGamepad() ?: "未就緒"
            val inp = RootVirtualDisplayManager.pingInputServer() ?: "未連線"
            withContext(Dispatchers.Main) {
                hasRoot = rootOk
                vdStatus = vd ?: "未啟動"
                inputStatus = "手把:$gp / 鍵鼠:$inp"
                appendLog("Root 權限: ${if (rootOk) "已取得" else "未取得"}")
            }
            try {
                val dir = AssetExtractor.ensureExtracted(activity)
                withContext(Dispatchers.Main) { workDirPath = dir.absolutePath }
                loadPythonData(dir.absolutePath)
                withContext(Dispatchers.Main) { appendLog("OneDragon 引擎初始化完成") }
                if (auditEndpoints) {
                    val auditJson = Python.getInstance().getModule("zzz_od.android_entry")
                        .callAttr("audit_all_endpoints", dir.absolutePath).toString()
                    java.io.File(activity.filesDir, "audit_report.json").writeText(auditJson)
                    Log.i("ZZZAudit", "ZZZ_AUDIT_DONE: $auditJson")
                }
                if (autoSelfTest) {
                    val reportJson = Python.getInstance().getModule("zzz_od.android_entry")
                        .callAttr("self_test_all", dir.absolutePath).toString()
                    java.io.File(activity.filesDir, "self_test_report.json").writeText(reportJson)
                    Log.i("ZZZSelfTest", "ZZZ_SELF_TEST_DONE")
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { appendLog("[初始化警告] ${t.message}") }
            }
        }
    }

    // 即時輪詢 Python 日誌與運行狀態 (避免 Activity 重建或切背景後按鈕消失)
    LaunchedEffect(workDirPath) {
        if (workDirPath == null) return@LaunchedEffect
        while (true) {
            delay(800)
            val (newLines, runState) = withContext(Dispatchers.IO) {
                val mod = Python.getInstance().getModule("zzz_od.android_entry")
                val lines = try {
                    val raw = mod.callAttr("poll_logs").toString()
                    val arr = JSONArray(raw)
                    buildList {
                        for (i in 0 until arr.length()) add(arr.getString(i))
                    }
                } catch (_: Throwable) {
                    emptyList()
                }
                val stateObj = try {
                    JSONObject(mod.callAttr("get_run_state").toString())
                } catch (_: Throwable) {
                    null
                }
                lines to stateObj
            }
            if (newLines.isNotEmpty()) {
                appendLog(newLines.joinToString("\n"))
            }
            if (runState != null) {
                val pyRunning = runState.optBoolean("running", false)
                val pyPaused = runState.optBoolean("paused", false)
                val pyLabel = runState.optString("label", "")
                TaskRuntimeState.isRunning = pyRunning
                TaskRuntimeState.isPaused = pyPaused
                if (pyLabel.isNotEmpty()) TaskRuntimeState.runningLabel = pyLabel
                isRunningTask = pyRunning
                isPausedTask = pyPaused
                runningLabel = TaskRuntimeState.runningLabel
            }
        }
    }

    // 即時動態預覽 (在虛擬螢幕分頁自動以 ~6 FPS 更新畫面)
    LaunchedEffect(currentTab, livePreviewEnabled) {
        if (currentTab != 0 || !livePreviewEnabled) return@LaunchedEffect
        while (true) {
            val bmp = withContext(Dispatchers.IO) {
                RootVirtualDisplayManager.fetchPreviewBitmap()
            }
            if (bmp != null) {
                previewBmp = bmp
            }
            delay(160)
        }
    }

    // 任務執行期間及結束後更新一條龍各項目狀態圖示 (✔ / ✘)
    LaunchedEffect(isRunningTask, workDirPath) {
        val dir = workDirPath ?: return@LaunchedEffect
        if (!isRunningTask) {
            withContext(Dispatchers.IO) {
                try { loadPythonData(dir) } catch (_: Throwable) {}
            }
            return@LaunchedEffect
        }
        while (isRunningTask) {
            withContext(Dispatchers.IO) {
                try { loadPythonData(dir) } catch (_: Throwable) {}
            }
            delay(1500)
        }
    }

    fun runTask(label: String, block: (String) -> String) {
        val dir = workDirPath
        if (dir == null) {
            snackMsg = "資源尚未解壓完成，請稍候"
            return
        }
        TaskRuntimeState.isRunning = true
        TaskRuntimeState.isPaused = false
        TaskRuntimeState.runningLabel = label
        isRunningTask = true
        isPausedTask = false
        runningLabel = label
        appendLog("▶ 開始執行：$label")
        OneDragonForegroundService.start(activity, label)
        TaskRuntimeState.appScope.launch {
            try {
                val res = block(dir)
                withContext(Dispatchers.Main) {
                    appendLog("✔ 完成 [$label]: $res")
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    appendLog("✘ 失敗 [$label]: ${t.message}")
                }
            } finally {
                OneDragonForegroundService.stop(activity)
                withContext(Dispatchers.Main) {
                    TaskRuntimeState.isRunning = false
                    TaskRuntimeState.isPaused = false
                    TaskRuntimeState.runningLabel = ""
                    isRunningTask = false
                    isPausedTask = false
                    runningLabel = ""
                }
            }
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Text("🖥️", fontSize = 18.sp) },
                    label = { Text("虛擬螢幕", maxLines = 1) }
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = { currentTab = 1 },
                    icon = { Text("🐉", fontSize = 18.sp) },
                    label = { Text("一條龍", maxLines = 1) }
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = { currentTab = 2 },
                    icon = { Text("📜", fontSize = 18.sp) },
                    label = { Text("委託助手", maxLines = 1, fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = currentTab == 3,
                    onClick = { currentTab = 3 },
                    icon = { Text("🧩", fontSize = 18.sp) },
                    label = { Text("單獨應用", maxLines = 1, fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = currentTab == 4,
                    onClick = { currentTab = 4 },
                    icon = { Text("⚙️", fontSize = 18.sp) },
                    label = { Text("更多/設定", maxLines = 1, fontSize = 11.sp) }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text("絕區零一條龍 Android", style = MaterialTheme.typography.titleLarge)

            if (isRunningTask) {
                Spacer(Modifier.height(6.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isPausedTask) "⏸ 已暫停：$runningLabel" else "▶ 執行中：$runningLabel",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        val res = JSONObject(
                                            Python.getInstance().getModule("zzz_od.android_entry")
                                                .callAttr("toggle_pause_resume").toString()
                                        )
                                        val paused = res.optBoolean("paused", false)
                                        withContext(Dispatchers.Main) {
                                            TaskRuntimeState.isPaused = paused
                                            isPausedTask = paused
                                        }
                                    } catch (_: Throwable) {}
                                }
                            }
                        ) { Text(if (isPausedTask) "繼續 (F9)" else "暫停 (F9)", fontSize = 12.sp) }
                        Button(
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        Python.getInstance().getModule("zzz_od.android_entry").callAttr("stop_current")
                                    } catch (_: Throwable) {}
                                }
                            }
                        ) { Text("停止 (F10)", fontSize = 12.sp, color = Color.White) }
                    }
                }
            }

            snackMsg?.let { msg ->
                AssistChip(
                    onClick = { snackMsg = null },
                    label = { Text(msg) }
                )
            }

            Spacer(Modifier.height(8.dp))

            when (currentTab) {
                0 -> VirtualDisplayTab(
                    hasRoot = hasRoot,
                    vdStatus = vdStatus,
                    inputStatus = inputStatus,
                    selectedPkg = selectedPkg,
                    previewBmp = previewBmp,
                    livePreviewEnabled = livePreviewEnabled,
                    logs = logs,
                    onClearLogs = {
                        TaskRuntimeState.logs = ""
                        logs = ""
                    },
                    onToggleLivePreview = { livePreviewEnabled = !livePreviewEnabled },
                    onTapPreview = { x1920, y1080 ->
                        scope.launch(Dispatchers.IO) {
                            val ok = RootVirtualDisplayManager.sendClick(x1920, y1080)
                            withContext(Dispatchers.Main) {
                                appendLog("[預覽點擊] ($x1920, $y1080) -> ${if (ok) "OK" else "失敗"}")
                            }
                        }
                    },
                    onSelectPkg = { selectedPkg = it },
                    onStartVd = {
                        scope.launch(Dispatchers.IO) {
                            val res = RootVirtualDisplayManager.startService(activity)
                            withContext(Dispatchers.Main) {
                                vdStatus = res
                                appendLog("[虛擬螢幕] $res")
                            }
                        }
                    },
                    onStopVd = {
                        scope.launch(Dispatchers.IO) {
                            val res = RootVirtualDisplayManager.stopService()
                            withContext(Dispatchers.Main) {
                                vdStatus = "已停止"
                                previewBmp = null
                                appendLog("[虛擬螢幕] $res")
                            }
                        }
                    },
                    onLaunchGame = {
                        scope.launch(Dispatchers.IO) {
                            val res = RootVirtualDisplayManager.launchGame(selectedPkg)
                            withContext(Dispatchers.Main) { appendLog("[啟動遊戲] $res") }
                        }
                    },
                    onRefreshPreview = {
                        scope.launch(Dispatchers.IO) {
                            val vd = RootVirtualDisplayManager.pingFrameService() ?: "未連線"
                            val gp = RootVirtualDisplayManager.pingGamepad() ?: "未就緒"
                            val inp = RootVirtualDisplayManager.pingInputServer() ?: "未連線"
                            val bmp = RootVirtualDisplayManager.fetchPreviewBitmap()
                            val pyConn = try {
                                Python.getInstance().getModule("zzz_od.android_entry").callAttr("test_connection").toString()
                            } catch (e: Throwable) {
                                e.message ?: "error"
                            }
                            withContext(Dispatchers.Main) {
                                vdStatus = vd
                                inputStatus = "手把:$gp / 鍵鼠:$inp"
                                if (bmp != null) previewBmp = bmp
                                appendLog("[連線檢查] $pyConn")
                            }
                        }
                    }
                )

                1 -> OneDragonTab(
                    apps = oneDragonApps,
                    isRunning = isRunningTask,
                    onToggle = { appId, enabled ->
                        val dir = workDirPath ?: return@OneDragonTab
                        oneDragonApps = oneDragonApps.map {
                            if (it.appId == appId) it.copy(enabled = enabled) else it
                        }
                        scope.launch(Dispatchers.IO) {
                            try {
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("set_one_dragon_app_enabled", dir, appId, enabled)
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onMoveUp = { appId ->
                        val dir = workDirPath ?: return@OneDragonTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                val res = Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("move_one_dragon_app_up", dir, appId).toString()
                                val arr = JSONArray(res)
                                val list = buildList {
                                    for (i in 0 until arr.length()) {
                                        val o = arr.getJSONObject(i)
                                        add(OneDragonAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("enabled"), o.optInt("run_status", 0), o.optBoolean("has_settings", false)))
                                    }
                                }
                                withContext(Dispatchers.Main) { oneDragonApps = list }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[排序錯誤] ${t.message}") }
                            }
                        }
                    },
                    onOpenSettings = { item -> editingApp = item.appId to item.appName },
                    onRunAll = {
                        runTask("一條龍日常") { dir ->
                            Python.getInstance().getModule("zzz_od.android_entry")
                                .callAttr("run_one_dragon", dir).toString()
                        }
                    }
                )

                2 -> CommissionAssistantTab(
                    workDir = workDirPath,
                    isRunning = isRunningTask,
                    onRun = {
                        runTask("委託助手") { dir ->
                            Python.getInstance().getModule("zzz_od.android_entry")
                                .callAttr("run_app", dir, "commission_assistant", false).toString()
                        }
                    },
                    onStop = {
                        scope.launch(Dispatchers.IO) {
                            try {
                                Python.getInstance().getModule("zzz_od.android_entry").callAttr("stop_current")
                            } catch (_: Throwable) {}
                        }
                    },
                    onLog = { appendLog(it) }
                )

                3 -> SingleAppsTab(
                    standaloneApps = standaloneApps.filter { it.appId != "commission_assistant" },
                    dailyApps = dailyApps,
                    isRunning = isRunningTask,
                    loopEnabled = singleAppLoop,
                    onToggleLoop = { singleAppLoop = it },
                    onOpenSettings = { item -> editingApp = item.appId to item.appName },
                    onRunApp = { item ->
                        runTask(if (singleAppLoop) "${item.appName}(循環)" else item.appName) { dir ->
                            Python.getInstance().getModule("zzz_od.android_entry")
                                .callAttr("run_app", dir, item.appId, singleAppLoop).toString()
                        }
                    }
                )

                4 -> SettingsAndLogsTab(
                    workDirPath = workDirPath,
                    instances = instances,
                    gameRegion = gameRegion,
                    controlMode = controlMode,
                    gameSettings = gameSettings,
                    logs = logs,
                    onSelectControlMode = { mode ->
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        controlMode = mode
                        scope.launch(Dispatchers.IO) {
                            try {
                                val payload = JSONObject().put("control_mode", mode).toString()
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_settings", dir, payload)
                                withContext(Dispatchers.Main) { appendLog("[設定] 已切換控制模式為 $mode") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onSelectRegion = { region ->
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        gameRegion = region
                        scope.launch(Dispatchers.IO) {
                            try {
                                val payload = JSONObject().put("game_region", region).toString()
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_settings", dir, payload)
                                withContext(Dispatchers.Main) { appendLog("[設定] 已切換區服為 $region") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onSelectInstance = { idx ->
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                val payload = JSONObject().put("instance_idx", idx).toString()
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_settings", dir, payload)
                                loadPythonData(dir)
                                withContext(Dispatchers.Main) { appendLog("[設定] 已切換實例 $idx") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onCreateInstance = {
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                val payload = JSONObject().put("create_instance", true).toString()
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_settings", dir, payload)
                                loadPythonData(dir)
                                withContext(Dispatchers.Main) { appendLog("[設定] 已新增帳號實例") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onDeleteInstance = { idx ->
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                val payload = JSONObject().put("delete_instance_idx", idx).toString()
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_settings", dir, payload)
                                loadPythonData(dir)
                                withContext(Dispatchers.Main) { appendLog("[設定] 已刪除實例 $idx") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onUpdateGameSetting = { key, valueJson ->
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("update_game_setting", dir, key, valueJson)
                                loadPythonData(dir)
                                withContext(Dispatchers.Main) { appendLog("[遊戲設定] $key = $valueJson") }
                            } catch (t: Throwable) {
                                withContext(Dispatchers.Main) { appendLog("[遊戲設定錯誤] ${t.message}") }
                            }
                        }
                    },
                    onRefreshApps = {
                        val dir = workDirPath ?: return@SettingsAndLogsTab
                        scope.launch(Dispatchers.IO) {
                            try {
                                loadPythonData(dir)
                            } catch (_: Throwable) {}
                        }
                    },
                    onLog = { appendLog(it) },
                    onClearLogs = {
                        TaskRuntimeState.logs = ""
                        logs = ""
                    }
                )
            }

            val editTarget = editingApp
            val dir = workDirPath
            if (editTarget != null && dir != null) {
                AppSettingsDialog(
                    workDir = dir,
                    appId = editTarget.first,
                    appName = editTarget.second,
                    onDismiss = { editingApp = null },
                    onLog = { appendLog(it) }
                )
            }
        }
    }
}

@Composable
private fun VirtualDisplayTab(
    hasRoot: Boolean?,
    vdStatus: String,
    inputStatus: String,
    selectedPkg: String,
    previewBmp: Bitmap?,
    livePreviewEnabled: Boolean,
    logs: String,
    onClearLogs: () -> Unit,
    onToggleLivePreview: () -> Unit,
    onTapPreview: (Int, Int) -> Unit,
    onSelectPkg: (String) -> Unit,
    onStartVd: () -> Unit,
    onStopVd: () -> Unit,
    onLaunchGame: () -> Unit,
    onRefreshPreview: () -> Unit
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Root 權限: ${when (hasRoot) { true -> "已取得"; false -> "未取得"; null -> "檢查中..." }}", fontSize = 13.sp)
                Text("虛擬螢幕 (27016): $vdStatus", fontSize = 13.sp)
                Text("鍵鼠控制 (27015): $inputStatus", fontSize = 13.sp)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedPkg == "com.HoYoverse.Nap",
                onClick = { onSelectPkg("com.HoYoverse.Nap") },
                label = { Text("國際服 (HoYoverse)", maxLines = 1) }
            )
            FilterChip(
                selected = selectedPkg == "com.miHoYo.Nap",
                onClick = { onSelectPkg("com.miHoYo.Nap") },
                label = { Text("陸服 (miHoYo)", maxLines = 1) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("背景虛擬螢幕即時預覽 (~6 FPS)", fontSize = 12.sp, color = Color.Gray)
            Switch(checked = livePreviewEnabled, onCheckedChange = { onToggleLivePreview() })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(modifier = Modifier.weight(1f), onClick = onStartVd) { Text("1. 啟動虛擬螢幕") }
            Button(modifier = Modifier.weight(1f), onClick = onLaunchGame) { Text("2. 背景啟動絕區零") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(modifier = Modifier.weight(1f), onClick = onRefreshPreview) { Text("3. 檢查連線 & 刷新") }
            OutlinedButton(modifier = Modifier.weight(1f), onClick = onStopVd) { Text("停止虛擬螢幕") }
        }

        if (previewBmp != null) {
            Image(
                bitmap = previewBmp.asImageBitmap(),
                contentDescription = "VirtualDisplay Preview",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black)
                    .onSizeChanged { boxSize = it }
                    .pointerInput(boxSize) {
                        detectTapGestures { offset ->
                            if (boxSize.width > 0 && boxSize.height > 0) {
                                val x1920 = (offset.x / boxSize.width * 1920f).toInt().coerceIn(0, 1919)
                                val y1080 = (offset.y / boxSize.height * 1080f).toInt().coerceIn(0, 1079)
                                onTapPreview(x1920, y1080)
                            }
                        }
                    }
            )
            Text("提示：預覽畫面即時更新，可直接點擊預覽畫面操作背景遊戲", fontSize = 11.sp, color = Color.Gray)
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF161616)),
                contentAlignment = Alignment.Center
            ) {
                Text("啟動虛擬螢幕並開啟遊戲後，此處將即時顯示背景畫面", color = Color.Gray, fontSize = 12.sp)
            }
        }

        var logsExpanded by remember { mutableStateOf(true) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("即時運行日誌", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { logsExpanded = !logsExpanded }) {
                    Text(if (logsExpanded) "收起" else "展開")
                }
                TextButton(onClick = onClearLogs) { Text("清空") }
            }
        }

        if (logsExpanded) {
            val logScrollState = rememberScrollState()
            LaunchedEffect(logs) {
                logScrollState.animateScrollTo(logScrollState.maxValue)
            }
            Text(
                text = logs,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(Color(0xFF121212))
                    .padding(8.dp)
                    .verticalScroll(logScrollState)
            )
        }

        VirtualGamepadPanel()
    }
}

@Composable
private fun OneDragonTab(
    apps: List<OneDragonAppItem>,
    isRunning: Boolean,
    onToggle: (String, Boolean) -> Unit,
    onMoveUp: (String) -> Unit,
    onOpenSettings: (OneDragonAppItem) -> Unit,
    onRunAll: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !isRunning,
            onClick = onRunAll
        ) {
            Text(if (isRunning) "任務運行中..." else "執行已勾選的一條龍日常 (${apps.count { it.enabled }}/${apps.size})")
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(apps, key = { it.appId }) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = item.enabled,
                            onCheckedChange = { onToggle(item.appId, it) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.appName, fontSize = 14.sp)
                            Text(item.appId, fontSize = 11.sp, color = Color.Gray)
                        }
                        when (item.runStatus) {
                            1 -> Text("✔", color = Color(0xFF4FC3F7), fontSize = 18.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            2 -> Text("✘", color = Color(0xFFEF5350), fontSize = 18.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            3 -> Text("●", color = Color(0xFFFFCA28), fontSize = 16.sp, modifier = Modifier.padding(horizontal = 4.dp))
                        }
                        if (item.hasSettings) {
                            IconButton(onClick = { onOpenSettings(item) }) {
                                Text("⚙️", fontSize = 16.sp)
                            }
                        }
                        IconButton(onClick = { onMoveUp(item.appId) }) {
                            Text("↑", fontSize = 16.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommissionAssistantTab(
    workDir: String?,
    isRunning: Boolean,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onLog: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var fields by remember { mutableStateOf<JSONArray?>(null) }

    fun reload() {
        val dir = workDir ?: return
        scope.launch(Dispatchers.IO) {
            try {
                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("get_app_settings", dir, "commission_assistant").toString()
                val arr = JSONObject(raw).optJSONArray("fields") ?: JSONArray()
                withContext(Dispatchers.Main) { fields = arr }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[委託助手載入錯誤] ${t.message}") }
            }
        }
    }

    LaunchedEffect(workDir) { reload() }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                modifier = Modifier.weight(1f),
                enabled = !isRunning && workDir != null,
                onClick = onRun
            ) { Text(if (isRunning) "運行中..." else "開始委託助手") }
            if (isRunning) {
                FilledTonalButton(onClick = onStop) { Text("停止") }
            }
        }

        val arr = fields
        if (arr == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (i in 0 until arr.length()) {
                    val f = arr.getJSONObject(i)
                    val key = f.getString("key")
                    val label = f.optString("label", key)
                    val type = f.getString("type")
                    val choices = f.optJSONArray("choices") ?: JSONArray()
                    FieldEditorRow(
                        key = key,
                        label = label,
                        type = type,
                        value = f.get("value"),
                        choices = choices,
                        onSave = { newValJson ->
                            val dir = workDir ?: return@FieldEditorRow
                            scope.launch(Dispatchers.IO) {
                                try {
                                    Python.getInstance().getModule("zzz_od.android_entry")
                                        .callAttr("update_app_setting", dir, "commission_assistant", key, newValJson)
                                    onLog("[委託助手] $key = $newValJson")
                                    reload()
                                } catch (t: Throwable) {
                                    onLog("[委託助手錯誤] ${t.message}")
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleAppsTab(
    standaloneApps: List<SingleAppItem>,
    dailyApps: List<SingleAppItem>,
    isRunning: Boolean,
    loopEnabled: Boolean,
    onToggleLoop: (Boolean) -> Unit,
    onOpenSettings: (SingleAppItem) -> Unit,
    onRunApp: (SingleAppItem) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("循環執行單個應用", fontSize = 14.sp)
                    Text("開啟後將重複執行所選應用，直到手動停止", fontSize = 11.sp, color = Color.Gray)
                }
                Switch(checked = loopEnabled, onCheckedChange = onToggleLoop)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text("獨立功能 / 助手（自動戰鬥、閃避助手、刮刮卡等）", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            items(standaloneApps, key = { "st_${it.appId}" }) { item ->
                SingleAppRow(item, isRunning, onOpenSettings, onRunApp)
            }
            item {
                Spacer(Modifier.height(6.dp))
                Text("單獨執行日常模組", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            items(dailyApps, key = { "dy_${it.appId}" }) { item ->
                SingleAppRow(item, isRunning, onOpenSettings, onRunApp)
            }
        }
    }
}

@Composable
private fun SingleAppRow(
    item: SingleAppItem,
    isRunning: Boolean,
    onOpenSettings: (SingleAppItem) -> Unit,
    onRunApp: (SingleAppItem) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.appName, fontSize = 14.sp)
                Text(item.appId, fontSize = 11.sp, color = Color.Gray)
            }
            if (item.hasSettings) {
                IconButton(onClick = { onOpenSettings(item) }) {
                    Text("⚙️", fontSize = 16.sp)
                }
            }
            FilledTonalButton(
                enabled = !isRunning,
                onClick = { onRunApp(item) }
            ) {
                Text("執行")
            }
        }
    }
}

@Composable
private fun SettingsAndLogsTab(
    workDirPath: String?,
    instances: List<InstanceItem>,
    gameRegion: String,
    controlMode: String,
    gameSettings: JSONArray,
    logs: String,
    onSelectControlMode: (String) -> Unit,
    onSelectRegion: (String) -> Unit,
    onSelectInstance: (Int) -> Unit,
    onCreateInstance: () -> Unit,
    onDeleteInstance: (Int) -> Unit,
    onUpdateGameSetting: (String, String) -> Unit,
    onRefreshApps: () -> Unit,
    onLog: (String) -> Unit,
    onClearLogs: () -> Unit
) {
    var subPage by remember { mutableIntStateOf(0) } // 0=設定, 1=資源管理, 2=插件, 3=日誌
    var showGameKeys by remember { mutableStateOf(false) }
    var deleteConfirmInst by remember { mutableStateOf<InstanceItem?>(null) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TabRow(selectedTabIndex = subPage) {
            listOf("設定", "資源管理", "插件", "日誌").forEachIndexed { idx, title ->
                Tab(
                    selected = subPage == idx,
                    onClick = { subPage = idx },
                    text = { Text(title, fontSize = 12.sp, maxLines = 1) }
                )
            }
        }

        when (subPage) {
            0 -> Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("控制模式 (免注入手把 / LSPosed 鍵鼠)", fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("gamepad" to "純 Root 手把 (免注入)", "socket" to "LSPosed 鍵鼠").forEach { (code, label) ->
                                FilterChip(
                                    selected = controlMode == code,
                                    onClick = { onSelectControlMode(code) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Text("遊戲區服 (game_region)", fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("os" to "國際服", "cn" to "官服", "cnb" to "B服").forEach { (code, label) ->
                                FilterChip(
                                    selected = gameRegion == code,
                                    onClick = { onSelectRegion(code) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("帳號實例 (${instances.size})", fontSize = 13.sp)
                            TextButton(onClick = onCreateInstance) { Text("+ 新增實例") }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            instances.forEach { inst ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = inst.active,
                                        onClick = { onSelectInstance(inst.idx) },
                                        label = { Text("${inst.idx}: ${inst.name}") },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (instances.size > 1) {
                                        TextButton(
                                            onClick = { deleteConfirmInst = inst },
                                            colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFEF5350))
                                        ) { Text("刪除") }
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { showGameKeys = true }
                        ) {
                            Text("遊戲按鍵 / 轉向靈敏度設定 (${gameSettings.length()})")
                        }
                    }
                }
            }

            1 -> Box(modifier = Modifier.fillMaxSize()) {
                ResourceManagementPage(workDirPath = workDirPath, onLog = onLog)
            }

            2 -> Box(modifier = Modifier.fillMaxSize()) {
                PluginManagementPage(
                    workDirPath = workDirPath,
                    onLog = onLog,
                    onPluginsChanged = onRefreshApps
                )
            }

            else -> Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                var logsExpanded by remember { mutableStateOf(true) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("即時運行日誌", fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { logsExpanded = !logsExpanded }) {
                            Text(if (logsExpanded) "收起" else "展開")
                        }
                        TextButton(onClick = onClearLogs) { Text("清空") }
                    }
                }

                if (logsExpanded) {
                    val scrollState = rememberScrollState()
                    LaunchedEffect(logs) {
                        scrollState.animateScrollTo(scrollState.maxValue)
                    }
                    Text(
                        text = logs,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(Color(0xFF121212))
                            .padding(8.dp)
                            .verticalScroll(scrollState)
                    )
                }

                VirtualGamepadPanel()
            }
        }

        deleteConfirmInst?.let { inst ->
            AlertDialog(
                onDismissRequest = { deleteConfirmInst = null },
                title = { Text("刪除帳號實例") },
                text = { Text("確定要刪除實例「${inst.idx}: ${inst.name}」嗎？該實例的設定資料夾將會一併移除。") },
                confirmButton = {
                    TextButton(onClick = {
                        deleteConfirmInst = null
                        onDeleteInstance(inst.idx)
                    }) { Text("刪除", color = Color(0xFFEF5350)) }
                },
                dismissButton = {
                    TextButton(onClick = { deleteConfirmInst = null }) { Text("取消") }
                }
            )
        }

        if (showGameKeys) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showGameKeys = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.82f),
                    shape = MaterialTheme.shapes.large,
                    tonalElevation = 6.dp
                ) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("遊戲按鍵 / 轉向靈敏度設定", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { showGameKeys = false }) { Text("關閉") }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Column(
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            for (i in 0 until gameSettings.length()) {
                                val gs = gameSettings.getJSONObject(i)
                                val k = gs.getString("key")
                                val lbl = gs.optString("label", k)
                                val t = gs.getString("type")
                                key(k) {
                                    FieldEditorRow(
                                        key = k,
                                        label = lbl,
                                        type = t,
                                        value = gs.get("value"),
                                        choices = JSONArray(),
                                        onSave = { jv -> onUpdateGameSetting(k, jv) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
