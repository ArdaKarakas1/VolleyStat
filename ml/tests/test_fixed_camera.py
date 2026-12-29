"""Tests of the finder for a camera that stands still behind the end line.

The hall is drawn (court_clips.py) and the random signs are random. Both show that the code
does what it did when it was measured, and nothing about a real hall:
measurements/fixed_camera_1/README.md has the measurements of the one match there is.
"""
import dataclasses
import hashlib
import itertools
import json
import signal
import subprocess
import tracemalloc
from pathlib import Path

import numpy as np
import pytest

import court_clips
from test_cli import annotation, assert_unusable, run, write_json
from test_segmenter import needs_posix_shell, stand_in_decoder, time_limit   # noqa: F401 (a fixture)
from volleystat_ml import cli, fixed_camera, segmenter
from volleystat_ml.fixed_camera import FinderSettings, InputMissing, decode, find_rallies, picture, rallies
from volleystat_ml.fixed_camera.camera import Motion, SteadyDifferences, motion, places
from volleystat_ml.fixed_camera.checks import camera_work, reasons, refusal
from volleystat_ml.fixed_camera.flights import FLIGHT, PictureEvidence, link, picture_evidence
from volleystat_ml.fixed_camera.picture import PictureFeatures, picture_features
from volleystat_ml.fixed_camera.sound import Hits, SoundFeatures, SoundSigns, sound_features, sound_signs
from volleystat_ml.metrics import evaluate_boundaries

SETTINGS = FinderSettings()
BOTH, PICTURE, SOUND = ("picture", "sound"), ("picture",), ("sound",)


def rows(found):
    return [(round(rally.start_s * 1000), round(rally.end_s * 1000), round(rally.points, 2)) for rally in found]


def assert_the_drawn_rallies(result, hall):
    evaluation = evaluate_boundaries(hall.rallies_ms, result.intervals)
    assert (result.status, evaluation.tp, evaluation.fp, evaluation.fn) == (fixed_camera.OK, 4, 0, 0)
    assert all(type(value) is int for interval in result.intervals for value in interval)
    assert result.duration_ms == hall.duration_ms


# --- files ------------------------------------------------------------------------------

def test_the_rallies_of_the_drawn_hall_are_found_from_picture_and_sound(hall):
    result = find_rallies(hall.match)
    assert_the_drawn_rallies(result, hall)
    assert result.inputs == BOTH
    # Half of the 25 pictures per second.
    assert (result.frames_processed, result.frames_expected) == (950, 950)
    assert result.whistles == 8 and result.flights > 20 and result.sound_share == 1
    assert 0.3 < result.picture_grain < 1.5 and result.free_share > 0.5
    assert result.camera_moving_share == 0 and result.camera_sway < 0.001
    # Every serve is heard as a hit, so the starts are nearer than one sampled picture.
    starts = [interval.start_ms for interval in result.intervals]
    assert starts == pytest.approx([start for start, _ in hall.rallies_ms], abs=80)


def test_a_video_without_a_sound_track_is_read_from_the_picture_alone(hall):
    result = find_rallies(hall.without_sound)
    assert_the_drawn_rallies(result, hall)
    assert result.inputs == PICTURE and result.whistles is None and result.sound_share is None
    assert fixed_camera.NO_SOUND in result.reasons
    # The caller can ask for the same with a video that has sound, and then misses nothing.
    asked = find_rallies(hall.match, inputs="picture")
    assert fixed_camera.NO_SOUND not in asked.reasons
    assert dataclasses.replace(asked, reasons=result.reasons) == result


def test_a_file_with_sound_only_is_read_from_the_sound_alone(hall):
    result = find_rallies(hall.sound_only)
    assert_the_drawn_rallies(result, hall)
    assert result.inputs == SOUND
    # What was not looked at is missing. It is not zero.
    assert (result.frames_processed, result.frames_expected, result.picture_grain, result.flights) == (None,) * 4
    assert (result.camera_moving_share, result.camera_sway, result.free_share) == (None,) * 3
    assert find_rallies(hall.match, inputs="sound") == result


@pytest.mark.parametrize("inputs, used", [("auto", BOTH), ("picture", PICTURE), ("sound", SOUND)])
def test_people_who_run_without_a_ball_and_a_whistle_give_no_rally(hall, inputs, used):
    result = find_rallies(hall.nothing_played, inputs=inputs)
    assert (result.status, result.intervals, result.inputs) == (fixed_camera.NO_RALLY, (), used)


def test_a_file_too_short_for_two_rallies_says_so(hall):
    result = find_rallies(hall.short)
    assert (result.status, result.intervals) == (fixed_camera.TOO_SHORT, ()) and result.duration_ms == pytest.approx(5000, abs=100)


@pytest.mark.parametrize("clip, inputs, missing", [
    ("without_sound", "both", "the video has no sound"), ("without_sound", "sound", "the video has no sound"),
    ("sound_only", "both", "the video has no picture"), ("sound_only", "picture", "the video has no picture"),
])
def test_an_input_the_file_does_not_have_is_refused_and_not_replaced(hall, clip, inputs, missing):
    with pytest.raises(InputMissing, match=missing):
        find_rallies(getattr(hall, clip), inputs=inputs)


def test_an_unknown_input_is_refused(hall):
    with pytest.raises(ValueError, match="auto, both, picture, sound"):
        find_rallies(hall.match, inputs="video")


@pytest.mark.parametrize("inputs, part", [("auto", "picture|sound"), ("picture", "picture"), ("sound", "sound")])
@pytest.mark.parametrize("clip", ["truncated", "damaged"])
def test_a_file_that_was_not_read_to_its_end_is_refused(hall, clip, inputs, part):
    # ffmpeg exits with 0 for both files; only its messages tell that something is missing.
    with pytest.raises(segmenter.DecodeError, match=f"could not decode every part of the ({part}): "):
        find_rallies(getattr(hall, clip), inputs=inputs)


def test_a_file_that_is_no_video_is_refused(clips, tmp_path):
    for path in (clips.not_a_video, tmp_path / "missing.mp4"):
        with pytest.raises(segmenter.DecodeError, match="could not read a duration"):
            find_rallies(path)


def test_the_demuxer_can_be_forced(hall):
    assert find_rallies(hall.short, demuxer="mov").status == fixed_camera.TOO_SHORT
    with pytest.raises(segmenter.DecodeError):
        find_rallies(hall.short, demuxer="matroska")


def test_a_cover_image_is_no_picture_of_the_match(hall, ffmpeg, tmp_path):
    image, song = tmp_path / "cover.png", tmp_path / "song.m4a"
    ffmpeg("-i", hall.match, "-frames:v", 1, image)
    ffmpeg("-i", hall.sound_only, "-i", image, "-map", 0, "-map", 1, "-c", "copy", "-disposition:v:0", "attached_pic", song)
    streams = decode.probe(song)
    assert (streams.width, streams.height, streams.frame_rate, streams.has_sound) == (None, None, None, True)


