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


_KEY_MAP = {
    'lshift': 'shift',
    'rshift': 'shift',
    'shift_l': 'shift',
    'shift_r': 'shift',
    'lctrl': 'ctrl',
    'rctrl': 'ctrl',
    'ctrl_l': 'ctrl',
    'ctrl_r': 'ctrl',
    'lalt': 'alt',
    'ralt': 'alt',
    'alt_l': 'alt',
    'alt_r': 'alt',
    'escape': 'esc',
    'return': 'enter',
}

_MOUSE_BTN_MAP = {
    'mouse_left': 'left',
    'left': 'left',
    'mouse_right': 'right',
    'right': 'right',
    'mouse_middle': 'middle',
    'middle': 'middle',
}


class AndroidSocketController(ZPcController):
    """Android 控制器：透過 127.0.0.1:27015 (LSPosed) 送出鍵鼠事件，
    透過 127.0.0.1:27016 (Root device-service VirtualScreen) 擷取 1920x1080 RGB 畫面。
    """

    def __init__(
        self,
        game_config: GameConfig,
        screenshot_method: str = 'android_virtual_display',
        standard_width: int = 1920,
        standard_height: int = 1080,
        input_host: str = '127.0.0.1',
        input_port: int = 27015,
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
        self._input_host = input_host
        self._input_port = int(os.environ.get('ZZZ_INPUT_PORT', input_port))
        self._frame_host = frame_host
        self._frame_port = int(os.environ.get('ZZZ_FRAME_PORT', frame_port))

        self._input_sock: socket.socket | None = None
        self._input_lock = threading.Lock()
        self._frame_sock: socket.socket | None = None
        self._frame_lock = threading.Lock()
        self._last_pos = Point(standard_width // 2, standard_height // 2)

    @property
    def is_game_window_ready(self) -> bool:
        return True

    def init_game_win(self) -> bool:
        self._ensure_input_socket()
        self._ensure_frame_socket()
        return True

    def init_before_context_run(self) -> bool:
        self.action_keys = self.game_config.get_action_keys()
        return self.init_game_win()

    def enable_keyboard(self):
        self.action_keys = self.game_config.get_action_keys()

    def enable_foreground_mode(self) -> None:
        self.enable_keyboard()

    def cleanup_after_app_shutdown(self) -> None:
        with self._input_lock:
            if self._input_sock is not None:
                try:
                    self._input_sock.close()
                except OSError:
                    pass
                self._input_sock = None
        with self._frame_lock:
            if self._frame_sock is not None:
                try:
                    self._frame_sock.close()
                except OSError:
                    pass
                self._frame_sock = None

    def _ensure_input_socket(self) -> socket.socket:
        if self._input_sock is not None:
            return self._input_sock
        sock = socket.create_connection((self._input_host, self._input_port), timeout=5.0)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        greeting = sock.recv(64)
        if not greeting.startswith(b'READY'):
            log.warning('27015 握手回應異常: %r', greeting)
        self._input_sock = sock
        return sock

    def _send_input_cmd(self, cmd: str) -> str:
        with self._input_lock:
            for attempt in range(2):
                try:
                    sock = self._ensure_input_socket()
                    sock.sendall((cmd + '\n').encode('utf-8'))
                    resp = sock.recv(1024).decode('utf-8', errors='replace').strip()
                    return resp
                except OSError as e:
                    if self._input_sock is not None:
                        try:
                            self._input_sock.close()
                        except OSError:
                            pass
                        self._input_sock = None
                    if attempt == 1:
                        log.error('27015 指令失敗 (%s): %s', cmd, e)
                        return ''
        return ''

    def _ensure_frame_socket(self) -> socket.socket:
        if self._frame_sock is not None:
            return self._frame_sock
        sock = socket.create_connection((self._frame_host, self._frame_port), timeout=5.0)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self._frame_sock = sock
        return sock

    def _recv_exact(self, sock: socket.socket, n: int) -> bytes:
        buf = bytearray(n)
        view = memoryview(buf)
        received = 0
        while received < n:
            chunk = sock.recv_into(view[received:], n - received)
            if chunk == 0:
                raise ConnectionError('frame socket closed')
            received += chunk
        return bytes(buf)

    def get_screenshot(self, independent: bool = False) -> MatLike | None:
        with self._frame_lock:
            for attempt in range(2):
                try:
                    sock = self._ensure_frame_socket()
                    sock.sendall(b'FRAME\n')
                    header = self._recv_exact(sock, 12)
                    width, height, payload_len = struct.unpack('<III', header)
                    if width <= 0 or height <= 0 or payload_len < width * height * 4:
                        raise ValueError(f'無效幀頭: {width}x{height} len={payload_len}')
                    raw = self._recv_exact(sock, payload_len)
                    arr = np.frombuffer(raw, dtype=np.uint8).reshape((height, width, 4))[:, :, :3].copy()
                    return arr
                except (OSError, ValueError, ConnectionError) as e:
                    if self._frame_sock is not None:
                        try:
                            self._frame_sock.close()
                        except OSError:
                            pass
                        self._frame_sock = None
                    if attempt == 1:
                        log.error('VirtualScreen 擷取失敗: %s', e)
                        return None
        return None

    def _clamp_pos(self, pos: Point) -> tuple[int, int]:
        x = max(0, min(self.standard_width - 1, int(round(pos.x))))
        y = max(0, min(self.standard_height - 1, int(round(pos.y))))
        return x, y

    def click(self, pos: Point = None, press_time: float = 0.1, pc_alt: bool = False,
              gamepad_key: str | None = None) -> bool:
        alt_pressed = False
        try:
            if pc_alt:
                self._send_input_cmd('key alt press 0')
                alt_pressed = True
                time.sleep(0.15)
            if pos is not None:
                x, y = self._clamp_pos(pos)
                self._last_pos = Point(x, y)
                self._send_input_cmd(f'pos {x} {y}')
            ms = max(20, int(round(max(0.04, press_time) * 1000)))
            resp = self._send_input_cmd(f'click left {ms}')
            return resp.startswith('OK')
        finally:
            if alt_pressed:
                time.sleep(0.05)
                self._send_input_cmd('key alt release 0')

    def mouse_move(self, game_pos: Point) -> None:
        x, y = self._clamp_pos(game_pos)
        self._last_pos = Point(x, y)
        self._send_input_cmd(f'pos {x} {y}')

    def move_mouse_relative(self, dx: float, dy: float):
        idx = int(round(dx))
        idy = int(round(dy))
        if idx == 0 and idy == 0:
            return
        self._send_input_cmd(f'move {idx} {idy}')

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
        self._send_input_cmd(f'pos {sx} {sy}')
        self._send_input_cmd('press left 0')
        if timing is not None and timing.press_wait > 0:
            time.sleep(timing.press_wait)
        release_wait = 0.15 if timing is None else timing.release_wait
        move_dur = max(0.1, (duration - release_wait) if timing is None else timing.move_duration)
        steps = max(int(move_dur / 0.02), 5)
        for i in range(1, steps + 1):
            t = i / steps
            cx = int(round(sx + (ex - sx) * t))
            cy = int(round(sy + (ey - sy) * t))
            self._send_input_cmd(f'pos {cx} {cy}')
            time.sleep(move_dur / steps)
        if release_wait > 0:
            time.sleep(release_wait)
        self._send_input_cmd('release left 0')
        self._last_pos = Point(ex, ey)

    def scroll(self, down: int, pos: Point | None = None) -> None:
        if pos is not None:
            self.mouse_move(pos)
        self._send_input_cmd(f'wheel {-int(down) * 5} 0')

    def _normalize_key(self, key: str) -> str:
        k = (key or '').strip().lower()
        return _KEY_MAP.get(k, k)

    def btn_tap(self, key: str, duration: float = 0.05) -> None:
        k = (key or '').strip().lower()
        ms = max(20, int(round(max(0.02, duration) * 1000)))
        if k in _MOUSE_BTN_MAP:
            self._send_input_cmd(f'click {_MOUSE_BTN_MAP[k]} {ms}')
            return
        nk = self._normalize_key(k)
        if nk:
            self._send_input_cmd(f'key {nk} tap {ms}')

    def btn_press(self, key: str, press_time: float | None = None) -> None:
        k = (key or '').strip().lower()
        if press_time is not None and press_time > 0:
            self.btn_tap(key, press_time)
            return
        if k in _MOUSE_BTN_MAP:
            self._send_input_cmd(f'press {_MOUSE_BTN_MAP[k]} 0')
            return
        nk = self._normalize_key(k)
        if nk:
            self._send_input_cmd(f'key {nk} press 0')

    def btn_release(self, key: str) -> None:
        k = (key or '').strip().lower()
        if k in _MOUSE_BTN_MAP:
            self._send_input_cmd(f'release {_MOUSE_BTN_MAP[k]} 0')
            return
        nk = self._normalize_key(k)
        if nk:
            self._send_input_cmd(f'key {nk} release 0')

    def input_str(self, to_input: str, interval: float = 0.1) -> None:
        for ch in to_input:
            if ch.isalnum():
                self._send_input_cmd(f'key {ch.lower()} tap 40')
                if interval > 0:
                    time.sleep(interval)
