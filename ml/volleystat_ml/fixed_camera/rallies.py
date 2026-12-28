"""Adds up the signs of a rally and picks the rallies.

In a rally the ball keeps flying above the heads of the players, where nothing else moves.
Before the serve the players stand still, after it they all move. The referee whistles
before the serve and after the rally. Each sign adds or takes points. Every stretch that
earns more than nothing is a candidate, and `schedule` picks the set of candidates with the
most points in which no two are too close.

The points order candidates of one video. They are no probability.
"""
from __future__ import annotations

from typing import NamedTuple

import numpy as np

from .flights import PictureEvidence
from .settings import FinderSettings
from .sound import SECONDS_PER_STEP, Hits, SoundFeatures, hits, whistles

# Windows beside a moment, in seconds from it. A serve is judged by what follows it: the
# first tenths are skipped, because the movement starts with the hit and not before it.
_AFTER_SERVE = (0.2, 2.0)
_DURING_TOSS = (-0.6, 0.0)
_AFTER_TOSS = (0.2, 1.4)
_AFTER_FIRST_FLIGHT = (0.6, 1.2)
_BEFORE_HIT = (-1.0, 0.0)
_AFTER_HIT = (0.1, 1.3)
_AFTER_WHISTLE = (0.1, 1.6)
# Where the hit of the serve is looked for, from the end of the toss, from the first flight,
# and from a first flight that was itself the toss.
_HIT_NEAR_TOSS = (-0.6, 0.6)
_HIT_NEAR_FLIGHT = (-1.0, 1.0)
_HIT_AFTER_THROWN_FLIGHT = (-1.0, 2.0)
# The start or the end of the video is too near to judge the stillness. The candidate then
# loses this many times the highest value of one sign.
_UNJUDGED = 4.0
# Movement below this counts as none; it keeps a perfectly still picture out of the division.
_LEAST_STILLNESS = 1e-3
_LEAST_RATIO = 1e-6
# Added to both movements around a hit, so that noise in a still picture makes no large ratio.
_MOVEMENT_FLOOR = 0.1
# Too little movement after the serve counts twice as much as the other signs.
_NO_PLAY_WEIGHT = 2
# A toss goes up and down in one place: sideways at most this share of its rise and fall.
_TOSS_SLOPE = 0.35
# The measured ends of a tone and of a flight may overlap by this much.
_OVERLAP_S = 0.3
# Of several whistles after a rally the longest counts. A second later costs this many
# seconds of length.
_LATER_WHISTLE = 0.2
# The first whistle needs this much time before the hit.
_WHISTLE_TO_HIT_S = 0.1
# A hit this many decibels louder than the neutral one is one point.
_HIT_DB_PER_POINT = 5
# A flight belongs to the play when it begins near the place where one of this many flights
# before it ended. One alone is not enough: a chance line can come between two real flights.
_FLIGHTS_LOOKED_BACK = 2


class Candidate(NamedTuple):
    start_s: float
    end_s: float
    points: float


def find(picture: PictureEvidence | None, sound: SoundFeatures | None, settings: FinderSettings) -> list[Candidate]:
    """The rallies of one video in their order. Either input may be missing, not both."""
    candidates: list[Candidate] = []
    tones, noises = (whistles(sound, settings), hits(sound, settings)) if sound is not None else (None, None)
    if picture is not None:
        candidates += _from_flights(picture, tones, noises, settings)
    if sound is not None and len(tones):
        candidates += _from_whistles(tones, noises, sound.low, picture, settings)
    chosen = schedule(candidates, settings)
    return [rally for index, rally in enumerate(chosen)
            if (index > 0 and rally.start_s - chosen[index - 1].end_s <= settings.company_s)
            or (index + 1 < len(chosen) and chosen[index + 1].start_s - rally.end_s <= settings.company_s)]


def schedule(candidates: list[Candidate], settings: FinderSettings) -> list[Candidate]:
    """The candidates with the most points in total, any two at least `min_pause_s` apart."""
    ordered = sorted(candidates, key=lambda candidate: candidate.end_s)
    ends = np.array([candidate.end_s for candidate in ordered])
    best = [0.0]                          # best[k]: most points with the first k candidates
    taken_after: list[int | None] = [None]   # the k the k-th candidate builds on, None when it is left out
    for index, candidate in enumerate(ordered):
        earlier = int(np.searchsorted(ends[:index], candidate.start_s - settings.min_pause_s, "right"))
        if best[earlier] + candidate.points > best[-1]:
            best.append(best[earlier] + candidate.points)
            taken_after.append(earlier)
        else:
            best.append(best[-1])
            taken_after.append(None)
    chosen = []
    index = len(ordered)
    while index > 0:
        earlier = taken_after[index]
        if earlier is None:
            index -= 1
        else:
            chosen.append(ordered[index - 1])
            index = earlier
    return chosen[::-1]