def near(intervals, others):
    """The same number of intervals, with every boundary within one sampled picture."""
    return np.array(intervals) == pytest.approx(np.array(others), abs=80)


@pytest.mark.parametrize("inputs", ["both", "picture", "sound"])
def test_times_count_from_the_first_picture_when_the_sound_starts_earlier(hall, inputs):
    # The picture starts 2 s after the sound.
    later = [(start - 2000, end - 2000) for start, end in find_rallies(hall.match, inputs=inputs).intervals]
    result = find_rallies(hall.late_picture, inputs=inputs)
    assert near(result.intervals, later)
    # No second of the shown time is without sound.
    assert result.sound_share == (None if inputs == "picture" else 1.0)


@pytest.mark.parametrize("name, late_s", [("match.ts", 5), ("match.mkv", 20)])
def test_a_file_whose_clock_does_not_start_at_zero_is_read_as_any_other(hall, ffmpeg, tmp_path, name, late_s):
    stream = tmp_path / name
    ffmpeg("-i", hall.match, "-c", "copy", "-output_ts_offset", late_s, stream)
    assert decode.probe(stream).before_picture_s < 0.1
    result = find_rallies(stream)
    assert near(result.intervals, find_rallies(hall.match).intervals)
    # The duration of an .mkv counts from the zero of its clock. No sound is missing in it.
    assert (result.sound_share, result.reasons) == (1.0, ())


def test_a_hole_in_the_sound_track_does_not_move_what_comes_after_it(hall, ffmpeg, tmp_path):
    holed = tmp_path / "holed.mkv"
    ffmpeg("-i", hall.match, "-c:v", "copy", "-af", "aselect='not(between(t,14,21))'", "-c:a", "pcm_s16le", holed)
    assert sum(map(len, decode.sound_blocks(holed))) / decode.SOUND_RATE_HZ == pytest.approx(76, abs=0.2)
    assert near(find_rallies(holed, inputs="sound").intervals, find_rallies(hall.sound_only).intervals)


def test_a_rally_that_seems_to_end_after_the_video_ends_with_it():
    found = [rallies.Candidate(1.0, 5.6, 1.0), rallies.Candidate(20.0, 30.4, 1.0), rallies.Candidate(30.1, 31.0, 1.0)]
    assert fixed_camera._intervals(found, 30_000) == ((1000, 5600), (20_000, 30_000))


def test_a_sound_that_starts_after_the_picture_keeps_its_place(hall):
    result = find_rallies(hall.late_sound, inputs="sound")
    assert near(result.intervals, find_rallies(hall.sound_only).intervals)
    assert result.sound_share == pytest.approx(74.5 / 76, abs=0.02)


def test_a_video_that_is_stored_turned_is_read_as_a_player_shows_it(hall, ffmpeg, tmp_path):
    lying, turned = tmp_path / "lying.mp4", tmp_path / "turned.mp4"
    ffmpeg("-i", hall.match, "-vf", "transpose=1", "-c:v", "libx264", "-preset", "ultrafast", "-crf", 12, "-c:a", "copy", lying)
    ffmpeg("-display_rotation:v:0", 90, "-i", lying, "-c", "copy", turned)
    streams = decode.probe(turned)
    assert (streams.width, streams.height) == (320, 180) and decode.probe(lying).width == 180
    result = find_rallies(turned)
    assert_the_drawn_rallies(result, hall)
    assert near(result.intervals, find_rallies(hall.match).intervals)


def test_a_portrait_video_keeps_its_shape(hall, ffmpeg, tmp_path):
    # The drawn hall stands in the lower part of an upright picture, as behind an end line.
    upright = tmp_path / "upright.mp4"
    ffmpeg("-i", hall.match, "-vf", "crop=180:180:60:0,pad=180:320:0:120:color=0x606060", "-c:v", "libx264",
           "-preset", "ultrafast", "-crf", 12, "-an", upright)
    shapes = []
    blocks = decode.picture_blocks

    def watched(path, width, height, fps, **options):
        shapes.append((width, height))
        return blocks(path, width, height, fps, **options)

    with pytest.MonkeyPatch.context() as patch:
        patch.setattr(fixed_camera, "picture_blocks", watched)
        assert find_rallies(upright).frames_processed == 950
    assert shapes == [(180, 320)]


def test_the_longer_side_of_a_picture_stays_bounded(monkeypatch):
    # The memory of the finder grows with it.
    asked = []

    def watched(path, width, height, fps, **options):
        asked.append((width, height))
        yield np.zeros((2, height, width), np.uint8)

    monkeypatch.setattr(fixed_camera, "probe", lambda path, demuxer: decode.Streams(60_000, 64, 4000, 25.0, False))
    monkeypatch.setattr(fixed_camera, "picture_blocks", watched)
    find_rallies(Path("unused.mp4"))
    assert asked == [(180, 4096)]


def test_wide_pixels_are_made_square(hall, ffmpeg, tmp_path):
    wide = tmp_path / "wide.mp4"
    ffmpeg("-i", hall.without_sound, "-vf", "scale=240:180,setsar=4/3", "-c:v", "libx264", "-preset", "ultrafast", wide)
    streams = decode.probe(wide)
    assert (streams.width, streams.height) == (320, 180)


# --- progress and memory -----------------------------------------------------------------

@pytest.mark.parametrize("clip, inputs, total", [
    ("match", "auto", 950 + 57), ("match", "picture", 950), ("match", "sound", 57), ("late_picture", "picture", 925),
])
def test_progress_grows_to_its_total(hall, clip, inputs, total):
    calls = []
    find_rallies(getattr(hall, clip), inputs=inputs, progress=lambda done, of: calls.append((done, of)))
    done = [call[0] for call in calls]
    assert len(calls) > 3 and done == sorted(done) and all(0 < now <= of for now, of in calls)
    # A picture that ends before the file does corrects the total, and nothing is reported twice.
    assert calls[-1] == (total, total) and len(set(calls)) == len(calls)


@needs_posix_shell
@pytest.mark.parametrize("inputs", ["picture", "sound"])
def test_an_error_in_the_progress_callback_ends_the_decoder(stand_in_decoder, monkeypatch, inputs):   # noqa: F811
    stand_in_decoder("exec cat /dev/zero")   # never ends on its own
    monkeypatch.setattr(fixed_camera, "probe", lambda path, demuxer: decode.Streams(60_000, 320, 180, 25.0, True))
    started, popen = [], subprocess.Popen

    def recording_popen(*arguments, **options):
        started.append(popen(*arguments, **options))
        return started[-1]

    def cancel(done, total):
        raise RuntimeError("cancelled")

    monkeypatch.setattr(decode.subprocess, "Popen", recording_popen)
    with time_limit(60), pytest.raises(RuntimeError, match="cancelled"):
        find_rallies(Path("unused.mp4"), inputs=inputs, progress=cancel)
    (process,) = started
    assert process.returncode == -signal.SIGKILL and process.stdout.closed


