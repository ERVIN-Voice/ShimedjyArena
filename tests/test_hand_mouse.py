"""Unit tests for HandMouse PC Control (anti-misclick gesture mouse engine)."""

from __future__ import annotations

from pathlib import Path

import numpy as np

from build_exe_handmouse.generate_icon import generate_icon
from hand_mouse.cursor_engine import (
    HandMouseConfig,
    HandMouseController,
    PointerMode,
    extract_aim_point,
    map_norm_to_screen,
)
from hand_mouse.main import parse_args
from hand_mouse.win_input import ScreenBounds, VirtualPointerBackend
from windows.hand_detection import GestureEvent, GestureType, HandDetectionResult, Point2D


def _make_21_landmarks(
    anchor_x: float,
    anchor_y: float,
    *,
    tip_dx: float = 0.0,
    tip_dy: float = -0.14,
) -> tuple[Point2D, ...]:
    """Synthesize 21 normalized hand landmarks with controllable index fingertip shift."""
    pts = [Point2D(anchor_x, anchor_y) for _ in range(21)]
    pts[0] = Point2D(anchor_x, anchor_y + 0.08)   # wrist
    pts[5] = Point2D(anchor_x - 0.02, anchor_y)   # index MCP
    pts[9] = Point2D(anchor_x + 0.01, anchor_y)   # middle MCP
    pts[8] = Point2D(anchor_x + tip_dx, anchor_y + tip_dy)  # index tip
    return tuple(pts)


def _hand_event(
    gesture: GestureType,
    x: float,
    y: float,
    *,
    t: float,
    pinch_ratio: float = 0.85,
    tip_dx: float = 0.0,
    tip_dy: float = -0.14,
) -> GestureEvent:
    lm = _make_21_landmarks(x, y, tip_dx=tip_dx, tip_dy=tip_dy)
    hand = HandDetectionResult(
        detected=True,
        confidence=0.95,
        palm_center=Point2D(x, y),
        pinch_ratio=pinch_ratio,
        tracker_name="mediapipe",
        landmarks_21=lm,
    )
    return GestureEvent(
        gesture=gesture,
        confidence=0.95,
        timestamp=t,
        hand=hand,
        smoothed_palm=Point2D(x, y),
    )


def test_anchor_aim_point_ignores_fingertip_shift_during_pinch() -> None:
    lm_open = _make_21_landmarks(0.50, 0.50, tip_dx=0.0, tip_dy=-0.15)
    lm_pinching = _make_21_landmarks(0.50, 0.50, tip_dx=-0.06, tip_dy=-0.03)

    h_open = HandDetectionResult(detected=True, confidence=0.95, palm_center=Point2D(0.5, 0.5), landmarks_21=lm_open, tracker_name="mediapipe")
    h_pinch = HandDetectionResult(detected=True, confidence=0.95, palm_center=Point2D(0.5, 0.5), landmarks_21=lm_pinching, tracker_name="mediapipe")

    # Classic fingertip shifts drastically when pinching...
    tip_open = extract_aim_point(h_open, aim_source="index_tip")
    tip_pinch = extract_aim_point(h_pinch, aim_source="index_tip")
    assert tip_open is not None and tip_pinch is not None
    assert tip_open.distance_to(tip_pinch) > 0.10

    # ...whereas knuckle/palm anchor stays rock-steady (zero pinch drift!)
    anc_open = extract_aim_point(h_open, aim_source="anchor")
    anc_pinch = extract_aim_point(h_pinch, aim_source="anchor")
    assert anc_open is not None and anc_pinch is not None
    assert anc_open.distance_to(anc_pinch) < 1e-6


def test_active_zone_mapping_reaches_full_screen_edges() -> None:
    bounds = ScreenBounds(0, 0, 1920, 1080)
    cfg = HandMouseConfig(mirror_x=False, active_zone_x0=0.15, active_zone_x1=0.85, active_zone_y0=0.15, active_zone_y1=0.85)

    lx, ly = map_norm_to_screen(Point2D(0.15, 0.15), bounds, cfg)
    rx, ry = map_norm_to_screen(Point2D(0.85, 0.85), bounds, cfg)
    assert lx == 0.0 and ly == 0.0
    assert rx == 1919.0 and ry == 1079.0


