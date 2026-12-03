package com.zzz.onedragon

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class VKey(val label: String, val code: String, val weight: Float = 1f)

@Composable
fun VirtualKeyboardPanel(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(true) }
    var comboMode by remember { mutableStateOf(false) }
    var ctrlHeld by remember { mutableStateOf(false) }
    var shiftHeld by remember { mutableStateOf(false) }
    var altHeld by remember { mutableStateOf(false) }
    var metaHeld by remember { mutableStateOf(false) }

    fun releaseModifiers() {
        if (ctrlHeld) { RootVirtualDisplayManager.sendInputKey("lctrl", "release"); ctrlHeld = false }
        if (shiftHeld) { RootVirtualDisplayManager.sendInputKey("lshift", "release"); shiftHeld = false }
        if (altHeld) { RootVirtualDisplayManager.sendInputKey("lalt", "release"); altHeld = false }
        if (metaHeld) { RootVirtualDisplayManager.sendInputKey("lmeta", "release"); metaHeld = false }
    }

    fun toggleModifier(code: String, current: Boolean, set: (Boolean) -> Unit) {
        val next = !current
        set(next)
        RootVirtualDisplayManager.sendInputKey(code, if (next) "press" else "release")
    }

    fun onKeyState(code: String, pressed: Boolean) {
        if (code.isEmpty()) return
        if (pressed) {
            RootVirtualDisplayManager.sendInputKey(code, "press")
        } else {
            RootVirtualDisplayManager.sendInputKey(code, "release")
            if (!comboMode) releaseModifiers()
        }
    }

    val rows = remember {
        listOf(
            listOf(
                VKey("- _", "-"), VKey("= +", "="), VKey("[ {", "["), VKey("] }", "]"), VKey("\\ |", "\\"),
                VKey("; :", ";"), VKey("' \"", "'"), VKey(", <", ","), VKey(". >", "."), VKey("/ ?", "/"),
                VKey("Esc", "esc", 1.25f), VKey("Tab", "tab", 1.25f), VKey("~ `", "`", 1.25f),
                VKey("PrtScr", "prtscr", 1.25f), VKey("ScrLK", "scrlk", 1.25f), VKey("Pause", "pause", 1.25f)
            ),
            listOf(
                VKey("1", "1"), VKey("2", "2"), VKey("3", "3"), VKey("4", "4"), VKey("5", "5"),
                VKey("6", "6"), VKey("7", "7"), VKey("8", "8"), VKey("9", "9"), VKey("0", "0"),
                VKey("F1", "f1", 1.875f), VKey("F2", "f2", 1.875f), VKey("F3", "f3", 1.875f),
                VKey("Ins", "ins", 1.25f), VKey("Home", "home", 1.25f), VKey("PgUp", "pgup", 1.25f)
            ),
            listOf(
                VKey("Q", "q"), VKey("W", "w"), VKey("E", "e"), VKey("R", "r"), VKey("T", "t"),
                VKey("Y", "y"), VKey("U", "u"), VKey("I", "i"), VKey("O", "o"), VKey("P", "p"),
                VKey("F4", "f4", 1.875f), VKey("F5", "f5", 1.875f), VKey("F6", "f6", 1.875f),
                VKey("Del", "del", 1.25f), VKey("End", "end", 1.25f), VKey("PgDn", "pgdn", 1.25f)
            ),
            listOf(
                VKey("A", "a"), VKey("S", "s"), VKey("D", "d"), VKey("F", "f"), VKey("G", "g"),
                VKey("H", "h"), VKey("J", "j"), VKey("K", "k"), VKey("L", "l"), VKey("⌫", "backspace"),
                VKey("F7", "f7", 1.875f), VKey("F8", "f8", 1.875f), VKey("F9", "f9", 1.875f),
                VKey("Caps", "caps", 1.25f), VKey("▲", "up", 1.25f), VKey("", "", 1.25f)
            ),
            listOf(
                VKey("Z", "z"), VKey("X", "x"), VKey("C", "c"), VKey("V", "v"), VKey("B", "b"),
                VKey("N", "n"), VKey("M", "m"), VKey("Space", "space", 1.5f), VKey("Enter", "enter", 1.5f),
                VKey("F10", "f10", 1.875f), VKey("F11", "f11", 1.875f), VKey("F12", "f12", 1.875f),
                VKey("◀", "left", 1.25f), VKey("▼", "down", 1.25f), VKey("▶", "right", 1.25f)
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF14151A))
            .border(1.dp, Color(0xFF2D303C), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("虛擬鍵盤", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE4E6EE))
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.height(28.dp)) {
                Text(if (expanded) "收起" else "展開", fontSize = 11.sp)
            }
        }

        if (!expanded) return@Column

        // Top modifier bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable {
                    comboMode = !comboMode
                    if (!comboMode) releaseModifiers()
                }.padding(end = 4.dp)
            ) {
                Checkbox(
                    checked = comboMode,
                    onCheckedChange = {
                        comboMode = it
                        if (!it) releaseModifiers()
                    },
                    modifier = Modifier.height(24.dp).width(24.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("組合鍵", fontSize = 10.sp, color = Color(0xFFDDE0EA))
            }
            ModKey("Control", ctrlHeld) { toggleModifier("lctrl", ctrlHeld) { ctrlHeld = it } }
            ModKey("Shift", shiftHeld) { toggleModifier("lshift", shiftHeld) { shiftHeld = it } }
            ModKey("Alt", altHeld) { toggleModifier("lalt", altHeld) { altHeld = it } }
            ModKey("⌘", metaHeld) { toggleModifier("lmeta", metaHeld) { metaHeld = it } }
        }

        // Main 5-row keyboard grid
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                row.forEach { k ->
                    if (k.code.isEmpty()) {
                        Spacer(modifier = Modifier.weight(k.weight))
                    } else {
                        KeyCap(
                            label = k.label,
                            modifier = Modifier.weight(k.weight),
                            onPressChange = { pressed -> onKeyState(k.code, pressed) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModKey(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) Color(0xFF4C63B6) else Color(0xFF23252E))
            .border(1.dp, Color(0xFF3A3D4A), RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 10.sp, color = Color.White, maxLines = 1)
    }
}

@Composable
private fun KeyCap(
    label: String,
    modifier: Modifier = Modifier,
    onPressChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (pressed) Color(0xFF4A5066) else Color(0xFF22242C))
            .border(1.dp, Color(0xFF343744), RoundedCornerShape(4.dp))
            .pointerInput(label) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Press -> { pressed = true; onPressChange(true) }
                            PointerEventType.Release, PointerEventType.Exit -> {
                                if (pressed) { pressed = false; onPressChange(false) }
                            }
                            else -> {}
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (label.length > 3) 8.sp else 10.sp,
            color = Color(0xFFE8EAF2),
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}
