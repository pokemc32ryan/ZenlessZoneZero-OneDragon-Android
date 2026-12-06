from __future__ import annotations

import os
import socket
import struct
import threading
import time
from collections.abc import Callable
from typing import TYPE_CHECKING

import numpy as np
from cv2.typing import MatLike

from one_dragon.base.controller.gamepad_input import GamepadSide, GamepadState, normalize_gamepad_key
from one_dragon.base.geometry.point import Point
from one_dragon.utils import cv2_utils
from one_dragon.utils.log_utils import log
from zzz_od.const import game_const
from zzz_od.controller.macos_battle_input_guard import MacBattleInputScope
from zzz_od.controller.zzz_pc_controller import ZPcController

if TYPE_CHECKING:
    from one_dragon.base.controller.drag_timing import DragTiming
    from zzz_od.config.game_config import GameConfig


# uinput_gamepad.cpp bitmask constants
BTN_A = 1 << 0
BTN_B = 1 << 1
BTN_X = 1 << 2
BTN_Y = 1 << 3
BTN_LB = 1 << 4
BTN_RB = 1 << 5
BTN_BACK = 1 << 6
BTN_START = 1 << 7
BTN_LS = 1 << 8
BTN_RS = 1 << 9
BTN_MODE = 1 << 10

_STICK_MAX = 32767

_NORM_TO_BUTTON: dict[str, int] = {
    'south': BTN_A,
    'east': BTN_B,
    'west': BTN_X,
    'north': BTN_Y,
    'left_shoulder': BTN_LB,
    'right_shoulder': BTN_RB,
    'back': BTN_BACK,
    'start': BTN_START,
    'left_stick_click': BTN_LS,
    'right_stick_click': BTN_RS,
    'guide': BTN_MODE,
}

_NORM_TO_DPAD: dict[str, tuple[int, int]] = {
    'dpad_up': (0, -1),
    'dpad_down': (0, 1),
    'dpad_left': (-1, 0),
    'dpad_right': (1, 0),
}

_NORM_TO_STICK_DIR: dict[str, tuple[str, str]] = {
    'left_stick_up': ('left', 'w'),
    'left_stick_down': ('left', 's'),
    'left_stick_left': ('left', 'a'),
    'left_stick_right': ('left', 'd'),
    'right_stick_up': ('right', 'w'),
    'right_stick_down': ('right', 's'),
    'right_stick_left': ('right', 'a'),
    'right_stick_right': ('right', 'd'),
}

# 舊鍵鼠名稱備援映射（當業務流程尚未完全走 gamepad_key 時使用）
_LEGACY_KEY_MAP: dict[str, str] = {
    'mouse_left': 'west',
    'left': 'west',
    'j': 'west',
    'shift': 'south',
    'lshift': 'south',
    'mouse_right': 'south',
    'right': 'south',
    'f': 'south',
    'e': 'north',
    'q': 'right_trigger',
    'space': 'right_shoulder',
    'c': 'left_shoulder',
    'r': 'right_shoulder',
    'mouse_middle': 'right_stick_click',
    'middle': 'right_stick_click',
    'esc': 'east',
    'escape': 'east',
    'm': 'dpad_right',
    'tab': 'left_trigger',
    'w': 'left_stick_up',
    's': 'left_stick_down',
    'a': 'left_stick_left',
    'd': 'left_stick_right',
}


class _AndroidGamepadProxy:
    """提供與 OjdGamepadClient 相容的介面，供 operation/gamepad 模組呼叫。"""

    def __init__(self, owner: AndroidGamepadController) -> None:
        self._owner = owner
        self.key_press_time = 0.06
        self.combo_press_time = 0.08

    @property
    def is_connected(self) -> bool:
        return True

    @property
    def state(self) -> GamepadState:
        return self._owner.gamepad_state

    @property
    def last_error(self) -> str | None:
        return None

    def connect(self) -> None:
        self._owner.init_game_win()

    def reset(self) -> None:
        self._owner.reset_gamepad()

    def tap(self, key: str) -> None:
        self._owner.btn_tap(key, duration=self.key_press_time)

    def press(self, key: str, press_time: float | None = None) -> None:
        self._owner.btn_press(key, press_time=press_time)

    def release(self, key: str) -> None:
        self._owner.btn_release(key)

    def tap_combo(self, keys: list[str]) -> None:
        self._owner.tap_combo(keys, hold=self.combo_press_time)

    def set_stick(self, stick: GamepadSide, x: float, y: float, press_time: float | None = None) -> None:
        self._owner.set_gamepad_stick(stick, x, y, press_time=press_time)

    def set_trigger(self, trigger: str, value: float, press_time: float | None = None) -> None:
        key = 'left_trigger' if trigger == 'left' else 'right_trigger'
        if value > 0:
            self._owner.btn_press(key, press_time=press_time)
        else:
            self._owner.btn_release(key)


