"""Tests of the finder for a camera that stands still behind the end line.

The hall is drawn (court_clips.py) and the random signs are random. Both show that the code
does what version 0.1 did when it was measured, and nothing about a real hall:
measurements/fixed_camera_1/README.md has the one measurement there is.
"""
import dataclasses
import hashlib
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
from volleystat_ml.fixed_camera import FinderSettings, InputMissing, decode, find_rallies, rallies
from volleystat_ml.fixed_camera.flights import link, picture_evidence
from volleystat_ml.fixed_camera.picture import PictureFeatures, picture_features
from volleystat_ml.fixed_camera.sound import SoundFeatures, sound_features, whistles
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
    assert result.whistles == 8 and result.flights > 20 and 1 < result.picture_noise < 3
    # Every serve is heard as a hit, so the starts are nearer than one sampled picture.
    starts = [interval.start_ms for interval in result.intervals]
    assert starts == pytest.approx([start for start, _ in hall.rallies_ms], abs=80)


def test_a_video_without_a_sound_track_is_read_from_the_picture_alone(hall):
    result = find_rallies(hall.without_sound)
    assert_the_drawn_rallies(result, hall)
    assert result.inputs == PICTURE and result.whistles is None
    # The caller can ask for the same with a video that has sound.
    assert find_rallies(hall.match, inputs="picture") == result


def test_a_file_with_sound_only_is_read_from_the_sound_alone(hall):
    result = find_rallies(hall.sound_only)
    assert_the_drawn_rallies(result, hall)
    assert result.inputs == SOUND
    # What was not looked at is missing. It is not zero.
    assert (result.frames_processed, result.frames_expected, result.picture_noise, result.flights) == (None,) * 4
    assert find_rallies(hall.match, inputs="sound") == result


@pytest.mark.parametrize("inputs, used", [("auto", BOTH), ("picture", PICTURE), ("sound", SOUND)])
def test_people_who_run_without_a_ball_and_a_whistle_give_no_rally(hall, inputs, used):
    result = find_rallies(hall.nothing_played, inputs=inputs)
    assert (result.status, result.intervals, result.inputs) == (fixed_camera.NO_RALLY, (), used)


def test_a_file_too_short_for_two_rallies_says_so(hall):
    result = find_rallies(hall.short)
    assert (result.status, result.intervals, result.duration_ms) == (fixed_camera.TOO_SHORT, (), 8000)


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


def test_an_early_sound_is_not_moved_a_known_limit(hall):
    # Documents a limit of version 0.1, not a wish. The picture starts 2 s after the sound.
    # Times count from the first picture, so the whistles belong 2 s earlier than they are
    # put: the times from the sound alone are 2 s late for the player that shows the video.
    assert find_rallies(hall.late_picture, inputs="sound").intervals == find_rallies(hall.sound_only).intervals
    assert find_rallies(hall.late_picture, inputs="picture").intervals == find_rallies(hall.without_sound).intervals


# --- progress and memory -----------------------------------------------------------------