# --- candidates from the flights ---------------------------------------------------------

def _from_flights(picture: PictureEvidence, tones: np.ndarray | None, noises: Hits | None,
                  settings: FinderSettings) -> list[Candidate]:
    """Every run of flights that could be a rally."""
    flights = picture.flights
    if not len(flights):
        return []
    warm_up = _several_balls(picture, settings)
    start_points, begin = _serves(picture, tones, noises, settings)
    end_points, end = _ends(flights, tones, settings)
    weight = _whistle_weight(tones, settings) if tones is not None else None
    first_seen, last_seen = flights["air_from"], np.maximum.accumulate(flights["air_to"])
    x_begin, x_stop, air_spots = flights["x_begin"], flights["x_stop"], flights["air_spots"]

    candidates = []
    for i in range(len(flights)):
        if warm_up[i]:
            continue
        points = spots = 0.0
        for j in range(i, len(flights)):
            if j > i:
                gap = first_seen[j] - last_seen[j - 1]
                if gap > settings.max_air_gap_s:
                    break
                points -= settings.air_gap_cost_per_s * max(0.0, gap - settings.air_gap_free_s)
                jump = min(abs(x_begin[j] - x_stop[k]) for k in range(max(i, j - _FLIGHTS_LOOKED_BACK), j))
                if jump > settings.ball_jump_share * picture.height_px:
                    points -= settings.ball_jump_cost
            if last_seen[j] - first_seen[i] > settings.max_rally_s:
                break
            points += settings.air_point_gain * air_spots[j]
            spots += air_spots[j]
            if end[j] - begin[i] < settings.min_rally_s:
                continue
            value = (start_points[i] + end_points[j] + points
                     + _doublings(spots / settings.air_points, settings) - settings.rally_cost)
            if tones is not None:
                inside = ((tones[:, 0] > begin[i] + settings.inner_whistle_from_s)
                          & (tones[:, 0] < last_seen[j] - settings.inner_whistle_to_s))
                value -= settings.inner_whistle_cost * float(weight[inside].sum())
            if value > 0:
                candidates.append(Candidate(max(0.0, begin[i]), end[j], value))
    return candidates


def _several_balls(picture: PictureEvidence, settings: FinderSettings) -> np.ndarray:
    """For every flight: whether two balls were often in the air at once around it."""
    seconds, count = picture.seconds_per_picture, len(picture.movement)
    balls = np.zeros(count + 1, int)
    for flight in picture.flights:
        # Without the first and the last picture: one flight often begins where the one
        # before it stops, and that is one ball.
        balls[int(round(flight["air_from"] / seconds)) + 1: int(round(flight["air_to"] / seconds))] += 1
    together = np.r_[0, np.cumsum(balls >= 2)] * seconds
    half = int(settings.practice_window_s / 2 / seconds)
    around = [together[min(count, int(time / seconds) + half)] - together[max(0, int(time / seconds) - half)]
              for time in picture.flights["air_from"]]
    return np.array(around) >= settings.practice_two_balls_s


def _serves(picture: PictureEvidence, tones: np.ndarray | None, noises: Hits | None,
            settings: FinderSettings) -> tuple[np.ndarray, np.ndarray]:
    """For every flight, taken as the first one of a rally: the points of the serve and its time."""
    first_seen = picture.flights["air_from"]
    movement, seconds = picture.movement, picture.seconds_per_picture
    allowed = (tones[tones[:, 1] - tones[:, 0] >= settings.serve_whistle_min_s] if tones is not None else None)
    points, begin = np.zeros(len(first_seen)), first_seen - settings.serve_lead_s
    for i, seen in enumerate(first_seen):
        points[i] = _stillness(movement, seconds, seen, settings)
        tossed = _toss_end(picture, i, settings)
        if tossed is not None:
            begin[i] = tossed
        # Everybody is still quiet after the first flight: that was the ball thrown up.
        thrown = tossed is None and _mean(movement, seconds, seen, _AFTER_FIRST_FLIGHT) < settings.quiet_after_level
        if thrown:
            begin[i] = seen + settings.toss_typical_s
        if begin[i] > seen:
            points[i] = max(points[i], _stillness(movement, seconds, begin[i], settings))
        if tones is not None:
            near = _HIT_NEAR_TOSS if tossed is not None else _HIT_AFTER_THROWN_FLIGHT if thrown else _HIT_NEAR_FLIGHT
            hit = _serve_hit(noises, picture, tossed if tossed is not None else seen, near, settings.hit_db_per_s, settings)
            if hit is not None:
                begin[i] = hit
            whistled = ((begin[i] - allowed[:, 1] > -_OVERLAP_S)
                        & (begin[i] - allowed[:, 0] < settings.serve_whistle_max_s)).any()
            points[i] += settings.whistle_points if whistled else -settings.whistle_points
    return points, begin