class AndroidGamepadController(ZPcController):
    """純 Root 零注入 Android 手把控制器：
    - 畫面擷取與彈窗觸控點擊/滑動：127.0.0.1:27016 (device-service VirtualDisplay)
    - 遊戲操作與手把選單導航：127.0.0.1:27016 `GP` 指令 -> /dev/uinput Xbox 360 手把
    """

    def __init__(
        self,
        game_config: GameConfig,
        screenshot_method: str = 'android_virtual_display',
        standard_width: int = 1920,
        standard_height: int = 1080,
        frame_host: str = '127.0.0.1',
        frame_port: int = 27016,
    ):
        ZPcController.__init__(
            self,
            game_config=game_config,
            screenshot_method=screenshot_method,
            standard_width=standard_width,
            standard_height=standard_height,
            keyboard_mouse_controller=None,
        )
        self._host = frame_host
        self._port = int(os.environ.get('ZZZ_FRAME_PORT', frame_port))

        self._sock: socket.socket | None = None
        self._sock_lock = threading.Lock()
        self._gp_lock = threading.Lock()
        self._last_pos = Point(standard_width // 2, standard_height // 2)

        self.action_keys: dict[str, str] = game_config.get_action_keys('xbox')
        self.gamepad_action_keys: dict[str, list[str]] = game_config.get_gamepad_action_keys('xbox')
        self.gamepad = _AndroidGamepadProxy(self)
        self._battle_input_scope: MacBattleInputScope | None = None
        self.turn_distance_per_second: float = 800.0
        self.turn_degrees_per_second: float = 120.0
        self.turn_stick_amplitude: float = 1.0

        # 目前虛擬手把狀態
        self._buttons = 0
        self._lx = 0
        self._ly = 0
        self._rx = 0
        self._ry = 0
        self._lt = 0
        self._rt = 0
        self._hatx = 0
        self._haty = 0
        self._dpad_dirs: set[str] = set()
        self._left_dirs: set[str] = set()
        self._right_dirs: set[str] = set()

    @property
    def is_game_window_ready(self) -> bool:
        return True

    @property
    def battle_input_blocked(self) -> bool:
        scope = self._battle_input_scope
        return scope is not None and scope.blocked

    @property
    def gamepad_state(self) -> GamepadState:
        with self._gp_lock:
            return GamepadState(
                left_stick=(self._lx / _STICK_MAX, self._ly / _STICK_MAX),
                right_stick=(self._rx / _STICK_MAX, self._ry / _STICK_MAX),
                left_trigger=self._lt / 255.0,
                right_trigger=self._rt / 255.0,
            )

    def begin_battle_input_scope(self, hud_check: Callable[[MatLike], bool]) -> None:
        self._battle_input_scope = MacBattleInputScope(hud_check)

    def refresh_battle_input_scope(self) -> bool:
        scope = self._battle_input_scope
        if scope is None:
            return True
        img = self.get_screenshot()
        if img is None:
            return False
        return scope.refresh(img)

    def end_battle_input_scope(self) -> None:
        self._battle_input_scope = None
        self.reset_gamepad()

    def reset_input(self) -> None:
        self.is_moving = False
        self.reset_gamepad()

    def pause_input(self) -> None:
        self.is_moving = False
        self.reset_gamepad()

    def resume_input(self) -> None:
        self.reset_gamepad()

    def cleanup_after_app_shutdown(self) -> None:
        self._battle_input_scope = None
        self.is_moving = False
        self.reset_gamepad()

    def init_game_win(self) -> bool:
        resp = self._send_cmd('GP_PING')
        if not resp.startswith('OK'):
            log.warning('27016 GP_PING 回應異常: %s', resp)
        return True

    def init_before_context_run(self) -> bool:
        self.action_keys = self.game_config.get_action_keys('xbox')
        self.gamepad_action_keys = self.game_config.get_gamepad_action_keys('xbox')
        return self.init_game_win()

    def enable_keyboard(self):
        self.action_keys = self.game_config.get_action_keys('xbox')

    def enable_xbox(self) -> None:
        self.action_keys = self.game_config.get_action_keys('xbox')
        self.gamepad_action_keys = self.game_config.get_gamepad_action_keys('xbox')

    def enable_foreground_mode(self) -> None:
        self.enable_xbox()

    def reset_gamepad(self) -> None:
        with self._gp_lock:
            self._buttons = 0
            self._lx = 0
            self._ly = 0
            self._rx = 0
            self._ry = 0
            self._lt = 0
            self._rt = 0
            self._hatx = 0
            self._haty = 0
            self._dpad_dirs.clear()
            self._left_dirs.clear()
            self._right_dirs.clear()
        self._send_cmd('GP 0 0 0 0 0 0 0 0 0')

    def cleanup_after_app_shutdown(self) -> None:
        self.reset_gamepad()
        with self._sock_lock:
            if self._sock is not None:
                try:
                    self._sock.close()
                except OSError:
                    pass
                self._sock = None

    def _ensure_socket(self) -> socket.socket:
        if self._sock is not None:
            return self._sock
        sock = socket.create_connection((self._host, self._port), timeout=5.0)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self._sock = sock
        return sock

    def _recv_exact(self, sock: socket.socket, n: int) -> bytes:
        buf = bytearray(n)
        view = memoryview(buf)
        received = 0
        while received < n:
            chunk = sock.recv_into(view[received:], n - received)
            if chunk == 0:
                raise ConnectionError('device-service socket closed')
            received += chunk
        return bytes(buf)

    def _recv_line(self, sock: socket.socket) -> str:
        chunks = []
        while True:
            b = sock.recv(1)
            if not b:
                raise ConnectionError('device-service socket closed')
            if b == b'\n':
                break
            chunks.append(b)
        return b''.join(chunks).decode('utf-8', errors='replace').strip()

    def _send_cmd(self, cmd: str) -> str:
        with self._sock_lock:
            for attempt in range(2):
                try:
                    sock = self._ensure_socket()
                    sock.sendall((cmd + '\n').encode('utf-8'))
                    return self._recv_line(sock)
                except (OSError, ConnectionError) as e:
                    if self._sock is not None:
                        try:
                            self._sock.close()
                        except OSError:
                            pass
                        self._sock = None
                    if attempt == 1:
                        log.error('27016 指令失敗 (%s): %s', cmd, e)
                        return ''
        return ''

    def fill_uid_black(self, screen: MatLike) -> MatLike:
        """遮擋移動端手柄佈局右下角的 UID。"""
        return cv2_utils.mark_area_as_color(
            screen, pos=[1750, 1052, 170, 28],
            color=game_const.YOLO_DEFAULT_COLOR, new_image=True,
        )

    def get_screenshot(self, independent: bool = False) -> MatLike | None:
        with self._sock_lock:
            for attempt in range(2):
                try:
                    sock = self._ensure_socket()
                    sock.sendall(b'FRAME\n')
                    header = self._recv_exact(sock, 12)
                    width, height, payload_len = struct.unpack('<III', header)
                    if width <= 0 or height <= 0 or payload_len < width * height * 4:
                        raise ValueError(f'無效幀頭: {width}x{height} len={payload_len}')
                    raw = self._recv_exact(sock, payload_len)
                    arr = np.frombuffer(raw, dtype=np.uint8).reshape((height, width, 4))[:, :, :3].copy()
                    return arr
                except (OSError, ValueError, ConnectionError) as e:
                    if self._sock is not None:
                        try:
                            self._sock.close()
                        except OSError:
                            pass
                        self._sock = None
                    if attempt == 1:
                        log.error('VirtualScreen 擷取失敗: %s', e)
                        return None
        return None

    def _clamp_pos(self, pos: Point) -> tuple[int, int]:
        x = max(0, min(self.standard_width - 1, int(round(pos.x))))
        y = max(0, min(self.standard_height - 1, int(round(pos.y))))
        return x, y

    def _flush_gp(self) -> None:
        cmd = (
            f'GP {self._buttons} {self._hatx} {self._haty} '
            f'{self._lx} {self._ly} {self._rx} {self._ry} {self._lt} {self._rt}'
        )
        self._send_cmd(cmd)

    def _recompute_dpad_and_sticks(self) -> None:
        hx = 0
        hy = 0
        if 'dpad_left' in self._dpad_dirs:
            hx -= 1
        if 'dpad_right' in self._dpad_dirs:
            hx += 1
        if 'dpad_up' in self._dpad_dirs:
            hy -= 1
        if 'dpad_down' in self._dpad_dirs:
            hy += 1
        self._hatx = hx
        self._haty = hy

        if self._left_dirs:
            lx = (-_STICK_MAX if 'a' in self._left_dirs else 0) + (_STICK_MAX if 'd' in self._left_dirs else 0)
            ly = (-_STICK_MAX if 'w' in self._left_dirs else 0) + (_STICK_MAX if 's' in self._left_dirs else 0)
            self._lx = max(-_STICK_MAX, min(_STICK_MAX, lx))
            self._ly = max(-_STICK_MAX, min(_STICK_MAX, ly))
        if self._right_dirs:
            rx = (-_STICK_MAX if 'a' in self._right_dirs else 0) + (_STICK_MAX if 'd' in self._right_dirs else 0)
            ry = (-_STICK_MAX if 'w' in self._right_dirs else 0) + (_STICK_MAX if 's' in self._right_dirs else 0)
            self._rx = max(-_STICK_MAX, min(_STICK_MAX, rx))
            self._ry = max(-_STICK_MAX, min(_STICK_MAX, ry))

    def _resolve_norm_key(self, key: str) -> str:
        raw = (key or '').strip()
        low = raw.casefold()
        if low in _LEGACY_KEY_MAP:
            return _LEGACY_KEY_MAP[low]
        return normalize_gamepad_key(raw)

    def _apply_norm_key(self, norm: str, pressed: bool) -> None:
        if norm in _NORM_TO_BUTTON:
            mask = _NORM_TO_BUTTON[norm]
            if pressed:
                self._buttons |= mask
            else:
                self._buttons &= ~mask
        elif norm == 'left_trigger':
            self._lt = 255 if pressed else 0
        elif norm == 'right_trigger':
            self._rt = 255 if pressed else 0
        elif norm in _NORM_TO_DPAD:
            if pressed:
                self._dpad_dirs.add(norm)
            else:
                self._dpad_dirs.discard(norm)
            self._recompute_dpad_and_sticks()
        elif norm in _NORM_TO_STICK_DIR:
            side, d = _NORM_TO_STICK_DIR[norm]
            dirs = self._left_dirs if side == 'left' else self._right_dirs
            if pressed:
                dirs.add(d)
            else:
                dirs.discard(d)
            if not dirs:
                if side == 'left':
                    self._lx = 0
                    self._ly = 0
                else:
                    self._rx = 0
                    self._ry = 0
            else:
                self._recompute_dpad_and_sticks()

    def btn_tap(self, key: str, duration: float = 0.10) -> None:
        norm = self._resolve_norm_key(key)
        hold_ms = max(12, int(round(duration * 1000)))
        with self._gp_lock:
            self._apply_norm_key(norm, True)
            p_cmd = (
                f'{self._buttons} {self._hatx} {self._haty} '
                f'{self._lx} {self._ly} {self._rx} {self._ry} {self._lt} {self._rt}'
            )
            self._apply_norm_key(norm, False)
            r_cmd = (
                f'{self._buttons} {self._hatx} {self._haty} '
                f'{self._lx} {self._ly} {self._rx} {self._ry} {self._lt} {self._rt}'
            )
        if hold_ms <= 500:
            resp = self._send_cmd(f'GP_TAP {p_cmd} {hold_ms} {r_cmd}')
            if resp.startswith('OK'):
                return
        # Fallback if device-service is older and lacks GP_TAP
        self._send_cmd(f'GP {p_cmd}')
        time.sleep(hold_ms / 1000.0)
        self._send_cmd(f'GP {r_cmd}')

    def btn_press(self, key: str, press_time: float | None = None) -> None:
        norm = self._resolve_norm_key(key)
        with self._gp_lock:
            self._apply_norm_key(norm, True)
            self._flush_gp()
        if press_time is not None and press_time > 0:
            time.sleep(press_time)
            with self._gp_lock:
                self._apply_norm_key(norm, False)
                self._flush_gp()

    def btn_release(self, key: str) -> None:
        norm = self._resolve_norm_key(key)
        with self._gp_lock:
            self._apply_norm_key(norm, False)
            self._flush_gp()

    def tap_combo(self, keys: list[str], hold: float = 0.10) -> None:
        norms = [self._resolve_norm_key(k) for k in keys]
        if not norms:
            return
        for i, n in enumerate(norms):
            with self._gp_lock:
                self._apply_norm_key(n, True)
                self._flush_gp()
            if i < len(norms) - 1:
                time.sleep(0.30)
        time.sleep(max(0.04, hold))
        for n in reversed(norms):
            with self._gp_lock:
                self._apply_norm_key(n, False)
                self._flush_gp()

    def set_gamepad_stick(
        self,
        side: GamepadSide,
        x: float,
        y: float,
        press_time: float | None = None,
    ) -> None:
        ix = int(max(-_STICK_MAX, min(_STICK_MAX, round(x * _STICK_MAX))))
        iy = int(max(-_STICK_MAX, min(_STICK_MAX, round(y * _STICK_MAX))))
        with self._gp_lock:
            if side == 'left':
                self._left_dirs.clear()
                self._lx = ix
                self._ly = iy
            else:
                self._right_dirs.clear()
                self._rx = ix
                self._ry = iy
            self._flush_gp()
        if press_time is not None and press_time > 0 and (ix != 0 or iy != 0):
            time.sleep(press_time)
            with self._gp_lock:
                if side == 'left':
                    self._lx = 0
                    self._ly = 0
                else:
                    self._rx = 0
                    self._ry = 0
                self._flush_gp()

    # ---- 點擊與觸控操作 ----

    def click(
        self,
        pos: Point | None = None,
        press_time: float = 0.10,
        pc_alt: bool = False,
        gamepad_key: str | None = None,
    ) -> bool:
        if gamepad_key:
            if gamepad_key == 'compendium':
                self.btn_press('xbox_lt')
                time.sleep(0.12)
                self.btn_tap('xbox_a', duration=0.04)
                time.sleep(0.05)
                self.btn_release('xbox_lt')
                return True
            keys = self.gamepad_action_keys.get(gamepad_key)
            if not keys:
                log.warning('未設定手柄動作鍵: %s', gamepad_key)
                return False
            self.tap_combo(keys)
            return True
        if pos is None:
            pos = self._last_pos
        x, y = self._clamp_pos(pos)
        self._last_pos = Point(x, y)
        if press_time > 0.25:
            ms = int(round(press_time * 1000))
            resp = self._send_cmd(f'SWIPE {x} {y} {x} {y} {ms}')
            return resp.startswith('OK')
        resp = self._send_cmd(f'TAP {x} {y}')
        return resp.startswith('OK')

    def mouse_move(self, game_pos: Point) -> None:
        x, y = self._clamp_pos(game_pos)
        self._last_pos = Point(x, y)

    def move_camera(self, x: float, y: float, press_time: float) -> None:
        self.set_gamepad_stick('right', x, y, press_time=press_time)

    def move_mouse_relative(self, dx: float, dy: float):
        distance = max(abs(dx), abs(dy))
        if distance < 1:
            return
        dur = max(0.02, min(0.6, distance / self.turn_distance_per_second))
        amp = self.turn_stick_amplitude
        self.set_gamepad_stick('right', (dx / distance) * amp, (dy / distance) * amp, press_time=dur)

    def turn_by_angle_diff(self, angle_diff: float) -> None:
        if angle_diff == 0:
            return
        dur = max(0.02, min(1.5, abs(angle_diff) / self.turn_degrees_per_second))
        self.set_gamepad_stick('right', -1.0 if angle_diff > 0 else 1.0, 0.0, press_time=dur)

    def drag_to(
        self,
        end: Point,
        start: Point | None = None,
        duration: float = 0.5,
        *,
        timing: DragTiming | None = None,
    ) -> None:
        if start is None:
            start = self._last_pos
        sx, sy = self._clamp_pos(start)
        ex, ey = self._clamp_pos(end)
        ms = max(80, int(round(duration * 1000)))
        self._send_cmd(f'SWIPE {sx} {sy} {ex} {ey} {ms}')
        self._last_pos = Point(ex, ey)

    def scroll(self, down: int, pos: Point | None = None) -> None:
        if pos is None:
            pos = self._last_pos
        x, y = self._clamp_pos(pos)
        dy = -160 if down > 0 else 160
        y2 = max(0, min(self.standard_height - 1, y + dy))
        self._send_cmd(f'SWIPE {x} {y} {x} {y2} 180')

    def input_str(self, to_input: str, interval: float = 0.1) -> None:
        log.debug('AndroidGamepadController 略過鍵盤文字輸入: %s', to_input)
