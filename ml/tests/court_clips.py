"""A drawn hall for the tests of the fixed-camera finder. No real footage is used.

Six blocks stand for the players, a small bright square for the ball, tones for the whistle
and short bursts of noise for the hits. The clip proves that the finder reads the signs it
is written for at known times. It says nothing about a real hall.
"""
import subprocess
import wave
from pathlib import Path

import numpy as np

WIDTH, HEIGHT, FPS = 320, 180, 25
SOUND_RATE = 16_000
CLIP_MS = 76_000
# Serve and end of each rally.
RALLIES_MS = [(6000, 12600), (25000, 32700), (43500, 48900), (62000, 68600)]
ARC_S = 1.1   # one flight from player to player
PLAYERS_X = (30, 80, 130, 185, 235, 285)
PLAYERS_TOP, PLAYER = 112, (42, 14)   # height and width of a block
STILL_BEFORE_SERVE_S = 4.0
WHISTLE_BEFORE_SERVE_S = 3.8


def _in_rally(second):
    return next(((start / 1000, end / 1000) for start, end in RALLIES_MS if start / 1000 <= second < end / 1000), None)


def _ball(second):
    """Place of the ball: arcs high above the players in a rally, still on the floor otherwise."""
    rally = _in_rally(second)
    if rally is None:
        return 300, 170
    flight, passed = divmod((second - rally[0]) / ARC_S, 1)
    left, right = 60 + 11 * (flight % 3), 250 - 13 * (flight % 4)
    x = left + (right - left) * (passed if flight % 2 == 0 else 1 - passed)
    return x, 104 - 86 * 4 * passed * (1 - passed)


def _players(second, playing):
    """How far each block stands from its place: running in a rally, still before a serve,
    walking slowly after a point."""
    if playing or _in_rally(second):
        return [16 * np.sin(2 * np.pi * (0.8 * second + 0.17 * index)) for index in range(len(PLAYERS_X))]
    next_serve = min((start / 1000 for start, _ in RALLIES_MS if start / 1000 > second), default=np.inf)
    last_step = min(second, next_serve - STILL_BEFORE_SERVE_S)
    return [5 * np.sin(2 * np.pi * (0.25 * last_step + 0.17 * index)) for index in range(len(PLAYERS_X))]


