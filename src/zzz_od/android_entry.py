"""Chaquopy Android 入口模組：提供桌面依賴墊片、完整一條龍 / 單獨應用 / 設定讀寫與即時日誌。"""
from __future__ import annotations

from collections import deque
import json
import logging
import os
import socket
import struct
import sys
import threading
import types
from typing import Any


def _install_desktop_shims() -> None:
    """在 Android (無 pynput / pyautogui / pygit2 / Quartz / soundcard / librosa / scipy / sklearn / one_dragon_qt) 下提供安全墊片。"""
    def _dummy_mod(name: str, attrs: dict[str, Any] | None = None) -> types.ModuleType:
        mod = types.ModuleType(name)
        if attrs:
            for k, v in attrs.items():
                setattr(mod, k, v)
        return mod

    if 'pynput' not in sys.modules:
        try:
            import pynput  # noqa: F401
        except ImportError:
            class _KeyEnum:
                alt = 'lalt'
                alt_l = 'lalt'
                alt_r = 'ralt'
                ctrl = 'lctrl'
                ctrl_l = 'lctrl'
                ctrl_r = 'rctrl'
                shift = 'lshift'
                shift_l = 'lshift'
                shift_r = 'rshift'
                esc = 'esc'
                space = 'space'
                enter = 'enter'
                tab = 'tab'
                backspace = 'backspace'

            class _KeyCode:
                @staticmethod
                def from_char(c: str):
                    return c

            class _DummyController:
                def press(self, *_args, **_kwargs):
                    pass

                def release(self, *_args, **_kwargs):
                    pass

                def type(self, *_args, **_kwargs):
                    pass

            class _DummyListener:
                def __init__(self, *_args, **_kwargs):
                    pass

                def start(self):
                    pass

                def stop(self):
                    pass

            class _MouseButton:
                left = 'mouse_left'
                right = 'mouse_right'
                middle = 'mouse_middle'

            kb_mod = _dummy_mod(
                'pynput.keyboard',
                {
                    'Key': _KeyEnum,
                    'KeyCode': _KeyCode,
                    'Controller': _DummyController,
                    'Listener': _DummyListener,
                },
            )
            ms_mod = _dummy_mod(
                'pynput.mouse',
                {
                    'Button': _MouseButton,
                    'Controller': _DummyController,
                    'Listener': _DummyListener,
                },
            )
            pynput_mod = _dummy_mod('pynput', {'keyboard': kb_mod, 'mouse': ms_mod})
            sys.modules['pynput'] = pynput_mod
            sys.modules['pynput.keyboard'] = kb_mod
            sys.modules['pynput.mouse'] = ms_mod

    if 'pyautogui' not in sys.modules:
        try:
            import pyautogui  # noqa: F401
        except ImportError:
            sys.modules['pyautogui'] = _dummy_mod(
                'pyautogui',
                {
                    'PAUSE': 0.001,
                    'FAILSAFE': False,
                    'PRIMARY': 'left',
                    'SECONDARY': 'right',
                    'screenshot': lambda *a, **kw: None,
                    'moveTo': lambda *a, **kw: None,
                    'moveRel': lambda *a, **kw: None,
                    'mouseDown': lambda *a, **kw: None,
                    'mouseUp': lambda *a, **kw: None,
                    'scroll': lambda *a, **kw: None,
                    'position': lambda: (0, 0),
                    'getWindowsWithTitle': lambda *a, **kw: [],
                },
            )

    if 'pygit2' not in sys.modules:
        try:
            import pygit2  # noqa: F401
        except ImportError:
            class _AutoEnum:
                def __getattr__(self, _name):
                    return 0

            enums_mod = _dummy_mod(
                'pygit2.enums',
                {
                    'CheckoutStrategy': _AutoEnum(),
                    'ConfigLevel': _AutoEnum(),
                    'ResetMode': _AutoEnum(),
                    'SortMode': _AutoEnum(),
                },
            )

            class _DummySettings:
                def set_ssl_cert_locations(self, *_a, **_kw):
                    pass

            sys.modules['pygit2'] = _dummy_mod(
                'pygit2',
                {
                    'enums': enums_mod,
                    'Blob': object,
                    'Commit': object,
                    'Oid': object,
                    'Remote': object,
                    'RemoteCallbacks': object,
                    'Repository': object,
                    'Walker': object,
                    'discover_repository': lambda *_a, **_kw: None,
                    'init_repository': lambda *_a, **_kw: None,
                    'settings': _DummySettings(),
                    'GitError': Exception,
                },
            )
            sys.modules['pygit2.enums'] = enums_mod

    if 'scipy' not in sys.modules:
        try:
            import scipy  # noqa: F401
        except ImportError:
            import numpy as _np

            def _np_find_peaks(x, height=None, prominence=None, wlen=None, **_kwargs):
                arr = _np.asarray(x, dtype=_np.float64)
                if arr.size < 3:
                    return _np.array([], dtype=_np.int64), {'peak_heights': _np.array([], dtype=_np.float64)}
                idx = _np.where((arr[1:-1] > arr[:-2]) & (arr[1:-1] >= arr[2:]))[0] + 1
                if height is not None:
                    idx = idx[arr[idx] >= float(height)]
                if prominence is not None and idx.size > 0:
                    keep = []
                    p_req = float(prominence)
                    for i in idx:
                        h = arr[i]
                        left = arr[:i]
                        higher_l = _np.where(left > h)[0]
                        l_start = int(higher_l[-1]) + 1 if higher_l.size > 0 else 0
                        l_min = float(_np.min(arr[l_start:i])) if i > l_start else h
                        right = arr[i + 1:]
                        higher_r = _np.where(right > h)[0]
                        r_end = i + 1 + int(higher_r[0]) if higher_r.size > 0 else arr.size
                        r_min = float(_np.min(arr[i + 1:r_end])) if r_end > i + 1 else h
                        if h - max(l_min, r_min) >= p_req:
                            keep.append(i)
                    idx = _np.array(keep, dtype=_np.int64)
                return idx, {'peak_heights': arr[idx]}

            def _np_convolve(in1, in2, mode='full', method='auto'):
                return _np.convolve(in1, in2, mode=mode)

            scipy_sig = _dummy_mod(
                'scipy.signal',
                {
                    'find_peaks': _np_find_peaks,
                    'convolve': _np_convolve,
                    'butter': lambda *a, **kw: (None, None),
                    'correlate': lambda *a, **kw: None,
                    'filtfilt': lambda *a, **kw: None,
                    'resample_poly': lambda x, *a, **kw: x,
                },
            )
            scipy_spa = _dummy_mod('scipy.spatial', {'KDTree': object})
            scipy_fft = _dummy_mod(
                'scipy.fft',
                {
                    'irfft': _np.fft.irfft,
                    'rfft': _np.fft.rfft,
                    'next_fast_len': lambda n, *a, **kw: n,
                },
            )
            scipy_io_wavfile = _dummy_mod(
                'scipy.io.wavfile',
                {
                    'WavFileWarning': UserWarning,
                    'read': lambda *a, **kw: (44100, _np.zeros(0)),
                    'write': lambda *a, **kw: None,
                },
            )
            scipy_io = _dummy_mod('scipy.io', {'wavfile': scipy_io_wavfile})
            scipy_mod = _dummy_mod(
                'scipy',
                {
                    'signal': scipy_sig,
                    'spatial': scipy_spa,
                    'fft': scipy_fft,
                    'io': scipy_io,
                },
            )
            sys.modules['scipy'] = scipy_mod
            sys.modules['scipy.signal'] = scipy_sig
            sys.modules['scipy.spatial'] = scipy_spa
            sys.modules['scipy.fft'] = scipy_fft
            sys.modules['scipy.io'] = scipy_io
            sys.modules['scipy.io.wavfile'] = scipy_io_wavfile

    if 'sklearn' not in sys.modules:
        try:
            import sklearn  # noqa: F401
        except ImportError:
            sk_prep = _dummy_mod('sklearn.preprocessing', {'scale': lambda x, *a, **kw: x})
            sk_mod = _dummy_mod('sklearn', {'preprocessing': sk_prep})
            sys.modules['sklearn'] = sk_mod
            sys.modules['sklearn.preprocessing'] = sk_prep

    if 'one_dragon_qt' not in sys.modules:
        class _YamlConfigAdapter:
            def __init__(self, config, field: str, default_val=None, getter_convert=None, setter_convert=None):
                self.config = config
                self.field = field
                self.default_val = default_val
                self.getter_convert = getter_convert
                self.setter_convert = setter_convert

            def get_value(self):
                val = getattr(self.config, self.field)
                if self.getter_convert == 'str':
                    return str(val)
                if self.getter_convert == 'int':
                    return int(val)
                if self.getter_convert == 'float':
                    return float(val)
                return val

            def set_value(self, new_value):
                val = new_value
                if self.setter_convert == 'str':
                    val = str(new_value)
                elif self.setter_convert == 'int':
                    val = int(new_value)
                elif self.setter_convert == 'float':
                    val = float(new_value)
                self.config.update(self.field, val)

        qt_yaml_mod = _dummy_mod(
            'one_dragon_qt.widgets.setting_card.yaml_config_adapter',
            {'YamlConfigAdapter': _YamlConfigAdapter},
        )
        qt_sc_mod = _dummy_mod('one_dragon_qt.widgets.setting_card', {'yaml_config_adapter': qt_yaml_mod})
        qt_w_mod = _dummy_mod('one_dragon_qt.widgets', {'setting_card': qt_sc_mod})
        qt_mod = _dummy_mod('one_dragon_qt', {'widgets': qt_w_mod})
        sys.modules['one_dragon_qt'] = qt_mod
        sys.modules['one_dragon_qt.widgets'] = qt_w_mod
        sys.modules['one_dragon_qt.widgets.setting_card'] = qt_sc_mod
        sys.modules['one_dragon_qt.widgets.setting_card.yaml_config_adapter'] = qt_yaml_mod

    if 'soundcard' not in sys.modules:
        try:
            import soundcard  # noqa: F401
        except ImportError:
            sc_mf = _dummy_mod('soundcard.mediafoundation', {'SoundcardRuntimeWarning': Warning})
            sc_mod = _dummy_mod(
                'soundcard',
                {
                    'mediafoundation': sc_mf,
                    'all_microphones': lambda *a, **kw: [],
                    'all_speakers': lambda *a, **kw: [],
                    'default_speaker': lambda *a, **kw: None,
                    'default_microphone': lambda *a, **kw: None,
                },
            )
            sys.modules['soundcard'] = sc_mod
            sys.modules['soundcard.mediafoundation'] = sc_mf

    for pkg in ('Quartz', 'AppKit', 'librosa'):
        if pkg not in sys.modules:
            try:
                __import__(pkg)
            except ImportError:
                sys.modules[pkg] = _dummy_mod(pkg)

    try:
        import cv2
        if 'cv2.typing' not in sys.modules:
            try:
                import cv2.typing  # noqa: F401
            except ImportError:
                cv2_typing = _dummy_mod('cv2.typing', {'MatLike': object, 'Rect': tuple, 'Point': tuple})
                cv2.typing = cv2_typing
                sys.modules['cv2.typing'] = cv2_typing
    except ImportError:
        pass