def test_pre_pinch_freeze_lock_and_cancel_prevents_misclicks() -> None:
    ptr = VirtualPointerBackend(ScreenBounds(0, 0, 1920, 1080))
    cfg = HandMouseConfig(
        mirror_x=False,
        left_click_confirm_sec=0.12,
        freeze_on_pre_pinch=True,
        pre_pinch_freeze_ratio=0.56,
        yield_to_physical_mouse=False,
    )
    ctrl = HandMouseController(ptr, cfg)

    # 1. Aim cleanly at target
    s_aim = ctrl.update(_hand_event(GestureType.POINT, 0.50, 0.50, t=1.0, pinch_ratio=0.90), now=1.0)
    assert s_aim.mode == PointerMode.AIM
    aim_x, aim_y = s_aim.target_x, s_aim.target_y

    # 2. Fingers begin closing -> PRE_CLICK_LOCK freezes target even if hand jitters slightly!
    s_pre = ctrl.update(_hand_event(GestureType.POINT, 0.512, 0.508, t=1.03, pinch_ratio=0.47), now=1.03)
    assert s_pre.mode == PointerMode.PRE_CLICK_LOCK
    assert s_pre.target_locked is True
    assert (s_pre.target_x, s_pre.target_y) == (aim_x, aim_y)

    # 3. Brief pinch released BEFORE left_click_confirm_sec -> ZERO clicks fired!
    s_short = ctrl.update(_hand_event(GestureType.PINCH, 0.515, 0.510, t=1.05, pinch_ratio=0.30), now=1.05)
    assert s_short.mode == PointerMode.LEFT_HOLD
    assert (s_short.target_x, s_short.target_y) == (aim_x, aim_y)
    ctrl.update(_hand_event(GestureType.POINT, 0.50, 0.50, t=1.10, pinch_ratio=0.88), now=1.10)
    assert not any(ev[0] == "down" for ev in ptr.events)

    # 4. Full confirmed pinch fires LMB at exact frozen pixel!
    ctrl.update(_hand_event(GestureType.PINCH, 0.50, 0.50, t=1.20, pinch_ratio=0.30), now=1.20)
    s_fire = ctrl.update(_hand_event(GestureType.PINCH, 0.508, 0.506, t=1.35, pinch_ratio=0.28), now=1.35)
    assert s_fire.last_click is not None
    assert s_fire.last_click.kind == "left"
    assert (s_fire.last_click.x, s_fire.last_click.y) == (aim_x, aim_y)
    assert ("down", ("left", aim_x, aim_y)) in ptr.events
    assert ("up", ("left", aim_x, aim_y)) in ptr.events


def test_double_click_magnetic_snap_and_drag_and_drop() -> None:
    ptr = VirtualPointerBackend(ScreenBounds(0, 0, 1920, 1080))
    cfg = HandMouseConfig(
        mirror_x=False,
        left_click_confirm_sec=0.08,
        double_click_window_sec=0.60,
        double_click_snap_px=45.0,
        drag_hold_sec=0.30,
        yield_to_physical_mouse=False,
    )
    ctrl = HandMouseController(ptr, cfg)

    # First click
    s1 = ctrl.update(_hand_event(GestureType.POINT, 0.50, 0.50, t=1.0), now=1.0)
    ctrl.update(_hand_event(GestureType.PINCH, 0.50, 0.50, t=1.02, pinch_ratio=0.28), now=1.02)
    s_c1 = ctrl.update(_hand_event(GestureType.PINCH, 0.50, 0.50, t=1.12, pinch_ratio=0.28), now=1.12)
    assert s_c1.last_click is not None and s_c1.last_click.kind == "left"
    first_pt = (s1.target_x, s1.target_y)

    # Release and drift slightly (~15 px), then second pinch snaps magnetically to first_pt!
    ctrl.update(_hand_event(GestureType.POINT, 0.507, 0.504, t=1.20), now=1.20)
    ctrl.update(_hand_event(GestureType.PINCH, 0.507, 0.504, t=1.25, pinch_ratio=0.28), now=1.25)
    s_c2 = ctrl.update(_hand_event(GestureType.PINCH, 0.507, 0.504, t=1.36, pinch_ratio=0.28), now=1.36)
    assert s_c2.last_click is not None and s_c2.last_click.kind == "double"
    assert (s_c2.last_click.x, s_c2.last_click.y) == first_pt

    # Keep holding pinch past drag_hold_sec and sweep right -> Drag & Drop!
    s_drag = ctrl.update(_hand_event(GestureType.PINCH, 0.65, 0.50, t=1.70, pinch_ratio=0.28), now=1.70)
    assert s_drag.mode == PointerMode.DRAG
    assert "left" in ptr.pressed
    assert s_drag.target_x > first_pt[0]

    # Release pinch -> mouse_up('left')
    ctrl.update(_hand_event(GestureType.POINT, 0.65, 0.50, t=1.80, pinch_ratio=0.85), now=1.80)
    assert "left" not in ptr.pressed


