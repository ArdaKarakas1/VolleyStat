"""What moves in the picture of a camera on a stand.

One pass over small grey pictures keeps three things:

* a change map: for every cell of the picture, how many of its pixels differ from the
  picture before. People make large parts of a cell change.
* spots: small lonely things that stand at a place in one picture only. A flying ball is
  one; so are a waving hand and a flickering lamp, and flights.py tells them apart.
* one view of the hall per minute. It shows whether somebody moved the stand.

The first two are read after the movement of the camera and the change of the light are taken
out (camera.py), and they are measured against the grain of this recording at that place.
"""
from __future__ import annotations

from typing import Iterable, NamedTuple

import numpy as np

from .camera import Motion, SteadyDifferences, motion, places, unfit
from .settings import FinderSettings

# Every pixel is averaged with its eight neighbours, the nearer ones count more. That takes
# out more than half of the grain and little of a ball, which is larger than a pixel. The
# weights add up to 16, and the pictures keep that scale: whole numbers are twice as fast.
_UNIT = 16
# The grain is the middle of this many blocks, about ten minutes: the light of a hall
# changes slowly, and one block can be full of people.
_GRAIN_BLOCKS = 120
# A jolt moves the picture this many times as far as is usual in the same block.
_JOLT_OVER_USUAL = 3
# A view is the middle of so many pictures that lie this far apart. In a minute people move
# on and the hall stays.
_VIEW_PICTURES = 12
_VIEW_EVERY_S = 5


class PictureFeatures(NamedTuple):
    # (pictures, rows, columns): share of the pixels of a cell that changed, 0 to 255.
    change: np.ndarray
    # (spots, 4): picture number, x, y and pixels of each spot, in the order of the pictures.
    spots: np.ndarray
    # Usual change of a pixel where nothing moves, in grey levels, after the averaging. None
    # for a video of one picture.
    grain: float | None
    # From every picture to the next one.
    motion: Motion
    seconds_per_picture: float
    # (views, height, width): the hall without the people, grey levels.
    views: np.ndarray


def pictures_per_view(seconds_per_picture: float) -> int:
    return _VIEW_PICTURES * max(1, round(_VIEW_EVERY_S / seconds_per_picture))


