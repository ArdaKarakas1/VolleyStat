"""Whether a video suits the finder, and what makes its result weaker.

The finder needs a camera that stays where it is, room above the players in which the ball
can be seen, and a picture in which the ball is stronger than the grain. Without one of them
it proposes nothing and says why, because its rallies would be chance. A weaker trouble is
reported next to the rallies.

The limits (settings.py) were set with a few recordings in view. They are no measurement.
"""
from __future__ import annotations

from typing import NamedTuple

import numpy as np

from .camera import travel
from .picture import PictureFeatures
from .settings import FinderSettings
from .sound import SoundSigns

# Statuses of a video that does not suit the finder.
CAMERA_MOVES = "CAMERA_MOVES"           # it pans, zooms or cuts
NO_ROOM_ABOVE = "NO_ROOM_ABOVE_PLAYERS"
TOO_GRAINY = "PICTURE_TOO_GRAINY"

# Reasons why the result may be weaker than usual. An application makes sentences of them.
CAMERA_SWAYS = "CAMERA_SWAYS"
GRAINY_PICTURE = "GRAINY_PICTURE"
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


def camera_work(features: PictureFeatures, settings: FinderSettings) -> CameraWork:
    window = max(1, round(_WATCHED_S / features.seconds_per_picture))
    if len(features.motion.misfit) < window:
        return CameraWork(0.0, 0.0)
    moved = travel(features.motion, window) / settings.picture_side_px
    cuts = np.r_[0, np.cumsum(features.motion.misfit > settings.cut_misfit)]
    moving = (moved > settings.pan_share) | (cuts[window:] > cuts[:-window])
    return CameraWork(float(moving.mean()), float(np.median(moved)))


def refusal(features: PictureFeatures, camera: CameraWork, free_share: float, settings: FinderSettings) -> str | None:
    """The status of a video that does not suit the finder, None for one that does."""
    if camera.moving_share > settings.most_moving_share:
        return CAMERA_MOVES
    if features.grain > settings.most_grain:
        return TOO_GRAINY
    if free_share < settings.least_free_share:
        return NO_ROOM_ABOVE
    return None


def reasons(features: PictureFeatures | None, camera: CameraWork | None, sound: SoundSigns | None, sound_share: float | None,
            settings: FinderSettings, *, sound_wanted: bool) -> tuple[str, ...]:
    """Every trouble of the used inputs. A sound that nobody asked for is not missed."""
    found = []
    if camera is not None and camera.sway > settings.sway_share:
        found.append(CAMERA_SWAYS)
    if features is not None and features.grain > settings.much_grain:
        found.append(GRAINY_PICTURE)
    if sound is None:
        if sound_wanted:
            found.append(NO_SOUND)
    else:
        if sound_share < settings.whole_sound_share:
            found.append(PART_WITHOUT_SOUND)
        if sound.referee.sum() < settings.whistle_share * sound.heard.sum():
            found.append(NO_WHISTLE)
    return tuple(found)