_active_ctx = None
_ctx_lock = threading.Lock()


def _get_factories(ctx):
    if ctx.run_context._application_factory_map:
        return list(ctx.run_context._application_factory_map.values())
    with _ctx_lock:
        if ctx.run_context._application_factory_map:
            return list(ctx.run_context._application_factory_map.values())
        return ctx.factory_manager.discover_factories()
_log_buffer: deque[str] = deque(maxlen=300)
_log_buf_lock = threading.Lock()
_log_handler_installed = False


class _AndroidLogHandler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        try:
            msg = self.format(record)
            with _log_buf_lock:
                _log_buffer.append(msg)
        except Exception:
            pass


def _ensure_log_handler() -> None:
    global _log_handler_installed
    if _log_handler_installed:
        return
    _log_handler_installed = True
    from one_dragon.utils.log_utils import log
    h = _AndroidLogHandler()
    h.setFormatter(logging.Formatter('[%(asctime)s] [%(levelname)s] %(message)s', datefmt='%H:%M:%S'))
    log.addHandler(h)


def poll_logs() -> str:
    with _log_buf_lock:
        if not _log_buffer:
            return '[]'
        lines = list(_log_buffer)
        _log_buffer.clear()
        return json.dumps(lines, ensure_ascii=False)


def _control_mode_file(work_dir: str) -> str:
    return os.path.join(work_dir, 'config', 'android_control_mode.txt')


def _load_control_mode(work_dir: str) -> str:
    path = _control_mode_file(work_dir)
    try:
        if os.path.isfile(path):
            val = open(path, 'r', encoding='utf-8').read().strip().lower()
            if val in ('gamepad', 'socket'):
                return val
    except Exception:
        pass
    return 'gamepad'


def _save_control_mode(work_dir: str, mode: str) -> str:
    val = 'socket' if str(mode).strip().lower() == 'socket' else 'gamepad'
    os.makedirs(os.path.join(work_dir, 'config'), exist_ok=True)
    with open(_control_mode_file(work_dir), 'w', encoding='utf-8') as f:
        f.write(val)
    os.environ['ZZZ_CONTROL_MODE'] = val
    return val


def init_context(work_dir: str):
    global _active_ctx
    with _ctx_lock:
        if _active_ctx is not None:
            return _active_ctx

        _install_desktop_shims()
        os.environ['ZZZ_ANDROID_SOCKET'] = '1'
        os.environ['ZZZ_CONTROL_MODE'] = _load_control_mode(work_dir)
        from one_dragon.utils import os_utils
        os_utils.set_work_dir(work_dir)
        _ensure_log_handler()

        import zzz_od
        from pathlib import Path
        from one_dragon.base.operation.application.plugin_info import PluginSource
        from one_dragon.base.operation.application.plugin_import_service import PluginImportService
        from one_dragon.utils import file_utils, plugin_module_loader

        app_root = Path(zzz_od.__file__).resolve().parent.parent
        plugins_dir = Path(work_dir) / 'plugins'
        plugins_dir.mkdir(parents=True, exist_ok=True)
        file_utils.find_src_dir = lambda _p: app_root
        plugin_module_loader.find_src_dir = lambda _p: app_root

        from zzz_od.context.zzz_context import ZContext
        ZContext.plugins_dir = property(lambda _self: plugins_dir)
        ZContext.application_plugin_dirs = property(lambda _self: [
            (app_root / 'zzz_od' / 'application', PluginSource.BUILTIN),
            (plugins_dir, PluginSource.THIRD_PARTY),
        ])
        PluginImportService.plugins_dir = property(lambda _self: plugins_dir)

        ctx = ZContext()
        ctx.factory_manager.set_plugin_dirs(ctx.application_plugin_dirs)
        ctx.init()
        ctx.init_for_application()
        _active_ctx = ctx
        return ctx


