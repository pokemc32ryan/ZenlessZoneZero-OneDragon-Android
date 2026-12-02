package com.zzz.onedragon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun AppSettingsDialog(
    workDir: String,
    appId: String,
    appName: String,
    onDismiss: () -> Unit,
    onLog: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var dataJson by remember { mutableStateOf<JSONObject?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch(Dispatchers.IO) {
            try {
                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("get_app_settings", workDir, appId).toString()
                val obj = JSONObject(raw)
                withContext(Dispatchers.Main) {
                    dataJson = obj
                    loading = false
                    errorMsg = null
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    loading = false
                    errorMsg = t.message ?: "載入失敗"
                }
            }
        }
    }

    LaunchedEffect(appId) { reload() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("$appName 設置", style = MaterialTheme.typography.titleMedium)
                        Text(appId, fontSize = 11.sp, color = Color.Gray)
                    }
                    TextButton(onClick = onDismiss) { Text("關閉") }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    errorMsg != null -> Text("錯誤: $errorMsg", color = MaterialTheme.colorScheme.error)
                    dataJson != null -> {
                        val obj = dataJson!!
                        val fields = obj.optJSONArray("fields") ?: JSONArray()
                        val plans = obj.optJSONArray("plans") ?: JSONArray()
                        val planOpts = obj.optJSONObject("plan_options")
                        val codes = obj.optJSONArray("codes") ?: JSONArray()

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (fields.length() == 0 && plans.length() == 0 && appId != "charge_plan" && appId != "redemption_code") {
                                Text("此應用無需額外參數設置，可直接執行。", color = Color.Gray, fontSize = 13.sp)
                            }

                            for (i in 0 until fields.length()) {
                                val f = fields.getJSONObject(i)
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
                                        scope.launch(Dispatchers.IO) {
                                            try {
                                                Python.getInstance().getModule("zzz_od.android_entry")
                                                    .callAttr("update_app_setting", workDir, appId, key, newValJson)
                                                onLog("[設置] $appId.$key = $newValJson")
                                                reload()
                                            } catch (t: Throwable) {
                                                onLog("[設置錯誤] ${t.message}")
                                            }
                                        }
                                    }
                                )
                            }

                            if (appId == "charge_plan" && planOpts != null) {
                                HorizontalDivider()
                                ChargePlanEditorSection(
                                    plans = plans,
                                    planOpts = planOpts,
                                    onAction = { action, payload ->
                                        scope.launch(Dispatchers.IO) {
                                            try {
                                                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                                                    .callAttr("charge_plan_action", workDir, action, payload).toString()
                                                val updated = JSONObject(raw)
                                                withContext(Dispatchers.Main) { dataJson = updated }
                                            } catch (t: Throwable) {
                                                onLog("[體力計畫錯誤] ${t.message}")
                                            }
                                        }
                                    }
                                )
                            }

                            if (appId == "notorious_hunt" && planOpts != null) {
                                HorizontalDivider()
                                NotoriousHuntEditorSection(
                                    plans = plans,
                                    planOpts = planOpts,
                                    onAction = { action, payload ->
                                        scope.launch(Dispatchers.IO) {
                                            try {
                                                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                                                    .callAttr("notorious_hunt_action", workDir, action, payload).toString()
                                                val updated = JSONObject(raw)
                                                withContext(Dispatchers.Main) { dataJson = updated }
                                            } catch (t: Throwable) {
                                                onLog("[惡名狩獵錯誤] ${t.message}")
                                            }
                                        }
                                    }
                                )
                            }

                            if (appId == "redemption_code") {
                                HorizontalDivider()
                                RedemptionCodeSection(
                                    codes = codes,
                                    onAction = { action, code ->
                                        scope.launch(Dispatchers.IO) {
                                            try {
                                                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                                                    .callAttr("redemption_code_action", workDir, action, code).toString()
                                                val updated = JSONObject(raw)
                                                withContext(Dispatchers.Main) { dataJson = updated }
                                            } catch (t: Throwable) {
                                                onLog("[兌換碼錯誤] ${t.message}")
                                            }
                                        }
                                    }
                                )
                            }

                            if (appId == "lost_void") {
                                HorizontalDivider()
                                LostVoidExtraSection(
                                    workDir = workDir,
                                    refreshTrigger = dataJson?.toString() ?: "",
                                    onReloadParent = { reload() },
                                    onLog = onLog
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FieldEditorRow(
    key: String,
    label: String = key,
    type: String,
    value: Any,
    choices: JSONArray,
    onSave: (String) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (type) {
                "bool" -> {
                    val checked = value as? Boolean ?: false
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(
                            checked = checked,
                            onCheckedChange = { onSave(if (it) "true" else "false") }
                        )
                    }
                }
                else -> {
                    Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    if (choices.length() > 0) {
                        var expanded by remember { mutableStateOf(false) }
                        val list = buildList {
                            for (i in 0 until choices.length()) add(choices.getString(i))
                        }
                        Box {
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { expanded = true }
                            ) {
                                Text(value.toString(), modifier = Modifier.weight(1f))
                                Text("▼")
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                list.forEach { opt ->
                                    DropdownMenuItem(
                                        text = { Text(opt) },
                                        onClick = {
                                            expanded = false
                                            onSave(JSONObject.quote(opt))
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        var text by remember(value) { mutableStateOf(value.toString()) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = text,
                                onValueChange = { text = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(onClick = {
                                val jsonVal = when (type) {
                                    "int" -> (text.toIntOrNull() ?: 0).toString()
                                    "float" -> (text.toDoubleOrNull() ?: 0.0).toString()
                                    else -> JSONObject.quote(text)
                                }
                                onSave(jsonVal)
                            }) { Text("儲存") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChargePlanEditorSection(
    plans: JSONArray,
    planOpts: JSONObject,
    onAction: (String, String) -> Unit
) {
    Text("體力刷本計畫列表 (${plans.length()})", style = MaterialTheme.typography.titleSmall)

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onAction("reset_runs", "{}") }) {
            Text("重置已刷次數")
        }
    }

    for (i in 0 until plans.length()) {
        val p = plans.getJSONObject(i)
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${p.getString("category_name")} · ${p.getString("mission_type_name")}", fontSize = 13.sp)
                    Text("${p.getString("mission_name")} (${p.getInt("run_times")}/${p.getInt("plan_times")}次) · 卡片:${p.getString("card_num")}", fontSize = 11.sp, color = Color.Gray)
                    Text("戰鬥: ${p.getString("auto_battle_config")}", fontSize = 11.sp, color = Color.Gray)
                }
                IconButton(onClick = { onAction("move_up", JSONObject().put("idx", i).toString()) }) { Text("↑") }
                IconButton(onClick = { onAction("delete", JSONObject().put("idx", i).toString()) }) { Text("✕") }
            }
        }
    }

    val cats = planOpts.optJSONArray("categories") ?: JSONArray()
    val typesByCat = planOpts.optJSONObject("types_by_cat") ?: JSONObject()
    val missionsByCatType = planOpts.optJSONObject("missions_by_cat_type") ?: JSONObject()
    val abConfigs = planOpts.optJSONArray("auto_battle_configs") ?: JSONArray()
    val cardNums = planOpts.optJSONArray("card_nums") ?: JSONArray()

    if (cats.length() > 0) {
        var selCat by remember { mutableStateOf(cats.getString(0)) }
        val availTypes = typesByCat.optJSONArray(selCat) ?: JSONArray()
        var selType by remember(selCat) {
            mutableStateOf(if (availTypes.length() > 0) availTypes.getString(0) else "")
        }
        val availMissions = missionsByCatType.optJSONArray("$selCat||$selType") ?: JSONArray()
        var selMission by remember(selCat, selType) {
            mutableStateOf(if (availMissions.length() > 0) availMissions.getString(0) else "")
        }
        var selCard by remember { mutableStateOf(if (cardNums.length() > 0) cardNums.getString(0) else "默认数量") }
        var selAb by remember { mutableStateOf(if (abConfigs.length() > 0) abConfigs.getString(0) else "全配队通用") }
        var timesText by remember { mutableStateOf("1") }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("新增體力計畫", style = MaterialTheme.typography.titleSmall)
                SimpleDropdown("分類", selCat, jsonArrToList(cats)) { selCat = it }
                if (availTypes.length() > 0) {
                    SimpleDropdown("類型", selType, jsonArrToList(availTypes)) { selType = it }
                }
                if (availMissions.length() > 0) {
                    SimpleDropdown("關卡", selMission, jsonArrToList(availMissions)) { selMission = it }
                }
                SimpleDropdown("卡片數量", selCard, jsonArrToList(cardNums)) { selCard = it }
                SimpleDropdown("自動戰鬥", selAb, jsonArrToList(abConfigs)) { selAb = it }
                OutlinedTextField(
                    value = timesText,
                    onValueChange = { timesText = it },
                    label = { Text("目標次數") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val payload = JSONObject()
                            .put("category_name", selCat)
                            .put("mission_type_name", selType)
                            .put("mission_name", selMission)
                            .put("card_num", selCard)
                            .put("auto_battle_config", selAb)
                            .put("plan_times", timesText.toIntOrNull() ?: 1)
                            .toString()
                        onAction("add", payload)
                    }
                ) { Text("+ 新增體力計畫") }
            }
        }
    }
}

@Composable
private fun NotoriousHuntEditorSection(
    plans: JSONArray,
    planOpts: JSONObject,
    onAction: (String, String) -> Unit
) {
    Text("惡名狩獵目標列表 (${plans.length()})", style = MaterialTheme.typography.titleSmall)

    OutlinedButton(onClick = { onAction("reset_runs", "{}") }) {
        Text("重置已打次數")
    }

    for (i in 0 until plans.length()) {
        val p = plans.getJSONObject(i)
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(p.getString("mission_type_name"), fontSize = 13.sp)
                    Text("${p.getString("level")} · BUFF:${p.optInt("notorious_hunt_buff_num", 1)} (${p.getInt("run_times")}/${p.getInt("plan_times")}次)", fontSize = 11.sp, color = Color.Gray)
                    Text("戰鬥: ${p.getString("auto_battle_config")}", fontSize = 11.sp, color = Color.Gray)
                }
                IconButton(onClick = { onAction("move_up", JSONObject().put("idx", i).toString()) }) { Text("↑") }
                IconButton(onClick = { onAction("delete", JSONObject().put("idx", i).toString()) }) { Text("✕") }
            }
        }
    }

    val missions = planOpts.optJSONArray("missions") ?: JSONArray()
    val levels = planOpts.optJSONArray("levels") ?: JSONArray()
    val buffs = planOpts.optJSONArray("buffs") ?: JSONArray()
    val abConfigs = planOpts.optJSONArray("auto_battle_configs") ?: JSONArray()

    if (missions.length() > 0) {
        var selMission by remember { mutableStateOf(missions.getString(0)) }
        var selLevel by remember { mutableStateOf(if (levels.length() > 0) levels.getString(0) else "默认等级") }
        var selBuff by remember { mutableStateOf(if (buffs.length() > 0) buffs.getString(0) else "1") }
        var selAb by remember { mutableStateOf(if (abConfigs.length() > 0) abConfigs.getString(0) else "全配队通用") }
        var timesText by remember { mutableStateOf("1") }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("新增惡名狩獵目標", style = MaterialTheme.typography.titleSmall)
                SimpleDropdown("目標 Boss", selMission, jsonArrToList(missions)) { selMission = it }
                SimpleDropdown("難度等級", selLevel, jsonArrToList(levels)) { selLevel = it }
                SimpleDropdown("鳴徽 BUFF", selBuff, jsonArrToList(buffs)) { selBuff = it }
                SimpleDropdown("自動戰鬥", selAb, jsonArrToList(abConfigs)) { selAb = it }
                OutlinedTextField(
                    value = timesText,
                    onValueChange = { timesText = it },
                    label = { Text("目標次數") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val payload = JSONObject()
                            .put("mission_type_name", selMission)
                            .put("level", selLevel)
                            .put("notorious_hunt_buff_num", selBuff.toIntOrNull() ?: 1)
                            .put("auto_battle_config", selAb)
                            .put("plan_times", timesText.toIntOrNull() ?: 1)
                            .toString()
                        onAction("add", payload)
                    }
                ) { Text("+ 新增狩獵目標") }
            }
        }
    }
}

