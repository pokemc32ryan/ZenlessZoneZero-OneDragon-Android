"""戰鬥 HUD 守衛（供手把戰鬥流程複用）。"""

from __future__ import annotations

import threading
from collections.abc import Callable
from typing import TYPE_CHECKING

from one_dragon.utils import cv2_utils

if TYPE_CHECKING:
    from cv2.typing import MatLike
    from zzz_od.auto_battle.auto_battle_context import AutoBattleContext


class MacBattleHudGuard:
    """只接受普通攻擊按鈕或明確的連攜角色頭像，不接受結算畫面。"""

    def __init__(self, battle: AutoBattleContext) -> None:
        self.battle: AutoBattleContext = battle

    def __call__(self, image: MatLike) -> bool:
        if image is None or image.shape != (1080, 1920, 3):
            return False
        if self.battle.is_normal_attack_btn_available(image):
            return True
        agents = self.battle.agent_context.get_possible_agent_list()
        if not agents:
            return False
        for area in (self.battle.area_chain_1, self.battle.area_chain_2):
            part = cv2_utils.crop_image_only(image, area.rect)
            if self.battle._match_chain_agent_in(part, agents, area.rect) is not None:
                return True
        return False


class MacBattleInputScope:
    """單場戰鬥輸入狀態。"""

    def __init__(self, hud_check: Callable[[MatLike], bool]) -> None:
        self._hud_check: Callable[[MatLike], bool] = hud_check
        self._lock: threading.Lock = threading.Lock()
        self._blocked: bool = False

    @property
    def blocked(self) -> bool:
        with self._lock:
            return self._blocked

    def refresh(self, image: MatLike) -> bool:
        with self._lock:
            self._blocked = not self._hud_check(image)
            return not self._blocked