def test_connection(input_port: int = 27015, frame_port: int = 27016) -> str:
    result = {'input_ok': False, 'input_state': '', 'frame_ok': False, 'frame_size': ''}
    try:
        with socket.create_connection(('127.0.0.1', input_port), timeout=2.0) as s:
            greeting = s.recv(64).decode('utf-8', errors='replace').strip()
            s.sendall(b'state\n')
            state = s.recv(512).decode('utf-8', errors='replace').strip()
            result['input_ok'] = greeting.startswith('READY') and state.startswith('OK')
            result['input_state'] = state
    except OSError as e:
        result['input_state'] = str(e)

    try:
        with socket.create_connection(('127.0.0.1', frame_port), timeout=2.0) as s:
            s.sendall(b'FRAME\n')
            hdr = s.recv(12)
            if len(hdr) == 12:
                w, h, plen = struct.unpack('<III', hdr)
                result['frame_ok'] = w > 0 and h > 0 and plen >= w * h * 4
                result['frame_size'] = f'{w}x{h} ({plen} bytes)'
    except OSError as e:
        result['frame_size'] = str(e)

    try:
        import numpy
        import cv2
        import onnxruntime
        result['deps_ok'] = True
        result['deps_info'] = f'numpy={numpy.__version__}, cv2={cv2.__version__}, ort={onnxruntime.__version__}'
    except Exception as e:
        result['deps_ok'] = False
        result['deps_info'] = f'{type(e).__name__}: {e}'

    return json.dumps(result, ensure_ascii=False)


def _app_has_settings(ctx, app_id: str) -> bool:
    if app_id in ('charge_plan', 'notorious_hunt', 'redemption_code', 'lost_void'):
        return True
    cfg = _resolve_app_config(ctx, app_id)
    if cfg is None:
        return False
    for name in dir(type(cfg)):
        if name.startswith('_'):
            continue
        attr = getattr(type(cfg), name, None)
        if isinstance(attr, property) and attr.fset is not None:
            try:
                val = getattr(cfg, name)
            except Exception:
                continue
            if isinstance(val, (bool, int, float, str)):
                return True
    return False


def get_one_dragon_apps(work_dir: str) -> str:
    ctx = init_context(work_dir)
    gcfg = ctx.app_group_manager.get_group_config(ctx.current_instance_idx, 'one_dragon')
    factories = {f.app_id: f for f in _get_factories(ctx)}
    items = []
    for item in gcfg.app_list:
        f = factories.get(item.app_id)
        rec = ctx.run_context.get_run_record(item.app_id, ctx.current_instance_idx)
        run_status = int(rec.run_status_under_now) if rec is not None else 0
        items.append({
            'app_id': item.app_id,
            'app_name': f.app_name if f else item.app_id,
            'enabled': bool(item.enabled),
            'run_status': run_status,
            'has_settings': _app_has_settings(ctx, item.app_id),
        })
    return json.dumps(items, ensure_ascii=False)


def set_one_dragon_app_enabled(work_dir: str, app_id: str, enabled: bool) -> str:
    ctx = init_context(work_dir)
    gcfg = ctx.app_group_manager.get_group_config(ctx.current_instance_idx, 'one_dragon')
    gcfg.set_app_enable(app_id, bool(enabled))
    return json.dumps({'ok': True, 'app_id': app_id, 'enabled': bool(enabled)})


def move_one_dragon_app_up(work_dir: str, app_id: str) -> str:
    ctx = init_context(work_dir)
    gcfg = ctx.app_group_manager.get_group_config(ctx.current_instance_idx, 'one_dragon')
    gcfg.move_up_app(app_id)
    return get_one_dragon_apps(work_dir)


def get_all_apps(work_dir: str) -> str:
    ctx = init_context(work_dir)
    factories = _get_factories(ctx)
    standalone = []
    daily = []
    for f in factories:
        if f.app_id == 'one_dragon':
            continue
        entry = {
            'app_id': f.app_id,
            'app_name': f.app_name,
            'default_group': bool(f.default_group),
            'has_settings': _app_has_settings(ctx, f.app_id),
        }
        if f.default_group:
            daily.append(entry)
        else:
            standalone.append(entry)
    return json.dumps({'standalone': standalone, 'daily': daily}, ensure_ascii=False)


def get_settings(work_dir: str) -> str:
    ctx = init_context(work_dir)
    instances = [
        {'idx': inst.idx, 'name': inst.name, 'active': inst.idx == ctx.current_instance_idx}
        for inst in ctx.one_dragon_config.instance_list
    ]
    return json.dumps({
        'instances': instances,
        'current_instance_idx': ctx.current_instance_idx,
        'game_region': ctx.game_account_config.game_region,
        'control_mode': os.environ.get('ZZZ_CONTROL_MODE', _load_control_mode(work_dir)),
    }, ensure_ascii=False)


def update_settings(work_dir: str, payload_json: str) -> str:
    ctx = init_context(work_dir)
    data = json.loads(payload_json)
    if 'control_mode' in data:
        _save_control_mode(work_dir, str(data['control_mode']))
        ctx.init_controller()
    if 'instance_idx' in data:
        idx = int(data['instance_idx'])
        if idx != ctx.current_instance_idx:
            ctx.switch_instance(idx)
    if 'game_region' in data:
        ctx.game_account_config.game_region = str(data['game_region'])
    if data.get('create_instance'):
        ctx.one_dragon_config.create_new_instance(True)
    if 'delete_instance_idx' in data:
        del_idx = int(data['delete_instance_idx'])
        if len(ctx.one_dragon_config.instance_list) <= 1:
            raise ValueError('至少需保留一個帳號實例')
        was_active = (del_idx == ctx.current_instance_idx)
        ctx.one_dragon_config.delete_instance(del_idx)
        remaining = ctx.one_dragon_config.instance_list
        if was_active and remaining:
            ctx.switch_instance(remaining[0].idx)
            ctx.one_dragon_config.active_instance(remaining[0].idx)
    return get_settings(work_dir)


def _list_auto_battle_names(work_dir: str) -> list[str]:
    names = []
    ab_dir = os.path.join(work_dir, 'config', 'auto_battle')
    if os.path.isdir(ab_dir):
        for fn in sorted(os.listdir(ab_dir)):
            if fn.endswith('.yml') or fn.endswith('.yaml'):
                names.append(os.path.splitext(fn)[0])
    if '全配队通用' not in names:
        names.insert(0, '全配队通用')
    return names


def _resolve_app_config(ctx, app_id: str):
    if app_id in ('auto_battle', 'dodge_assistant'):
        return ctx.battle_assistant_config
    factories = {f.app_id: f for f in _get_factories(ctx)}
    f = factories.get(app_id)
    gid = 'one_dragon' if (f is not None and f.default_group) else app_id
    try:
        return ctx.run_context.get_config(app_id, ctx.current_instance_idx, gid)
    except Exception:
        return None


