package com.zzz.onedragon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val GP_BTN_A = 1 shl 0
private const val GP_BTN_B = 1 shl 1
private const val GP_BTN_X = 1 shl 2
private const val GP_BTN_Y = 1 shl 3
private const val GP_BTN_L1 = 1 shl 4
private const val GP_BTN_R1 = 1 shl 5
private const val GP_BTN_SELECT = 1 shl 6
private const val GP_BTN_START = 1 shl 7
private const val GP_BTN_L3 = 1 shl 8
private const val GP_BTN_R3 = 1 shl 9

@Composable
fun VirtualGamepadPanel(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(true) }
    var buttons by remember { mutableIntStateOf(0) }
    var hatX by remember { mutableIntStateOf(0) }
    var hatY by remember { mutableIntStateOf(0) }
    var lxNorm by remember { mutableFloatStateOf(0f) }
    var lyNorm by remember { mutableFloatStateOf(0f) }
    var rxNorm by remember { mutableFloatStateOf(0f) }
    var ryNorm by remember { mutableFloatStateOf(0f) }
    var ltVal by remember { mutableFloatStateOf(0f) }
    var rtVal by remember { mutableFloatStateOf(0f) }

    fun emit() {
        RootVirtualDisplayManager.sendGamepadState(
            buttons = buttons,
            hatX = hatX,
            hatY = hatY,
            lx = (lxNorm * 32767f).roundToInt().coerceIn(-32767, 32767),
            ly = (lyNorm * 32767f).roundToInt().coerceIn(-32767, 32767),
            rx = (rxNorm * 32767f).roundToInt().coerceIn(-32767, 32767),
            ry = (ryNorm * 32767f).roundToInt().coerceIn(-32767, 32767),
            lt = ltVal.roundToInt().coerceIn(0, 255),
            rt = rtVal.roundToInt().coerceIn(0, 255),
        )
    }

    fun setBtn(mask: Int, pressed: Boolean) {
        val next = if (pressed) (buttons or mask) else (buttons and mask.inv())
        if (next != buttons) {
            buttons = next
            emit()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1D202A))
            .border(1.dp, Color(0xFF33384A), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("虛擬手柄", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE4E6EE))
            Text(
                text = if (expanded) "收起" else "展開",
                fontSize = 12.sp,
                color = Color(0xFF9C8CFF),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        if (!expanded) return@Column

        // L2 / R2 sliders
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TriggerSlider(
                label = "L2",
                value = ltVal,
                onValueChange = { ltVal = it; emit() },
                onValueChangeFinished = { ltVal = 0f; emit() },
                modifier = Modifier.weight(1f)
            )
            TriggerSlider(
                label = "R2",
                value = rtVal,
                onValueChange = { rtVal = it; emit() },
                onValueChangeFinished = { rtVal = 0f; emit() },
                modifier = Modifier.weight(1f)
            )
        }

        // Middle controls: D-pad | L1/R1 Select/Start L3/R3 | Y/X/B/A
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // D-pad
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PadRoundButton("▲", 34.dp, isPressed = hatY == -1) { p ->
                    hatY = if (p) -1 else 0; emit()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    PadRoundButton("◀", 34.dp, isPressed = hatX == -1) { p ->
                        hatX = if (p) -1 else 0; emit()
                    }
                    PadRoundButton("▶", 34.dp, isPressed = hatX == 1) { p ->
                        hatX = if (p) 1 else 0; emit()
                    }
                }
                PadRoundButton("▼", 34.dp, isPressed = hatY == 1) { p ->
                    hatY = if (p) 1 else 0; emit()
                }
            }

            // Center L1/R1, select/start, L3/R3
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PadPillButton("L1", (buttons and GP_BTN_L1) != 0) { setBtn(GP_BTN_L1, it) }
                    PadPillButton("R1", (buttons and GP_BTN_R1) != 0) { setBtn(GP_BTN_R1, it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PadPillButton("select", (buttons and GP_BTN_SELECT) != 0) { setBtn(GP_BTN_SELECT, it) }
                    PadPillButton("start", (buttons and GP_BTN_START) != 0) { setBtn(GP_BTN_START, it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PadPillButton("L3", (buttons and GP_BTN_L3) != 0) { setBtn(GP_BTN_L3, it) }
                    PadPillButton("R3", (buttons and GP_BTN_R3) != 0) { setBtn(GP_BTN_R3, it) }
                }
            }

            // Face buttons Y / X / B / A
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PadRoundButton("Y", 34.dp, (buttons and GP_BTN_Y) != 0) { setBtn(GP_BTN_Y, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    PadRoundButton("X", 34.dp, (buttons and GP_BTN_X) != 0) { setBtn(GP_BTN_X, it) }
                    PadRoundButton("B", 34.dp, (buttons and GP_BTN_B) != 0) { setBtn(GP_BTN_B, it) }
                }
                PadRoundButton("A", 34.dp, (buttons and GP_BTN_A) != 0) { setBtn(GP_BTN_A, it) }
            }
        }

        // Bottom dual analog sticks
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnalogStick(
                xNorm = lxNorm,
                yNorm = lyNorm,
                onMove = { x, y -> lxNorm = x; lyNorm = y; emit() }
            )
            AnalogStick(
                xNorm = rxNorm,
                yNorm = ryNorm,
                onMove = { x, y -> rxNorm = x; ryNorm = y; emit() }
            )
        }
    }
}

