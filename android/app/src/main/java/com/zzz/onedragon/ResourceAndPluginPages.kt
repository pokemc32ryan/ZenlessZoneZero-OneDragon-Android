package com.zzz.onedragon

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@Composable
fun ResourceManagementPage(
    workDirPath: String?,
    onLog: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var stateObj by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var downloadingKey by remember { mutableStateOf<String?>(null) }
    var proxyInput by remember { mutableStateOf("") }

    fun reload() {
        val dir = workDirPath ?: return
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { loading = true }
            try {
                val res = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("get_resource_state", dir).toString()
                val obj = JSONObject(res)
                val env = obj.getJSONObject("env")
                val pt = env.optString("proxy_type", "none")
                val addr = if (pt == "personal") env.optString("personal_proxy", "") else env.optString("gh_proxy_url", "")
                withContext(Dispatchers.Main) {
                    stateObj = obj
                    proxyInput = addr
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[資源管理錯誤] ${t.message}") }
            } finally {
                withContext(Dispatchers.Main) { loading = false }
            }
        }
    }

    fun updateSetting(payload: JSONObject) {
        val dir = workDirPath ?: return
        scope.launch(Dispatchers.IO) {
            try {
                val res = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("update_resource_setting", dir, payload.toString()).toString()
                val obj = JSONObject(res)
                val env = obj.getJSONObject("env")
                val pt = env.optString("proxy_type", "none")
                val addr = if (pt == "personal") env.optString("personal_proxy", "") else env.optString("gh_proxy_url", "")
                withContext(Dispatchers.Main) {
                    stateObj = obj
                    proxyInput = addr
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[資源設定錯誤] ${t.message}") }
            }
        }
    }

    LaunchedEffect(workDirPath) { reload() }

    val obj = stateObj
    if (obj == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator() else Text("載入資源資訊中…")
        }
        return
    }

    val env = obj.getJSONObject("env")
    val sourceOpts = env.optJSONArray("resource_source_options") ?: JSONArray()
    val curSource = env.optString("resource_source", "auto")
    val proxyType = env.optString("proxy_type", "none")
    val noConfirm = env.optBoolean("resource_download_no_confirm", false)
    val modelsArr = obj.getJSONArray("models")
    val modelItems = remember(modelsArr) {
        (0 until modelsArr.length()).map { modelsArr.getJSONObject(it) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("下載與代理設定", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        TextButton(onClick = { reload() }) { Text("重新整理") }
                    }
                    Text("資源下載源", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in 0 until sourceOpts.length()) {
                            val opt = sourceOpts.getJSONObject(i)
                            val v = opt.getString("value")
                            FilterChip(
                                selected = curSource == v,
                                onClick = { updateSetting(JSONObject().put("resource_source", v)) },
                                label = { Text(opt.getString("label"), fontSize = 12.sp) }
                            )
                        }
                    }
                    Text("網路代理", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("none" to "無代理", "ghproxy" to "免費 GHProxy", "personal" to "個人代理").forEach { (v, lbl) ->
                            FilterChip(
                                selected = proxyType == v,
                                onClick = { updateSetting(JSONObject().put("proxy_type", v)) },
                                label = { Text(lbl, fontSize = 12.sp) }
                            )
                        }
                    }
                    if (proxyType == "personal" || proxyType == "ghproxy") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = proxyInput,
                                onValueChange = { proxyInput = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text(if (proxyType == "personal") "個人代理 URL" else "GHProxy URL") }
                            )
                            Button(onClick = {
                                val key = if (proxyType == "personal") "personal_proxy" else "gh_proxy_url"
                                updateSetting(JSONObject().put(key, proxyInput.trim()))
                                onLog("[資源管理] 已儲存代理地址")
                            }) { Text("儲存") }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("自動下載缺失模型不彈窗", fontSize = 13.sp)
                        Switch(
                            checked = noConfirm,
                            onCheckedChange = { updateSetting(JSONObject().put("resource_download_no_confirm", it)) }
                        )
                    }
                }
            }
        }

        items(modelItems, key = { it.getString("config_key") }) { m ->
            val key = m.getString("config_key")
            val name = m.getString("display_name")
            val cur = m.getString("current")
            val installed = m.getBoolean("installed")
            val hasGpu = m.getBoolean("has_gpu")
            val gpuKey = m.optString("gpu_config_key", "")
            val useGpu = m.optBoolean("use_gpu", false)
            val opts = m.getJSONArray("options")
            var expanded by remember { mutableStateOf(false) }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(key, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            text = if (installed) "✔ 已就緒" else "⚠ 缺失",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (installed) Color(0xFF4FC3F7) else Color(0xFFFFB74D)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                onClick = { expanded = true }
                            ) {
                                Text(
                                    text = "版本：$cur",
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    maxLines = 2
                                )
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                for (i in 0 until opts.length()) {
                                    val optVal = opts.getString(i)
                                    DropdownMenuItem(
                                        text = { Text(optVal) },
                                        onClick = {
                                            expanded = false
                                            val payload = if (key == "ocr") {
                                                JSONObject().put("ocr", optVal)
                                            } else {
                                                JSONObject().put("model_key", key).put("model_value", optVal)
                                            }
                                            updateSetting(payload)
                                        }
                                    )
                                }
                            }
                        }

                        Button(
                            enabled = downloadingKey == null,
                            onClick = {
                                val dir = workDirPath ?: return@Button
                                downloadingKey = key
                                onLog("[資源管理] 開始下載 $name ($cur)…")
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        val res = JSONObject(
                                            Python.getInstance().getModule("zzz_od.android_entry")
                                                .callAttr("download_resource_model", dir, key).toString()
                                        )
                                        withContext(Dispatchers.Main) {
                                            onLog("[資源管理] ${res.optString("message")}")
                                        }
                                        reload()
                                    } catch (t: Throwable) {
                                        withContext(Dispatchers.Main) { onLog("[資源下載錯誤] ${t.message}") }
                                    } finally {
                                        withContext(Dispatchers.Main) { downloadingKey = null }
                                    }
                                }
                            }
                        ) {
                            Text(
                                if (downloadingKey == key) "下載中…"
                                else if (installed) "重新下載" else "下載"
                            )
                        }
                    }

                    if (hasGpu && gpuKey.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("GPU 加速 ($gpuKey)", fontSize = 12.sp)
                            Switch(
                                checked = useGpu,
                                onCheckedChange = { v ->
                                    val payload = if (key == "ocr") {
                                        JSONObject().put("ocr_use_gpu", v)
                                    } else {
                                        JSONObject().put("gpu_key", gpuKey).put("gpu_value", v)
                                    }
                                    updateSetting(payload)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PluginManagementPage(
    workDirPath: String?,
    onLog: (String) -> Unit,
    onPluginsChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subTab by remember { mutableIntStateOf(0) } // 0 = 已安裝, 1 = 插件商店
    var stateObj by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var deleteConfirmTarget by remember { mutableStateOf<Pair<String, String>?>(null) } // (dir_name, name)

    fun loadPlugins(forceMarket: Boolean = false) {
        val dir = workDirPath ?: return
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { loading = true }
            try {
                val res = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("get_plugins_state", dir, forceMarket).toString()
                val obj = JSONObject(res)
                withContext(Dispatchers.Main) { stateObj = obj }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[插件錯誤] ${t.message}") }
            } finally {
                withContext(Dispatchers.Main) { loading = false }
            }
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val dir = workDirPath ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val tmpFile = File(context.cacheDir, "import_plugin_${System.currentTimeMillis()}.zip")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmpFile.outputStream().use { output -> input.copyTo(output) }
                }
                val payload = JSONObject().put("zip_path", tmpFile.absolutePath).toString()
                val res = JSONObject(
                    Python.getInstance().getModule("zzz_od.android_entry")
                        .callAttr("plugin_action", dir, "import_zip", payload).toString()
                )
                tmpFile.delete()
                withContext(Dispatchers.Main) {
                    onLog("[插件] 匯入 ZIP: ${res.optString("message")}")
                }
                if (res.optBoolean("ok")) {
                    onPluginsChanged()
                    loadPlugins(false)
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[插件匯入錯誤] ${t.message}") }
            }
        }
    }

    LaunchedEffect(workDirPath) { loadPlugins(false) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = subTab == 0, onClick = { subTab = 0 }, label = { Text("已安裝插件") })
            FilterChip(selected = subTab == 1, onClick = { subTab = 1 }, label = { Text("插件商店") })
            Spacer(modifier = Modifier.weight(1f))
            if (subTab == 0) {
                TextButton(onClick = { zipPicker.launch("application/zip") }) { Text("匯入 ZIP") }
            }
            TextButton(onClick = { loadPlugins(forceMarket = subTab == 1) }) { Text("刷新") }
        }

        if (loading && stateObj == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return
        }

        val obj = stateObj ?: JSONObject()
        if (subTab == 0) {
            val arr = obj.optJSONArray("installed") ?: JSONArray()
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }
            if (list.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("尚未安裝任何插件", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.getString("app_id") + "_" + it.optString("dir_name") }) { item ->
                        val name = item.getString("name")
                        val ver = item.optString("version", "")
                        val author = item.optString("author", "")
                        val desc = item.optString("description", "")
                        val dirName = item.optString("dir_name", "")
                        val canDelete = item.optBoolean("can_delete", false)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("$name ${if (ver.isNotEmpty()) "v$ver" else ""}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    if (author.isNotEmpty()) Text("作者: $author", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (desc.isNotEmpty()) Text(desc, fontSize = 12.sp, maxLines = 2)
                                }
                                if (canDelete && dirName.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = { deleteConfirmTarget = dirName to name },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF5350))
                                    ) { Text("刪除") }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜尋插件名稱、作者或簡介…") }
            )
            val err = obj.optString("market_error", "")
            if (err.isNotEmpty()) {
                Text("商店載入失敗: $err", fontSize = 12.sp, color = Color(0xFFEF5350))
            }
            val arr = obj.optJSONArray("market") ?: JSONArray()
            val q = searchQuery.trim().lowercase()
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }.filter {
                q.isEmpty() ||
                    it.optString("name").lowercase().contains(q) ||
                    it.optString("author").lowercase().contains(q) ||
                    it.optString("description").lowercase().contains(q)
            }
            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list, key = { it.getString("plugin_id") }) { item ->
                    val pid = item.getString("plugin_id")
                    val name = item.getString("name")
                    val ver = item.optString("version", "")
                    val author = item.optString("author", "")
                    val desc = item.optString("description", "")
                    val dlUrl = item.optString("download_url", "")
                    val installed = item.optBoolean("installed", false)
                    val instVer = item.optString("installed_version", "")
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("$name ${if (ver.isNotEmpty()) "v$ver" else ""}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                if (author.isNotEmpty()) Text("作者: $author", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (desc.isNotEmpty()) Text(desc, fontSize = 12.sp, maxLines = 2)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                enabled = busyId == null && dlUrl.isNotEmpty(),
                                onClick = {
                                    val dir = workDirPath ?: return@Button
                                    busyId = pid
                                    onLog("[插件商店] 開始安裝 $name ($ver)…")
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val payload = JSONObject()
                                                .put("plugin_id", pid)
                                                .put("download_url", dlUrl)
                                                .toString()
                                            val res = JSONObject(
                                                Python.getInstance().getModule("zzz_od.android_entry")
                                                    .callAttr("plugin_action", dir, "install_market", payload).toString()
                                            )
                                            withContext(Dispatchers.Main) {
                                                onLog("[插件商店] ${res.optString("message")}")
                                            }
                                            if (res.optBoolean("ok")) {
                                                onPluginsChanged()
                                                loadPlugins(false)
                                            }
                                        } catch (t: Throwable) {
                                            withContext(Dispatchers.Main) { onLog("[插件安裝錯誤] ${t.message}") }
                                        } finally {
                                            withContext(Dispatchers.Main) { busyId = null }
                                        }
                                    }
                                }
                            ) {
                                Text(
                                    when {
                                        busyId == pid -> "安裝中…"
                                        installed && instVer == ver -> "重裝"
                                        installed -> "更新"
                                        else -> "安裝"
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteConfirmTarget?.let { (dirName, name) ->
        AlertDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = { Text("刪除插件") },
            text = { Text("確定要移除插件「$name」嗎？") },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirmTarget = null
                    val dir = workDirPath ?: return@TextButton
                    scope.launch(Dispatchers.IO) {
                        try {
                            val payload = JSONObject().put("dir_name", dirName).toString()
                            val res = JSONObject(
                                Python.getInstance().getModule("zzz_od.android_entry")
                                    .callAttr("plugin_action", dir, "delete", payload).toString()
                            )
                            withContext(Dispatchers.Main) {
                                onLog("[插件] 刪除 $name: ${res.optString("message")}")
                            }
                            if (res.optBoolean("ok")) {
                                onPluginsChanged()
                                loadPlugins(false)
                            }
                        } catch (t: Throwable) {
                            withContext(Dispatchers.Main) { onLog("[插件刪除錯誤] ${t.message}") }
                        }
                    }
                }) { Text("刪除", color = Color(0xFFEF5350)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTarget = null }) { Text("取消") }
            }
        )
    }
}