@needs_posix_shell
def test_many_messages_do_not_block_the_decoder_and_the_last_one_is_named(stand_in_decoder):   # noqa: F811
    stand_in_decoder('yes "damaged frame" | head -n 150000 >&2\nhead -c 57600 /dev/zero')
    with time_limit(60), pytest.raises(segmenter.DecodeError, match="every part of the picture: damaged frame$"):
        assert sum(len(block) for block in decode.picture_blocks(Path("unused.mp4"), 320, 180, 12.5)) == 1
    stand_in_decoder('echo "moov atom not found" >&2\nexit 1')
    with time_limit(60), pytest.raises(segmenter.DecodeError, match="could not decode the sound: moov atom not found$"):
        list(decode.sound_blocks(Path("unused.mp4")))


def test_a_missing_ffmpeg_is_reported_as_such(hall, monkeypatch, tmp_path):
    monkeypatch.setenv("PATH", str(tmp_path))
    with pytest.raises(segmenter.FfmpegMissing):
        find_rallies(hall.match)
    with pytest.raises(segmenter.FfmpegMissing):
        next(decode.picture_blocks(hall.match, 320, 180, 12.5))


@needs_posix_shell
def test_a_long_video_needs_little_memory(stand_in_decoder, monkeypatch):   # noqa: F811
    seconds = 800
    pixels, samples = 320 * 180 * 12.5 * seconds, decode.SOUND_RATE_HZ * seconds
    stand_in_decoder(f'case "$*" in *rawvideo*) exec head -c {int(pixels)} /dev/zero;; *) exec head -c {2 * samples} /dev/zero;; esac')
    monkeypatch.setattr(fixed_camera, "probe", lambda path, demuxer: decode.Streams(seconds * 1000, 1280, 720, 25.0, True))
    tracemalloc.start()
    try:
        with time_limit(300):
            result = find_rallies(Path("unused.mp4"))
        peak = tracemalloc.get_traced_memory()[1]
    finally:
        tracemalloc.stop()
    assert (result.status, result.frames_processed) == (fixed_camera.NO_RALLY, 12.5 * seconds)
    # The pictures and the sound of the video take 602 MB. One block of each is held at a time
    # with the numbers made from it, and 13 KB are kept for every second.
    assert peak < 100_000_000 < pixels + 2 * samples


# --- the behaviour of version 0.3 --------------------------------------------------------
# Expected values: the output of the code when the settings were frozen. Versions 0.1 and 0.2
# gave the same times in the drawn hall. Rows are (start ms, end ms, points).
DRAWN_GRAIN = 0.7945
DRAWN = {
    "both": [(5966, 12556, 18.89), (24956, 32636, 20.0), (43466, 48836, 17.62), (61966, 68556, 18.89)],
    "picture": [(5900, 13260, 14.89), (24940, 33340, 16.0), (43420, 49580, 13.62), (61900, 69260, 14.89)],
    "sound": [(5966, 12556, 3.63), (24956, 32636, 3.73), (43466, 48836, 3.92), (61966, 68556, 3.63)],
}
RANDOM = {
    1: {
        "both": [
            (7936, 11226, 7.93), (21626, 26796, 10.8), (36106, 39740, 0.83), (48406, 50576, 6.36),
            (58576, 61260, 1.59), (72126, 77006, 6.56), (86656, 93020, 7.0), (102346, 105660, 3.54)],
        "picture": [
            (7120, 7900, 6.78), (22380, 26380, 6.8), (36220, 39740, 0.83), (48540, 49900, 2.36),
            (58080, 61260, 7.5), (78380, 93020, 8.79), (102380, 105660, 7.54)],
        "sound": [
            (5996, 11226, 1.9), (21256, 22136, 3.14), (39266, 42866, 6.16), (61056, 64386, 6.93),
            (79366, 87076, 2.35)],
    },
    3: {
        "both": [
            (5416, 9616, 11.16), (32326, 33296, 4.25), (42996, 47416, 11.41), (82306, 84206, 6.02),
            (108346, 111340, 2.42)],
        "picture": [
            (5260, 6620, 4.28), (14960, 15740, 6.78), (32460, 36860, 0.26), (95100, 99580, 1.24),
            (108060, 111340, 6.42)],
        "sound": [
            (5416, 9616, 5.18), (25406, 33296, 5.61), (45646, 47416, 5.89), (59356, 61646, 3.82),
            (82306, 84206, 7.46)],
    },
    4: {
        "both": [
            (11246, 12196, 9.14), (24066, 26446, 4.4), (39876, 41500, 8.36), (55896, 62536, 4.63),
            (72236, 77846, 10.57), (94016, 95420, 5.58), (104006, 107100, 0.98)],
        "picture": [
            (16780, 18300, 3.5), (29100, 30700, 1.72), (39520, 41500, 8.36), (51980, 53900, 4.1),
            (63280, 63980, 1.47), (72860, 78540, 7.23), (93820, 95420, 5.58), (104380, 107100, 4.98)],
        "sound": [
            (10086, 12196, 7.46), (28786, 33796, 5.83), (47236, 52016, 7.4), (61236, 62536, 6.34),
            (76486, 77846, 4.21)],
    },
}


def assert_same(found, expected):
    assert found.keys() == expected.keys()
    for mode in expected:
        assert [row[:2] for row in found[mode]] == [row[:2] for row in expected[mode]], mode
        # Equal to the second digit; the last one may round the other way on another machine.
        assert [row[2] for row in found[mode]] == pytest.approx([row[2] for row in expected[mode]], abs=0.011), mode


@pytest.fixture(scope="module")
def drawn_signs():
    """The drawn hall without a video file between the drawing and the finder, so that the
    version of ffmpeg makes no difference."""
    pictures = np.stack(list(court_clips.pictures()))[::2]
    samples = court_clips.sound().astype(np.float32) / 32768
    blocks = [pictures[first:first + decode.PICTURES_PER_BLOCK] for first in range(0, len(pictures), decode.PICTURES_PER_BLOCK)]
    pieces = [samples[first:first + 320_000] for first in range(0, len(samples), 320_000)]
    return blocks, pieces


NO_VIEWS = np.zeros((0, 1, 1), np.uint8)


def no_motion(steps):
    return Motion(np.zeros((steps, 4)), np.zeros((steps, 2)), np.zeros(steps))


def in_every_mode(change, spots, seconds, features):
    evidence = picture_evidence(PictureFeatures(change, spots, 1.0, no_motion(len(change) - 1), seconds, NO_VIEWS), SETTINGS)
    sound = sound_signs(features, SETTINGS)
    return {"both": rows(rallies.find(evidence, sound, SETTINGS)), "picture": rows(rallies.find(evidence, None, SETTINGS)),
            "sound": rows(rallies.find(None, sound, SETTINGS))}



