"""How the whole picture moved and brightened from one picture to the next.

A phone on a stand sways, turns a little and jolts, and its exposure breathes. All of that
changes every pixel at once and buries a ball that changes a few. Six numbers describe it:
the shift in both directions, zoom, turn, and a step and a stretch of the brightness. They
are fitted to sharp and flat places all over the picture. People cover few of these places
and move on their own, so places that do not follow the rest count little or nothing.
"""
from __future__ import annotations

from typing import NamedTuple

import numpy as np

from .settings import FinderSettings

# Zoom, turn and stretch are counted per this many pixels or grey levels. All six numbers
# then have about the same size, which keeps the equations well behaved.
_UNIT = 100.0
_MIDDLE_GREY = 128
_ROUNDS = 6
# The fit ends when it moves the picture by less than this, in pixels per picture.
_FINE_ENOUGH = 0.003
# A place counts in full up to twice the usual misfit and not at all from six times on. The
# usual misfit is taken to be at least one grey level: compression leaves half of a still
# picture exactly as it was.
_FULL_UP_TO, _NOTHING_FROM, _LEAST_MISFIT = 2.0, 6.0, 1.0
# Holds the equations together in a picture without any sharp place.
_STEADY = 1e-3
# Places this near to the border can move out of the picture.
_MARGIN_PX = 4
# Grain alone lets two pictures fit about as badly as the grain is strong. Pictures that
# do not belong together fit at least this many times worse.
_OVER_GRAIN = 2.0
# The camera stands elsewhere when its picture lies farther away than this, in pixels. No edge
# counts for more than this percentile of all edges: people in bright shirts who changed their
# places are not the hall.
_ELSEWHERE_PX = 10
_STRONG_EDGE = 90
# A smaller movement of the corners, in pixels, and a smaller change of the light, in grey
# levels, are left alone: the correction would cost more sharpness and time than it gains.
_STANDS_STILL = 0.03
_SAME_LIGHT = 0.05


class Motion(NamedTuple):
    """From one picture to the next, one row per step. What stands at (x, y) stood at
    (x, y) - `offsets` of `field` in the picture before."""
    # (steps, 4): shift right, shift down, zoom, turn; the last two per 100 pixels.
    camera: np.ndarray
    # (steps, 2): grey levels added to a middle grey, and what every 100 levels above it get more.
    light: np.ndarray
    # Usual misfit in grey levels. It is large at a cut, where nothing fits.
    misfit: np.ndarray


def places(picture: np.ndarray, cell: int) -> np.ndarray:
    """The sharpest and the flattest pixel of every cell, as positions in the flat picture."""
    height, width = picture.shape
    sharp = np.full((height, width), -1.0, np.float32)
    sharp[1:-1, 1:-1] = (np.abs(picture[2:, 1:-1] - picture[:-2, 1:-1])
                         + np.abs(picture[1:-1, 2:] - picture[1:-1, :-2]))
    for edge in (slice(None, _MARGIN_PX), slice(-_MARGIN_PX, None)):
        sharp[edge], sharp[:, edge] = -1, -1
    rows, columns = height // cell, width // cell
    def in_cells(values: np.ndarray) -> np.ndarray:
        return values[:rows * cell, :columns * cell].reshape(rows, cell, columns, cell).swapaxes(1, 2).reshape(rows * columns, -1)
    values, position = in_cells(sharp), in_cells(np.arange(height * width).reshape(height, width))
    chosen = np.stack([values.argmax(1), np.where(values < 0, np.inf, values).argmin(1)], 1)
    inside = np.take_along_axis(values, chosen, 1) >= 0
    return np.take_along_axis(position, chosen, 1)[inside]