def _get_field_choices(ctx, app_id: str, key: str, work_dir: str) -> list[str]:
    if key == 'restore_charge':
        return ['不使用', '使用储蓄电量', '使用以太电池', '同时使用储蓄电量和以太电池']
    if key == 'selected_sign':
        return ['hou_hou_bakery', 'trigrams_collection']
    if key == 'story_mode':
        return ['自动点击', '等待剧情自动播放', '跳过剧情']
    if key == 'dialog_option':
        return ['第一个', '最后一个']
    if key == 'dismantle_level':
        return ['A及以下', 'S及以下']
    if key in ('auto_battle', 'auto_battle_config'):
        return _list_auto_battle_names(work_dir)
    if key == 'dodge_config':
        dodge_dir = os.path.join(work_dir, 'config', 'dodge')
        if os.path.isdir(dodge_dir):
            return [os.path.splitext(fn)[0] for fn in sorted(os.listdir(dodge_dir)) if fn.endswith(('.yml', '.yaml'))]
        return []
    if key == 'transport_point' and app_id == 'coffee':
        from zzz_od.application.coffee.coffee_config import CoffeeTransportPoint
        return [e.value.value for e in CoffeeTransportPoint]
    if key == 'transport_point' and app_id == 'random_play':
        from zzz_od.application.random_play.random_play_config import RandomPlayTransportPoint
        return [e.value.value for e in RandomPlayTransportPoint]
    if key in ('agent_name_1', 'agent_name_2') and app_id == 'random_play':
        from zzz_od.application.random_play.random_play_config import RANDOM_AGENT_NAME
        from zzz_od.game_data.agent import AgentEnum
        return [RANDOM_AGENT_NAME] + [a.value.agent_name for a in AgentEnum]
    if key == 'mission_name' and app_id == 'lost_void':
        return [m.value if hasattr(m, 'value') else str(m) for m in ctx.compendium_service.get_lost_void_mission_name_list()]
    if key == 'extra_task' and app_id == 'lost_void':
        from zzz_od.application.hollow_zero.lost_void.lost_void_config import LostVoidTaskEnum
        return [e.value.value for e in LostVoidTaskEnum]
    if key == 'challenge_config' and app_id == 'lost_void':
        from zzz_od.application.hollow_zero.lost_void.lost_void_challenge_config import get_all_lost_void_challenge_config
        return [c.module_name for c in get_all_lost_void_challenge_config()]
    if key == 'mission_name' and app_id == 'withered_domain':
        return [m.value if hasattr(m, 'value') else str(m) for m in ctx.compendium_service.get_hollow_zero_mission_name_list()]
    if key == 'extra_task' and app_id == 'withered_domain':
        from zzz_od.application.hollow_zero.withered_domain.withered_domain_config import HollowZeroExtraTask
        return [e.value.value for e in HollowZeroExtraTask]
    if key == 'extra_exit' and app_id == 'withered_domain':
        from zzz_od.application.hollow_zero.withered_domain.withered_domain_config import HollowZeroExtraExitEnum
        return [e.value.value for e in HollowZeroExtraExitEnum]
    if key == 'challenge_config' and app_id == 'withered_domain':
        from zzz_od.hollow_zero.hollow_zero_challenge_config import get_all_hollow_zero_challenge_config
        return [c.module_name for c in get_all_hollow_zero_challenge_config()]
    if app_id == 'suibian_temple':
        if key == 'adventure_duration':
            from zzz_od.application.suibian_temple.operations.suibian_temple_adventure_dispatch import SuibianTempleAdventureDispatchDuration
            return [e.name for e in SuibianTempleAdventureDispatchDuration]
        if key.startswith('adventure_mission_'):
            from zzz_od.application.suibian_temple.suibian_temple_config import SuibianTempleAdventureMission
            return [e.name for e in SuibianTempleAdventureMission]
    return []


_FIELD_LABELS = {
    'mission_name': '挑戰副本',
    'extra_task': '刷取目標',
    'extra_exit': '額外退出條件',
    'challenge_config': '挑戰配置',
    'daily_plan_times': '每天進入次數',
    'weekly_plan_times': '每週進入次數',
    'auto_battle': '自動戰鬥配置',
    'auto_battle_config': '自動戰鬥配置',
    'auto_battle_switch': '自動戰鬥切換',
    'dodge_config': '閃避配置',
    'dodge_switch': '閃避開關',
    'dialog_option': '對話選項偏好',
    'dialog_click_interval': '對話點擊間隔 (秒)',
    'pause_in_background': '切背景暫停',
    'sleep_after_empty_screen': '黑屏等待時間 (秒)',
    'story_mode': '劇情模式',
    'transport_point': '傳送點',
    'run_charge_plan_afterwards': '完成後執行體力刷本',
    'agent_name_1': '宣傳代理人 1',
    'agent_name_2': '宣傳代理人 2',
    'selected_sign': '簽到項目',
    'dismantle_level': '拆解等級',
    'dismantle_abandon': '拆解已棄置驅動盤',
    'loop': '循環執行',
    'weekly_challenge_start_weekday': '每週挑戰起始星期',
    'is_agent_plan': '代理人養成模式',
    'estimated_charge_power': '預估電量',
    'daily_reset_plan_times': '每日重置計畫次數',
    'last_daily_reset_dt': '上次每日重置日期',
    'skip_plan': '跳過體力計畫',
    'double_reward': '雙倍獎勵',
    'restore_charge': '恢復電量方式',
    'uid': '帳號 UID',
    'predefined_team_idx': '預編隊伍編號',
    'exp_grind_mode': '經驗刷取模式',
    'critical_max_node_idx': '劇變節點最大關卡',
    'route_list': '鋤大地路線清單',
    'ui_disappear_action': '介面消失處理',
    'ui_disappear_seconds': '介面消失等待 (秒)',
    'route_retry_times': '路線重試次數',
    'route_retry_action': '路線重試處理',
    'daily_loop_count': '每日循環次數',
    'loop_interval_seconds': '循環間隔 (秒)',
    'yum_cha_sin': '飲茶仙自動執行',
    'yum_cha_sin_period_refresh': '飲茶仙定期採辦刷新',
    'adventure_duration': '遊歷時長',
    'adventure_mission_1': '遊歷任務 1',
    'adventure_mission_2': '遊歷任務 2',
    'adventure_mission_3': '遊歷任務 3',
    'adventure_mission_4': '遊歷任務 4',
    'craft_drag_times': '製造拖曳次數',
    'good_goods_purchase_enabled': '好物鋪自動購買',
    'boo_box_purchase_enabled': '邦布盲盒自動購買',
    'boo_box_adventure_price': '邦布盲盒遊歷價格上限',
    'boo_box_craft_price': '邦布盲盒製造價格上限',
    'boo_box_sell_price': '邦布盲盒出售價格下限',
    'pawnshop_omnicoin_enabled': '當鋪萬能幣兌換',
    'pawnshop_crest_enabled': '當鋪徽章兌換',
    'pawnshop_crest_unlimited_denny_enabled': '當鋪無限丁尼兌換',
    'auto_manage_enabled': '自動託管開關',
    'operation_template': '操作範本',
    'repeat_enabled': '重複執行',
    'frequency_second': '截圖頻率 (秒)',
    'length_second': '錄製時長 (秒)',
    'key_save': '儲存截圖按鍵',
    'dodge_detect': '閃避偵測',
    'screenshot_before_key': '按鍵前截圖',
    'mini_map_angle_detect': '小地圖朝向偵測',
    'turn_dx': '視角轉向靈敏度 (turn_dx)',
    'key_normal_attack': '普通攻擊按鍵',
    'key_dodge': '閃避按鍵',
    'key_special_attack': '特殊技按鍵',
    'key_ultimate': '終結技按鍵',
    'key_switch_next': '切換下一位角色按鍵',
    'key_switch_prev': '切換上一位角色按鍵',
    'key_interact': '互動按鍵',
}


