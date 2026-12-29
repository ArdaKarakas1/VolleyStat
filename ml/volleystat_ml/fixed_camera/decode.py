"""Reads the picture and the sound of a video through ffmpeg, a block at a time.

A video that ffmpeg could not read to its end is refused with DecodeError, as segmenter.py
does it: rallies from the readable part would pass for the whole match.
"""
from __future__ import annotations

import json
import math
import subprocess
import tempfile
from contextlib import closing
from pathlib import Path
from typing import Any, Iterator, NamedTuple

import numpy as np

from ..segmenter import PROBE_TIMEOUT_SECONDS, DecodeError, FfmpegMissing, _last_line, _tail

# Pictures in one block. The noise of the picture is measured once per block, so another
# number changes the result.
PICTURES_PER_BLOCK = 64
SOUND_RATE_HZ = 16_000
SOUND_BLOCK_SECONDS = 20
_BYTES_PER_SAMPLE = 2
# One decoder thread: numpy, on the other side of the pipe, keeps a second core busy, and
# the pictures do not depend on the number of threads.
_DECODER_THREADS = "1"


class Streams(NamedTuple):
    duration_ms: int
    # None when the file has no picture (a cover image is none). The size is the one a player
    # shows: a phone held upright stores its pictures lying and a note to turn them.
    width: int | None
    height: int | None
    frame_rate: float | None
    has_sound: bool
    # How long the file runs before its first picture. Its sound can start that much earlier.
    before_picture_s: float = 0.0


def probe(path: Path, demuxer: str | None = None) -> Streams:
    """What the file holds. `demuxer` forces the input format, so that ffmpeg never guesses
    the container from the content of a file somebody uploaded."""
    command = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", *_forced(demuxer), "-show_entries",
               "stream=codec_type,width,height,avg_frame_rate,sample_aspect_ratio,start_time:"
               "stream_disposition=attached_pic:stream_side_data=rotation:format=duration,start_time",
               "-of", "json", str(Path(path).resolve())]
    try:
        completed = subprocess.run(command, capture_output=True, text=True, timeout=PROBE_TIMEOUT_SECONDS)
    except FileNotFoundError as error:
        raise FfmpegMissing("ffprobe is not installed or not on PATH") from error
    except subprocess.TimeoutExpired as error:
        raise DecodeError(f"ffprobe did not finish within {PROBE_TIMEOUT_SECONDS} s") from error
    try:
        document: dict[str, Any] = json.loads(completed.stdout)
        seconds = float(document["format"]["duration"])
    except (ValueError, KeyError):
        document, seconds = {}, math.nan
    if completed.returncode != 0 or not (math.isfinite(seconds) and seconds > 0):
        raise DecodeError(f"ffprobe could not read a duration: {_last_line(completed.stderr)}")

    width = height = frame_rate = None
    has_sound = False
    before_picture = 0.0
    for stream in document.get("streams", []):
        if stream.get("codec_type") == "audio":
            has_sound = True
        elif (stream.get("codec_type") == "video" and frame_rate is None
              and not stream.get("disposition", {}).get("attached_pic")):
            width, height = _shown_size(stream)
            # A stream without a size or a rate holds nothing that can be put on a time line.
            frame_rate = _fraction(stream.get("avg_frame_rate", "")) if width and height else None
            before_picture = max(0.0, _seconds(stream) - _seconds(document["format"]))
    return Streams(round(seconds * 1000), width, height, frame_rate, has_sound, before_picture)


def _seconds(part: dict[str, Any]) -> float:
    try:
        start = float(part.get("start_time", 0))
    except ValueError:
        return 0.0
    return start if math.isfinite(start) else 0.0


def _shown_size(stream: dict[str, Any]) -> tuple[int | None, int | None]:
    """Width and height after the pixels are made square and the picture is turned, as ffmpeg
    and a player do it."""
    width, height = stream.get("width"), stream.get("height")
    if not (width and height):
        return None, None
    width = round(width * (_fraction(stream.get("sample_aspect_ratio", "").replace(":", "/")) or 1))
    turns = [round(side["rotation"] / 90) for side in stream.get("side_data_list", []) if "rotation" in side]
    return (height, width) if turns and turns[0] % 2 else (width, height)