def test_right_click_scroll_and_physical_mouse_yield() -> None:
    ptr = VirtualPointerBackend(ScreenBounds(0, 0, 1920, 1080))
    cfg = HandMouseConfig(
        mirror_x=False,
        right_click_confirm_sec=0.25,
        scroll_on_fist=True,
        hscroll_on_palm=True,
        yield_to_physical_mouse=True,
        physical_mouse_override_px=25.0,
        physical_mouse_yield_sec=1.0,
    )
    ctrl = HandMouseController(ptr, cfg)

    # Aim
    s_aim = ctrl.update(_hand_event(GestureType.POINT, 0.45, 0.45, t=1.0), now=1.0)
    aim_pt = (s_aim.target_x, s_aim.target_y)

    # PEACE held -> Right Click at frozen target
    ctrl.update(_hand_event(GestureType.PEACE, 0.45, 0.45, t=1.05), now=1.05)
    s_rmb = ctrl.update(_hand_event(GestureType.PEACE, 0.46, 0.46, t=1.35), now=1.35)
    assert s_rmb.mode == PointerMode.RIGHT_HOLD
    assert s_rmb.last_click is not None and s_rmb.last_click.kind == "right"
    assert (s_rmb.last_click.x, s_rmb.last_click.y) == aim_pt

    # Open palm moving RIGHT -> horizontal wheel scroll
    ctrl.update(_hand_event(GestureType.RECEIVE_PET, 0.30, 0.50, t=1.50), now=1.50)
    s_hscr = ctrl.update(_hand_event(GestureType.RECEIVE_PET, 0.60, 0.50, t=1.55), now=1.55)
    assert s_hscr.mode == PointerMode.SCROLL
    assert any(ev[0] == "hscroll" for ev in ptr.events)

    # FIST of the leading hand -> vertical wheel scroll (cursor stays put)
    pos_before_fist = (ptr.cursor_x, ptr.cursor_y)
    ctrl.update(_hand_event(GestureType.FIST, 0.55, 0.65, t=1.65), now=1.65)
    s_fist = ctrl.update(_hand_event(GestureType.FIST, 0.55, 0.35, t=1.75), now=1.75)
    assert s_fist.mode == PointerMode.SCROLL
    assert any(ev[0] == "scroll" and ev[1] > 0 for ev in ptr.events)
    assert (ptr.cursor_x, ptr.cursor_y) == pos_before_fist

    # User grabs physical mouse and moves 150 px away -> controller politely yields
    ptr.cursor_x += 150
    s_yield = ctrl.update(_hand_event(GestureType.POINT, 0.25, 0.25, t=1.75), now=1.75)
    assert s_yield.mode == PointerMode.PAUSED
    assert s_yield.yielded_to_mouse is True


def test_cli_parse_args_and_icon_generation(tmp_path: Path) -> None:
    ns = parse_args(["--camera", "ps3_eye", "--camera-index", "2", "--paused", "--tray", "--self-test"])
    assert ns.camera == "ps3_eye"
    assert ns.camera_index == 2
    assert ns.paused is True
    assert ns.tray is True
    assert ns.self_test is True

    ico = generate_icon(tmp_path / "test_reticle.ico")
    assert ico.exists() and ico.stat().st_size > 1000