def get_app_settings(work_dir: str, app_id: str) -> str:
    ctx = init_context(work_dir)
    factories = {f.app_id: f for f in _get_factories(ctx)}
    f = factories.get(app_id)
    cfg = _resolve_app_config(ctx, app_id)

    fields_out = []
    if cfg is not None:
        for name in sorted(dir(type(cfg))):
            if name.startswith('_'):
                continue
            attr = getattr(type(cfg), name, None)
            if not (isinstance(attr, property) and attr.fset is not None):
                continue
            val = getattr(cfg, name)
            if isinstance(val, bool):
                ftype = 'bool'
            elif isinstance(val, int):
                ftype = 'int'
            elif isinstance(val, float):
                ftype = 'float'
            elif isinstance(val, str):
                ftype = 'str'
            else:
                continue
            fields_out.append({
                'key': name,
                'label': _FIELD_LABELS.get(name, name),
                'type': ftype,
                'value': val,
                'choices': _get_field_choices(ctx, app_id, name, work_dir),
            })

    plans_out = []
    plan_options: dict[str, Any] = {}
    if app_id == 'charge_plan' and cfg is not None and hasattr(cfg, 'plan_list'):
        for idx, p in enumerate(cfg.plan_list):
            plans_out.append({
                'idx': idx,
                'category_name': p.category_name,
                'mission_type_name': p.mission_type_name,
                'mission_name': p.mission_name or '',
                'level': p.level,
                'auto_battle_config': p.auto_battle_config,
                'plan_times': p.plan_times,
                'run_times': p.run_times,
                'card_num': str(p.card_num),
            })
        cats = []
        types_by_cat: dict[str, list[str]] = {}
        missions_by_cat_type: dict[str, list[str]] = {}
        for c in ctx.compendium_service.get_charge_plan_category_list():
            cat_name = c.value
            cats.append(cat_name)
            mtypes = ctx.compendium_service.get_charge_plan_mission_type_list(cat_name)
            types_by_cat[cat_name] = [mt.value for mt in mtypes]
            for mt in mtypes:
                mt_name = mt.value
                ms = ctx.compendium_service.get_charge_plan_mission_list(cat_name, mt_name)
                missions_by_cat_type[f'{cat_name}||{mt_name}'] = [m.value for m in ms]
        plan_options = {
            'categories': cats,
            'types_by_cat': types_by_cat,
            'missions_by_cat_type': missions_by_cat_type,
            'auto_battle_configs': _list_auto_battle_names(work_dir),
            'card_nums': ['默认数量', '1', '2', '3', '4', '5'],
        }
    elif app_id == 'notorious_hunt' and cfg is not None and hasattr(cfg, 'plan_list'):
        for idx, p in enumerate(cfg.plan_list):
            plans_out.append({
                'idx': idx,
                'category_name': getattr(p, 'category_name', '恶名狩猎'),
                'mission_type_name': getattr(p, 'mission_type_name', ''),
                'mission_name': getattr(p, 'mission_name', '') or '',
                'level': getattr(p, 'level', '默认等级'),
                'auto_battle_config': getattr(p, 'auto_battle_config', '全配队通用'),
                'plan_times': getattr(p, 'plan_times', 1),
                'run_times': getattr(p, 'run_times', 0),
                'notorious_hunt_buff_num': getattr(p, 'notorious_hunt_buff_num', 1),
                'card_num': '1',
            })
        nh_types = [mt.value for mt in ctx.compendium_service.get_notorious_hunt_plan_mission_type_list('恶名狩猎')]
        plan_options = {
            'missions': nh_types,
            'levels': ['默认等级', '等级Lv.65', '等级Lv.60', '等级Lv.50', '等级Lv.40', '等级Lv.30'],
            'buffs': ['1', '2', '3'],
            'auto_battle_configs': _list_auto_battle_names(work_dir),
        }

    codes_out = []
    if app_id == 'redemption_code' and cfg is not None and hasattr(cfg, 'code_list'):
        codes_out = list(cfg.code_list)

    return json.dumps({
        'app_id': app_id,
        'app_name': f.app_name if f else app_id,
        'fields': fields_out,
        'plans': plans_out,
        'plan_options': plan_options,
        'codes': codes_out,
    }, ensure_ascii=False)


def update_app_setting(work_dir: str, app_id: str, key: str, value_json: str) -> str:
    ctx = init_context(work_dir)
    cfg = _resolve_app_config(ctx, app_id)
    if cfg is None:
        return json.dumps({'ok': False, 'error': 'no config'})
    raw_val = json.loads(value_json)
    cur = getattr(cfg, key)
    if isinstance(cur, bool):
        val = bool(raw_val)
    elif isinstance(cur, int):
        val = int(raw_val)
    elif isinstance(cur, float):
        val = float(raw_val)
    else:
        val = str(raw_val)
    setattr(cfg, key, val)
    return json.dumps({'ok': True, 'key': key, 'value': getattr(cfg, key)}, ensure_ascii=False)


def charge_plan_action(work_dir: str, action: str, payload_json: str) -> str:
    ctx = init_context(work_dir)
    cfg = _resolve_app_config(ctx, 'charge_plan')
    data = json.loads(payload_json) if payload_json else {}
    if action == 'add':
        from zzz_od.application.charge_plan.charge_plan_config import ChargePlanItem
        item = ChargePlanItem(
            category_name=data.get('category_name', '实战模拟室'),
            mission_type_name=data.get('mission_type_name', '基础材料'),
            mission_name=data.get('mission_name', '调查专项'),
            plan_times=int(data.get('plan_times', 1)),
            card_num=str(data.get('card_num', '默认数量')),
            auto_battle_config=data.get('auto_battle_config', '全配队通用'),
        )
        cfg.add_plan(item)
    elif action == 'delete':
        cfg.delete_plan(int(data['idx']))
    elif action == 'move_up':
        cfg.move_up(int(data['idx']))
    elif action == 'reset_runs':
        for p in cfg.plan_list:
            p.run_times = 0
        cfg.save()
    return get_app_settings(work_dir, 'charge_plan')


def notorious_hunt_action(work_dir: str, action: str, payload_json: str) -> str:
    ctx = init_context(work_dir)
    cfg = _resolve_app_config(ctx, 'notorious_hunt')
    data = json.loads(payload_json) if payload_json else {}
    if action == 'add':
        from zzz_od.application.charge_plan.charge_plan_config import ChargePlanItem
        item = ChargePlanItem(
            tab_name='训练',
            category_name='恶名狩猎',
            mission_type_name=data.get('mission_type_name', ''),
            mission_name=None,
            level=data.get('level', '默认等级'),
            auto_battle_config=data.get('auto_battle_config', '全配队通用'),
            plan_times=int(data.get('plan_times', 1)),
            notorious_hunt_buff_num=int(data.get('notorious_hunt_buff_num', 1)),
        )
        cfg.add_plan(item)
    elif action == 'delete':
        cfg.delete_plan(int(data['idx']))
    elif action == 'move_up':
        cfg.move_up(int(data['idx']))
    elif action == 'reset_runs':
        for p in cfg.plan_list:
            p.run_times = 0
        cfg.save()
    return get_app_settings(work_dir, 'notorious_hunt')


def redemption_code_action(work_dir: str, action: str, code: str) -> str:
    ctx = init_context(work_dir)
    cfg = _resolve_app_config(ctx, 'redemption_code')
    if action == 'add' and code.strip():
        codes = list(cfg.code_list)
        if code.strip() not in codes:
            codes.append(code.strip())
            cfg.update('code_list', codes)
    elif action == 'delete':
        codes = [c for c in cfg.code_list if c != code]
        cfg.update('code_list', codes)
    return get_app_settings(work_dir, 'redemption_code')