def test_the_drawn_hall_gives_what_the_measured_code_gave(drawn_signs):
    blocks, pieces = drawn_signs
    pictures, sound = picture_features(iter(blocks), 0.08, SETTINGS), sound_features(iter(pieces), SETTINGS)
    evidence = picture_evidence(pictures, SETTINGS)
    assert pictures.grain == pytest.approx(DRAWN_GRAIN, abs=1e-3)
    assert (len(evidence.flights), len(sound_signs(sound, SETTINGS).whistles)) == (52, 8)
    assert_same(in_every_mode(pictures.change, pictures.spots, 0.08, sound), DRAWN)


@pytest.mark.parametrize("seed", RANDOM)
def test_random_signs_give_what_the_measured_code_gave(seed):
    change, spots, seconds, *sound = court_clips.random_signs(seed)
    assert_same(in_every_mode(change, spots, seconds, SoundFeatures(*sound)), RANDOM[seed])


def one_flight(begin, stop, x, y, top, drops):
    """A flight seen above the players all the time; x, y and drops are pairs."""
    return (begin, stop, 5, begin, stop, x[0], y[0], x[1], y[1], top, *drops)


def test_the_toss_ends_where_the_ball_rises_again():
    # Up and down in one place, and 0.1 s later the served ball rises steeply from there.
    flights = np.array([one_flight(1.0, 1.6, (100, 102), (100, 92), 60, (-6, 6)),
                        one_flight(1.7, 1.9, (104, 118), (88, 50), 50, (-12, -8)),
                        one_flight(2.0, 2.6, (124, 220), (48, 60), 40, (-4, 5))], FLIGHT)
    movement = np.where(np.arange(100) * 0.08 < 1.6, 0.5, 2.0)
    picture = PictureEvidence(flights, movement, 0.08, 180, 0.5, 1)
    assert rallies._toss_end(picture, 0, SETTINGS) == 1.6


def test_a_whistle_may_begin_a_little_before_the_ball_is_seen_for_the_last_time():
    flights = np.array([one_flight(8.0, 10.0, (100, 160), (90, 90), 30, (-6, 6))], FLIGHT)
    nothing = np.zeros(20, bool)

    def end_of(whistle):
        sound = SoundSigns(np.array([whistle]), Hits(np.zeros(0), np.zeros(0)), np.zeros(2000), nothing, nothing)
        points, end = rallies._ends(flights, sound, SETTINGS)
        return points[0], round(end[0], 2)

    assert end_of((9.8, 10.9)) == (SETTINGS.whistle_points, 9.4)
    # This one belongs to something else, and the ball falls to the floor unheard.
    assert end_of((9.6, 10.7)) == (0, 10.7)


def test_a_rally_longer_than_the_longest_is_not_proposed(drawn_signs):
    sound = sound_signs(sound_features(iter(drawn_signs[1]), SETTINGS), SETTINGS)
    # The second rally takes 7.7 s and the others 6.6 s at most.
    found = rallies.find(None, sound, dataclasses.replace(SETTINGS, max_rally_s=7.0))
    assert rows(found) == [DRAWN["sound"][number] for number in (0, 2, 3)]


def moving_spot(step, without=()):
    return np.array([(picture, 50 + step * picture, 40, 6) for picture in range(12) if picture not in without], np.float32)


@pytest.mark.parametrize("spots, flights", [
    (moving_spot(6), 1),
    (moving_spot(6, without=(5, 6)), 1),          # a flight survives two pictures without a spot
    (moving_spot(6, without=(5, 6, 7)), 2),       # and not three
    (moving_spot(1.5), 0),                        # too slow for a ball in the air
])
def test_spots_that_move_on_make_a_flight(spots, flights):
    assert len(set(link(spots, 12, SETTINGS)[:, 0])) == flights


@pytest.mark.parametrize("aside, flights", [(2.6, 1), (4.6, 2)])
def test_a_flight_may_bend_a_little_while_it_is_not_seen(aside, flights):
    # It comes back so many pixels away from the straight line. The nearer one is too far for
    # the next picture and near enough after a picture without it.
    spots = moving_spot(6, without=(6,))
    spots[spots[:, 0] > 6, 1] += aside
    assert len(set(link(spots, 12, SETTINGS)[:, 0])) == flights


def test_two_flights_do_not_share_a_spot():
    # Two balls whose ways cross. Where they meet, the picture shows one spot.
    rising, falling = ([(picture, 50 + 6 * picture, height + step * picture, 6) for picture in range(12)]
                       for height, step in ((56, -3), (20, 3)))
    spots = np.array(sorted(set(rising + falling)), np.float32)
    assert len(spots) == 23
    chained = link(spots, 12, SETTINGS)
    assert len(set(chained[:, 0])) == 2 and len(set(map(tuple, chained[:, 1:4]))) == len(chained)


def wall(pictures=9, grain=0.0):
    """A wall with edges in every part, and grain of so many grey levels."""
    random = np.random.RandomState(5)
    blocks = np.repeat(np.repeat(random.randint(60, 140, (18, 32)), 10, axis=0), 10, axis=1)
    return np.clip(np.round(blocks + random.normal(0, grain, (pictures, 180, 320))), 0, 255).astype(np.uint8)


@pytest.mark.parametrize("height, width, grey, grain, spots", [
    (3, 3, 60, 0, 1),
    (1, 1, 6, 0, 0),        # fewer pixels than a ball has
    (30, 30, 60, 0, 0),     # larger than a ball
    (3, 3, 2, 0, 0),        # weaker than the smallest step that counts
    (3, 3, 10, 0, 1),
    (3, 3, 10, 12, 0),      # the same thing drowns in the grain
    (3, 3, 90, 12, 1),
    (3, 3, -40, 0, 1),      # a dark ball before a bright wall
])
def test_a_small_thing_in_one_picture_is_a_spot(height, width, grey, grain, spots):
    pictures = wall(grain=grain)
    without = picture_features([pictures], 0.08, SETTINGS)
    there = (4, slice(82, 82 + height), slice(162, 162 + width))
    pictures[there] = np.clip(pictures[there].astype(int) + grey, 0, 255)
    found = picture_features([pictures], 0.08, SETTINGS)
    # Grain makes a spot now and then, in the picture without the thing as well.
    here = [spot for spot in found.spots.tolist() if spot[0] == 4 and abs(spot[1] - 163) < 3 and abs(spot[2] - 83) < 3]
    assert len(here) == spots and len(found.spots) <= len(without.spots) + spots
    assert (found.grain > 1) == (grain > 0)


