"""The whistle of the referee and the hits of the ball in the sound of a hall.

One pass over the sound writes four values every 10 ms. The whistle is a narrow high tone
that holds; a hit is a sudden broad noise.
"""
from __future__ import annotations

from typing import Iterable, NamedTuple

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view

from .decode import SOUND_RATE_HZ
from .settings import FinderSettings

# One spectrum covers 32 ms and the next one starts 10 ms later.
_WINDOW = 512
_HOP = 160
SECONDS_PER_STEP = _HOP / SOUND_RATE_HZ
_WINDOW_SECONDS = _WINDOW / SOUND_RATE_HZ
# The loudness that tells a whistle from a soft tone is read here.
_WHISTLE_BAND_HZ = (2900, 4100)
# A hit is loud in all of these. The band of the whistle is left out.
_HIT_BANDS_HZ = ((200, 500), (500, 1000), (1000, 1700), (1700, 2400), (4600, 6000), (6000, 7800))
# Silence has no logarithm. Both values lie far below the noise of any microphone.
_LEAST_POWER = 1e-10
_LEAST_BAND_POWER = 1e-7
# A tone is compared with the middle of the 29 lines around it (0.9 kHz). That level changes
# slowly, so it is worked out for every fourth line only.
_LINES_BESIDE = 14
_LEVEL_EVERY = 4
# The tone is looked at in every second step, and one in five values within its holding time
# may drop out.
_TONE_EVERY = 2
_DROPOUTS_ONE_IN = 5
# A hit is measured against the loudness this many steps before; a single band can not add
# more than the limit, which keeps one click in one band from passing for a hit.
_RISE_STEPS = 3
_RISE_LIMIT_DB = 30
# Steps over which the loudness of the whistle band is smoothed (0.11 s).
_LOUDNESS_STEPS = 11
_STEPS_PER_SECOND = int(round(1 / SECONDS_PER_STEP))
# Usual and highest loudness, as percentiles: a single bang is not the highest. They are read
# in a moving window, once for so many seconds.
_USUAL_AND_HIGHEST = (50, 99)
_LEVEL_SECONDS = 10
# A second whose whistle band stays below this holds no sound: the last bit of a 16-bit
# recording alone gives about this much.
_SILENCE_DB = -50.0


class SoundFeatures(NamedTuple):
    # All in decibels, one value per step.
    tone: np.ndarray   # how far a narrow high line stands above its neighbours while it holds
    high: np.ndarray   # loudness of the whistle band
    hit: np.ndarray    # rise of the loudness, mean over the bands of a hit
    low: np.ndarray    # loudness of those bands


class Hits(NamedTuple):
    times_s: np.ndarray
    strengths_db: np.ndarray


