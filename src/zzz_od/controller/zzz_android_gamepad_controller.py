from __future__ import annotations

import os
import socket
import struct
import threading
import time
from typing import TYPE_CHECKING

import numpy as np
from cv2.typing import MatLike

from one_dragon.base.geometry.point import Point
from one_dragon.utils.log_utils import log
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

# 動作名稱 -> (button_mask, lt, rt)
_ACTION_TO_GAMEPAD: dict[str, tuple[int, int, int]] = {
    'normal_attack': (BTN_X, 0, 0),
    'dodge': (BTN_A, 0, 0),
    'interact': (BTN_A, 0, 0),
    'special_attack': (BTN_Y, 0, 0),
    'ultimate': (0, 0, 255),
    'switch_next': (BTN_RB, 0, 0),
    'switch_prev': (BTN_LB, 0, 0),
    'switch_backup': (BTN_RB, 0, 0),
    'chain_left': (BTN_LB, 0, 0),
    'chain_right': (BTN_RB, 0, 0),
    'chain_cancel': (BTN_B, 0, 0),
    'lock': (BTN_RS, 0, 0),
}

# 鍵鼠按鍵名稱 -> (button_mask, lt, rt) 備援映射
_KEY_TO_GAMEPAD: dict[str, tuple[int, int, int]] = {
    'mouse_left': (BTN_X, 0, 0),
    'left': (BTN_X, 0, 0),
    'j': (BTN_X, 0, 0),
    'shift': (BTN_A, 0, 0),
    'lshift': (BTN_A, 0, 0),
    'mouse_right': (BTN_A, 0, 0),
    'right': (BTN_A, 0, 0),
    'f': (BTN_A, 0, 0),
    'e': (BTN_Y, 0, 0),
    'q': (0, 0, 255),
    'space': (BTN_RB, 0, 0),
    'c': (BTN_LB, 0, 0),
    'r': (BTN_RB, 0, 0),
    'mouse_middle': (BTN_RS, 0, 0),
    'middle': (BTN_RS, 0, 0),
    'esc': (BTN_B, 0, 0),
    'escape': (BTN_B, 0, 0),
    'm': (BTN_BACK, 0, 0),
    'tab': (BTN_START, 0, 0),
}