def get_game_settings(work_dir: str) -> str:
    ctx = init_context(work_dir)
    gc = ctx.game_config
    keys = [
        ('turn_dx', gc.turn_dx),
        ('key_normal_attack', gc.key_normal_attack),
        ('key_dodge', gc.key_dodge),
        ('key_special_attack', gc.key_special_attack),
        ('key_ultimate', gc.key_ultimate),
        ('key_switch_next', gc.key_switch_next),
        ('key_switch_prev', gc.key_switch_prev),
        ('key_interact', gc.key_interact),
    ]
    return json.dumps([{'key': k, 'label': _FIELD_LABELS.get(k, k), 'value': v, 'type': 'float' if isinstance(v, float) else 'str'} for k, v in keys], ensure_ascii=False)


def update_game_setting(work_dir: str, key: str, value_json: str) -> str:
    ctx = init_context(work_dir)
    gc = ctx.game_config
    raw_val = json.loads(value_json)
    cur = getattr(gc, key)
    setattr(gc, key, float(raw_val) if isinstance(cur, float) else str(raw_val))
    return json.dumps({'ok': True})


_stop_requested = False
_current_task_label = ''


def _send_vd_tap(x: int, y: int) -> bool:
    try:
        with socket.create_connection(('127.0.0.1', 27016), timeout=3.0) as s:
            s.sendall(f'TAP {int(x)} {int(y)}\n'.encode('utf-8'))
            resp = s.recv(256).decode('utf-8', errors='replace').strip()
            return resp.startswith('OK')
    except OSError:
        return False


def _ensure_entered_game(ctx) -> bool:
    """若遊戲仍在登入/進入遊戲/加載畫面，透過 VirtualDisplay TAP 進入並等待加載完成。"""
    import time
    from one_dragon.base.geometry.point import Point
    from one_dragon.utils.log_utils import log

    ctx.init_controller()
    ctx.controller.init_before_context_run()
    login_keywords = (
        '按一下進入遊戲', '点击进入游戏', 'Click to Enter', '點擊登入', '点击登录', 'Tap to Log In',
        '进入游戏', '進入遊戲', 'Enter Game',
    )
    loading_keywords = ('加載', '加载', 'Loading', '下載', '下载', '進入遊戲')

    for _ in range(25):
        if _stop_requested:
            return False
        img = ctx.controller.get_screenshot()
        if img is None:
            time.sleep(1.0)
            continue
        ocr_map = ctx.ocr.run_ocr(img)
        matched = None
        is_loading = False
        for text, mrl in ocr_map.items():
            if any(kw in text for kw in login_keywords):
                matched = (text, mrl)
                break
            if any(kw in text for kw in loading_keywords):
                is_loading = True

        if matched is not None:
            log.info('偵測到啟動/登入畫面 [%s]，進入遊戲', matched[0])
            if getattr(ctx, 'is_android_gamepad_mode', False):
                ctx.controller.btn_tap('south')
            else:
                mrl = matched[1]
                if len(mrl) > 0:
                    pt = mrl.max.center
                    _send_vd_tap(pt.x, pt.y)
                    ctx.controller.click(pt)
                else:
                    _send_vd_tap(960, 825)
                    ctx.controller.click(Point(960, 825))
            time.sleep(3.0)
            continue

        if is_loading:
            log.info('偵測到遊戲加載中，等待進入遊戲...')
            time.sleep(2.5)
            continue

        # 既不在登入畫面也不在加載畫面，代表已進入遊戲
        return True

    return False


def run_app(work_dir: str, app_id: str, loop: bool = False) -> str:
    global _stop_requested, _current_task_label
    import time
    _stop_requested = False
    ctx = init_context(work_dir)
    factories = {f.app_id: f for f in _get_factories(ctx)}
    f = factories.get(app_id)
    group_id = 'one_dragon' if (f is not None and f.default_group) else app_id
    _current_task_label = f.app_name if f is not None else app_id
    runs = 0
    ok = True
    try:
        while True:
            if _stop_requested:
                break
            ok = ctx.run_context.run_application(
                app_id=app_id,
                instance_idx=ctx.current_instance_idx,
                group_id=group_id,
            )
            runs += 1
            if not loop or _stop_requested or not ok:
                break
            time.sleep(1.0)
    finally:
        _current_task_label = ''
    return json.dumps({'ok': bool(ok), 'app_id': app_id, 'runs': runs}, ensure_ascii=False)


def run_one_dragon(work_dir: str) -> str:
    global _stop_requested, _current_task_label
    _stop_requested = False
    ctx = init_context(work_dir)
    _current_task_label = '一條龍日常'
    try:
        entered = _ensure_entered_game(ctx)
        if _stop_requested:
            return json.dumps({'ok': False, 'stopped': True}, ensure_ascii=False)
        if not entered:
            return json.dumps({'ok': False, 'error': '未能進入遊戲（仍停留在啟動/登入畫面）'}, ensure_ascii=False)
        ok = ctx.run_context.run_application(
            app_id='one_dragon',
            instance_idx=ctx.current_instance_idx,
            group_id='one_dragon',
        )
        return json.dumps({'ok': bool(ok)}, ensure_ascii=False)
    finally:
        _current_task_label = ''


def stop_current() -> str:
    global _stop_requested
    _stop_requested = True
    if _active_ctx is not None:
        _active_ctx.run_context.stop_running()
        return json.dumps({'ok': True})
    return json.dumps({'ok': False, 'reason': 'no active context'})


def toggle_pause_resume() -> str:
    if _active_ctx is not None:
        _active_ctx.run_context.switch_context_pause_and_run()
        return json.dumps({
            'ok': True,
            'paused': bool(_active_ctx.run_context.is_context_pause),
        })
    return json.dumps({'ok': False, 'paused': False})


def get_run_state() -> str:
    if _active_ctx is not None:
        rc = _active_ctx.run_context
        running = bool(rc.is_context_running or rc.is_context_pause or _current_task_label)
        paused = bool(rc.is_context_pause)
        return json.dumps({
            'running': running,
            'paused': paused,
            'label': _current_task_label,
        }, ensure_ascii=False)
    return json.dumps({'running': False, 'paused': False, 'label': ''})


def self_test_all(work_dir: str) -> str:
    """在實機上依序測試截圖、OCR、27015 輸入與全部 30 個應用的啟動/執行/停止。"""
    import time
    ctx = init_context(work_dir)
    report: dict[str, Any] = {'screenshot': None, 'ocr': None, 'apps': {}}

    try:
        ctx.init_controller()
        ctx.controller.init_before_context_run()
        img = ctx.controller.get_screenshot()
        if img is not None:
            report['screenshot'] = {'ok': True, 'shape': list(img.shape), 'mean': float(img.mean())}
            ocr_res = ctx.ocr.run_ocr(img)
            report['ocr'] = {'ok': True, 'keys': list(ocr_res.keys())[:10]}
        else:
            report['screenshot'] = {'ok': False, 'error': 'None returned'}
    except Exception as e:
        import traceback
        report['screenshot'] = {'ok': False, 'error': f'{type(e).__name__}: {e}', 'tb': traceback.format_exc()}

    factories = _get_factories(ctx)
    for f in factories:
        if f.app_id in ('operation_debug', 'screenshot_helper'):
            continue
        err_holder = []

        def _runner(app_id=f.app_id, is_def=f.default_group):
            try:
                gid = 'one_dragon' if is_def else app_id
                ctx.run_context.run_application(
                    app_id=app_id,
                    instance_idx=ctx.current_instance_idx,
                    group_id=gid,
                )
            except Exception as exc:
                import traceback
                err_holder.append(f'{type(exc).__name__}: {exc}\n{traceback.format_exc()}')

        t = threading.Thread(target=_runner, daemon=True)
        t.start()
        time.sleep(1.5)
        ctx.run_context.stop_running()
        t.join(timeout=5.0)
        if err_holder:
            report['apps'][f.app_id] = {'ok': False, 'error': err_holder[0]}
        elif t.is_alive():
            report['apps'][f.app_id] = {'ok': False, 'error': 'stop_running timeout (thread still alive)'}
        else:
            report['apps'][f.app_id] = {'ok': True}

    return json.dumps(report, ensure_ascii=False)