@pytest.mark.parametrize("sizes", [(64, 64, 64), (1, 2, 189), (100, 92)])
def test_the_size_of_the_blocks_of_pictures_makes_no_difference_to_what_moves(sizes):
    pictures = court_clips.swaying(np.stack(list(itertools.islice(court_clips.pictures(), 5 * 25, 5 * 25 + 384)))[::2], 12.5)
    steady = dataclasses.replace(SETTINGS, spot_grain_factor=1e-6, people_grain_factor=1e-6)   # the grain is measured per block
    whole = picture_features([pictures], 0.08, steady)
    cuts = np.cumsum((0, *sizes))
    parts = picture_features([pictures[first:last] for first, last in zip(cuts, cuts[1:])], 0.08, steady)
    # The camera is measured at the places of the first picture of a block, so a block can
    # round a value the other way.
    assert whole.change.shape == parts.change.shape == (192, 18, 32)
    assert np.abs(whole.change.astype(int) - parts.change).mean() < 0.5
    assert np.percentile(np.abs(whole.motion.camera - parts.motion.camera), 90) < 0.05
    assert len(parts.spots) == pytest.approx(len(whole.spots), rel=0.15)


def small_pictures(random, blocks, levels):
    """Blocks of three small pictures in which every pixel flickers by so many grey levels."""
    return [np.clip(np.round(100 + random.normal(0, levels, (3, 40, 40))), 0, 255).astype(np.uint8) for _ in range(blocks)]


def test_the_grain_is_the_usual_one_of_the_last_ten_minutes():
    random = np.random.RandomState(4)
    calm, wild = small_pictures(random, 130, 0.3), small_pictures(random, 121, 25)
    change = picture_features([*calm, *wild], 0.08, SETTINGS).change
    # One wild block is no grain: something moves in front of the camera.
    assert change[390 + 1:393].mean() > 128
    # A hall that has flickered for the last 120 blocks is grainy, whatever it was before.
    assert change[-2:].mean() < 40


# --- the camera and the light ------------------------------------------------------------

def test_the_movement_of_the_camera_is_measured_between_two_pictures():
    right, down = np.array([0, 0.3, 1.4, 1.4, -0.4]), np.array([0, -0.2, 0.5, 0.5, 0.0])
    pictures = court_clips.moved(np.repeat(wall(1), 5, axis=0), right, down)
    pictures = picture._averaged(pictures).astype(np.float32) / 16
    found = motion(pictures, places(pictures[0], 10))
    assert found.camera[:, 0] == pytest.approx(np.diff(right), abs=0.05)
    assert found.camera[:, 1] == pytest.approx(np.diff(down), abs=0.05)
    assert np.abs(found.camera[:, 2:]).max() < 0.05 and np.abs(found.light).max() < 2


def test_a_change_of_the_light_is_told_from_a_movement():
    dark = wall(1).astype(np.float32)
    pictures = np.concatenate([dark, dark + 6, dark * 1.05 + 6])
    found = motion(pictures, places(pictures[0], 10))
    assert np.abs(found.camera).max() < 0.01
    # Levels added at a middle grey of 128, and what 100 levels above it get more.
    assert found.light == pytest.approx(np.array([[6, 0], [6.4 - 6 * 0.05, 5 / 1.05]]), abs=0.4)


@pytest.mark.parametrize("change", [
    lambda picture: court_clips.moved(picture, [1.4], [-0.6]),
    lambda picture: court_clips.zoomed_and_turned(picture, [0.01]),
    lambda picture: court_clips.zoomed_and_turned(picture, [0.0], [0.008]),
    lambda picture: picture + 6,
    lambda picture: 128 + (picture - 128) * 1.1,
], ids=["shift", "zoom", "turn", "brighter", "more contrast"])
def test_what_the_camera_and_the_light_did_is_taken_out_of_the_differences(change):
    down, across = np.mgrid[:180, :320]
    picture_before = (128 + 60 * np.sin(across / 9) * np.sin(down / 7))[None].astype(np.float32)
    pictures = np.round(16 * np.concatenate([picture_before, change(picture_before)])).astype(np.int16)
    differences = np.diff(pictures, axis=0)
    changed = np.abs(differences).mean()
    grey = pictures.astype(np.float32) / 16
    SteadyDifferences(180, 320).correct(differences, pictures, motion(grey, places(grey[0], 10)), 16)
    inside = np.abs(differences[:, 8:-8, 8:-8]).mean()
    assert inside < 4 and inside < changed / 8   # a quarter of a grey level


def test_people_who_run_do_not_pull_the_camera_along():
    pictures = np.stack(list(itertools.islice(court_clips.pictures(), 7 * 25, 9 * 25))).astype(np.float32)[::2]
    found = motion(pictures, places(pictures[0], 10))
    assert np.abs(found.camera).max() < 0.05 and found.misfit.max() < 5


def test_nothing_is_read_from_the_pictures_of_a_knock_against_the_stand():
    # A second of shaking that dies away; the picture stands still before and after it.
    shaking = np.zeros(64)
    shaking[30:42] = 5 * np.exp(-0.25 * np.arange(12)) * np.array([1, -1] * 6)
    before = wall(64, grain=1)
    for number, still in enumerate(before):   # somebody makes one step just before it
        still[110:150, 100 + 8 * (number > 28):120 + 8 * (number > 28)] = 250
    pictures = court_clips.moved(before, shaking, np.zeros(64))
    found = picture_features([pictures], 0.08, SETTINGS)
    read = picture_features([pictures], 0.08, dataclasses.replace(SETTINGS, jolt_px=1000.0))

    def spots_during_the_knock(features):
        picture, _, height, _ = features.spots.T
        return ((picture >= 29) & (picture <= 42) & (height < 100)).sum()   # above the walker

    assert spots_during_the_knock(found) == 0 < spots_during_the_knock(read)
    # People go on during the knock, so their part of the picture stays what it was.
    assert (found.change[30:42] == found.change[29]).all() and found.change[29].max() > 100


def test_a_steady_sway_is_no_knock_and_a_knock_during_a_sway_is_one():
    second = np.arange(64) / 12.5
    sway = 6 * np.sin(2 * np.pi * 0.4 * second)
    pictures = court_clips.moved(wall(64, grain=1), sway, 0.6 * sway)
    pictures[20, 82:85, 162:165] = 250
    assert 20 in picture_features([pictures], 0.08, SETTINGS).spots[:, 0]
    knock = np.where((second > 3) & (second < 3.4), 3 * np.where(np.arange(64) % 2, 1, -1), 0)
    pictures = court_clips.moved(wall(64, grain=1), sway + knock, 0.6 * sway)
    pictures[40, 82:85, 162:165] = 250
    assert 40 not in picture_features([pictures], 0.08, SETTINGS).spots[:, 0]


def test_two_pictures_that_do_not_belong_together_fit_badly():
    pictures = np.concatenate([wall(1), wall(1)[:, ::-1]]).astype(np.float32)
    assert motion(pictures, places(pictures[0], 10)).misfit[0] > SETTINGS.cut_misfit