@pytest.mark.parametrize("clip, inputs, total", [
    ("match", "auto", 950 + 57), ("match", "picture", 950), ("match", "sound", 57), ("late_picture", "picture", 950),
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
    assert peak < 80_000_000 < pixels + 2 * samples


# --- the behaviour of version 0.1 --------------------------------------------------------
# Expected values: the output of the code that was measured, before it became this package.
# Rows are (start ms, end ms, points).
DRAWN_NOISE = 1.9198
DRAWN = {
    "both": [
        (5966, 12556, 15.72), (24956, 32636, 16.5), (43466, 48836, 14.82), (61966, 68556, 15.72)],
    "picture": [
        (5900, 13260, 12.72), (24940, 33340, 13.5), (43420, 49580, 11.82), (61900, 69260, 12.72)],
    "sound": [
        (5966, 12556, 2.81), (24956, 32636, 2.88), (43466, 48836, 3.04), (61966, 68556, 2.81)],
}
RANDOM = {
    1: {
        "both": [
            (7936, 11226, 6.93), (21626, 26796, 9.2), (36106, 39820, 0.52), (57506, 61260, 6.64),
            (72126, 77006, 5.58), (85226, 87076, 6.34), (102346, 105660, 4.14)],
        "picture": [
            (7120, 7900, 6.48), (22380, 26380, 6.2), (36220, 39820, 0.52), (48540, 49900, 2.24),
            (58080, 61260, 6.64), (71600, 72620, 2.09), (85600, 89420, 5.46), (102380, 105660, 7.14)],
        "sound": [
            (5996, 8416, 0.2), (21256, 22136, 2.88), (39266, 42866, 5.48), (61056, 64386, 5.93),
            (79366, 87076, 1.85)],
    },
    3: {
        "both": [
            (5416, 9616, 9.51), (18236, 22256, 1.65), (32326, 33296, 3.02), (42996, 47416, 10.41),
            (82306, 84206, 5.02), (107976, 111420, 2.67)],
        "picture": [
            (5260, 6620, 4.13), (14880, 15820, 6.83), (32460, 33900, 0.02), (95100, 99580, 0.69),
            (108060, 111420, 5.67)],
        "sound": [
            (5416, 9616, 4.36), (25406, 33296, 4.31), (45646, 47416, 4.89), (61886, 70256, 2.99),
            (82306, 84206, 6.46)],
    },
    4: {
        "both": [
            (12066, 17796, 10.06), (29866, 30700, 1.47), (39876, 41500, 7.83), (52056, 53900, 3.73),
            (63286, 63980, 1.29), (72236, 77846, 8.83), (94016, 95420, 5.41), (104006, 107100, 1.66)],
        "picture": [
            (16700, 18380, 3.28), (29100, 30700, 1.47), (39520, 41500, 7.83), (51980, 53900, 3.73),
            (63280, 63980, 1.29), (72860, 78540, 6.33), (93820, 95420, 5.41), (104380, 107100, 4.66)],
        "sound": [
            (10086, 12196, 6.46), (28786, 33796, 4.83), (47236, 52016, 6.4), (61236, 62536, 5.62),
            (76486, 77846, 3.66)],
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


def in_every_mode(change, spots, seconds, sound):
    evidence = picture_evidence(PictureFeatures(change, spots, 1.0, seconds), SETTINGS)
    return {"both": rows(rallies.find(evidence, sound, SETTINGS)), "picture": rows(rallies.find(evidence, None, SETTINGS)),
            "sound": rows(rallies.find(None, sound, SETTINGS))}

def test_the_drawn_hall_gives_what_the_measured_code_gave(drawn_signs):
    blocks, pieces = drawn_signs
    pictures, sound = picture_features(iter(blocks), 0.08, SETTINGS), sound_features(iter(pieces), SETTINGS)
    evidence = picture_evidence(pictures, SETTINGS)
    assert pictures.noise == pytest.approx(DRAWN_NOISE, abs=1e-4)
    assert (len(evidence.flights), len(whistles(sound, SETTINGS))) == (52, 8)
    assert_same(in_every_mode(pictures.change, pictures.spots, 0.08, sound), DRAWN)


@pytest.mark.parametrize("seed", RANDOM)
def test_random_signs_give_what_the_measured_code_gave(seed):
    change, spots, seconds, *sound = court_clips.random_signs(seed)
    assert_same(in_every_mode(change, spots, seconds, SoundFeatures(*sound)), RANDOM[seed])


# The scenarios above do not notice when one of these is halved or doubled: inner_whistle_to_s,
# person_rate, toss_drift_share, toss_fall_share. The tests below look at the other settings
# they do not notice.

def test_a_rally_without_a_near_neighbour_is_dropped(drawn_signs):
    sound = sound_features(iter(drawn_signs[1]), SETTINGS)
    # The second and the third rally are 10.8 s apart, the other neighbours more than 12 s.
    near = rallies.find(None, sound, dataclasses.replace(SETTINGS, company_s=11.0))
    assert rows(near) == DRAWN["sound"][1:3]
    assert rallies.find(None, sound, dataclasses.replace(SETTINGS, company_s=10.0)) == []


def test_a_rally_longer_than_the_longest_is_not_proposed(drawn_signs):
    sound = sound_features(iter(drawn_signs[1]), SETTINGS)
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


@pytest.mark.parametrize("height, width, grey, spots", [
    (2, 2, 80, 1),
    (1, 2, 80, 0),       # fewer pixels than a ball has
    (30, 30, 80, 0),     # larger than a ball
    (2, 2, 6, 0),        # weaker than nine times the noise
    (2, 2, 14, 1),
])
def test_a_small_thing_in_one_picture_is_a_spot(height, width, grey, spots):
    # Every step from one picture to the next changes every pixel by 1, so the noise is 1.
    pictures = np.full((9, 180, 320), 100, np.uint8) + (np.arange(9) % 2).astype(np.uint8)[:, None, None]
    pictures[4, 80:80 + height, 160:160 + width] += np.uint8(grey)
    features = picture_features([pictures], 0.08, SETTINGS)
    assert features.noise == 1 and len(features.spots) == spots
    if spots:
        assert features.spots[0].tolist() == [4, 160.5, 80.5, 4]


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
    assert whistles(features, SETTINGS) == pytest.approx(np.array(found).reshape(-1, 2), abs=0.02)


def test_the_size_of_the_blocks_of_sound_makes_no_difference(drawn_signs):
    _, pieces = drawn_signs
    samples = np.concatenate(pieces)[:30 * decode.SOUND_RATE_HZ]
    whole = sound_features([samples], SETTINGS)
    # 100 samples are less than one step, 7777 are no whole number of steps.
    for size in (7777, 100_000):
        parts = sound_features((samples[first:first + size] for first in range(0, len(samples), size)), SETTINGS)
        assert all(np.allclose(one, other, atol=1e-3) for one, other in zip(whole, parts))
    assert sound_features(iter([samples[:100], samples[100:500]]), SETTINGS) is None


@pytest.mark.parametrize("frame_rate, sampled", [(25, 12.5), (30, 15), (30000 / 1001, 15000 / 1001), (50, 12.5), (60, 12), (24, 12), (10, 10)])
def test_every_nth_picture_is_sampled_so_that_none_is_shown_twice(frame_rate, sampled):
    assert fixed_camera._sampled_fps(frame_rate, SETTINGS) == pytest.approx(sampled)


def test_a_changed_setting_needs_a_new_version():
    # The one clean measurement belongs to version 0.1 with these settings. Whoever changes a
    # setting on purpose raises ALGORITHM_VERSION and writes the new sum here.
    text = json.dumps(dataclasses.asdict(SETTINGS), sort_keys=True)
    assert (fixed_camera.ALGORITHM_VERSION, hashlib.sha256(text.encode()).hexdigest()) == ("0.1", "a2be2e85e6153ce04c7ce3acd9fcf2827036a1c7d31bd4f5c4774d5396eb86f8")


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

    document = json.loads(out.read_text(encoding="utf-8"))
    assert document["analyzer"] == {"id": "ball-in-the-air", "version": "0.1", "kind": "BASELINE"}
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
    assert document["evidence"] == {"pictureNoise": None, "flights": None, "whistles": 0}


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


def test_the_package_that_gets_installed_holds_the_finder():
    listed = (Path(__file__).resolve().parent.parent / "pyproject.toml").read_text(encoding="utf-8")
    assert '"volleystat_ml.fixed_camera"' in listed