class AndroidGamepadController(ZPcController):
    """純 Root 零注入 Android 控制器：
    - 畫面擷取與觸控點擊/滑動：127.0.0.1:27016 (device-service VirtualDisplay)
    - 移動/視角/戰鬥輸入：127.0.0.1:27016 `GP` 指令 -> /dev/uinput Xbox 360 手把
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
        self._move_dirs: set[str] = set()

    @property
    def is_game_window_ready(self) -> bool:
        return True

    def init_game_win(self) -> bool:
        resp = self._send_cmd('GP_PING')
        if not resp.startswith('OK'):
            log.warning('27016 GP_PING 回應異常: %s', resp)
        return True

    def init_before_context_run(self) -> bool:
        self.action_keys = self.game_config.get_action_keys()
        return self.init_game_win()

    def enable_keyboard(self):
        self.action_keys = self.game_config.get_action_keys()

    def enable_foreground_mode(self) -> None:
        self.enable_keyboard()

    def cleanup_after_app_shutdown(self) -> None:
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
            self._move_dirs.clear()
        self._send_cmd('GP 0 0 0 0 0 0 0 0 0')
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
            f'GP {self._buttons} {self._lx} {self._ly} '
            f'{self._rx} {self._ry} {self._lt} {self._rt} {self._hatx} {self._haty}'
        )
        self._send_cmd(cmd)

    def _update_left_stick_from_dirs(self) -> None:
        lx = 0
        ly = 0
        if 'w' in self._move_dirs:
            ly -= _STICK_MAX
        if 's' in self._move_dirs:
            ly += _STICK_MAX
        if 'a' in self._move_dirs:
            lx -= _STICK_MAX
        if 'd' in self._move_dirs:
            lx += _STICK_MAX
        self._lx = max(-_STICK_MAX, min(_STICK_MAX, lx))
        self._ly = max(-_STICK_MAX, min(_STICK_MAX, ly))

    def _send_gamepad_action(
        self,
        btn_mask: int,
        lt: int,
        rt: int,
        press: bool = False,
        press_time: float | None = None,
        release: bool = False,
    ) -> None:
        if release:
            with self._gp_lock:
                self._buttons &= ~btn_mask
                if lt > 0:
                    self._lt = 0
                if rt > 0:
                    self._rt = 0
                self._flush_gp()
            return

        if press:
            with self._gp_lock:
                self._buttons |= btn_mask
                if lt > 0:
                    self._lt = lt
                if rt > 0:
                    self._rt = rt
                self._flush_gp()
            if press_time is not None and press_time > 0:
                time.sleep(press_time)
                with self._gp_lock:
                    self._buttons &= ~btn_mask
                    if lt > 0:
                        self._lt = 0
                    if rt > 0:
                        self._rt = 0
                    self._flush_gp()
            return

        # 預設單擊 (tap)
        hold = press_time if (press_time is not None and press_time > 0) else 0.06
        with self._gp_lock:
            self._buttons |= btn_mask
            if lt > 0:
                self._lt = lt
            if rt > 0:
                self._rt = rt
            self._flush_gp()
        time.sleep(hold)
        with self._gp_lock:
            self._buttons &= ~btn_mask
            if lt > 0:
                self._lt = 0
            if rt > 0:
                self._rt = 0
            self._flush_gp()

    def _gamepad_action(
        self,
        action_name: str,
        press: bool = False,
        press_time: float | None = None,
        release: bool = False,
    ) -> None:
        btn_mask, lt, rt = _ACTION_TO_GAMEPAD.get(action_name, (BTN_A, 0, 0))
        self._send_gamepad_action(btn_mask, lt, rt, press=press, press_time=press_time, release=release)

    def _move_dir(self, d: str, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        if release:
            with self._gp_lock:
                self._move_dirs.discard(d)
                self._update_left_stick_from_dirs()
                self._flush_gp()
            return
        if press:
            with self._gp_lock:
                self._move_dirs.add(d)
                self._update_left_stick_from_dirs()
                self._flush_gp()
            if press_time is not None and press_time > 0:
                time.sleep(press_time)
                with self._gp_lock:
                    self._move_dirs.discard(d)
                    self._update_left_stick_from_dirs()
                    self._flush_gp()
            return
        hold = press_time if (press_time is not None and press_time > 0) else 0.1
        with self._gp_lock:
            self._move_dirs.add(d)
            self._update_left_stick_from_dirs()
            self._flush_gp()
        time.sleep(hold)
        with self._gp_lock:
            self._move_dirs.discard(d)
            self._update_left_stick_from_dirs()
            self._flush_gp()

    # ---- 觸控操作 (VirtualDisplay input -d) ----

    def click(self, pos: Point = None, press_time: float = 0.1, pc_alt: bool = False) -> bool:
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

    def move_mouse_relative(self, dx: float, dy: float):
        if abs(dx) < 1 and abs(dy) < 1:
            return
        # 將相對視角位移映射到右搖桿脈衝
        mag = max(abs(dx), abs(dy))
        dur = max(0.02, min(0.35, mag / 1200.0))
        rx = int(max(-_STICK_MAX, min(_STICK_MAX, (dx / max(1.0, mag)) * _STICK_MAX))) if abs(dx) >= 1 else 0
        ry = int(max(-_STICK_MAX, min(_STICK_MAX, (dy / max(1.0, mag)) * _STICK_MAX))) if abs(dy) >= 1 else 0
        with self._gp_lock:
            self._rx = rx
            self._ry = ry
            self._flush_gp()
        time.sleep(dur)
        with self._gp_lock:
            self._rx = 0
            self._ry = 0
            self._flush_gp()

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

    # ---- 通用按鍵 ----

    def btn_tap(self, key: str, duration: float = 0.05) -> None:
        k = (key or '').strip().lower()
        if k in ('w', 'a', 's', 'd'):
            self._move_dir(k, press_time=duration)
            return
        btn_mask, lt, rt = _KEY_TO_GAMEPAD.get(k, (BTN_A, 0, 0))
        self._send_gamepad_action(btn_mask, lt, rt, press_time=duration)

    def btn_press(self, key: str, press_time: float | None = None) -> None:
        k = (key or '').strip().lower()
        if k in ('w', 'a', 's', 'd'):
            self._move_dir(k, press=True, press_time=press_time)
            return
        btn_mask, lt, rt = _KEY_TO_GAMEPAD.get(k, (BTN_A, 0, 0))
        self._send_gamepad_action(btn_mask, lt, rt, press=True, press_time=press_time)

    def btn_release(self, key: str) -> None:
        k = (key or '').strip().lower()
        if k in ('w', 'a', 's', 'd'):
            self._move_dir(k, release=True)
            return
        btn_mask, lt, rt = _KEY_TO_GAMEPAD.get(k, (BTN_A, 0, 0))
        self._send_gamepad_action(btn_mask, lt, rt, release=True)

    def input_str(self, to_input: str, interval: float = 0.1) -> None:
        log.debug('AndroidGamepadController 略過文字輸入: %s', to_input)

    # ---- ZZZ 遊戲動作覆寫為手把輸入 ----

    def dodge(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('dodge', press, press_time, release)

    def switch_next(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('switch_next', press, press_time, release)

    def switch_prev(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('switch_prev', press, press_time, release)

    def switch_backup(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('switch_backup', press, press_time, release)

    def normal_attack(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('normal_attack', press, press_time, release)

    def special_attack(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('special_attack', press, press_time, release)

    def ultimate(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('ultimate', press, press_time, release)

    def chain_left(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('chain_left', press, press_time, release)

    def chain_right(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('chain_right', press, press_time, release)

    def move_w(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._move_dir('w', press, press_time, release)

    def move_s(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._move_dir('s', press, press_time, release)

    def move_a(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._move_dir('a', press, press_time, release)

    def move_d(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._move_dir('d', press, press_time, release)

    def interact(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('interact', press, press_time, release)

    def lock(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('lock', press, press_time, release)

    def chain_cancel(self, press: bool = False, press_time: float | None = None, release: bool = False) -> None:
        self._gamepad_action('chain_cancel', press, press_time, release)