def sound_features(blocks: Iterable[np.ndarray], settings: FinderSettings) -> SoundFeatures | None:
    """None when the sound is shorter than one spectrum."""
    frequency = np.arange(_WINDOW // 2 + 1) * SOUND_RATE_HZ / _WINDOW
    window = np.hanning(_WINDOW).astype(np.float32)
    whistle_band = _band(frequency, _WHISTLE_BAND_HZ)
    hit_bands = [_band(frequency, band) for band in _HIT_BANDS_HZ]
    line_from, line_to = np.searchsorted(frequency, (settings.whistle_low_hz, settings.whistle_high_hz))
    hold = int(round(settings.tone_hold_s / SECONDS_PER_STEP / _TONE_EVERY)) | 1   # odd, so that it has a middle
    dropouts = hold // _DROPOUTS_ONE_IN

    left_over = np.zeros(0, np.float32)      # samples that did not fill a whole step
    unheld: np.ndarray | None = None         # tone values whose holding time goes on in the next block
    done = 0
    tones, highs, lows = [], [], []
    for block in blocks:
        samples = np.concatenate([left_over, block])
        steps = (len(samples) - _WINDOW) // _HOP + 1
        if steps <= 0:
            left_over = samples
            continue
        frames = sliding_window_view(samples, _WINDOW)[::_HOP][:steps]
        power = np.abs(np.fft.rfft(frames * window, axis=1)) ** 2 + _LEAST_POWER
        left_over = samples[steps * _HOP:]
        highs.append(10 * np.log10(power[:, whistle_band].sum(1)))
        lows.append(np.stack([10 * np.log10(power[:, band].sum(1) + _LEAST_BAND_POWER) for band in hit_bands], 1))

        stands_out = _narrow_lines(power[(-done) % _TONE_EVERY::_TONE_EVERY], line_from, line_to)
        done += steps
        joined = stands_out if unheld is None else np.concatenate([unheld, stands_out])
        if len(joined) >= hold:
            held = np.partition(sliding_window_view(joined, hold, axis=0), dropouts, axis=-1)[..., dropouts]
            tones.append(held.max(1))
            unheld = joined[-(hold - 1):]
        else:
            unheld = joined
    if not highs:
        return None

    high, low = np.concatenate(highs), np.concatenate(lows)
    tone = np.concatenate(tones) if tones else np.zeros(0)
    # A held value belongs to the middle of its holding time.
    tone = np.repeat(np.concatenate([np.zeros(hold // 2), tone, np.zeros(hold)]), _TONE_EVERY)[:len(high)]
    rise = np.zeros(len(low))
    rise[_RISE_STEPS:] = np.minimum(low[_RISE_STEPS:] - low[:-_RISE_STEPS], _RISE_LIMIT_DB).mean(1)
    return SoundFeatures(tone.astype(np.float32), high.astype(np.float32), rise.astype(np.float32),
                         low.mean(1).astype(np.float32))


def _band(frequency: np.ndarray, band_hz: tuple[float, float]) -> np.ndarray:
    return (frequency >= band_hz[0]) & (frequency < band_hz[1])


def _narrow_lines(power: np.ndarray, line_from: int, line_to: int) -> np.ndarray:
    """Decibels by which each line of the whistle range stands above the lines around it."""
    lines = 10 * np.log10(power[:, line_from - _LINES_BESIDE:line_to + _LINES_BESIDE])
    around = sliding_window_view(lines, 2 * _LINES_BESIDE + 1, axis=1)
    level = np.repeat(np.median(around[:, _LEVEL_EVERY // 2::_LEVEL_EVERY], axis=-1), _LEVEL_EVERY, axis=1)
    level = level[:, :line_to - line_from]
    above = lines[:, _LINES_BESIDE:_LINES_BESIDE + level.shape[1]] - level
    # A tone that wavers moves to the next line and back; the best of three lines follows it.
    above[:, 1:-1] = np.maximum(np.maximum(above[:, 1:-1], above[:, :-2]), above[:, 2:])
    return above


class SoundSigns(NamedTuple):
    """What the rules read. Times are seconds."""
    # Rows (start, end) of held loud high tones, voices among them.
    whistles: np.ndarray
    hits: Hits
    # Loudness against the usual loudness around that time, in decibels, one value per step.
    loudness: np.ndarray
    # One value per second: whether there is any sound at all, and whether the referee can be
    # heard around that time. Where he can not, a missing whistle says nothing.
    heard: np.ndarray
    referee: np.ndarray


def sound_signs(features: SoundFeatures, settings: FinderSettings) -> SoundSigns:
    heard, loud, usual = _levels(features, settings)
    found = _whistles(features, loud, settings)
    return SoundSigns(found, hits(features, settings), features.low - _per_step(usual, len(features.low)), heard,
                      _referee(found, heard, settings))


def _levels(features: SoundFeatures, settings: FinderSettings) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """For every second: whether there is sound, how loud a whistle has to be around that
    time, and the usual loudness of the bands of the hits."""
    steps = len(features.high)
    seconds = -(-steps // _STEPS_PER_SECOND)
    heard = np.array([np.median(features.high[first:first + _STEPS_PER_SECOND]) > _SILENCE_DB
                      for first in range(0, steps, _STEPS_PER_SECOND)])
    loud, usual = np.full(seconds, np.inf), np.zeros(seconds)
    with_sound = np.repeat(heard, _STEPS_PER_SECOND)[:steps]
    half = int(settings.sound_window_s / 2)
    for first in range(0, seconds, _LEVEL_SECONDS):
        window = slice(max(0, first - half) * _STEPS_PER_SECOND, (first + _LEVEL_SECONDS + half) * _STEPS_PER_SECOND)
        inside = with_sound[window]
        if inside.any():
            middle, highest = np.percentile(features.high[window][inside], _USUAL_AND_HIGHEST)
            loud[first:first + _LEVEL_SECONDS] = middle + settings.whistle_loud * (highest - middle)
            usual[first:first + _LEVEL_SECONDS] = np.median(features.low[window][inside])
    return heard, loud, usual


def _per_step(values: np.ndarray, steps: int) -> np.ndarray:
    return np.repeat(values, _STEPS_PER_SECOND)[:steps]


def _whistles(features: SoundFeatures, loud: np.ndarray, settings: FinderSettings) -> np.ndarray:
    """Rows (start s, end s) of held loud high tones."""
    loudness = np.convolve(features.high, np.ones(_LOUDNESS_STEPS) / _LOUDNESS_STEPS, "same")
    on = (features.tone >= settings.tone_db) & (loudness >= _per_step(loud, len(loudness)))
    # A step stands for the middle of its spectrum, and a tone is only on from the middle of
    # its holding time.
    middle, half_hold = _WINDOW_SECONDS / 2, settings.tone_hold_s / 2
    found = [(first * SECONDS_PER_STEP + middle - half_hold, last * SECONDS_PER_STEP + middle + half_hold)
             for first, last in _runs(on, int(settings.whistle_join_s / SECONDS_PER_STEP))]
    return np.array([(start, end) for start, end in found if end - start >= settings.whistle_min_s]).reshape(-1, 2)


def _referee(found: np.ndarray, heard: np.ndarray, settings: FinderSettings) -> np.ndarray:
    sure = np.zeros(len(heard) + 1)
    for start, end in found:
        if end - start >= settings.whistle_weak_s:
            sure[min(len(heard) - 1, max(0, int(start))) + 1] += 1
    total = np.cumsum(sure)
    second = np.arange(len(heard))
    half = int(settings.referee_window_s / 2)
    near = total[np.minimum(second + half + 1, len(heard))] - total[np.maximum(second - half, 0)]
    return heard & (near >= settings.referee_whistles)


def _runs(mask: np.ndarray, longest_gap: int) -> list[tuple[int, int]]:
    """Inclusive (first, last) pairs of the stretches where `mask` is true, short gaps included."""
    on = np.flatnonzero(mask)
    if not len(on):
        return []
    cuts = np.flatnonzero(np.diff(on) > longest_gap)
    return list(zip(on[np.r_[0, cuts + 1]], on[np.r_[cuts, len(on) - 1]]))


def hits(features: SoundFeatures, settings: FinderSettings) -> Hits:
    """Sudden broad noises that are the strongest within `hit_apart_s`."""
    rise = features.hit
    strongest = rise > settings.hit_db
    for distance in range(1, int(settings.hit_apart_s / SECONDS_PER_STEP) + 1):
        strongest[distance:] &= rise[distance:] >= rise[:-distance]
        strongest[:-distance] &= rise[:-distance] > rise[distance:]
    at = np.flatnonzero(strongest)
    return Hits(at * SECONDS_PER_STEP - settings.hit_early_s, rise[at].astype(float))