# ----------------------------------------------------------------------
# 資源管理 API (下載源 / 代理 / OCR 與 ONNX 模型)
# ----------------------------------------------------------------------

def get_resource_state(work_dir: str) -> str:
    ctx = init_context(work_dir)
    from one_dragon.base.config.basic_model_config import get_ocr_opts
    from one_dragon.base.matcher.ocr.onnx_ocr_matcher import get_final_file_list

    source_options = [
        {'label': item.label, 'value': item.value}
        for item in ctx.repo_config.resource_source_options
    ]
    env = {
        'resource_source': ctx.env_config.resource_source,
        'resource_source_options': source_options,
        'proxy_type': ctx.env_config.proxy_type,
        'personal_proxy': ctx.env_config.personal_proxy,
        'gh_proxy_url': ctx.env_config.gh_proxy_url,
        'resource_download_no_confirm': bool(ctx.env_config.resource_download_no_confirm),
    }

    models = []
    ocr_cur = ctx.model_config.ocr
    ocr_opts = [opt.label for opt in get_ocr_opts()]
    ocr_installed = all(os.path.isfile(p) for p in get_final_file_list(ocr_cur))
    models.append({
        'config_key': 'ocr',
        'display_name': 'OCR 識別模型',
        'current': ocr_cur,
        'default_model': ocr_opts[0] if ocr_opts else ocr_cur,
        'options': ocr_opts,
        'has_gpu': True,
        'gpu_config_key': 'ocr_use_gpu',
        'use_gpu': bool(ctx.model_config.ocr_use_gpu),
        'installed': ocr_installed,
    })

    for res in ctx.model_config.get_model_resources():
        cur = ctx.model_config.get_model_current(res)
        opts = [opt.label for opt in ctx.model_config.get_model_options(res)]
        installed = ctx.model_config._are_model_files_complete(res, cur)
        models.append({
            'config_key': res.config_key,
            'display_name': res.display_name,
            'current': cur,
            'default_model': res.default_model,
            'options': opts,
            'has_gpu': res.gpu_config_key is not None,
            'gpu_config_key': res.gpu_config_key or '',
            'use_gpu': bool(ctx.model_config.get(res.gpu_config_key, False)) if res.gpu_config_key else False,
            'installed': installed,
        })

    return json.dumps({'env': env, 'models': models}, ensure_ascii=False)


def update_resource_setting(work_dir: str, payload_json: str) -> str:
    ctx = init_context(work_dir)
    data = json.loads(payload_json)
    if 'resource_source' in data:
        ctx.env_config.resource_source = str(data['resource_source'])
    if 'proxy_type' in data:
        ctx.env_config.proxy_type = str(data['proxy_type'])
        ctx.env_config.init_system_proxy()
    if 'personal_proxy' in data:
        ctx.env_config.personal_proxy = str(data['personal_proxy'])
        ctx.env_config.init_system_proxy()
    if 'gh_proxy_url' in data:
        ctx.env_config.gh_proxy_url = str(data['gh_proxy_url'])
    if 'resource_download_no_confirm' in data:
        ctx.env_config.resource_download_no_confirm = bool(data['resource_download_no_confirm'])
    if 'ocr' in data:
        ctx.model_config.ocr = str(data['ocr'])
    if 'ocr_use_gpu' in data:
        ctx.model_config.ocr_use_gpu = bool(data['ocr_use_gpu'])
    if 'model_key' in data and 'model_value' in data:
        ctx.model_config.update(str(data['model_key']), str(data['model_value']))
    if 'gpu_key' in data and 'gpu_value' in data:
        ctx.model_config.update(str(data['gpu_key']), bool(data['gpu_value']))
    return get_resource_state(work_dir)


def download_resource_model(work_dir: str, config_key: str) -> str:
    ctx = init_context(work_dir)
    from one_dragon.base.config.basic_model_config import get_ocr_opts
    from one_dragon.base.web.zip_downloader import ZipDownloader
    from one_dragon.utils.log_utils import log

    param = None
    if config_key == 'ocr':
        cur = ctx.model_config.ocr
        for opt in get_ocr_opts():
            if opt.label == cur:
                param = opt.value
                break
    else:
        for res in ctx.model_config.get_model_resources():
            if res.config_key == config_key:
                cur = ctx.model_config.get_model_current(res)
                for opt in ctx.model_config.get_model_options(res):
                    if opt.label == cur:
                        param = opt.value
                        break
                break

    if param is None:
        return json.dumps({'ok': False, 'message': f'找不到模型設定: {config_key}'}, ensure_ascii=False)

    log.info(f'[資源管理] 開始下載模型: {config_key}')
    downloader = ZipDownloader(param)
    ok = downloader.download(
        source_order=ctx.env_config.get_resource_source_order(),
        ghproxy_url=ctx.env_config.gh_proxy_url if ctx.env_config.is_gh_proxy else None,
        proxy_url=ctx.env_config.personal_proxy if ctx.env_config.is_personal_proxy else None,
        skip_if_existed=False,
        fallback_on_slow=ctx.env_config.is_resource_source_auto,
    )
    if ok and config_key == 'ocr':
        try:
            ctx.init_ocr()
        except Exception as exc:
            log.error(f'[資源管理] 重新載入 OCR 失敗: {exc}')
    msg = f'{config_key} 下載並解壓完成' if ok else f'{config_key} 下載失敗，請檢查網路或代理設定'
    log.info(f'[資源管理] {msg}')
    return json.dumps({'ok': bool(ok), 'message': msg}, ensure_ascii=False)


# ----------------------------------------------------------------------
# 插件管理與插件商店 API
# ----------------------------------------------------------------------

def get_plugins_state(work_dir: str, force_market: bool = False) -> str:
    ctx = init_context(work_dir)
    from one_dragon.base.operation.application.plugin_info import PluginSource
    from one_dragon.base.operation.application.plugin_market import get_plugin_market_service

    installed = []
    installed_by_id = {}
    for info in ctx.factory_manager.third_party_plugins:
        dir_name = info.plugin_dir.name if info.plugin_dir else ''
        item = {
            'app_id': info.app_id,
            'name': info.app_name or info.app_id,
            'version': info.version or '',
            'author': info.author or '',
            'description': info.description or '',
            'dir_name': dir_name,
            'source': info.source.name,
            'can_delete': bool(info.plugin_dir is not None and info.source == PluginSource.THIRD_PARTY),
        }
        installed.append(item)
        installed_by_id[info.app_id] = item
        if dir_name:
            installed_by_id[dir_name] = item

    market_list = []
    market_error = ''
    try:
        snapshot = get_plugin_market_service().load(force=force_market)
        for p in snapshot.plugins:
            if not p.is_listed:
                continue
            inst_item = installed_by_id.get(p.plugin_id)
            rel = p.latest
            market_list.append({
                'plugin_id': p.plugin_id,
                'name': p.name,
                'author': p.author_name or '',
                'version': p.latest_version or '',
                'description': p.summary or '',
                'download_url': rel.download_url if rel else '',
                'installed': inst_item is not None,
                'installed_version': inst_item['version'] if inst_item else '',
            })
    except Exception as exc:
        market_error = str(exc)

    return json.dumps({
        'installed': installed,
        'market': market_list,
        'market_error': market_error,
    }, ensure_ascii=False)


