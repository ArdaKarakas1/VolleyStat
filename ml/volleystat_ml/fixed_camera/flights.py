"""Joins spots into flights and keeps the flights above the players.

A flight is a chain of spots that keeps its direction and speed from one picture to the
next, as a ball in the air does. The part of the picture above every place where people
move in this recording is the free air. During a rally the ball keeps coming back there.
"""
from __future__ import annotations

from array import array
from typing import Iterator, NamedTuple

import numpy as np

from .camera import moved_for_good
from .picture import PictureFeatures, pictures_per_view, sum_around
from .settings import FinderSettings

# Every further picture without a spot widens the place where the flight may continue by
# this share, because the ball had longer to leave the straight line.
_SLACK_PER_MISSED_PICTURE = 0.5
# Added to the distance of a spot that another flight took: farther than any picture is wide.
_TAKEN = 1e9
# Three spots in a row are tried in all combinations. Slices of the first spots keep one
# table near this many entries, however many spots a noisy picture has.
_TRIPLES_PER_TABLE = 1 << 20
# The change map is widened for so many pictures at a time, to keep the memory small.
_PICTURES_PER_TURN = 2000
_FULL_SHARE = 255   # the change map stores shares of a cell as 0 to 255
# Two percentiles of the part of the picture that people cross at a time: the usual moment and
# a lively one. Something large before the lens crosses this many times as much more than
# usual as a lively moment does.
_USUAL_AND_LIVELY = 50, 90
_BEFORE_THE_LENS = 5
# Stands in for the usual movement of a video in which nobody moves.
_LEAST_MOVEMENT = 1e-9

# One flight. Times are seconds, places are pixels of the small picture, y grows downwards.
FLIGHT = np.dtype([(name, float) for name in (
    "air_from", "air_to",     # first and last time above the players
    "air_spots",              # spots above the players
    "begin", "stop",          # first and last time at all
    "x_begin", "y_begin", "x_stop", "y_stop",
    "top",                    # highest place
    "first_drop", "last_drop",   # change of y in the first and in the last step; below 0 it rises
)])


class PictureEvidence(NamedTuple):
    # Array of FLIGHT, ordered by the time they come above the players.
    flights: np.ndarray
    # Movement of the people in each picture, 1 is the usual movement of this recording.
    movement: np.ndarray
    seconds_per_picture: float
    # The shorter side of the picture. Lengths are counted against it, so that a video taken
    # upright and one taken lying are judged alike.
    height_px: int
    # Share of the picture that lies above every place where people move.
    free_share: float
    # At how many places the camera stood, one after the other.
    camera_places: int


def picture_evidence(features: PictureFeatures, settings: FinderSettings) -> PictureEvidence:
    count, *shape = features.change.shape
    # The people stand somewhere else in the picture after somebody moved the stand, so every
    # place of the camera is judged on its own.
    moved = moved_for_good(features.views, features.motion, pictures_per_view(features.seconds_per_picture))
    stood = [slice(first, last) for first, last in zip([0, *moved], [*moved, count])]
    movement, free = np.zeros(count), np.zeros((len(stood), *shape), bool)
    for number, part in enumerate(stood):
        people, free[number] = _people_and_free_air(features.change[part], settings)
        if people.any():
            movement[part] = features.change[part][:, people].mean(1) / float(_FULL_SHARE)
        movement[part] /= float(np.median(movement[part])) or _LEAST_MOVEMENT
    height = min(shape) * settings.cell_px
    place = np.repeat(np.arange(len(stood)), [part.stop - part.start for part in stood])
    return PictureEvidence(
        flights=_flights(features, free, place, height, settings),
        movement=movement,
        seconds_per_picture=features.seconds_per_picture,
        height_px=height,
        free_share=float(free.mean((1, 2))[place].mean()),
        camera_places=len(stood),
    )


def _people_and_free_air(change: np.ndarray, settings: FinderSettings) -> tuple[np.ndarray, np.ndarray]:
    """Two masks of cells: where people move now and then, and what lies above all of that."""
    share = np.concatenate([crossed.mean((1, 2)) for crossed in _crossed(change, settings)])
    # Somebody who passes close to the camera covers the free air as well. The ball is hidden
    # for a moment, and the air belongs to it again afterwards.
    usual, lively = np.percentile(share[share > 0], _USUAL_AND_LIVELY) if share.any() else (0.0, 0.0)
    counts = share <= usual + _BEFORE_THE_LENS * (lively - usual)
    times = np.zeros(change.shape[1:], int)
    for turn, crossed in enumerate(_crossed(change, settings)):
        first = turn * _PICTURES_PER_TURN
        times += crossed[counts[first:first + _PICTURES_PER_TURN]].sum(0)
    people = times > settings.person_rate * times.max()
    return people, np.cumsum(people, axis=0) == 0


def _crossed(change: np.ndarray, settings: FinderSettings) -> Iterator[np.ndarray]:
    """For every cell of every picture: whether something large moved there."""
    cells = sum_around(np.ones((1, *change.shape[1:]), np.int32), 1)[0]   # 9, fewer at the border
    for first in range(0, len(change), _PICTURES_PER_TURN):
        nearby = sum_around(change[first:first + _PICTURES_PER_TURN].astype(np.int32), 1)
        yield nearby > _FULL_SHARE * settings.person_share * cells