def test_threaded_camera_reader_end_to_end_with_hand_mouse() -> None:
    import time
    from windows.camera import ThreadedCameraReader, create_camera
    from windows.hand_detection import GestureRecognizer, OpenCVHandDetector

    cam = create_camera("synthetic")
    reader = ThreadedCameraReader(cam, max_poll_hz=60.0)
    assert reader.start() is True
    try:
        frame = None
        for _ in range(40):
            frame, _ = reader.get_latest(0)
            if frame is not None:
                break
            time.sleep(0.01)
        assert frame is not None
        rec = GestureRecognizer(detector=OpenCVHandDetector(), hold_frames=1)
        ctrl = HandMouseController(VirtualPointerBackend(ScreenBounds(0, 0, 1920, 1080)))
        ev = rec.process_frame(frame)
        st = ctrl.update(ev, now=1.0)
        assert st.target_x >= 0 and st.target_y >= 0
    finally:
        reader.stop()


# ---------------------------------------------------------------------------
# Two-hand PC control (second hand = system actions, never moves the cursor)
# ---------------------------------------------------------------------------


def _two_hand_controller(**cfg_overrides) -> tuple[HandMouseController, VirtualPointerBackend]:
    ptr = VirtualPointerBackend(ScreenBounds(0, 0, 1920, 1080))
    cfg = HandMouseConfig(
        mirror_x=False,
        left_click_confirm_sec=0.05,
        yield_to_physical_mouse=False,
        **cfg_overrides,
    )
    return HandMouseController(ptr, cfg), ptr


def test_second_hand_pinch_fires_right_click_at_frozen_target() -> None:
    ctrl, _ptr = _two_hand_controller()

    aim = ctrl.update(_hand_event(GestureType.POINT, 0.50, 0.50, t=1.0, pinch_ratio=0.90), now=1.0)
    assert aim.mode == PointerMode.AIM
    target = (aim.target_x, aim.target_y)

    # Second hand starts a pinch: RMB is armed, cursor must NOT move
    armed = ctrl.update(
        _hand_event(GestureType.POINT, 0.50, 0.50, t=1.05, pinch_ratio=0.90),
        now=1.05,
        second=_hand_event(GestureType.PINCH, 0.22, 0.50, t=1.05, pinch_ratio=0.30),
    )
    assert armed.two_hand is True
    assert armed.second_gesture == GestureType.PINCH
    assert armed.second_action.startswith("ПКМ")
    assert (armed.target_x, armed.target_y) == target

    # Confirmation window elapsed -> right click fires exactly at the frozen pixel
    fired = ctrl.update(
        _hand_event(GestureType.POINT, 0.50, 0.50, t=1.20, pinch_ratio=0.90),
        now=1.20,
        second=_hand_event(GestureType.PINCH, 0.22, 0.50, t=1.20, pinch_ratio=0.30),
    )
    assert fired.last_click is not None
    assert fired.last_click.kind == "right"
    assert (fired.last_click.x, fired.last_click.y) == target
    assert (fired.target_x, fired.target_y) == target
    assert fired.second_action == "ПКМ ✓"


def test_second_hand_peace_gives_double_click() -> None:
    ctrl, _ptr = _two_hand_controller()
    ctrl.update(_hand_event(GestureType.POINT, 0.40, 0.55, t=1.0, pinch_ratio=0.90), now=1.0)
    ctrl.update(
        _hand_event(GestureType.POINT, 0.40, 0.55, t=1.05, pinch_ratio=0.90),
        now=1.05,
        second=_hand_event(GestureType.PEACE, 0.75, 0.50, t=1.05, pinch_ratio=0.72),
    )
    state = ctrl.update(
        _hand_event(GestureType.POINT, 0.40, 0.55, t=1.25, pinch_ratio=0.90),
        now=1.25,
        second=_hand_event(GestureType.PEACE, 0.75, 0.50, t=1.25, pinch_ratio=0.72),
    )
    assert state.last_click is not None
    assert state.last_click.kind == "double"
    assert state.second_action.startswith("2×ЛКМ")


def test_second_hand_fist_freezes_cursor_while_primary_moves() -> None:
    ctrl, _ptr = _two_hand_controller()
    start = ctrl.update(_hand_event(GestureType.POINT, 0.40, 0.40, t=1.0, pinch_ratio=0.90), now=1.0)
    frozen = (start.target_x, start.target_y)

    # Primary hand sweeps far right, second hand holds a fist -> cursor stays put
    state = ctrl.update(
        _hand_event(GestureType.POINT, 0.80, 0.80, t=1.30, pinch_ratio=0.90),
        now=1.30,
        second=_hand_event(GestureType.FIST, 0.20, 0.50, t=1.30, pinch_ratio=0.30),
    )
    assert state.mode == PointerMode.CLUTCH
    assert state.second_action == "ЗАМОРОЗКА"
    assert (state.target_x, state.target_y) == frozen

    # Second hand opens (POINT) -> cursor catches up again
    resumed = ctrl.update(
        _hand_event(GestureType.POINT, 0.80, 0.80, t=1.60, pinch_ratio=0.90),
        now=1.60,
        second=_hand_event(GestureType.POINT, 0.20, 0.50, t=1.60, pinch_ratio=0.90),
    )
    assert resumed.mode == PointerMode.AIM
    assert (resumed.target_x, resumed.target_y) != frozen


