"""The settings of the finder for a camera that stands still behind the end line, version 0.1.

They were set by trial on the first two sets (88 rallies) of the one match in
measurements/fixed_camera_1/ and were frozen before the finder saw the other two sets.
They fit that recording. Nobody knows yet how well they fit another hall, another camera
place or another phone.

Lengths in the picture are pixels of the small picture the finder works on, which is
`picture_height_px` high. "Points" is the common unit in which the signs of a rally are
added up; it is not a probability and must never be shown as a confidence.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, fields


@dataclass(frozen=True)
class FinderSettings:
    # --- the picture that is looked at -------------------------------------------------
    # Pictures per second. The finder takes every n-th picture of the video, with the n
    # that comes nearest to this rate, so that no picture is shown twice.
    sample_fps: float = 12.5
    picture_height_px: int = 180

    # --- what moves in it --------------------------------------------------------------
    # A pixel counts as changed when it differs by more than this many times the noise
    # that the quiet parts of this recording show.
    noise_factor: float = 9.0
    # Side of the square cells in which changed pixels are counted.
    cell_px: int = 10
    # A cell with more than this share of changed pixels is crossed by something large, a
    # person. A cell belongs to the people when that happens there at least this often,
    # compared with the busiest cell.
    person_share: float = 0.25
    person_rate: float = 0.02
    # A spot is a small thing that stands at a place in one picture only. It is looked for
    # in cells of this side, needs this many pixels in the 3 by 3 cells around its middle
    # and may have at most this share of them in the ring of cells around those.
    spot_cell_px: int = 4
    spot_min_px: int = 3
    spot_ring_share: float = 0.2

    # --- spots that make a flight ------------------------------------------------------
    # A spot continues a flight when it lies this near to the place the flight should have
    # reached: so many pixels, or this share of the step from one picture to the next.
    link_px: float = 2.0
    link_speed_share: float = 0.3
    # Slower things are no ball in the air; a flight whose mean step is longer than this
    # share of the picture height is a chance line through unrelated spots.
    min_speed_px: float = 2.0
    max_speed_share: float = 0.25
    # A flight survives this many pictures without a spot.
    link_miss_steps: int = 2
    # Spots a flight needs above the players.
    flight_min_points: int = 2

    # --- flights that make a rally -----------------------------------------------------
    # From the last spot above the players to the floor.
    fall_s: float = 0.7
    # From the serve to the first spot above the players.
    serve_lead_s: float = 0.1
    min_rally_s: float = 0.6
    max_rally_s: float = 60.0
    # The referee, the ball and the next server need at least this long between two rallies.
    min_pause_s: float = 8.0
    # What every proposed rally has to earn before it counts.
    rally_cost: float = 0.5
    # Spots above the players: this many are neutral, twice as many are one point.
    air_points: float = 10.0
    air_point_gain: float = 0.06
    # Time without a ball in the air: free up to the first value, then paid by the second,
    # and the rally is over at the last one.
    air_gap_free_s: float = 0.8
    air_gap_cost_per_s: float = 1.0
    max_air_gap_s: float = 3.0
    # A ball that comes back farther away than this share of the picture height is
    # probably not the same play.
    ball_jump_share: float = 0.33
    ball_jump_cost: float = 2.0
    # One match has one ball. Two in the air for this long within the window mean warm-up.
    practice_window_s: float = 30.0
    practice_two_balls_s: float = 0.4
    # A set has many rallies in a row. One without a neighbour this near is something else.
    company_s: float = 75.0

    # --- everybody still before the serve, everybody moving after it -------------------
    # The time before the serve that is looked at, counted back from the serve.
    still_from_s: float = 3.0
    still_to_s: float = 0.6
    # Movement is measured against its middle value in this recording: at most this much
    # of it before the serve, at least this much after it, and this many times more after
    # than before.
    still_level: float = 0.75
    play_level: float = 0.6
    jump_ratio: float = 1.5
    still_weight: float = 2.0
    jump_weight: float = 1.0
    # No single sign counts for more than this, in doublings or halvings.
    sign_limit: float = 2.0

    # --- the ball the server throws up -------------------------------------------------
    # Flights that belong to one toss follow each other this closely, stay within this
    # share of the picture height sideways and take at most this long.
    toss_join_s: float = 0.25
    toss_drift_share: float = 0.12
    toss_max_s: float = 2.0
    # Rise and fall together, and the fall alone, as shares of the picture height.
    toss_height_share: float = 0.2
    toss_fall_share: float = 0.06
    # The served ball is seen this soon after the toss ends.
    toss_to_serve_s: float = 0.45
    # During the toss the players hardly move, after the serve they move more.
    toss_still_level: float = 1.3
    toss_jump_ratio: float = 1.05
    # When the players stay this quiet after the first flight, that flight was the toss,
    # and the serve follows this much later.
    quiet_after_level: float = 0.9
    toss_typical_s: float = 0.8

    # --- the whistle of the referee ----------------------------------------------------
    whistle_low_hz: float = 2500.0
    whistle_high_hz: float = 4500.0
    # The tone stands this far above the frequencies beside it and holds this long.
    tone_db: float = 8.5
    tone_hold_s: float = 0.2
    # Its loudness as a place between the usual (0) and the highest (1) of the recording.
    whistle_loud: float = 0.5
    # A held tone that breaks off for less than the first time goes on; one that is over
    # before the second time is dropped.
    whistle_join_s: float = 0.15
    whistle_min_s: float = 0.25
    # A short tone may be a voice, a long one is a whistle: no weight up to the first
    # length, full weight from the second one.
    whistle_weak_s: float = 0.6
    whistle_strong_s: float = 0.9
    whistle_points: float = 1.5
    short_tone_doubt: float = 0.5
    # The whistle that allows the serve: its length, and how long before the serve it starts.
    serve_whistle_min_s: float = 0.45
    serve_whistle_max_s: float = 9.0
    # The whistle that ends the rally: how long after the last spot above the players it
    # may come, and how long after the ball is dead it sounds.
    end_whistle_max_s: float = 2.6
    whistle_delay_s: float = 0.4
    # A whistle inside a rally speaks against it, except near its two ends.
    inner_whistle_from_s: float = 1.0
    inner_whistle_to_s: float = 0.5
    inner_whistle_cost: float = 6.0

    # --- the hit of the serve ----------------------------------------------------------
    # A sudden broad noise: how much louder than just before, and how far apart two are.
    hit_db: float = 4.0
    hit_apart_s: float = 0.06
    # The measured time of a hit lies this much after the hit.
    hit_early_s: float = 0.034
    # What a hit loses per second away from the expected time, and what it gains when the
    # movement after it is twice the movement before it.
    hit_db_per_s: float = 5.0
    hit_motion_db: float = 5.0

    # --- a rally between two whistles, whose ball was not seen -------------------------
    # The usual time from the first whistle to the serve, and what a hit loses per second
    # away from it. That time varies much, so the loss is small.
    serve_after_whistle_s: float = 4.0
    hit_db_per_s_free: float = 1.5
    # A hit this loud is neutral.
    serve_hit_db: float = 9.0
    # The hall goes quiet for a serve and gets loud after a point.
    hush_db: float = 5.0
    hush_points: float = 1.5
    # With a picture, a rally without any flight costs this much and is this short.
    no_flight_cost: float = 2.0
    no_flight_max_s: float = 6.0
    long_cost_per_s: float = 0.02

    def __post_init__(self) -> None:
        for field in fields(self):
            value = getattr(self, field.name)
            if not (math.isfinite(value) and value > 0):
                raise ValueError(f"{field.name} must be a number greater than 0")