def picture_features(blocks: Iterable[np.ndarray], seconds_per_picture: float, settings: FinderSettings) -> PictureFeatures:
    """`blocks` are arrays (pictures, height, width) of grey levels, one after the other."""
    changes: list[np.ndarray] = []
    spots: list[np.ndarray] = []
    motions: list[Motion] = []
    grains: list[np.ndarray] = []   # one map of cells per block
    steady: SteadyDifferences | None = None
    last_picture: np.ndarray | None = None      # of the block before
    last_difference: np.ndarray | None = None
    done = 0                                    # pictures before the block
    views: list[np.ndarray] = []
    for_view: list[np.ndarray] = []             # pictures of the view that is not full yet
    every = pictures_per_view(seconds_per_picture) // _VIEW_PICTURES
    for block in blocks:
        for number in range(-done % every, len(block), every):
            for_view.append(block[number].copy())
            if len(for_view) == _VIEW_PICTURES:
                views.append(np.median(for_view, axis=0).astype(np.uint8))
                for_view.clear()
        pictures = _averaged(block)
        if last_picture is None:
            # Nothing comes before the first picture, so nothing changed in it.
            changes.append(np.zeros((1, block.shape[1] // settings.cell_px, block.shape[2] // settings.cell_px), np.uint8))
            steady = SteadyDifferences(*block.shape[1:])
        else:
            pictures = np.concatenate([last_picture, pictures])
        first = done + len(block) - len(pictures) + 1   # number of the picture of differences[0]
        done += len(block)
        last_picture = pictures[-1:].copy()
        if len(pictures) < 2:
            continue
        differences = np.diff(pictures, axis=0)
        grey = pictures.astype(np.float32) / _UNIT
        motions.append(motion(grey, places(grey[0], settings.cell_px)))
        steady.correct(differences, pictures, motions[-1], _UNIT)

        grains.append(_grain(differences, settings.cell_px))
        # Two pictures that lie far apart never fit to the pixel. A jolt is over after a few
        # pictures, so nothing is read from them. A steady sway is no jolt. After a hard one
        # the movement is not found at all, and only the misfit tells it.
        moved = np.abs(motions[-1].camera[:, :2]).max(1)
        jolted = ((moved > max(settings.jolt_px, _JOLT_OVER_USUAL * float(np.median(moved))))
                  | unfit(motions[-1], float(np.median(grains[-1])), settings))
        differences[jolted] = 0
        grain = np.median(grains[-_GRAIN_BLOCKS:], axis=0)
        size = np.abs(differences)
        limit = _for_pixels(settings.people_from_levels + settings.people_grain_factor * grain, differences.shape[1:], settings.cell_px)
        changes.append(_held(_changed_share(size > limit, settings.cell_px), jolted, changes[-1][-1]))
        # A spot of a picture is only known when the next one is seen.
        joined = differences if last_difference is None else np.concatenate([last_difference, differences])
        if len(joined) >= 2:
            # Compression can smooth a still wall until nothing changes at all.
            limit = _for_pixels(np.maximum(settings.spot_least_levels, settings.spot_grain_factor * grain), differences.shape[1:], settings.cell_px)
            spots.append(_spots(joined, first + len(differences) - len(joined), limit, settings))
        last_difference = differences[-1:].copy()
    return PictureFeatures(
        change=np.concatenate(changes) if changes else np.zeros((0, 0, 0), np.uint8),
        spots=np.concatenate(spots) if spots else np.zeros((0, 4), np.float32),
        grain=float(np.median(grains)) if grains else None,
        motion=Motion(*map(np.concatenate, zip(*motions))) if motions else Motion(np.zeros((0, 4)), np.zeros((0, 2)), np.zeros(0)),
        seconds_per_picture=seconds_per_picture,
        views=np.array(views, np.uint8) if views else np.zeros((0, 1, 1), np.uint8),
    )


def _averaged(pictures: np.ndarray) -> np.ndarray:
    """Every pixel with its neighbours, weights 1 2 1 in both directions; the border is repeated."""
    values = pictures.astype(np.int16)
    for axis in (1, 2):
        ahead, behind = [slice(None)] * 3, [slice(None)] * 3
        ahead[axis], behind[axis] = slice(1, None), slice(None, -1)
        first, last = [slice(None)] * 3, [slice(None)] * 3
        first[axis], last[axis] = slice(0, 1), slice(-1, None)
        summed = 2 * values
        summed[tuple(ahead)] += values[tuple(behind)]
        summed[tuple(first)] += values[tuple(first)]
        summed[tuple(behind)] += values[tuple(ahead)]
        summed[tuple(last)] += values[tuple(last)]
        values = summed
    return values


def _sum_in_cells(values: np.ndarray, cell: int, dtype: type) -> np.ndarray:
    count, height, width = values.shape
    rows, columns = height // cell, width // cell
    summed = values[:, :rows * cell].reshape(count, rows, cell, width).sum(2, dtype=dtype)
    return summed[:, :, :columns * cell].reshape(count, rows, columns, cell).sum(3, dtype=dtype)


def _grain(differences: np.ndarray, cell: int) -> np.ndarray:
    """Root mean square change of every cell in its middle picture, in grey levels."""
    squares = differences.astype(np.float32)
    squares *= squares
    return np.sqrt(np.median(_sum_in_cells(squares, cell, np.float32), axis=0)) / (cell * _UNIT)


def _for_pixels(levels: np.ndarray, shape: tuple[int, int], cell: int) -> np.ndarray:
    """The limit of every pixel from the limits of the cells, in the unit of the pictures."""
    limit = np.round(levels * _UNIT).astype(np.int16)
    rows, columns = (np.minimum(np.arange(size) // cell, cells - 1) for size, cells in zip(shape, limit.shape))
    return limit[rows[:, None], columns]


def _changed_share(changed: np.ndarray, cell: int) -> np.ndarray:
    return np.round(_sum_in_cells(changed, cell, np.uint16) * (255.0 / cell ** 2)).astype(np.uint8)


def _held(change: np.ndarray, jolted: np.ndarray, before: np.ndarray) -> np.ndarray:
    """People go on during a jolt, so a jolted picture shows the change of the last calm one."""
    for number in np.flatnonzero(jolted):
        change[number] = change[number - 1] if number else before
    return change


def _spots(differences: np.ndarray, number: int, limit: np.ndarray, settings: FinderSettings) -> np.ndarray:
    """Spots of the pictures between two differences; `number` is the number of the first one."""
    since_before, until_after = differences[:-1], -differences[1:]
    # Brighter than in both neighbours, or darker than in both.
    only_here = (np.minimum(since_before, until_after) > limit) | (np.maximum(since_before, until_after) < -limit)
    picture, y, x = np.nonzero(only_here)
    cell = settings.spot_cell_px
    shape = (len(only_here), limit.shape[0] // cell + 1, limit.shape[1] // cell + 1)
    size = shape[0] * shape[1] * shape[2]
    place = (picture * shape[1] + y // cell) * shape[2] + x // cell
    pixels = np.bincount(place, minlength=size).reshape(shape).astype(np.int32)
    sum_x = np.bincount(place, x, size).reshape(shape)
    sum_y = np.bincount(place, y, size).reshape(shape)

    near = sum_around(pixels, 1)              # 3 by 3 cells
    ring = sum_around(pixels, 2) - near       # the cells around those
    # The fullest cell among its neighbours stands for the spot. It holds at least its share
    # of the smallest spot that counts, because a spot covers up to three cells in a row.
    chosen = (pixels >= settings.spot_min_px / 3) & _fullest_among_neighbours(pixels)
    chosen &= (near >= settings.spot_min_px) & (ring <= settings.spot_ring_share * near)
    at = np.nonzero(chosen)
    mass = near[at]
    return np.stack([at[0] + number, sum_around(sum_x, 1)[at] / mass, sum_around(sum_y, 1)[at] / mass, mass],
                    axis=1).astype(np.float32)


def sum_around(values: np.ndarray, reach: int) -> np.ndarray:
    """Sum over the square of cells up to `reach` away, for every cell; outside the picture is 0."""
    down = values.copy()
    for distance in range(1, reach + 1):
        down[:, distance:] += values[:, :-distance]
        down[:, :-distance] += values[:, distance:]
    both = down.copy()
    for distance in range(1, reach + 1):
        both[:, :, distance:] += down[:, :, :-distance]
        both[:, :, :-distance] += down[:, :, distance:]
    return both


def _fullest_among_neighbours(values: np.ndarray) -> np.ndarray:
    """Where no neighbour is larger; of equal neighbours the first one counts."""
    rows, columns = values.shape[1:]
    fullest = np.ones(values.shape, bool)
    for down in (-1, 0, 1):
        for right in (-1, 0, 1):
            if (down, right) == (0, 0):
                continue
            neighbour = np.zeros_like(values)   # moved by (down, right), 0 where nothing came in
            neighbour[:, max(0, down):rows - max(0, -down), max(0, right):columns - max(0, -right)] = \
                values[:, max(0, -down):rows - max(0, down), max(0, -right):columns - max(0, right)]
            fullest &= values > neighbour if (down, right) > (0, 0) else values >= neighbour
    return fullest