def motion(pictures: np.ndarray, at: np.ndarray) -> Motion:
    """`pictures` are float32 grey levels (steps + 1, height, width), `at` comes from places()."""
    steps, (height, width) = len(pictures) - 1, pictures.shape[1:]
    flat = pictures.reshape(steps + 1, -1)
    y, x = (values.astype(np.float32) for values in np.divmod(at, width))
    across, down = (x - width / 2) / _UNIT, (y - height / 2) / _UNIT
    now = flat[1:].take(at, axis=1)
    slope_x, slope_y = (flat.take(at + step, axis=1) - flat.take(at - step, axis=1) for step in (1, width))
    slope_x, slope_y = ((slope[1:] + slope[:-1]) / 4 for slope in (slope_x, slope_y))
    level = (now - _MIDDLE_GREY) / _UNIT
    # (steps, 6, places): how the misfit of every place answers to each of the six numbers.
    answers = np.stack([slope_x, slope_y, slope_x * across + slope_y * down, slope_y * across - slope_x * down,
                        -np.ones_like(level), -level], 1)

    found, misfit = np.zeros((steps, 6), np.float32), np.zeros(steps)
    open_steps = np.arange(steps)
    wrong = now - flat[:-1].take(at, axis=1)
    for turn in range(_ROUNDS):
        size = np.abs(wrong)
        usual = np.maximum(_LEAST_MISFIT, 1.48 * np.median(size, axis=1, keepdims=True))
        misfit[open_steps] = usual[:, 0]
        weight = np.minimum(1, _FULL_UP_TO * usual / np.maximum(size, 1e-6))
        weight[size > _NOTHING_FROM * usual] = 0
        some = answers[open_steps]
        weighted = some * weight[:, None]
        equations = weighted @ some.transpose(0, 2, 1)
        equations[:, range(6), range(6)] += _STEADY * len(at)
        change = np.linalg.solve(equations, -(weighted @ wrong[:, :, None]))[..., 0]
        found[open_steps] += change.astype(np.float32)
        if turn:
            open_steps = open_steps[np.abs(change[:, :4]).max(1) > _FINE_ENOUGH]
            if not len(open_steps):
                break
        camera, light = found[open_steps, :4], found[open_steps, 4:]
        right, below = offsets(camera, across, down)
        before = flat[open_steps]
        before = (_between(before.reshape(-1), len(before), height, width, x - right, y - below)
                  if np.abs(camera).max() > _FINE_ENOUGH else before.take(at, axis=1))
        wrong = now[open_steps] - before - light[:, :1] - light[:, 1:] * level[open_steps]
    return Motion(found[:, :4], found[:, 4:], misfit)


