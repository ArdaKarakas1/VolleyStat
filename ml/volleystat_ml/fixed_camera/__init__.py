"""EXPERIMENT: rally finder for a camera that stands still behind the end line (kind BASELINE).

The finder looks for a ball that flies above the heads of the players, for players who
stand still before a serve and move after it, and for the whistle of the referee. It uses
picture and sound when the video has both, and one of them when it has only one.

It is a set of rules with settings, not a trained model. It was measured on one match. The
settings were chosen on the first two sets. In the other two, looked at once and by the
frozen version 0.1, it found 76 of 87 rallies with 88 proposals when it used picture and
sound, 60 with 83 proposals from the picture alone and 48 with 88 from the sound alone. An
AI wrote the labels and no person confirmed them. One match says nothing about another
hall. The same recording with a camera that sways by two pixels, with a dark grainy
picture or with a silent sound track gave much worse results, and version 0.1 does not
notice any of the three. measurements/fixed_camera_1/README.md has every number.

The finder knows nothing about the court or the score, so it never proposes a winner and
never produces a confidence value. The default finder of the package is segmenter.py.

Intervals count from the first picture of the video, as in segmenter.py. Known limit of
version 0.1: when the sound of a file starts before its picture, the sound is not moved by
that difference, and the two do not fit together.
"""
from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterator

import numpy as np

from ..segmenter import OK, TOO_SHORT, DecodeError, Interval, ProgressCallback, SegmenterError
from .decode import SOUND_RATE_HZ, Streams, picture_blocks, probe, sound_blocks
from .flights import picture_evidence
from .picture import PictureFeatures, picture_features
from .rallies import Candidate, find
from .settings import FinderSettings
from .sound import SoundFeatures, sound_features, whistles

ALGORITHM_ID = "ball-in-the-air"
# Stored proposals carry this version. Change it whenever the algorithm or a setting
# changes: the one clean measurement belongs to version 0.1.
ALGORITHM_VERSION = "0.1"
EXPERIMENT_NOTE = ("Experiment for a camera that stands still behind the end line. Measured on one match only. "
                   "A person has to check every proposed rally.")

# The whole video was looked at and no stretch of it earned enough points to be proposed.
# OK and TOO_SHORT mean what they mean in segmenter.py.
NO_RALLY = "NO_RALLY"

PICTURE, SOUND = "picture", "sound"
# What the caller may ask for. AUTO takes what the video has.
AUTO = "auto"
INPUTS = {AUTO: (PICTURE, SOUND), "both": (PICTURE, SOUND), PICTURE: (PICTURE,), SOUND: (SOUND,)}

# A picture wider than this against its height is no picture of a court. The width stays
# bounded, because the memory of the finder grows with it.
_MAX_WIDTH_PX = 4096
_MIN_WIDTH_CELLS = 4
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
    # The rest is None where the input it comes from was not used.
    frames_processed: int | None = None
    frames_expected: int | None = None
    # Diagnostics for a person who looks for the reason of a poor result. None of them is a
    # confidence.
    picture_noise: float | None = None   # grey levels
    flights: int | None = None           # chains of spots above the players
    whistles: int | None = None          # held high tones, voices among them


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
    fps = _sampled_fps(streams.frame_rate, settings) if PICTURE in wanted else 0.0
    seconds = streams.duration_ms / 1000
    expected = max(1, round(seconds * fps)) if PICTURE in wanted else 0
    work = _Progress(progress, expected, max(1, round(seconds * _PICTURES_PER_SOUND_SECOND)) if SOUND in wanted else 0)

    pictures = _read_picture(path, streams, fps, settings, demuxer, work) if PICTURE in wanted else None
    sound = _read_sound(path, settings, demuxer, work) if SOUND in wanted else None
    if sound is None and (inputs != AUTO or pictures is None) and SOUND in wanted:
        raise InputMissing("the sound track of the video is empty")
    work.end()

    evidence = picture_evidence(pictures, settings) if pictures is not None else None
    intervals = _intervals(find(evidence, sound, settings), streams.duration_ms)
    too_short = seconds < 2 * settings.min_rally_s + settings.min_pause_s
    return FinderResult(
        status=OK if intervals else TOO_SHORT if too_short else NO_RALLY,
        intervals=intervals,
        duration_ms=streams.duration_ms,
        inputs=tuple(name for name, used in ((PICTURE, pictures), (SOUND, sound)) if used is not None),
        frames_processed=None if pictures is None else len(pictures.change),
        frames_expected=None if pictures is None else expected,
        picture_noise=None if pictures is None else round(pictures.noise, 2),
        flights=None if evidence is None else len(evidence.flights),
        whistles=None if sound is None else len(whistles(sound, settings)),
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


def _sampled_fps(frame_rate: float, settings: FinderSettings) -> float:
    """The rate next to the wanted one that takes every n-th picture of the video."""
    return frame_rate / max(1, round(frame_rate / settings.sample_fps))


def _read_picture(path: Path, streams: Streams, fps: float, settings: FinderSettings, demuxer: str | None,
                  work: _Progress) -> PictureFeatures:
    height = settings.picture_height_px
    # The shape of the stored picture, with an even number of columns. A video that a phone
    # stores turned by 90 degrees is squeezed into that shape: a known limit of version 0.1.
    width = int(round(height * streams.width / streams.height / 2)) * 2
    width = min(max(width, _MIN_WIDTH_CELLS * settings.cell_px), _MAX_WIDTH_PX)
    with closing(picture_blocks(path, width, height, fps, demuxer=demuxer)) as blocks:
        features = picture_features(_counted(blocks, work.pictures_read), 1.0 / fps, settings)
    if not len(features.change):
        raise DecodeError("ffmpeg decoded no video frames")
    work.pictures_ended(len(features.change))
    return features


def _read_sound(path: Path, settings: FinderSettings, demuxer: str | None, work: _Progress) -> SoundFeatures | None:
    with closing(sound_blocks(path, demuxer=demuxer)) as blocks:
        return sound_features(_counted(blocks, lambda samples: work.sound_read(samples / SOUND_RATE_HZ)), settings)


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
