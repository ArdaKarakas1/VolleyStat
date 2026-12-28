"""What moves in the picture of a camera that stands still.

One pass over small grey pictures keeps two things:

* a change map: for every cell of the picture, how many of its pixels differ from the
  picture before. People make large parts of a cell change.
* spots: small lonely things that stand at a place in one picture only. A flying ball is
  one; so are a waving hand and a flickering lamp, and flights.py tells them apart.
"""
from __future__ import annotations

from typing import Iterable, NamedTuple

import numpy as np

from .settings import FinderSettings

# The first pictures of a block are enough to measure its noise.
_NOISE_PICTURES = 17
# The noise is read in the quietest cells, one in so many. Nobody moves there.
_QUIET_ONE_IN = 4
# Video compression can smooth a still wall until nothing changes. Below this many grey
# levels the limit for a changed pixel would react to rounding.
_LEAST_NOISE = 0.3
# Taken when a video is one picture long and the noise can not be measured.
_NOISE_UNKNOWN = 1.0


class PictureFeatures(NamedTuple):
    # (pictures, rows, columns): share of the pixels of a cell that changed, 0 to 255.
    change: np.ndarray
    # (spots, 4): picture number, x, y and pixels of each spot, in the order of the pictures.
    spots: np.ndarray
    # Usual change of a pixel in the quiet parts, in grey levels.
    noise: float
    seconds_per_picture: float


def picture_features(blocks: Iterable[np.ndarray], seconds_per_picture: float, settings: FinderSettings) -> PictureFeatures:
    """`blocks` are arrays (pictures, height, width) of grey levels, one after the other."""
    changes: list[np.ndarray] = []
    spots: list[np.ndarray] = []
    noise_of_blocks: list[float] = []
    noise = _NOISE_UNKNOWN
    before: np.ndarray | None = None   # the last two pictures of the block before
    done = 0
    for block in blocks:
        rows, columns = block.shape[1] // settings.cell_px, block.shape[2] // settings.cell_px
        if min(len(block), _NOISE_PICTURES) > 1:
            noise_of_blocks.append(_noise(block[:_NOISE_PICTURES], rows, columns, settings.cell_px))
            noise = max(_LEAST_NOISE, float(np.median(noise_of_blocks)))
        limit = settings.noise_factor * noise

        now = block.astype(np.int16)   # differences of grey levels need a sign
        # A spot of the last picture is only known when the next one is seen, so the last two
        # pictures go into the next round.
        joined = now if before is None else np.concatenate([before, now])
        first = done - (0 if before is None else len(before))   # picture number of joined[0]
        previous = np.concatenate([now[:1] if before is None else before[-1:], now[:-1]])
        changes.append(_changed_share(np.abs(now - previous) > limit, rows, columns, settings.cell_px))
        if len(joined) >= 3:
            start = max(1, done - 1 - first)
            spots.append(_spots(joined[start - 1:], first + start, limit, settings))
        done += len(now)
        before = joined[-2:].copy()
    return PictureFeatures(
        change=np.concatenate(changes) if changes else np.zeros((0, 0, 0), np.uint8),
        spots=np.concatenate(spots) if spots else np.zeros((0, 4), np.float32),
        noise=noise,
        seconds_per_picture=seconds_per_picture,
    )


def _in_cells(pixels: np.ndarray, rows: int, columns: int, cell: int) -> np.ndarray:
    """View with one axis per cell row, pixel row in the cell, cell column, pixel column."""
    return pixels[:, :rows * cell, :columns * cell].reshape(len(pixels), rows, cell, columns, cell)


def _noise(pictures: np.ndarray, rows: int, columns: int, cell: int) -> float:
    """Root mean square change from picture to picture in the quiet cells."""
    # The square of a step from black to white does not fit into 16 bits.
    step = np.diff(pictures[:, :rows * cell, :columns * cell].astype(np.int32), axis=0)
    squares = _in_cells((step * step).astype(np.float32), rows, columns, cell).mean((0, 2, 4))
    quietest = np.sort(squares.ravel())[:rows * columns // _QUIET_ONE_IN]
    return float(np.sqrt(quietest.mean()))


def _changed_share(changed: np.ndarray, rows: int, columns: int, cell: int) -> np.ndarray:
    counts = _in_cells(changed, rows, columns, cell).sum((2, 4))
    return np.round(counts * (255.0 / cell ** 2)).astype(np.uint8)


def _spots(pictures: np.ndarray, number: int, limit: float, settings: FinderSettings) -> np.ndarray:
    """Spots of every picture but the first and the last; `number` is the number of the second."""
    middle = pictures[1:-1]
    since_before, until_after = middle - pictures[:-2], middle - pictures[2:]
    # Brighter than in both neighbours, or darker than in both.
    only_here = (np.minimum(since_before, until_after) > limit) | (np.maximum(since_before, until_after) < -limit)
    picture, y, x = np.nonzero(only_here)
    cell = settings.spot_cell_px
    shape = (len(middle), pictures.shape[1] // cell + 1, pictures.shape[2] // cell + 1)
    size = shape[0] * shape[1] * shape[2]
    place = (picture * shape[1] + y // cell) * shape[2] + x // cell
    pixels = np.bincount(place, minlength=size).reshape(shape).astype(np.int32)
    sum_x = np.bincount(place, x, size).reshape(shape)
    sum_y = np.bincount(place, y, size).reshape(shape)

    near = _sum_around(pixels, 1)              # 3 by 3 cells
    ring = _sum_around(pixels, 2) - near       # the cells around those
    # The fullest cell among its neighbours stands for the spot. It holds at least its share
    # of the smallest spot that counts, because a spot covers up to three cells in a row.
    chosen = (pixels >= settings.spot_min_px / 3) & _fullest_among_neighbours(pixels)
    chosen &= (near >= settings.spot_min_px) & (ring <= settings.spot_ring_share * near)
    at = np.nonzero(chosen)
    mass = near[at]
    return np.stack([at[0] + number, _sum_around(sum_x, 1)[at] / mass, _sum_around(sum_y, 1)[at] / mass, mass],
                    axis=1).astype(np.float32)


def _sum_around(values: np.ndarray, reach: int) -> np.ndarray:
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