def offsets(camera: np.ndarray, across: np.ndarray, down: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """How far places moved right and down. `across` and `down` are their distances from the
    middle of the picture, per 100 pixels."""
    right, below, zoom, turn = (camera[:, number].reshape(-1, *[1] * across.ndim) for number in range(4))
    return right + zoom * across - turn * down, below + zoom * down + turn * across


def _between(flat: np.ndarray, count: int, height: int, width: int, x: np.ndarray, y: np.ndarray) -> np.ndarray:
    """Values of `count` pictures at places (count, n) between their pixels."""
    x, y = np.clip(x, 0, width - 1.001), np.clip(y, 0, height - 1.001)
    left, top = x.astype(np.int32), y.astype(np.int32)
    part_x, part_y = x - left, y - top
    at = np.arange(count, dtype=np.int32)[:, None] * (height * width) + top * width + left
    upper, lower = flat.take(at), flat.take(at + width)
    upper += part_x * (flat.take(at + 1) - upper)
    lower += part_x * (flat.take(at + width + 1) - lower)
    return upper + part_y * (lower - upper)


def travel(found: Motion, pictures: int) -> np.ndarray:
    """How far the picture moved within the last `pictures` steps, in pixels, one value per step
    from the first full window on. A cut has no travel; its misfit tells it."""
    path = np.concatenate([np.zeros((1, 4)), np.cumsum(found.camera, axis=0, dtype=float)])
    moved = np.abs(path[pictures:] - path[:-pictures])
    return np.hypot(moved[:, 0], moved[:, 1]) + moved[:, 2:].max(1)


def unfit(found: Motion, grain: float | None, settings: FinderSettings) -> np.ndarray:
    """Which steps join two pictures that do not belong together: a cut, or a hard knock."""
    return found.misfit > max(settings.cut_misfit, _OVER_GRAIN * (grain or 0.0))


def moved_for_good(views: np.ndarray, found: Motion, pictures_per_view: int) -> list[int]:
    """The numbers of the pictures from which on the camera stands somewhere else, because
    somebody moved the stand. `views` show the hall without the people, one after the other."""
    edges = [_edges(view) for view in views]
    # How much every step disturbed the picture, by movement and by misfit.
    trouble = np.hypot(found.camera[:, 0], found.camera[:, 1]) + found.misfit
    starts, standing = [], 0
    for number in range(1, len(edges)):
        next_one = min(number + 1, len(edges) - 1)
        if _elsewhere(edges[standing], edges[number]) and _elsewhere(edges[standing], edges[next_one]):
            # It happened in the time of this view or late in the one before.
            first = (number - 1) * pictures_per_view
            starts.append(first + 1 + int(trouble[first:(number + 1) * pictures_per_view].argmax()))
            standing = next_one
    return starts


def _edges(view: np.ndarray) -> np.ndarray:
    """The edges in a picture. A change of the light alters them little."""
    slopes = np.abs(np.gradient(view.astype(np.float32))).sum(0)
    slopes = np.minimum(slopes, np.percentile(slopes, _STRONG_EDGE))
    return slopes - slopes.mean()


def _elsewhere(before: np.ndarray, after: np.ndarray) -> bool:
    """Whether the edges fit best when one of the pictures is shifted."""
    # The fit at every shift at once; a shift to the left or up stands at the far end.
    fit = np.fft.irfft2(np.fft.rfft2(after) * np.conj(np.fft.rfft2(before)), before.shape)
    down, right = (min(shift, size - shift) for shift, size in zip(np.unravel_index(fit.argmax(), fit.shape), fit.shape))
    return max(down, right) > _ELSEWHERE_PX


class SteadyDifferences:
    """What changed from one picture to the next when neither the camera nor the light had changed."""

    def __init__(self, height: int, width: int) -> None:
        self._height, self._width = height, width
        self._y, self._x = (values.astype(np.float32) for values in np.mgrid[:height, :width])
        self._across, self._down = (self._x - width / 2) / _UNIT, (self._y - height / 2) / _UNIT

    def correct(self, differences: np.ndarray, pictures: np.ndarray, found: Motion, unit: float) -> None:
        """Rewrites the rows of `differences` for which it matters. Both arrays count
        1 / `unit` grey levels."""
        size = np.abs(found.camera)
        moved = size[:, :2].max(1) + size[:, 2:].sum(1) * max(self._height, self._width) / 2 / _UNIT > _STANDS_STILL
        dimmed = np.abs(found.light).sum(1) > _SAME_LIGHT
        for step in np.flatnonzero(moved | dimmed):
            before, after = pictures[step].astype(np.float32), pictures[step + 1].astype(np.float32)
            added, stretched = found.light[step]
            light = added * unit + stretched * (after - _MIDDLE_GREY * unit) / _UNIT
            if moved[step]:
                # Both pictures go half of the way, so that both lose the same sharpness.
                right, below = offsets(found.camera[step:step + 1] / 2, self._across, self._down)
                before, after = self._moved(before, right, below), self._moved(after, -right, -below)
            differences[step] = np.round(after - before - light)

    def _moved(self, picture: np.ndarray, right: np.ndarray, below: np.ndarray) -> np.ndarray:
        x, y = (self._x - right).reshape(1, -1), (self._y - below).reshape(1, -1)
        return _between(picture.reshape(-1), 1, self._height, self._width, x, y).reshape(self._height, self._width)