@Composable
private fun TriggerSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(label, fontSize = 11.sp, color = Color(0xFFD0D4E0))
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..255f,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF9C8CFF),
                activeTrackColor = Color(0xFF7B6CE6),
                inactiveTrackColor = Color(0xFF343848)
            ),
            modifier = Modifier.height(24.dp)
        )
        Text("${value.roundToInt()}", fontSize = 11.sp, color = Color(0xFFAAB0C0))
    }
}

@Composable
private fun PadRoundButton(
    label: String,
    size: Dp,
    isPressed: Boolean,
    onPressChange: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (isPressed) Color(0xFF535B75) else Color(0xFF323646))
            .border(1.dp, Color(0xFF555B70), CircleShape)
            .pointerInput(label) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Press -> onPressChange(true)
                            PointerEventType.Release, PointerEventType.Exit -> onPressChange(false)
                            else -> {}
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
    }
}

@Composable
private fun PadPillButton(
    label: String,
    isPressed: Boolean,
    onPressChange: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .width(56.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isPressed) Color(0xFF535B75) else Color(0xFF323646))
            .border(1.dp, Color(0xFF555B70), RoundedCornerShape(14.dp))
            .pointerInput(label) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Press -> onPressChange(true)
                            PointerEventType.Release, PointerEventType.Exit -> onPressChange(false)
                            else -> {}
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White)
    }
}

@Composable
private fun AnalogStick(
    xNorm: Float,
    yNorm: Float,
    onMove: (Float, Float) -> Unit
) {
    val sizeDp = 96.dp
    val radiusPx = with(LocalDensity.current) { (sizeDp / 2).toPx() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(sizeDp)
                .pointerInput(Unit) {
                    var offset = Offset.Zero
                    detectDragGestures(
                        onDragStart = { start ->
                            offset = Offset(start.x - radiusPx, start.y - radiusPx)
                            val dist = hypot(offset.x, offset.y).coerceAtLeast(1f)
                            val clamped = if (dist > radiusPx) offset * (radiusPx / dist) else offset
                            onMove((clamped.x / radiusPx).coerceIn(-1f, 1f), (clamped.y / radiusPx).coerceIn(-1f, 1f))
                        },
                        onDragEnd = {
                            offset = Offset.Zero
                            onMove(0f, 0f)
                        },
                        onDragCancel = {
                            offset = Offset.Zero
                            onMove(0f, 0f)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            offset += dragAmount
                            val dist = hypot(offset.x, offset.y).coerceAtLeast(1f)
                            val clamped = if (dist > radiusPx) offset * (radiusPx / dist) else offset
                            onMove((clamped.x / radiusPx).coerceIn(-1f, 1f), (clamped.y / radiusPx).coerceIn(-1f, 1f))
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.size(sizeDp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = Color(0xFF343846), radius = radiusPx)
                drawCircle(
                    color = Color(0xFF565C70),
                    radius = radiusPx,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                )
                val knob = Offset(
                    center.x + xNorm * (radiusPx * 0.72f),
                    center.y + yNorm * (radiusPx * 0.72f)
                )
                drawCircle(color = Color(0xFFD5D8E0), radius = 8.dp.toPx(), center = knob)
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = String.format("X %.2f  Y %.2f", xNorm, yNorm),
            fontSize = 10.sp,
            color = Color(0xFFB5BAC8)
        )
    }
}