@pytest.fixture(scope="module")
def drawn_pictures():
    return np.stack(list(court_clips.pictures()))[::2]


def evidence_of(pictures):
    blocks = (pictures[first:first + 64] for first in range(0, len(pictures), 64))
    features = picture_features(blocks, 0.08, SETTINGS)
    return features, picture_evidence(features, SETTINGS)


@pytest.mark.parametrize("worse", [
    lambda pictures: court_clips.swaying(pictures, 12.5, pixels=3),
    lambda pictures: court_clips.breathing(pictures, 12.5, levels=12),
    lambda pictures: court_clips.grainy(pictures, 1.5),
], ids=["sway", "flicker", "grain"])
def test_a_worse_phone_gives_the_same_rallies_of_the_drawn_hall(drawn_pictures, worse):
    _, evidence = evidence_of(worse(drawn_pictures))
    found = rows(rallies.find(evidence, None, SETTINGS))
    assert near([row[:2] for row in found], [row[:2] for row in DRAWN["picture"]])


@pytest.mark.parametrize("every_s, seconds", [(76, 1.6), (38, 0.8)])
def test_somebody_who_walks_past_the_camera_takes_nothing_from_the_free_air(drawn_pictures, every_s, seconds):
    _, plain = evidence_of(drawn_pictures)
    _, evidence = evidence_of(court_clips.passed_by(drawn_pictures, 12.5, every_s, seconds))
    assert evidence.free_share == pytest.approx(plain.free_share, abs=0.02)


def test_a_hard_knock_takes_nothing_from_the_free_air(drawn_pictures):
    # The picture jumps so far that the movement of the camera can not be found.
    shift = np.zeros(len(drawn_pictures))
    for first in range(60, len(shift) - 8, 90):
        shift[first:first + 4] = 14, -14, 14, -14
    _, plain = evidence_of(drawn_pictures)
    features, evidence = evidence_of(court_clips.moved(drawn_pictures, shift, 0.5 * shift))
    assert evidence.free_share == pytest.approx(plain.free_share, abs=0.02)
    assert not np.isin(features.spots[:, 0], np.flatnonzero(shift)).any()


@pytest.fixture(scope="module")
def three_times_drawn(drawn_pictures):
    """Long enough for a view of the hall before and after the stand is moved."""
    return np.concatenate([drawn_pictures] * 3)


def test_after_the_stand_was_moved_the_players_stand_somewhere_else(three_times_drawn):
    after = np.arange(len(three_times_drawn)) >= 1210
    features, evidence = evidence_of(court_clips.moved(three_times_drawn, 40 * after, -30 * after))
    assert evidence.camera_places == 2
    # A mask for the two places together would leave the free air of the higher players only.
    _, before = evidence_of(three_times_drawn[:1210])
    _, later = evidence_of(court_clips.moved(three_times_drawn[1210:], np.full(1640, 40), np.full(1640, -30)))
    parts = np.array([1210, 1640]) @ [before.free_share, later.free_share] / 2850
    assert evidence.free_share == pytest.approx(parts, abs=1e-3) and before.free_share > later.free_share + 0.05
    assert evidence.flights["air_spots"].sum() == pytest.approx(before.flights["air_spots"].sum() + later.flights["air_spots"].sum(), rel=0.02)
    # The usual movement is 1 in both places.
    assert [np.median(evidence.movement[:1210]), np.median(evidence.movement[1210:])] == pytest.approx([1, 1])
    found = reasons(features, camera_work(features, SETTINGS), evidence.camera_places, None, None, SETTINGS, few_pictures=False, sound_wanted=False)
    assert fixed_camera.CAMERA_WAS_MOVED in found


