"""EXPERIMENT: rally finder for a camera that stands still behind the end line (kind BASELINE).

The finder looks for a ball that flies above the heads of the players, for players who
stand still before a serve and move after it, and for the whistle of the referee. It uses
picture and sound when the video has both, and one of them when it has only one.

It is a set of rules with settings, not a trained model. It was measured on one match, and
an AI wrote the labels that no person confirmed. The only clean test belongs to version 0.1:
in the two sets that had no part in its settings it found 76 of 87 rallies with 88
proposals when it used picture and sound. The errors of version 0.1 in the other two sets had
been read before version 0.2 was made, so no number of a later version is a clean test. One
match says nothing about another hall.

Later versions were made because 0.1 broke down on worse copies of that match: a swaying
camera, a grainy picture, a flickering light or a silent sound track (0.2), and somebody who
walks past the camera, a hard knock against the stand or a stand that somebody moves (0.3).
Their settings and rules were chosen on the first two sets and such copies of them.
measurements/fixed_camera_1/README.md has the numbers.

A video that does not suit the finder ends in a status of its own without any rally: the
camera pans, zooms or cuts, there is hardly any room above the players, or the picture is
too grainy. What only makes the result weaker is listed in `reasons`. checks.py has both.

The finder knows nothing about the court or the score, so it never proposes a winner and
never produces a confidence value. The default finder of the package is segmenter.py.

Intervals count from the first picture of the video, as in segmenter.py.
"""
from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterator

import numpy as np

from ..segmenter import OK, TOO_SHORT, DecodeError, Interval, ProgressCallback, SegmenterError
from .checks import (CAMERA_MOVES, CAMERA_SWAYS, CAMERA_WAS_MOVED, FEW_PICTURES, GRAINY_PICTURE, NO_ROOM_ABOVE, NO_SOUND,
                     NO_WHISTLE, PART_WITHOUT_SOUND, TOO_GRAINY, camera_work, reasons, refusal)
from .decode import SOUND_RATE_HZ, Streams, picture_blocks, probe, sound_blocks
from .flights import picture_evidence
from .picture import PictureFeatures, picture_features
from .rallies import Candidate, find
from .settings import FinderSettings
from .sound import SoundSigns, sound_features, sound_signs

ALGORITHM_ID = "ball-in-the-air"
# Stored proposals carry this version. Change it whenever the algorithm or a setting
# changes: the one clean measurement belongs to version 0.1.
ALGORITHM_VERSION = "0.3"
EXPERIMENT_NOTE = ("Experiment for a camera that stands still behind the end line. Measured on one match only. "
                   "A person has to check every proposed rally.")

# The whole video was looked at and no stretch of it earned enough points to be proposed.
# OK and TOO_SHORT mean what they mean in segmenter.py. A video that does not suit the finder
# ends in one of the statuses of checks.py, without any rally.
NO_RALLY = "NO_RALLY"
REFUSED = (CAMERA_MOVES, NO_ROOM_ABOVE, TOO_GRAINY)
REASONS = (CAMERA_SWAYS, CAMERA_WAS_MOVED, GRAINY_PICTURE, FEW_PICTURES, NO_SOUND, PART_WITHOUT_SOUND, NO_WHISTLE)

PICTURE, SOUND = "picture", "sound"
# What the caller may ask for. AUTO takes what the video has.
AUTO = "auto"
INPUTS = {AUTO: (PICTURE, SOUND), "both": (PICTURE, SOUND), PICTURE: (PICTURE,), SOUND: (SOUND,)}

# No picture of a court is so much longer than wide. The longer side stays bounded, because
# the memory of the finder grows with it.
_MAX_SIDE_PX = 4096
# For the progress only: the sound of one second takes about as long as this many pictures.
_PICTURES_PER_SOUND_SECOND = 0.75


class InputMissing(SegmenterError):
    """The caller asked for the picture or the sound of a video that does not have it."""