def plugin_action(work_dir: str, action: str, payload_json: str = '{}') -> str:
    ctx = init_context(work_dir)
    from one_dragon.base.operation.application.plugin_import_service import PluginImportService
    from one_dragon.utils.log_utils import log

    data = json.loads(payload_json or '{}')
    svc = PluginImportService(ctx)

    if action == 'delete':
        dir_name = str(data.get('dir_name', '')).strip()
        if not dir_name:
            return json.dumps({'ok': False, 'message': '缺少插件目錄名稱'}, ensure_ascii=False)
        plugins_dir = ctx.plugins_dir
        if plugins_dir is None:
            return json.dumps({'ok': False, 'message': '找不到 plugins 目錄'}, ensure_ascii=False)
        target_dir = plugins_dir / dir_name
        res = svc.delete_plugin(target_dir)
        if res.success:
            ctx.refresh_application_registration()
        return json.dumps({'ok': bool(res.success), 'message': res.message}, ensure_ascii=False)

    if action == 'import_zip':
        zip_path = str(data.get('zip_path', '')).strip()
        if not zip_path or not os.path.isfile(zip_path):
            return json.dumps({'ok': False, 'message': f'找不到 ZIP 檔案: {zip_path}'}, ensure_ascii=False)
        res = svc.import_plugin(zip_path, overwrite=True)
        if res.success:
            ctx.refresh_application_registration()
        return json.dumps({'ok': bool(res.success), 'message': res.message}, ensure_ascii=False)

    if action == 'install_market':
        url = str(data.get('download_url', '')).strip()
        plugin_id = str(data.get('plugin_id', 'plugin')).strip() or 'plugin'
        if not url:
            return json.dumps({'ok': False, 'message': '此插件沒有可下載的發行版 URL'}, ensure_ascii=False)
        import tempfile
        import urllib.request

        if ctx.env_config.is_gh_proxy and 'github.com' in url and ctx.env_config.gh_proxy_url:
            proxy_prefix = ctx.env_config.gh_proxy_url.rstrip('/')
            url = f'{proxy_prefix}/{url}'

        log.info(f'[插件商店] 正在下載插件 {plugin_id}: {url}')
        tmp_path = os.path.join(tempfile.gettempdir(), f'{plugin_id}.zip')
        req = urllib.request.Request(url, headers={'User-Agent': 'OneDragon-Android/1.0'})
        with urllib.request.urlopen(req, timeout=60) as resp, open(tmp_path, 'wb') as out_f:
            out_f.write(resp.read())
        res = svc.import_plugin(tmp_path, overwrite=True)
        try:
            os.remove(tmp_path)
        except OSError:
            pass
        if res.success:
            ctx.refresh_application_registration()
        return json.dumps({'ok': bool(res.success), 'message': res.message}, ensure_ascii=False)

    return json.dumps({'ok': False, 'message': f'未知插件操作: {action}'}, ensure_ascii=False)


# ----------------------------------------------------------------------
# 迷失之地 (lost_void) 運行記錄與挑戰配置
# ----------------------------------------------------------------------

def lost_void_action(work_dir: str, action: str, payload_json: str = '{}') -> str:
    ctx = init_context(work_dir)
    from zzz_od.application.hollow_zero.lost_void import lost_void_const
    from zzz_od.application.hollow_zero.lost_void.lost_void_challenge_config import (
        LostVoidPeriodBuffNo,
        get_all_lost_void_challenge_config,
    )

    cfg = _resolve_app_config(ctx, lost_void_const.APP_ID)
    rec = ctx.run_context.get_run_record(lost_void_const.APP_ID, ctx.current_instance_idx)
    data = json.loads(payload_json or '{}')

    if action == 'reset_record' and rec is not None:
        rec.reset_record()
        rec.reset_for_weekly()

    if action == 'update_challenge' and cfg is not None:
        target_name = str(data.get('module_name') or cfg.challenge_config)
        for cc in get_all_lost_void_challenge_config():
            if cc.module_name == target_name:
                if getattr(cc, '_sample', False):
                    cc.copy_new()
                    cfg.challenge_config = cc.module_name
                if 'auto_battle' in data:
                    cc.auto_battle = str(data['auto_battle'])
                if 'artifact_priority_new' in data:
                    cc.artifact_priority_new = bool(data['artifact_priority_new'])
                if 'period_buff_no' in data:
                    cc.period_buff_no = str(data['period_buff_no'])
                break

    if rec is None:
        record_summary = '無運行記錄'
    elif rec.bounty_commission_complete:
        record_summary = '已完成懸賞委託（如有誤可點擊重置）'
    elif rec.period_reward_complete:
        record_summary = '已完成週期獎勵（如有誤可點擊重置）'
    elif rec.eval_point_complete:
        record_summary = '已完成業績點（如有誤可點擊重置）'
    else:
        record_summary = f'通關次數：本日 {rec.daily_run_times} / 本週 {rec.weekly_run_times}'

    cur_cc_name = cfg.challenge_config if cfg is not None else ''
    cur_cc_obj = None
    for cc in get_all_lost_void_challenge_config():
        if cc.module_name == cur_cc_name:
            cur_cc_obj = {
                'module_name': cc.module_name,
                'auto_battle': cc.auto_battle,
                'artifact_priority_new': bool(cc.artifact_priority_new),
                'period_buff_no': cc.period_buff_no,
            }
            break

    return json.dumps({
        'record_summary': record_summary,
        'challenge': cur_cc_obj,
        'auto_battle_choices': _list_auto_battle_names(work_dir),
        'period_buff_choices': [e.value.value for e in LostVoidPeriodBuffNo],
    }, ensure_ascii=False)


def audit_all_endpoints(work_dir: str) -> str:
    ctx = init_context(work_dir)
    report = {'ok': True, 'errors': {}, 'app_settings_checked': 0}
    checks = {
        'get_one_dragon_apps': lambda: get_one_dragon_apps(work_dir),
        'get_all_apps': lambda: get_all_apps(work_dir),
        'get_settings': lambda: get_settings(work_dir),
        'get_game_settings': lambda: get_game_settings(work_dir),
        'get_resource_state': lambda: get_resource_state(work_dir),
        'get_plugins_state': lambda: get_plugins_state(work_dir, force_market=True),
        'lost_void_action': lambda: lost_void_action(work_dir, 'get_state'),
    }
    for name, fn in checks.items():
        try:
            raw = fn()
            json.loads(raw)
        except Exception as exc:
            report['ok'] = False
            report['errors'][name] = f'{type(exc).__name__}: {exc}'

    for f in _get_factories(ctx):
        report['app_settings_checked'] += 1
        try:
            raw = get_app_settings(work_dir, f.app_id)
            data = json.loads(raw)
            for field in data.get('fields', []):
                if not field.get('label'):
                    raise ValueError(f'Missing label for {field.get("key")}')
        except Exception as exc:
            report['ok'] = False
            report['errors'][f'app_settings:{f.app_id}'] = f'{type(exc).__name__}: {exc}'

    return json.dumps(report, ensure_ascii=False)
