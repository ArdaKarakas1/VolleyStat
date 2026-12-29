"""Whether a video suits the finder, and what makes its result weaker.

The finder needs a camera that stays where it is, room above the players in which the ball
can be seen, and a picture in which the ball is stronger than the grain. Without one of them
it proposes nothing and says why, because the picture alone gives it too little. A weaker
trouble is reported next to the rallies.

The limits (settings.py) were set with a few recordings in view. They are no measurement.
With sound they may be too strict: on copies of the one measured match that end here, the
picture and the whistles together still found most of the rallies.
"""
from __future__ import annotations

from typing import NamedTuple

import numpy as np

from .camera import travel, unfit
from .picture import PictureFeatures
from .settings import FinderSettings
from .sound import SoundSigns

# Statuses of a video that does not suit the finder.
CAMERA_MOVES = "CAMERA_MOVES"           # it pans, zooms or cuts
NO_ROOM_ABOVE = "NO_ROOM_ABOVE_PLAYERS"
TOO_GRAINY = "PICTURE_TOO_GRAINY"       # grain of the sensor, or stripes of a lamp that flickers

# Reasons why the result may be weaker than usual. An application makes sentences of them.
CAMERA_SWAYS = "CAMERA_SWAYS"
CAMERA_WAS_MOVED = "CAMERA_WAS_MOVED"   # and then stood still in another place
GRAINY_PICTURE = "GRAINY_PICTURE"
FEW_PICTURES = "FEW_PICTURES"           # the video has fewer pictures per second than the finder was set for
NO_SOUND = "NO_SOUND"
PART_WITHOUT_SOUND = "PART_WITHOUT_SOUND"
NO_WHISTLE = "NO_WHISTLE"               # the sound is there and the referee can not be heard in most of it

# The camera is watched over this many seconds: a sway comes back within them, a pan does not.
_WATCHED_S = 2.0


class CameraWork(NamedTuple):
    # Share of the video in which the camera pans, zooms or cuts.
    moving_share: float
    # Usual movement of the picture within two seconds, as a share of its shorter side.
    sway: float


def camera_work(features: PictureFeatures, settings: FinderSettings) -> CameraWork | None:
    """None for a video shorter than the time over which the camera is watched."""
    window = max(1, round(_WATCHED_S / features.seconds_per_picture))
    if len(features.motion.misfit) < window:
        return None
    moved = travel(features.motion, window) / settings.picture_side_px
    # Strong grain alone makes no cut, so a still camera in a dark hall does not pass for a
    # moving one.
    cuts = np.r_[0, np.cumsum(unfit(features.motion, features.grain, settings))]
    moving = (moved > settings.pan_share) | (cuts[window:] > cuts[:-window])
    return CameraWork(float(moving.mean()), float(np.median(moved)))


def refusal(features: PictureFeatures, camera: CameraWork | None, free_share: float, settings: FinderSettings) -> str | None:
    """The status of a video that does not suit the finder, None for one that does. What was
    not measured refuses nothing."""
    if camera is not None and camera.moving_share > settings.most_moving_share:
        return CAMERA_MOVES
    if features.grain is not None and features.grain > settings.most_grain:
        return TOO_GRAINY
    if free_share < settings.least_free_share:
        return NO_ROOM_ABOVE
    return None


def reasons(features: PictureFeatures | None, camera: CameraWork | None, camera_places: int | None, sound: SoundSigns | None,
            sound_share: float | None, settings: FinderSettings, *, sound_wanted: bool) -> tuple[str, ...]:
    """Every trouble of the used inputs. A sound that nobody asked for is not missed."""
    found = []
    if camera is not None and camera.sway > settings.sway_share:
        found.append(CAMERA_SWAYS)
    if camera_places is not None and camera_places > 1:
        found.append(CAMERA_WAS_MOVED)
    if features is not None:
        if features.grain is not None and features.grain > settings.much_grain:
            found.append(GRAINY_PICTURE)
        if 1 / features.seconds_per_picture < settings.least_fps_share * settings.sample_fps:
            found.append(FEW_PICTURES)
    if sound is None:
        if sound_wanted:
            found.append(NO_SOUND)
    else:
        if sound_share < settings.whole_sound_share:
            found.append(PART_WITHOUT_SOUND)
        if sound.referee.sum() < settings.whistle_share * sound.heard.sum():
            found.append(NO_WHISTLE)
    return tuple(found)