@pytest.mark.parametrize("worse", [
    lambda pictures: pictures,
    lambda pictures: court_clips.swaying(pictures, 12.5, pixels=6),
    lambda pictures: court_clips.breathing(pictures, 12.5, levels=12),
    # Somebody turns the camera away and puts it back before the next minute ends.
    lambda pictures: court_clips.moved(pictures, 60 * (np.arange(len(pictures)) // 744 == 1), np.zeros(len(pictures))),
], ids=["still", "sway", "flicker", "turned away"])
def test_a_stand_that_nobody_moved_has_one_place(three_times_drawn, worse):
    assert evidence_of(worse(three_times_drawn))[1].camera_places == 1


def test_a_flickering_light_is_not_taken_for_grain(drawn_pictures):
    # The drawn ball is so strong that its rallies survive the flicker even when the light
    # is not corrected. A real ball does not: the grain is what drowns it.
    features, _ = evidence_of(court_clips.breathing(drawn_pictures, 12.5, levels=12))
    assert features.grain == pytest.approx(DRAWN_GRAIN, abs=0.05)


# --- a video that does not suit the finder -------------------------------------------------

def judged(pictures):
    features, evidence = evidence_of(pictures)
    camera = camera_work(features, SETTINGS)
    return (refusal(features, camera, evidence.free_share, SETTINGS),
            reasons(features, camera, evidence.camera_places, None, None, SETTINGS, few_pictures=False, sound_wanted=False))


def test_a_camera_on_a_stand_suits_the_finder(drawn_pictures):
    assert judged(court_clips.breathing(drawn_pictures, 12.5))[0] is None


@pytest.mark.parametrize("worse, status", [
    (lambda pictures: court_clips.panning(pictures, 12.5), fixed_camera.CAMERA_MOVES),
    (lambda pictures: court_clips.zooming(pictures, 12.5), fixed_camera.CAMERA_MOVES),
    (lambda pictures: court_clips.cut(pictures, 12.5), fixed_camera.CAMERA_MOVES),
    (lambda pictures: court_clips.grainy(pictures, 8), fixed_camera.TOO_GRAINY),
    # So much grain that a still picture fits the next one as badly as a cut does.
    (lambda pictures: court_clips.grainy(pictures, 60), fixed_camera.TOO_GRAINY),
    (lambda pictures: pictures[:, 100:180, 80:220], fixed_camera.NO_ROOM_ABOVE),   # the heads touch the upper edge
], ids=["pan", "zoom", "cut", "grain", "much grain", "no room"])
def test_a_video_that_does_not_suit_the_finder_is_refused(drawn_pictures, worse, status):
    assert judged(worse(drawn_pictures))[0] == status


def test_a_sway_and_a_grainy_picture_are_reported_next_to_the_rallies(drawn_pictures):
    refused, found = judged(court_clips.swaying(court_clips.grainy(drawn_pictures, 1.5), 12.5, pixels=2))
    assert refused is None and found == (fixed_camera.CAMERA_SWAYS, fixed_camera.GRAINY_PICTURE)


def test_a_camera_that_was_knocked_does_not_sway(drawn_pictures):
    shift = np.zeros(len(drawn_pictures))
    shift[400:406] = 6, -6, 4, -4, 2, -2
    assert judged(court_clips.moved(drawn_pictures, shift, np.zeros(len(shift)))) == (None, ())


def test_a_refused_file_has_no_rally_and_its_own_status(hall, ffmpeg, tmp_path):
    pan = tmp_path / "pan.mp4"
    ffmpeg("-i", hall.match, "-vf", "crop=240:180:'40+40*sin(2*PI*t/6)':0", "-c:v", "libx264", "-preset", "ultrafast",
           "-c:a", "copy", pan)
    result = find_rallies(pan)
    assert (result.status, result.intervals) == (fixed_camera.CAMERA_MOVES, ())
    assert result.camera_moving_share > 0.5
    # The caller can still ask for the sound alone.
    assert find_rallies(pan, inputs="sound").status == fixed_camera.OK


# --- the sound ---------------------------------------------------------------------------

def test_a_silent_track_is_a_missing_one(hall, ffmpeg, tmp_path):
    silent = tmp_path / "silent.mp4"
    ffmpeg("-i", hall.match, "-c:v", "copy", "-af", "volume=0", silent)
    result = find_rallies(silent)
    assert dataclasses.replace(result, duration_ms=0) == dataclasses.replace(find_rallies(hall.without_sound), duration_ms=0)
    with pytest.raises(InputMissing, match="no sound in the sound track"):
        find_rallies(silent, inputs="both")


@pytest.mark.parametrize("cut", ["volume=0:enable='gt(t,38)'", "atrim=0:38"])
def test_where_the_sound_stops_the_picture_goes_on_alone(hall, ffmpeg, tmp_path, cut):
    half = tmp_path / "half.mp4"
    ffmpeg("-i", hall.match, "-c:v", "copy", "-af", cut, half)
    result = find_rallies(half)
    assert result.sound_share == pytest.approx(0.5, abs=0.03)
    assert fixed_camera.PART_WITHOUT_SOUND in result.reasons
    # The first two rallies as with sound, the last two as without it.
    expected = [*find_rallies(hall.match).intervals[:2], *find_rallies(hall.without_sound).intervals[2:]]
    assert near(result.intervals, expected)


def test_a_recording_that_gets_quieter_keeps_its_whistles(drawn_signs):
    samples = np.concatenate(drawn_signs[1])
    settings = dataclasses.replace(SETTINGS, sound_window_s=30.0)
    whole = sound_signs(sound_features([samples], settings), settings).whistles
    quieter = np.where(np.arange(len(samples)) < 38 * decode.SOUND_RATE_HZ, samples, samples / 30).astype(np.float32)
    assert sound_signs(sound_features([quieter], settings), settings).whistles == pytest.approx(whole, abs=0.3)


def test_a_match_without_a_referee_does_not_pay_for_missing_whistles(drawn_signs):
    """Hall noise and hits without any whistle add nothing against a rally."""
    features = sound_features(iter(drawn_signs[1]), SETTINGS)
    signs = sound_signs(features._replace(tone=np.zeros_like(features.tone)), SETTINGS)
    assert not len(signs.whistles) and not signs.referee.any() and signs.heard.all()
    assert reasons(None, None, None, signs, 1.0, SETTINGS, few_pictures=False, sound_wanted=True) == (fixed_camera.NO_WHISTLE,)
    evidence = evidence_of(np.stack(list(court_clips.pictures()))[::2])[1]
    with_sound, alone = rallies.find(evidence, signs, SETTINGS), rallies.find(evidence, None, SETTINGS)
    assert [rally.points for rally in with_sound] == pytest.approx([rally.points for rally in alone], abs=1.0)


def test_the_referee_and_the_usual_loudness_are_judged_by_what_is_around(drawn_signs):
    """Fifteen minutes: two whistles near the start, one after 700 s, and a hall that is
    20 dB louder in the second half."""
    steps = 90_000
    tone, high, quiet = np.zeros(steps, np.float32), np.full(steps, -40, np.float32), np.zeros(steps, np.float32)
    for second in (20, 40, 700):
        tone[second * 100:second * 100 + 80], high[second * 100 - 10:second * 100 + 90] = 20, -10
    low = np.where(np.arange(steps) < steps / 2, -50, -30).astype(np.float32)
    signs = sound_signs(SoundFeatures(tone, high, quiet, low), SETTINGS)
    assert len(signs.whistles) == 3
    # One whistle in five minutes may be a voice. A referee whistles again.
    assert signs.referee[30] and not signs.referee[400] and not signs.referee[700]
    assert signs.loudness[[10_000, 80_000]] == pytest.approx([0, 0], abs=0.1)


@pytest.mark.parametrize("held, found", [
    ([(1.1, 1.3)], [(1.0, 1.4)]),
    ([(1.1, 1.12)], []),                          # too short for a whistle
    ([(1.1, 1.3), (1.4, 1.6)], [(1.0, 1.7)]),     # one tone that breaks off for a moment
    ([(1.1, 1.3), (1.6, 1.8)], [(1.0, 1.4), (1.5, 1.9)]),
])
def test_a_tone_that_breaks_off_for_a_moment_is_one_whistle(held, found):
    time = np.arange(400) / 100
    on = np.any([(time > start - 0.001) & (time < end - 0.001) for start, end in held], axis=0)
    # The loudness holds on, so that only the tone decides.
    quiet, loud = np.zeros(400, np.float32), np.where((time > 0.9) & (time < 2), -10, -40).astype(np.float32)
    features = SoundFeatures(np.where(on, 20, 0).astype(np.float32), loud, quiet, quiet)
    # The tone holds from 0.1 s before the place it is seen first to 0.1 s after the last one.
    assert sound_signs(features, SETTINGS).whistles == pytest.approx(np.array(found).reshape(-1, 2), abs=0.02)


def test_the_size_of_the_blocks_of_sound_makes_no_difference(drawn_signs):
    _, pieces = drawn_signs
    samples = np.concatenate(pieces)[:30 * decode.SOUND_RATE_HZ]
    whole = sound_features([samples], SETTINGS)
    # 100 samples are less than one step, 7777 are no whole number of steps.
    for size in (7777, 100_000):
        parts = sound_features((samples[first:first + size] for first in range(0, len(samples), size)), SETTINGS)
        assert all(np.allclose(one, other, atol=1e-3) for one, other in zip(whole, parts))
    assert sound_features(iter([samples[:100], samples[100:500]]), SETTINGS) is None


@pytest.mark.parametrize("frame_rate, sampled", [(25, 12.5), (30, 15), (30000 / 1001, 15000 / 1001), (50, 12.5), (60, 12), (24, 12)])
def test_every_nth_picture_is_sampled_so_that_none_is_shown_twice(frame_rate, sampled):
    assert fixed_camera._sampled_fps(frame_rate, SETTINGS) == (pytest.approx(sampled), False)


# A phone that gives 25 pictures a second for one half of the match and 12.5 for the other has
# a mean rate of 18.75, and every second picture would leave 9.4.
@pytest.mark.parametrize("frame_rate, sampled", [(18.75, 12.5), (20, 12.5), (10, 10)])
def test_a_rate_that_leaves_too_few_pictures_is_reported(frame_rate, sampled):
    assert fixed_camera._sampled_fps(frame_rate, SETTINGS) == (sampled, True)


def test_a_video_of_few_pictures_says_so(hall, ffmpeg, tmp_path):
    slow = court_clips.stream(tmp_path / "slow.mp4", "-i", hall.without_sound, "-vf", "fps=8", "-c:v", "libx264", "-preset", "ultrafast")
    assert fixed_camera.find_rallies(slow, inputs="picture").reasons == (fixed_camera.FEW_PICTURES,)


def test_what_a_short_video_can_not_show_is_missing_and_not_zero(hall, ffmpeg, tmp_path):
    one_second = court_clips.stream(tmp_path / "short.mp4", "-t", "1", "-i", hall.without_sound, "-c", "copy")
    result = fixed_camera.find_rallies(one_second)
    assert (result.status, result.camera_moving_share, result.camera_sway) == (fixed_camera.TOO_SHORT, None, None)
    assert picture_features([wall(1)], 0.08, SETTINGS).grain is None


def test_a_changed_setting_needs_a_new_version():
    # The measurements of version 0.3 belong to these settings. Whoever changes a setting on
    # purpose raises ALGORITHM_VERSION and writes the new sum here.
    text = json.dumps(dataclasses.asdict(SETTINGS), sort_keys=True)
    assert (fixed_camera.ALGORITHM_VERSION, hashlib.sha256(text.encode()).hexdigest()) == ("0.3", "64555dc77019ec70c70ed47bf095b36fbc190bb33a0799e0723e6f8c0ab13ecf")


@pytest.mark.parametrize("name", [field.name for field in dataclasses.fields(FinderSettings)])
def test_a_setting_that_is_no_positive_number_is_refused(name):
    for value in (0, -1, float("nan"), float("inf")):
        with pytest.raises(ValueError, match=f"{name} must be a number greater than 0"):
            FinderSettings(**{name: value})


# --- the command ---------------------------------------------------------------------------

def test_the_command_writes_what_segment_writes_and_says_that_it_is_an_experiment(hall, tmp_path, capsys):
    out = tmp_path / "pred.json"
    code, printed, err = run(capsys, "segment-fixed-camera", hall.match, "--video-id", "HALL-1", "--out", out)
    assert (code, printed) == (0, "")
    assert err.startswith(fixed_camera.EXPERIMENT_NOTE + "\n") and "steps 1007/1007" in err
    assert err.endswith("status OK: 4 interval(s)\nused: picture and sound\n")
    # What makes a result weaker is said as well.
    err = run(capsys, "segment-fixed-camera", hall.without_sound, "--out", tmp_path / "weaker.json")[2]
    assert err.endswith("status OK: 4 interval(s)\nused: picture\nweaker because of: NO_SOUND\n")

    document = json.loads(out.read_text(encoding="utf-8"))
    assert document["analyzer"] == {"id": "ball-in-the-air", "version": "0.3", "kind": "BASELINE"}
    assert document["experiment"].startswith("Experiment for a camera that stands still behind the end line.")
    assert (document["mock"], document["videoId"], document["durationMs"], document["status"]) == (False, "HALL-1", 76000, "OK")
    assert document["inputs"] == ["picture", "sound"] and document["frames"] == {"processed": 950, "expected": 950}
    assert document["params"] == dataclasses.asdict(SETTINGS)
    assert [set(rally) for rally in document["rallies"]] == [
        {"startMs", "endMs", "proposedWinner", "confidence", "uncertaintyReasons"}] * 4
    for rally in document["rallies"]:
        assert (rally["proposedWinner"], rally["confidence"], rally["uncertaintyReasons"]) == ("UNKNOWN", None, ["NO_WINNER_MODEL"])

    # The other commands read the file as they read the one of 'segment'.
    gold = write_json(tmp_path / "gold.json", annotation("HALL-1", hall.rallies_ms))
    code, printed, _ = run(capsys, "evaluate", "--gold", gold, "--pred", out, "--json")
    counts = json.loads(printed)
    assert code == 0 and (counts["tp"], counts["fp"], counts["fn"]) == (4, 0, 0)


def test_the_quiet_command_still_says_in_the_result_that_it_is_an_experiment(hall, capsys):
    code, printed, err = run(capsys, "segment-fixed-camera", hall.nothing_played, "--inputs", "sound", "--quiet")
    document = json.loads(printed)
    assert (code, err, document["status"], document["rallies"]) == (0, "", "NO_RALLY", [])
    assert document["experiment"] == fixed_camera.EXPERIMENT_NOTE and document["inputs"] == ["sound"]
    # What was not looked at is missing. It is not zero.
    assert document["frames"] == {"processed": None, "expected": None}
    assert document["evidence"] == {"pictureGrain": None, "cameraMovingShare": None, "cameraSway": None, "freeShare": None,
                                    "flights": None, "soundShare": 1.0, "whistles": 0}
    assert document["reasons"] == ["NO_WHISTLE"]


def test_the_command_refuses_what_it_can_not_use_in_one_line(hall, clips, capsys, tmp_path, monkeypatch):
    out = tmp_path / "pred.json"
    assert_unusable(run(capsys, "segment-fixed-camera", hall.truncated, "--quiet", "--out", out), "could not decode every part of the")
    assert_unusable(run(capsys, "segment-fixed-camera", hall.without_sound, "--inputs", "both", "--quiet", "--out", out), "the video has no sound")
    assert_unusable(run(capsys, "segment-fixed-camera", clips.not_a_video, "--quiet"), "could not read a duration")
    assert not out.exists()

    def never(*arguments, **options):
        raise AssertionError("the video was decoded although the result can not be written")

    monkeypatch.setattr(cli.fixed_camera, "find_rallies", never)
    assert_unusable(run(capsys, "segment-fixed-camera", hall.match, "--out", tmp_path), "is a directory")


def test_the_help_says_what_the_command_is_for(capsys):
    help_text = " ".join(run(capsys, "segment-fixed-camera", "--help")[1].split())
    assert "EXPERIMENT." in help_text and "camera stands still behind the end line" in help_text
    assert "measured on one match only" in help_text and "'segment' stays the default finder" in help_text
    assert "refuses a video whose camera pans, zooms or cuts" in help_text


def test_the_package_that_gets_installed_holds_the_finder():
    listed = (Path(__file__).resolve().parent.parent / "pyproject.toml").read_text(encoding="utf-8")
    assert '"volleystat_ml.fixed_camera"' in listed