@Composable
private fun RedemptionCodeSection(
    codes: JSONArray,
    onAction: (String, String) -> Unit
) {
    Text("兌換碼列表 (${codes.length()})", style = MaterialTheme.typography.titleSmall)
    var newCode by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = newCode,
            onValueChange = { newCode = it },
            label = { Text("輸入兌換碼") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        Button(onClick = {
            if (newCode.isNotBlank()) {
                onAction("add", newCode.trim())
                newCode = ""
            }
        }) { Text("新增") }
    }
    for (i in 0 until codes.length()) {
        val code = codes.getString(i)
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(code, fontSize = 13.sp)
                IconButton(onClick = { onAction("delete", code) }) { Text("✕") }
            }
        }
    }
}

@Composable
private fun SimpleDropdown(label: String, current: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { expanded = true }) {
            Text("$label: $current", modifier = Modifier.weight(1f))
            Text("▼")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(text = { Text(opt) }, onClick = { expanded = false; onSelect(opt) })
            }
        }
    }
}

private fun jsonArrToList(arr: JSONArray): List<String> = buildList {
    for (i in 0 until arr.length()) add(arr.getString(i))
}

@Composable
private fun LostVoidExtraSection(
    workDir: String,
    refreshTrigger: String,
    onReloadParent: () -> Unit,
    onLog: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<JSONObject?>(null) }

    fun runAction(action: String, payload: JSONObject = JSONObject(), reloadAfter: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            try {
                val raw = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("lost_void_action", workDir, action, payload.toString()).toString()
                val obj = JSONObject(raw)
                withContext(Dispatchers.Main) { state = obj }
                if (reloadAfter) onReloadParent()
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[迷失之地設置錯誤] ${t.message}") }
            }
        }
    }

    LaunchedEffect(workDir, refreshTrigger) { runAction("get_state") }

    val obj = state ?: return
    val recordSummary = obj.optString("record_summary", "")
    val cc = obj.optJSONObject("challenge")
    val autoBattleChoices = jsonArrToList(obj.optJSONArray("auto_battle_choices") ?: JSONArray())
    val periodBuffChoices = jsonArrToList(obj.optJSONArray("period_buff_choices") ?: JSONArray())

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("運行記錄", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Text(recordSummary, fontSize = 12.sp)
                }
                OutlinedButton(onClick = {
                    runAction("reset_record")
                    onLog("[迷失之地] 已重置運行記錄")
                }) { Text("重置記錄") }
            }
        }

        if (cc != null) {
            val modName = cc.optString("module_name", "")
            val autoBattle = cc.optString("auto_battle", "全配队通用")
            val artNew = cc.optBoolean("artifact_priority_new", false)
            val buffNo = cc.optString("period_buff_no", "")

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("挑戰配置細節：$modName", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    SimpleDropdown(
                        label = "自動戰鬥",
                        current = autoBattle,
                        options = autoBattleChoices,
                        onSelect = { sel ->
                            runAction(
                                "update_challenge",
                                JSONObject().put("module_name", modName).put("auto_battle", sel),
                                reloadAfter = true
                            )
                        }
                    )
                    SimpleDropdown(
                        label = "週期增益選擇",
                        current = buffNo,
                        options = periodBuffChoices,
                        onSelect = { sel ->
                            runAction(
                                "update_challenge",
                                JSONObject().put("module_name", modName).put("period_buff_no", sel),
                                reloadAfter = true
                            )
                        }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("優先選擇 NEW! 藏品", fontSize = 13.sp)
                        Switch(
                            checked = artNew,
                            onCheckedChange = { v ->
                                runAction(
                                    "update_challenge",
                                    JSONObject().put("module_name", modName).put("artifact_priority_new", v),
                                    reloadAfter = true
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