@dataclass(frozen=True)
class FinderResult:
    status: str
    # Milliseconds from the first picture.
    intervals: tuple[Interval, ...]
    # Duration of the container, which can be longer than the picture.
    duration_ms: int
    # What the finder really used: PICTURE, SOUND or both, in this order.
    inputs: tuple[str, ...]
    # Members of REASONS: why the result may be weaker than usual.
    reasons: tuple[str, ...] = ()
    # The rest is None where the input it comes from was not used, or too short to measure it.
    frames_processed: int | None = None
    frames_expected: int | None = None
    # Diagnostics for a person who looks for the reason of a poor result. None of them is a
    # confidence.
    picture_grain: float | None = None       # grey levels
    camera_moving_share: float | None = None   # of the video: the camera pans, zooms or cuts
    camera_sway: float | None = None         # usual movement within two seconds, share of the shorter side
    free_share: float | None = None          # of the picture: above every place where people move
    flights: int | None = None               # chains of spots above the players
    sound_share: float | None = None         # of the video: seconds with usable sound
    whistles: int | None = None              # held high tones, voices among them


def find_rallies(
    path: Path,
    settings: FinderSettings | None = None,
    *,
    inputs: str = AUTO,
    demuxer: str | None = None,
    progress: ProgressCallback | None = None,
) -> FinderResult:
    """Propose rally intervals for one video of a camera that stands still behind the end line.

    `inputs` is a key of INPUTS. `demuxer` forces the input format for a file somebody
    uploaded. `progress(done, total)` counts sampled pictures; the sound counts as the
    pictures that take as long.

    Raises DecodeError when ffmpeg could not read the used parts of the file to their end,
    and InputMissing when the caller asked for an input the file does not have.
    """
    settings = settings or FinderSettings()
    streams = probe(path, demuxer)
    wanted = _wanted(streams, inputs)
    fps, few_pictures = _sampled_fps(streams.frame_rate, settings) if PICTURE in wanted else (0.0, False)
    seconds = streams.duration_ms / 1000
    expected = max(1, round(seconds * fps)) if PICTURE in wanted else 0
    work = _Progress(progress, expected, max(1, round(seconds * _PICTURES_PER_SOUND_SECOND)) if SOUND in wanted else 0)

    pictures = _read_picture(path, streams, fps, settings, demuxer, work) if PICTURE in wanted else None
    sound = _read_sound(path, streams, settings, demuxer, work) if SOUND in wanted else None
    if sound is None and (inputs != AUTO or pictures is None) and SOUND in wanted:
        raise InputMissing("there is no sound in the sound track of the video")
    work.end()

    evidence = picture_evidence(pictures, settings) if pictures is not None else None
    camera = camera_work(pictures, settings) if pictures is not None else None
    refused = refusal(pictures, camera, evidence.free_share, settings) if pictures is not None else None
    # The duration of some containers counts from a clock that starts late, so the length of
    # the picture is taken from its pictures.
    shown_s = len(pictures.change) / fps if pictures is not None else seconds - streams.before_picture_s
    intervals = () if refused else _intervals(find(evidence, sound, settings), round(shown_s * 1000))
    too_short = seconds < 2 * settings.min_rally_s + settings.min_pause_s
    sound_share = None if sound is None else min(1.0, float(sound.heard[:max(1, round(shown_s))].sum()) / max(1.0, shown_s))
    return FinderResult(
        status=OK if intervals else TOO_SHORT if too_short else refused or NO_RALLY,
        intervals=intervals,
        duration_ms=streams.duration_ms,
        inputs=tuple(name for name, used in ((PICTURE, pictures), (SOUND, sound)) if used is not None),
        reasons=reasons(pictures, camera, None if evidence is None else evidence.camera_places, sound, sound_share, settings,
                        few_pictures=few_pictures, sound_wanted=SOUND in INPUTS[inputs]),
        frames_processed=None if pictures is None else len(pictures.change),
        frames_expected=None if pictures is None else expected,
        picture_grain=None if pictures is None or pictures.grain is None else round(pictures.grain, 2),
        camera_moving_share=None if camera is None else round(camera.moving_share, 3),
        camera_sway=None if camera is None else round(camera.sway, 4),
        free_share=None if evidence is None else round(evidence.free_share, 3),
        flights=None if evidence is None else len(evidence.flights),
        sound_share=None if sound is None else round(sound_share, 3),
        whistles=None if sound is None else len(sound.whistles),
    )