def _ends(flights: np.ndarray, tones: np.ndarray | None, settings: FinderSettings) -> tuple[np.ndarray, np.ndarray]:
    """For every flight, taken as the last one of a rally: the points of the end and its time."""
    last_seen = np.maximum.accumulate(flights["air_to"])
    points, end = np.zeros(len(flights)), last_seen + settings.fall_s
    if tones is None:
        return points, end
    length = tones[:, 1] - tones[:, 0]
    for j, seen in enumerate(last_seen):
        after = np.flatnonzero((tones[:, 0] > seen - _OVERLAP_S) & (tones[:, 0] < seen + settings.end_whistle_max_s))
        points[j] = -settings.whistle_points
        if len(after):
            rank = np.minimum(length[after], settings.whistle_strong_s) - _LATER_WHISTLE * (tones[after, 0] - seen)
            whistle = after[int(np.argmax(rank))]
            end[j] = tones[whistle, 0] - settings.whistle_delay_s
            # From minus one to one over the lengths between the shortest tone and a sure whistle.
            sure = 2 * (length[whistle] - settings.whistle_min_s) / (settings.whistle_strong_s - settings.whistle_min_s)
            points[j] = settings.whistle_points * float(np.clip(sure - settings.short_tone_doubt, -1, 1))
    return points, end


def _toss_end(picture: PictureEvidence, first: int, settings: FinderSettings) -> float | None:
    """When the ball that the server threw up comes down again: from flight `first` on, a chain
    that rises and falls steeply in one place, and a served ball right after it."""
    flights, height = picture.flights, picture.height_px
    last = first
    x, y, x_now, y_now, top = (flights[name][first] for name in ("x_begin", "y_begin", "x_stop", "y_stop", "top"))
    stop = flights["stop"][first]
    while last + 1 < len(flights) and flights["begin"][last + 1] - stop <= settings.toss_join_s:
        following = flights[last + 1]
        if flights["last_drop"][last] > 0 and following["first_drop"] < 0:
            break   # it fell and now something rises: the ball was hit
        drift = settings.toss_drift_share * height
        if abs(following["x_begin"] - x_now) > drift or abs(following["x_stop"] - following["x_begin"]) > drift:
            break
        x_now, y_now, stop = following["x_stop"], following["y_stop"], following["stop"]
        top = min(top, following["top"])
        last += 1
    rise, fall = y - top, y_now - top
    if not (stop - flights["begin"][first] <= settings.toss_max_s
            and rise + fall >= settings.toss_height_share * height
            and fall >= settings.toss_fall_share * height
            and abs(x_now - x) <= _TOSS_SLOPE * (rise + fall)
            and last + 1 < len(flights)
            and flights["begin"][last + 1] - stop <= settings.toss_to_serve_s):
        return None
    during = _mean(picture.movement, picture.seconds_per_picture, stop, _DURING_TOSS)
    after = _mean(picture.movement, picture.seconds_per_picture, stop, _AFTER_TOSS)
    return stop if during <= settings.toss_still_level and after >= settings.toss_jump_ratio * during else None


# --- candidates from the whistles --------------------------------------------------------