def test_second_hand_open_palm_scrolls_the_wheel() -> None:
    ctrl, ptr = _two_hand_controller()
    ctrl.update(_hand_event(GestureType.POINT, 0.40, 0.40, t=1.0, pinch_ratio=0.90), now=1.0)

    scroll_events = 0
    for i, palm_y in enumerate([0.60, 0.50, 0.40, 0.30]):
        ctrl.update(
            _hand_event(GestureType.POINT, 0.40, 0.40, t=1.1 + i * 0.1, pinch_ratio=0.90),
            now=1.1 + i * 0.1,
            second=_hand_event(GestureType.RECEIVE_PET, 0.20, palm_y, t=1.1 + i * 0.1, pinch_ratio=0.90),
        )
    scroll_events = sum(1 for kind, _ in ptr.events if kind == "scroll")
    assert scroll_events >= 1

    # Palm stopped moving -> no endless scrolling
    before = sum(1 for kind, _ in ptr.events if kind == "scroll")
    ctrl.update(
        _hand_event(GestureType.POINT, 0.40, 0.40, t=1.6, pinch_ratio=0.90),
        now=1.6,
        second=_hand_event(GestureType.RECEIVE_PET, 0.20, 0.30, t=1.6, pinch_ratio=0.90),
    )
    after = sum(1 for kind, _ in ptr.events if kind == "scroll")
    assert after == before


def test_both_peace_toggles_emergency_stop() -> None:
    ctrl, _ptr = _two_hand_controller()
    ctrl.update(_hand_event(GestureType.POINT, 0.5, 0.5, t=1.0, pinch_ratio=0.90), now=1.0)

    def both_peace(t: float):
        return ctrl.update(
            _hand_event(GestureType.PEACE, 0.4, 0.5, t=t, pinch_ratio=0.72),
            now=t,
            second=_hand_event(GestureType.PEACE, 0.6, 0.5, t=t, pinch_ratio=0.72),
        )

    both_peace(1.05)
    engaged = both_peace(1.75)  # held past emergency_stop_hold_sec (0.6 s)
    assert engaged.emergency_paused is True
    assert engaged.mode == PointerMode.PAUSED
    assert engaged.pending_action == "СТОП-КРАН"
    # The combo must NOT fire a right click / double click on either hand
    assert engaged.last_click is None

    # While engaged nothing moves or clicks, even with a pointing hand
    idle = ctrl.update(_hand_event(GestureType.POINT, 0.9, 0.9, t=2.0, pinch_ratio=0.90), now=2.0)
    assert idle.mode == PointerMode.PAUSED
    assert idle.last_click is None

    # Panel/F8 resume clears the stop-cock
    ctrl.set_emergency_paused(False)
    resumed = ctrl.update(_hand_event(GestureType.POINT, 0.5, 0.5, t=2.4, pinch_ratio=0.90), now=2.4)
    assert resumed.mode == PointerMode.AIM
    assert resumed.emergency_paused is False