def _wanted(streams: Streams, inputs: str) -> tuple[str, ...]:
    if inputs not in INPUTS:
        raise ValueError(f"inputs must be one of {', '.join(INPUTS)}")
    there = {PICTURE: streams.frame_rate is not None, SOUND: streams.has_sound}
    if inputs != AUTO:
        for name in INPUTS[inputs]:
            if not there[name]:
                raise InputMissing(f"the video has no {name}")
    wanted = tuple(name for name in INPUTS[inputs] if there[name])
    if not wanted:
        raise InputMissing("the video has no picture and no sound")
    return wanted


def _sampled_fps(frame_rate: float, settings: FinderSettings) -> tuple[float, bool]:
    """The rate next to the wanted one that takes every n-th picture of the video, and whether
    that leaves too few. Then it is the wanted rate, as long as the video has so many."""
    every_nth = frame_rate / max(1, round(frame_rate / settings.sample_fps))
    too_few = every_nth < settings.least_fps_share * settings.sample_fps
    return settings.sample_fps if too_few and frame_rate > settings.sample_fps else every_nth, too_few


def _read_picture(path: Path, streams: Streams, fps: float, settings: FinderSettings, demuxer: str | None,
                  work: _Progress) -> PictureFeatures:
    # The shorter side has its fixed length, whether the phone lay or stood. Even numbers only.
    shorter = min(streams.width, streams.height)
    width, height = (min(int(round(settings.picture_side_px * side / shorter / 2)) * 2, _MAX_SIDE_PX)
                     for side in (streams.width, streams.height))
    with closing(picture_blocks(path, width, height, fps, demuxer=demuxer)) as blocks:
        features = picture_features(_counted(blocks, work.pictures_read), 1.0 / fps, settings)
    if not len(features.change):
        raise DecodeError("ffmpeg decoded no video frames")
    work.pictures_ended(len(features.change))
    return features


def _read_sound(path: Path, streams: Streams, settings: FinderSettings, demuxer: str | None, work: _Progress) -> SoundSigns | None:
    """None when there is no sound in the track."""
    with closing(sound_blocks(path, demuxer=demuxer, skip_s=streams.before_picture_s)) as blocks:
        features = sound_features(_counted(blocks, lambda samples: work.sound_read(samples / SOUND_RATE_HZ)), settings)
    signs = None if features is None else sound_signs(features, settings)
    return signs if signs is not None and signs.heard.any() else None


def _counted(blocks: Iterator[np.ndarray], report: Callable[[int], None]) -> Iterator[np.ndarray]:
    """The blocks, with a report of how much of them was worked on so far."""
    done = 0
    for block in blocks:
        yield block
        done += len(block)
        report(done)


def _intervals(rallies: list[Candidate], duration_ms: int) -> tuple[Interval, ...]:
    # The end of a rally is reckoned from the last sight of the ball and can fall behind the
    # end of the video.
    whole = (Interval(int(round(rally.start_s * 1000)), min(int(round(rally.end_s * 1000)), duration_ms)) for rally in rallies)
    return tuple(interval for interval in whole if interval.start_ms < interval.end_ms)


class _Progress:
    """Puts the picture and the sound on one scale, in sampled pictures."""

    def __init__(self, callback: ProgressCallback | None, pictures: int, sound: int) -> None:
        self._callback, self._pictures, self._sound = callback, pictures, sound
        self._last = (0, 0)

    def pictures_read(self, done: int) -> None:
        # The expected number comes from the duration of the container and can be a picture
        # or two short.
        self._pictures = max(self._pictures, done)
        self._report(done)

    def pictures_ended(self, done: int) -> None:
        self._pictures = done

    def sound_read(self, seconds: float) -> None:
        self._report(self._pictures + min(self._sound, int(seconds * _PICTURES_PER_SOUND_SECOND)))

    def end(self) -> None:
        self._report(self._pictures + self._sound)

    def _report(self, done: int) -> None:
        now = (done, self._pictures + self._sound)
        if self._callback is not None and now != self._last:
            self._last = now
            self._callback(*now)