def _fraction(text: str) -> float | None:
    """The value of a fraction of ffprobe; it writes 0/0 when it does not know."""
    above, _, below = text.partition("/")
    try:
        rate = float(above) / float(below or 1)
    except (ValueError, ZeroDivisionError):
        return None
    return rate if math.isfinite(rate) and rate > 0 else None


def _forced(demuxer: str | None) -> list[str]:
    return ["-f", demuxer] if demuxer else []


def _input(path: Path, demuxer: str | None) -> list[str]:
    return ["ffmpeg", "-v", "error", "-nostdin", "-protocol_whitelist", "file", "-threads", _DECODER_THREADS,
            *_forced(demuxer), "-i", str(Path(path).resolve())]


def picture_blocks(path: Path, width: int, height: int, fps: float, *, demuxer: str | None = None) -> Iterator[np.ndarray]:
    """Small grey pictures as arrays (pictures, height, width) of up to PICTURES_PER_BLOCK."""
    # As in segmenter.py: the first picture is time 0, and picture k is the newest one at or
    # before k / fps, which is what a player shows then.
    filters = f"setpts=PTS-STARTPTS,fps=fps={fps!r}:round=up,scale={width}:{height}:flags=area,format=gray"
    # 0:V:0 is the first real video stream; cover art and thumbnails are skipped.
    command = [*_input(path, demuxer), "-map", "0:V:0", "-an", "-sn", "-dn", "-vf", filters, "-f", "rawvideo", "pipe:1"]
    size = width * height
    with closing(_output(command, size * PICTURES_PER_BLOCK, "picture")) as pieces:
        for piece in pieces:
            count = len(piece) // size
            if count:
                yield np.frombuffer(piece, np.uint8, count * size).reshape(count, height, width)


def sound_blocks(path: Path, *, demuxer: str | None = None, skip_s: float = 0.0) -> Iterator[np.ndarray]:
    """The first sound track, mixed to one channel, as float32 values from -1 to 1. The first
    `skip_s` seconds of the file are left out, so that the sound starts with the picture."""
    # Where packets are missing, aresample=async fills in silence. Without it every later
    # whistle would come too early against the picture.
    command = [*_input(path, demuxer), "-map", "0:a:0", "-vn", "-sn", "-dn", "-af", "aresample=async=1:first_pts=0",
               "-ac", "1", "-ar", str(SOUND_RATE_HZ), "-f", "s16le", "pipe:1"]
    skip = round(skip_s * SOUND_RATE_HZ)
    with closing(_output(command, SOUND_RATE_HZ * SOUND_BLOCK_SECONDS * _BYTES_PER_SAMPLE, "sound")) as pieces:
        for piece in pieces:
            samples = np.frombuffer(piece, "<i2", len(piece) // _BYTES_PER_SAMPLE)
            samples, skip = samples[skip:], max(0, skip - len(samples))
            if len(samples):
                yield samples.astype(np.float32) / 32768


def _output(command: list[str], block_bytes: int, what: str) -> Iterator[bytes]:
    """The output of one ffmpeg run in blocks. Whoever stops early closes the generator,
    which ends the process."""
    # ffmpeg's messages go to a file: an undrained stderr pipe would block the decoder once
    # it fills.
    with tempfile.TemporaryFile() as messages:
        try:
            process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=messages)
        except FileNotFoundError as error:
            raise FfmpegMissing("ffmpeg is not installed or not on PATH") from error
        try:
            while piece := process.stdout.read(block_bytes):
                yield piece
            return_code = process.wait()
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
            process.stdout.close()
        log = _tail(messages)
    if return_code != 0:
        raise DecodeError(f"ffmpeg could not decode the {what}: {_last_line(log)}")
    if log.strip():
        # The log level is "error", so every message names something that was not read.
        raise DecodeError(f"ffmpeg could not decode every part of the {what}: {_last_line(log)}")