def test_two_hand_recognizer_splits_hands_and_keeps_state_separate() -> None:
    from hand_mouse.two_hand import TwoHandGestureRecognizer, split_two_hands
    from windows.camera import CameraFrame

    class FakeTwoHandDetector:
        name = "fake_two_hand"

        def __init__(self) -> None:
            self.pair: tuple[HandDetectionResult, HandDetectionResult | None] = (
                HandDetectionResult(detected=False),
                None,
            )

        def detect(self, frame) -> HandDetectionResult:  # pragma: no cover - compatibility shim
            return self.pair[0]

        def detect_two(self, frame):
            return self.pair

    def hand(x: float, y: float) -> HandDetectionResult:
        return HandDetectionResult(
            detected=True,
            confidence=0.95,
            palm_center=Point2D(x, y),
            landmarks_21=_make_21_landmarks(x, y),
            tracker_name="mediapipe",
        )

    right = hand(0.70, 0.50)
    left = hand(0.25, 0.50)
    leading, secondary = split_two_hands([left, right], mirrored=True)
    assert leading is right and secondary is left

    detector = FakeTwoHandDetector()
    detector.pair = (left, right)  # detector order is irrelevant, roles are re-split
    rec = TwoHandGestureRecognizer(detector, hold_frames=1, mirrored=True)
    frame = CameraFrame(
        frame_bgr=np.zeros((48, 64, 3), dtype=np.uint8),
        timestamp=1.0,
        frame_index=0,
        source_kind="test",
    )
    out = rec.process_frame(frame)
    assert out.hand_count == 2
    assert out.secondary is not None
    assert out.primary_hand is right
    assert out.secondary_hand is left


def test_every_pose_has_an_action_on_both_hands() -> None:
    """Full two-hand map: no pose is left without a defined action."""
    ctrl, ptr = _two_hand_controller()
    ctrl.update(_hand_event(GestureType.POINT, 0.45, 0.45, t=1.0, pinch_ratio=0.90), now=1.0)

    # Leading hand: FIST -> vertical scroll, OPEN PALM -> horizontal scroll, PEACE -> RMB
    ctrl.update(_hand_event(GestureType.FIST, 0.55, 0.60, t=1.10, pinch_ratio=0.30), now=1.10)
    fist_scroll = ctrl.update(_hand_event(GestureType.FIST, 0.55, 0.38, t=1.20, pinch_ratio=0.30), now=1.20)
    assert fist_scroll.mode == PointerMode.SCROLL
    assert fist_scroll.pending_action.startswith("СКРОЛЛ ✊")

    ctrl.update(_hand_event(GestureType.RECEIVE_PET, 0.30, 0.50, t=1.30, pinch_ratio=0.90), now=1.30)
    palm_scroll = ctrl.update(_hand_event(GestureType.RECEIVE_PET, 0.62, 0.50, t=1.40, pinch_ratio=0.90), now=1.40)
    assert palm_scroll.mode == PointerMode.SCROLL
    assert palm_scroll.pending_action.startswith("СКРОЛЛ 🖐")

    # Second hand: every pose is labelled
    labels = {}
    for gesture, expect in (
        (GestureType.PINCH, "ПКМ"),
        (GestureType.PEACE, "2×ЛКМ"),
        (GestureType.FIST, "ЗАМОРОЗКА"),
        (GestureType.RECEIVE_PET, "СКРОЛЛ"),
        (GestureType.POINT, "ТОЧНО"),
    ):
        state = ctrl.update(
            _hand_event(GestureType.POINT, 0.45, 0.45, t=2.0, pinch_ratio=0.90),
            now=2.0,
            second=_hand_event(gesture, 0.75, 0.50, t=2.0, pinch_ratio=0.72),
        )
        labels[gesture] = state.second_action
        assert state.second_action.startswith(expect), (gesture, state.second_action)

    # POINT of the second hand is precision mode: the cursor moves much less than usual
    ptr.cursor_x, ptr.cursor_y = 960, 540
    ctrl_fast, ptr_fast = _two_hand_controller()
    ctrl_fast.update(_hand_event(GestureType.POINT, 0.40, 0.40, t=1.0, pinch_ratio=0.90), now=1.0)
    fast = ctrl_fast.update(_hand_event(GestureType.POINT, 0.70, 0.70, t=1.20, pinch_ratio=0.90), now=1.20)

    ctrl_precise, _ = _two_hand_controller()
    ctrl_precise.update(_hand_event(GestureType.POINT, 0.40, 0.40, t=1.0, pinch_ratio=0.90), now=1.0)
    precise = ctrl_precise.update(
        _hand_event(GestureType.POINT, 0.70, 0.70, t=1.20, pinch_ratio=0.90),
        now=1.20,
        second=_hand_event(GestureType.POINT, 0.80, 0.50, t=1.20, pinch_ratio=0.90),
    )
    assert precise.second_action == "ТОЧНО"
    fast_dx = abs(fast.target_x - 960)
    precise_dx = abs(precise.target_x - 960)
    assert precise_dx < fast_dx * 0.6