def _flights(features: PictureFeatures, free: np.ndarray, place: np.ndarray, height: int, settings: FinderSettings) -> np.ndarray:
    """`place` is the place of the camera in every picture, `free` the free air of every place."""
    chained = link(features.spots, len(features.change), settings)
    if not len(chained):
        return np.zeros(0, FLIGHT)
    chained = chained[np.lexsort((chained[:, 1], chained[:, 0]))]
    rows, columns = free.shape[1:]
    in_air = free[place[chained[:, 1].astype(int)],
                  np.minimum(chained[:, 3] // settings.cell_px, rows - 1).astype(int),
                  np.minimum(chained[:, 2] // settings.cell_px, columns - 1).astype(int)]
    seconds = features.seconds_per_picture
    cuts = np.flatnonzero(np.diff(chained[:, 0])) + 1
    found = []
    for first, last in zip(np.r_[0, cuts], np.r_[cuts, len(chained)]):
        path = chained[first:last]
        above = path[in_air[first:last]]
        if len(above) < settings.flight_min_points:
            continue
        if np.hypot(path[:, 4], path[:, 5]).mean() > settings.max_speed_share * height:
            continue
        x, y = path[:, 2], path[:, 3]
        found.append((above[0, 1] * seconds, above[-1, 1] * seconds, len(above),
                      path[0, 1] * seconds, path[-1, 1] * seconds,
                      x[0], y[0], x[-1], y[-1], y.min(), y[1] - y[0], y[-1] - y[-2]))
    return np.array(sorted(found), FLIGHT)


def link(spots: np.ndarray, pictures: int, settings: FinderSettings) -> np.ndarray:
    """Rows (number of the flight, picture, x, y, step in x, step in y), one per spot of a flight."""
    start_of = np.searchsorted(spots[:, 0].astype(np.int64), np.arange(pictures + 1))
    places = spots[:, 1:3].astype(float)
    # Plain numbers: a flight that a noisy video makes of every flicker costs 48 bytes per spot.
    rows = array("d")
    flights = 0
    live: list[tuple[int, int, float, float, float, float]] = []   # the last row of each open flight
    for picture in range(pictures):
        here = places[start_of[picture]:start_of[picture + 1]]
        taken = np.zeros(len(here), bool)
        still_live = []
        for flight in live:
            number, last, x, y, step_x, step_y = flight
            waited = picture - last
            if len(here):
                distance = np.hypot(here[:, 0] - (x + step_x * waited), here[:, 1] - (y + step_y * waited)) + _TAKEN * taken
                nearest = int(distance.argmin())
                reach = max(settings.link_px, settings.link_speed_share * np.hypot(step_x, step_y))
                if distance[nearest] <= reach * (1 + _SLACK_PER_MISSED_PICTURE * (waited - 1)):
                    taken[nearest] = True
                    new_x, new_y = here[nearest]
                    flight = (number, picture, new_x, new_y, (new_x - x) / waited, (new_y - y) / waited)
                    rows.extend(flight)
                    still_live.append(flight)
                    continue
            if waited <= settings.link_miss_steps:
                still_live.append(flight)
        if picture >= 2:
            first = places[start_of[picture - 2]:start_of[picture - 1]]
            second = places[start_of[picture - 1]:start_of[picture]]
            third = here[~taken]
            for a, b, c in _new_flights(first, second, third, settings):
                flights += 1
                step = (third[c] - first[a]) / 2
                for offset, place in ((2, first[a]), (1, second[b]), (0, third[c])):
                    rows.extend((flights, picture - offset, *place, *step))
                # The next spot is expected from the newest step, not from the mean of the two.
                still_live.append((flights, picture, *third[c], *(third[c] - second[b])))
        live = still_live
    return np.frombuffer(rows, float).reshape(-1, 6) if rows else np.zeros((0, 6))


def _new_flights(first: np.ndarray, second: np.ndarray, third: np.ndarray, settings: FinderSettings) -> list[tuple[int, int, int]]:
    """Spots of three pictures in a row that lie on a line at a steady speed, the straightest
    first; every spot is used once."""
    if not (len(first) and len(second) and len(third)):
        return []
    fits: list[tuple[float, int, int, int]] = []
    rows = max(1, _TRIPLES_PER_TABLE // (len(second) * len(third)))
    for start in range(0, len(first), rows):
        some = first[start:start + rows]
        bend = some[:, None, None] - 2 * second[None, :, None] + third[None, None]
        step = (third[None] - some[:, None]) / 2
        speed = np.hypot(step[..., 0], step[..., 1])[:, None, :]
        error = np.hypot(bend[..., 0], bend[..., 1])
        good = (error <= np.maximum(settings.link_px, settings.link_speed_share * speed)) & (speed >= settings.min_speed_px)
        fits += [(error[at], start + int(at[0]), int(at[1]), int(at[2])) for at in map(tuple, np.argwhere(good))]
    chosen = []
    used: tuple[set[int], set[int], set[int]] = (set(), set(), set())
    for _, *triple in sorted(fits):
        if not any(spot in seen for spot, seen in zip(triple, used)):
            for spot, seen in zip(triple, used):
                seen.add(spot)
            chosen.append(tuple(triple))
    return chosen