def pictures(rallies=True):
    random = np.random.RandomState(7)   # its numbers never change
    wall = np.repeat(np.repeat(random.randint(70, 110, (HEIGHT // 20, WIDTH // 20)), 20, axis=0), 20, axis=1)
    grain = random.normal(0, 1.5, (8, HEIGHT, WIDTH))
    for number in range(CLIP_MS * FPS // 1000):
        second = number / FPS
        picture = wall + grain[random.randint(len(grain))]
        for place, moved in zip(PLAYERS_X, _players(second, playing=not rallies)):
            left = int(round(place + moved)) - PLAYER[1] // 2
            picture[PLAYERS_TOP:PLAYERS_TOP + PLAYER[0], max(0, left):left + PLAYER[1]] = 190
        if rallies:
            x, y = (int(round(value)) for value in _ball(second))
            picture[y - 2:y + 2, x - 2:x + 2] = 250
        yield np.clip(picture, 0, 255).astype(np.uint8)


def sound(rallies=True):
    """Hall noise, a whistle before the serve and after the end of each rally, and the hits."""
    random = np.random.RandomState(11)
    values = random.normal(0, 0.004, CLIP_MS * SOUND_RATE // 1000)

    def add(second, seconds, wave_of):
        first = int(second * SOUND_RATE)
        time = np.arange(int(seconds * SOUND_RATE)) / SOUND_RATE
        values[first:first + len(time)] += wave_of(time)

    for start, end in ((start / 1000, end / 1000) for start, end in RALLIES_MS if rallies):
        for second, seconds in ((start - WHISTLE_BEFORE_SERVE_S, 0.7), (end + 0.4, 1.0)):
            add(second, seconds, lambda time: 0.2 * np.sin(2 * np.pi * 3200 * time))
        for second in np.arange(start, end, ARC_S):
            add(second, 0.03, lambda time: random.normal(0, 0.15, len(time)))
    return (np.clip(values, -1, 1) * 32767).astype("<i2")


def write(target: Path, rallies=True, picture=True, sound_track=True):
    """Encode the drawn hall. Returns `target`."""
    inputs, codecs = [], []
    if picture:
        inputs += ["-f", "rawvideo", "-pix_fmt", "gray", "-s", f"{WIDTH}x{HEIGHT}", "-r", str(FPS), "-i", "pipe:0"]
        codecs += ["-c:v", "libx264", "-preset", "ultrafast", "-crf", "16", "-pix_fmt", "yuv420p"]
    if sound_track:
        track = target.with_suffix(".sound.wav")
        with wave.open(str(track), "wb") as file:
            file.setnchannels(1)
            file.setsampwidth(2)
            file.setframerate(SOUND_RATE)
            file.writeframes(sound(rallies).tobytes())
        inputs += ["-i", str(track)]
        codecs += ["-c:a", "aac", "-b:a", "96k"]
    process = subprocess.Popen(["ffmpeg", "-v", "error", "-y", *inputs, *codecs, "-movflags", "+faststart", str(target)],
                               stdin=subprocess.PIPE)
    for frame in pictures(rallies) if picture else ():
        process.stdin.write(frame.tobytes())
    process.stdin.close()
    assert process.wait() == 0
    return target


def stream(target: Path, *arguments):
    """Run ffmpeg on finished files, for clips made from another clip. Returns `target`."""
    subprocess.run(["ffmpeg", "-v", "error", "-y", *map(str, arguments), str(target)], check=True)
    return target


def random_signs(seed):
    """Signs that no drawing gives: thrown balls, two balls at once, stray spots, whistles in
    a rally, a hall that goes loud and quiet. Returns the arrays the rules of the finder read:
    (change, spots, seconds per picture, tone, high, hit, low)."""
    random = np.random.RandomState(seed)
    seconds, count, rows, columns, people_from = 0.08, 1500, 18, 32, 9
    movement = np.repeat(random.choice([0.02, 0.2, 0.5, 1.0], count // 25), 25)
    change = np.zeros((count, rows, columns), np.uint8)
    moved = random.random_sample((count, rows - people_from, columns)) < movement[:, None, None] * 0.4
    change[:, people_from:] = moved * random.randint(60, 255, moved.shape)

    spots = [(random.randint(count), random.uniform(0, 319), random.uniform(0, 179), 3) for _ in range(count // 4)]
    for number in (5, 600) if seed % 2 else (5,):
        while number < count - 20:
            length, x, step = random.randint(4, 18), random.uniform(60, 260), random.choice([0, 0.5, 6, 11, -9])
            height = random.uniform(20, 85)
            for index in range(length):
                passed = index / (length - 1)
                spots.append((number + index, x + step * index, 90 - height * 4 * passed * (1 - passed), 6))
            number += length + random.choice([0, 1, 2, 8, 25, 130], p=[0.3, 0.25, 0.2, 0.1, 0.1, 0.05])
    inside = [spot for spot in spots if 0 <= spot[1] < 320]

    steps = int(count * seconds * 100)
    tone, high, low = random.normal(2, 2, steps), random.normal(-40, 2, steps), random.normal(-50, 3, steps)
    hit = np.abs(random.normal(0, 1.5, steps))
    for first in np.cumsum(random.randint(150, 900, 18)):
        length = random.randint(20, 130)
        tone[first:first + length], high[first:first + length] = 20, -10
        serve = first + random.randint(100, 600)
        hit[serve:serve + 2] = random.uniform(5, 25)
        low[first + length:first + length + 150] += random.choice([-8, 0, 8])
    hit[random.randint(0, steps, steps // 60)] = random.uniform(4, 20)
    return (change, np.array(sorted(inside, key=lambda spot: spot[0]), np.float32), seconds,
            *(values.astype(np.float32) for values in (tone, high, hit, low)))


# --- the drawn hall as a worse phone would film it --------------------------------------
# All take an array (pictures, height, width) of grey levels, `fps` pictures a second.

def moved(pictures, right, down):
    """Every picture shifted by its own number of pixels, whole or not. The border repeats."""
    height, width = pictures.shape[1:]
    result = np.empty_like(pictures)
    for number, picture in enumerate(pictures.astype(np.float32)):
        for axis, (shift, size) in enumerate(((down[number], height), (right[number], width))):
            place = np.clip(np.arange(size) - shift, 0, size - 1.001)
            whole = place.astype(int)
            part = (place - whole).reshape((-1, 1) if axis == 0 else (1, -1))
            picture = picture.take(whole, axis) * (1 - part) + picture.take(whole + 1, axis) * part
        result[number] = np.round(picture)
    return result


def zoomed_and_turned(pictures, zoom, turn=0.0):
    """Every picture made larger by its own share `zoom` around the middle and turned by its
    own angle `turn` in radians."""
    height, width = pictures.shape[1:]
    down, across = np.mgrid[:height, :width] - np.array([height / 2, width / 2])[:, None, None]
    result = np.empty_like(pictures)
    for number, (picture, larger, angle) in enumerate(zip(pictures.astype(np.float32), *np.broadcast_arrays(zoom, turn))):
        x = np.clip((across * np.cos(angle) + down * np.sin(angle)) / (1 + larger) + width / 2, 0, width - 1.001)
        y = np.clip((down * np.cos(angle) - across * np.sin(angle)) / (1 + larger) + height / 2, 0, height - 1.001)
        left, top = x.astype(int), y.astype(int)
        upper = picture[top, left] * (1 - x + left) + picture[top, left + 1] * (x - left)
        lower = picture[top + 1, left] * (1 - x + left) + picture[top + 1, left + 1] * (x - left)
        result[number] = np.round(upper * (1 - y + top) + lower * (y - top))
    return result


def swaying(pictures, fps, pixels=1.5):
    second = np.arange(len(pictures)) / fps
    return moved(pictures, pixels * np.sin(2 * np.pi * 0.4 * second), 0.6 * pixels * np.sin(2 * np.pi * 0.31 * second))


def breathing(pictures, fps, levels=8):
    """The exposure goes up and down every three seconds."""
    second = np.arange(len(pictures)) / fps
    light = levels * np.sin(2 * np.pi * second / 3)
    return np.clip(np.round(pictures + light[:, None, None]), 0, 255).astype(np.uint8)


def grainy(pictures, levels=5.0):
    random = np.random.RandomState(3)
    grain = random.normal(0, levels, (32, *pictures.shape[1:])).astype(np.float32)
    return np.stack([np.clip(np.round(picture + grain[random.randint(32)]), 0, 255).astype(np.uint8) for picture in pictures])


def panning(pictures, fps, pixels=40):
    """The camera follows the ball from side to side."""
    second = np.arange(len(pictures)) / fps
    return moved(pictures, pixels * np.sin(2 * np.pi * second / 6), np.zeros(len(pictures)))


def zooming(pictures, fps, share=0.15):
    """Somebody zooms in and out again every six seconds."""
    second = np.arange(len(pictures)) / fps
    return zoomed_and_turned(pictures, share * (1 - np.cos(2 * np.pi * second / 6)))


def passed_by(pictures, fps, every_s, seconds):
    """Somebody walks past close to the camera again and again. He is a fifth of the picture
    wide and higher than the picture, so he covers the air above the players as well."""
    result, width = pictures.copy(), pictures.shape[2]
    shirt = np.random.RandomState(5).randint(20, 60, (pictures.shape[1], width // 5))
    for first in range(int(every_s * fps / 2), len(pictures), int(every_s * fps)):
        for number in range(first, min(first + int(seconds * fps), len(pictures))):
            left = int((number - first) / (seconds * fps) * width * 1.2) - width // 5
            seen = slice(max(0, left), left + width // 5)
            result[number][:, seen] = shirt[:, seen.start - left:seen.start - left + result[number][:, seen].shape[1]]
    return result


def cut(pictures, fps, every_s=5):
    """Another camera every few seconds: the picture turned upside down."""
    result = pictures.copy()
    other = (np.arange(len(pictures)) / fps // every_s).astype(int) % 2 == 1
    result[other] = result[other, ::-1]
    return result