def _from_whistles(tones: np.ndarray, noises: Hits, loudness: np.ndarray, picture: PictureEvidence | None,
                   settings: FinderSettings) -> list[Candidate]:
    """Pairs of whistles with a hit after the first one. With a picture, the players also have
    to start moving at the hit."""
    weight = _whistle_weight(tones, settings)
    usual = float(np.median(loudness))
    after = np.array([_mean(loudness, SECONDS_PER_STEP, end, _AFTER_WHISTLE) - usual for end in tones[:, 1]])
    louder = np.clip(np.nan_to_num(after) / settings.hush_db, -1, 1) * settings.hush_points
    longest = settings.max_rally_s if picture is None else settings.no_flight_max_s

    candidates = []
    for first, (whistle, silence) in enumerate(tones):
        if silence - whistle < settings.serve_whistle_min_s:
            continue
        near = (silence - whistle - settings.serve_after_whistle_s + _WHISTLE_TO_HIT_S,
                settings.serve_whistle_max_s - settings.serve_after_whistle_s)
        hit = _serve_hit(noises, picture, whistle + settings.serve_after_whistle_s, near, settings.hit_db_per_s_free, settings)
        if hit is None:
            continue
        strength = noises.strengths_db[np.argmin(np.abs(noises.times_s - hit))]
        force = float(np.clip((strength - settings.serve_hit_db) / _HIT_DB_PER_POINT, -1, 1))
        start = (0.0 if picture is None else
                 _stillness(picture.movement, picture.seconds_per_picture, hit, settings) - settings.no_flight_cost)
        inside = 0.0
        for second in range(first + 1, len(tones)):
            end = tones[second, 0] - settings.whistle_delay_s
            if end - hit < settings.min_rally_s:
                continue
            if end - hit > longest:
                break
            value = (settings.whistle_points * (weight[first] + weight[second]) - louder[first] + louder[second] + force + start
                     - settings.inner_whistle_cost * inside - settings.long_cost_per_s * (end - hit) - settings.rally_cost)
            inside += weight[second]
            if value > 0:
                candidates.append(Candidate(hit, end, value))
    return candidates


# --- single signs ------------------------------------------------------------------------

def _mean(values: np.ndarray, seconds_per_value: float, moment: float, window: tuple[float, float]) -> float:
    """Mean over a window around a moment; not a number where the window lies outside."""
    first = max(0, int((moment + window[0]) / seconds_per_value))
    stop = max(0, int((moment + window[1]) / seconds_per_value))
    return float(values[first:stop].mean()) if stop > first and first < len(values) else np.nan


def _doublings(ratio: float, settings: FinderSettings) -> float:
    return float(np.clip(np.log2(max(ratio, _LEAST_RATIO)), -settings.sign_limit, settings.sign_limit))


def _stillness(movement: np.ndarray, seconds: float, moment: float, settings: FinderSettings) -> float:
    """Points for a serve at this moment: everybody still before it, everybody moving after it."""
    before = _mean(movement, seconds, moment, (-settings.still_from_s, -settings.still_to_s))
    after = _mean(movement, seconds, moment, _AFTER_SERVE)
    if not (np.isfinite(before) and np.isfinite(after)):
        return -_UNJUDGED * settings.sign_limit
    before = max(before, _LEAST_STILLNESS)
    return (settings.still_weight * _doublings(settings.still_level / before, settings)
            + settings.jump_weight * _doublings(after / before / settings.jump_ratio, settings)
            + min(0.0, _NO_PLAY_WEIGHT * _doublings(after / settings.play_level, settings)))


def _whistle_weight(tones: np.ndarray, settings: FinderSettings) -> np.ndarray:
    """0 for a tone that may be a voice, 1 for a sure whistle."""
    length = tones[:, 1] - tones[:, 0]
    return np.clip((length - settings.whistle_weak_s) / (settings.whistle_strong_s - settings.whistle_weak_s), 0, 1)


def _serve_hit(noises: Hits, picture: PictureEvidence | None, expected: float, near: tuple[float, float],
               db_per_s: float, settings: FinderSettings) -> float | None:
    """The time of the hit that fits a serve best: loud, close to the expected time and with
    more movement after it than before it."""
    at = np.flatnonzero((noises.times_s > expected + near[0]) & (noises.times_s < expected + near[1]))
    if not len(at):
        return None
    value = noises.strengths_db[at] - db_per_s * np.abs(noises.times_s[at] - expected)
    if picture is not None:
        seconds = picture.seconds_per_picture
        value = value + settings.hit_motion_db * np.log2([
            (_mean(picture.movement, seconds, time, _AFTER_HIT) + _MOVEMENT_FLOOR)
            / (_mean(picture.movement, seconds, time, _BEFORE_HIT) + _MOVEMENT_FLOOR)
            for time in noises.times_s[at]])
    return float(noises.times_s[at[int(np.nanargmax(value))]]) if np.isfinite(value).any() else None
