"""Two-hand PC control: the leading hand drives the cursor, the second hand fires actions.

This module bridges MediaPipe's two-hand output (`MediaPipeHandDetector.detect_two`) with the
anti-misclick `HandMouseController`:

* **Leading hand** — everything that already worked: cursor aim, pre-pinch freeze, LMB click,
  double click, drag & drop, palm scroll.
* **Second hand** — never moves the pointer, only triggers system actions at the frozen pixel:
  `PINCH` -> RMB, `PEACE` -> double click, `FIST` -> cursor freeze (clutch),
  open palm -> vertical wheel scroll, `POINT` -> precision (slow) cursor.
  Both hands showing `PEACE` for 0.6 s -> emergency stop (pause / resume).

Each hand gets its own `GestureRecognizer`, so a pinch on one hand never leaks its debounce,
hysteresis or velocity state into the other hand.
"""

from __future__ import annotations

from dataclasses import dataclass

from windows.hand_detection import (
    CameraFrame,
    GestureEvent,
    GestureRecognizer,
    HandDetectionResult,
    HandDetector,
)


@dataclass(frozen=True)
class TwoHandFrame:
    """One camera frame resolved into a leading hand and an optional second hand."""

    primary: GestureEvent
    secondary: GestureEvent | None = None
    hand_count: int = 0
    primary_hand: HandDetectionResult | None = None
    secondary_hand: HandDetectionResult | None = None

    @property
    def two_hand(self) -> bool:
        return self.secondary is not None and self.secondary.hand.detected


class _StaticHandDetector(HandDetector):
    """Detector adapter that replays a hand produced by the upstream two-hand pass."""

    def __init__(self) -> None:
        self._hand = HandDetectionResult(detected=False, tracker_name="mediapipe")

    def feed(self, hand: HandDetectionResult | None) -> None:
        self._hand = hand or HandDetectionResult(detected=False, tracker_name="mediapipe")

    @property
    def name(self) -> str:
        return "two_hand_static"

    def detect(self, frame: CameraFrame) -> HandDetectionResult:
        return self._hand


def _palm_x(hand: HandDetectionResult) -> float:
    """Palm X inside the frame that was handed to the recognizer."""
    lm = hand.landmarks_21
    if len(lm) >= 21:
        return (lm[0].x + lm[5].x + lm[9].x + lm[13].x + lm[17].x) / 5.0
    if hand.palm_center is not None:
        return hand.palm_center.x
    return 0.5


def split_two_hands(
    hands: list[HandDetectionResult],
    *,
    mirrored: bool = True,
) -> tuple[HandDetectionResult | None, HandDetectionResult | None]:
    """Assign `(leading, secondary)` roles.

    `mirrored=True` means the incoming frame is already flipped like a selfie preview, so the
    user's right hand sits on the right side of the image (max X) and leads. With
    `mirrored=False` the frame is unmirrored, the right hand sits on the left, and the
    left-most hand leads — the dominant hand keeps driving the cursor in both cases.
    """
    detected = [h for h in hands if h.detected]
    if not detected:
        return None, None
    detected.sort(key=_palm_x, reverse=mirrored)
    leading = detected[0]
    secondary = detected[1] if len(detected) > 1 else None
    return leading, secondary


class TwoHandGestureRecognizer:
    """Runs two independent temporal gesture classifiers, one per hand."""

    def __init__(
        self,
        detector: HandDetector,
        *,
        hold_frames: int = 2,
        pinch_ratio_threshold: float = 0.40,
        pinch_release_threshold: float = 0.52,
        miss_tolerance: int = 1,
        mirrored: bool = True,
    ) -> None:
        self.detector = detector
        self._mirrored = bool(mirrored)
        self._primary_detector = _StaticHandDetector()
        self._secondary_detector = _StaticHandDetector()
        kwargs = dict(
            hold_frames=hold_frames,
            pinch_ratio_threshold=pinch_ratio_threshold,
            pinch_release_threshold=pinch_release_threshold,
            miss_tolerance=miss_tolerance,
        )
        self._primary_recognizer = GestureRecognizer(self._primary_detector, **kwargs)
        self._secondary_recognizer = GestureRecognizer(self._secondary_detector, **kwargs)

    @property
    def supports_two_hands(self) -> bool:
        return hasattr(self.detector, "detect_two")

    def set_mirrored(self, mirrored: bool) -> None:
        self._mirrored = bool(mirrored)
        self.reset()

    def reset(self) -> None:
        self._primary_recognizer.reset()
        self._secondary_recognizer.reset()

    def process_frame(self, frame: CameraFrame) -> TwoHandFrame:
        primary_hand: HandDetectionResult | None = None
        secondary_hand: HandDetectionResult | None = None

        detect_two = getattr(self.detector, "detect_two", None)
        if callable(detect_two):
            try:
                primary_hand, secondary_hand = detect_two(frame)
            except Exception:  # noqa: BLE001 - fall back to single-hand tracking
                primary_hand = self.detector.detect(frame)
                secondary_hand = None
        else:
            primary_hand = self.detector.detect(frame)

        # If the two-hand pass returned them in the "wrong" order for the current mirror mode,
        # re-split them so the dominant hand always leads.
        if primary_hand is not None and secondary_hand is not None:
            primary_hand, secondary_hand = split_two_hands(
                [primary_hand, secondary_hand],
                mirrored=self._mirrored,
            )

        self._primary_detector.feed(primary_hand)
        self._secondary_detector.feed(secondary_hand)

        primary_event = self._primary_recognizer.process_frame(frame)
        secondary_event = (
            self._secondary_recognizer.process_frame(frame)
            if secondary_hand is not None and secondary_hand.detected
            else None
        )

        count = 0
        if primary_hand is not None and primary_hand.detected:
            count += 1
        if secondary_hand is not None and secondary_hand.detected:
            count += 1

        return TwoHandFrame(
            primary=primary_event,
            secondary=secondary_event,
            hand_count=count,
            primary_hand=primary_hand,
            secondary_hand=secondary_hand,
        )
