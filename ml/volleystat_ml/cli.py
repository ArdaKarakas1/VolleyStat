"""Command line: python -m volleystat_ml
<segment|segment-fixed-camera|evaluate|evaluate-winner|agreement|check-result|check-scout|validate-labels|
make-splits|check-leakage>.

Exit codes: 0 success, 1 the check found problems, 2 the input could not be used.
Input that can not be used is reported on standard error as "error: ..." without a
traceback: one line for a file, a folder or an option value, and one line per row when
the rows of a file break a rule.
"""
from __future__ import annotations

import argparse
import csv
import dataclasses
import hashlib
import json
import math
import re
import sys
from datetime import datetime, timezone
from pathlib import Path
from types import ModuleType
from typing import Any, Callable, NoReturn, Sequence

import numpy as np

from . import agreement, fixed_camera, labels, metrics, official, scout, scout_check, segmenter, splits, winner

EXIT_OK, EXIT_FOUND, EXIT_UNUSABLE = 0, 1, 2


class InputError(Exception):
    pass


class _Parser(argparse.ArgumentParser):
    def error(self, message: str) -> NoReturn:
        # argparse would print the usage text in front. A bad command line is reported like
        # every other unusable input, in one line; --help still prints the usage. argparse quotes what was
        # typed, and the name of a scout file is usually made of the names of the teams.
        message = re.sub(r"""(['"]).*?\.dvw.*?\1""", "a .dvw file", message, flags=re.IGNORECASE)
        self.exit(EXIT_UNUSABLE, f"error: {message}\n")


def main(argv: Sequence[str] | None = None) -> int:
    parser = _parser()
    args, unknown = parser.parse_known_args(argv)
    if unknown:
        # A path with a space and no quotes falls apart into such arguments.
        parser.error(f"check-scout was given {len(unknown)} argument(s) that belong to no option; put a path that holds a space in quotes"
                     if args.command == "check-scout" else f"unrecognized arguments: {' '.join(unknown)}")
    try:
        return args.run(args)
    # OSError covers a missing file, a directory given as a file and a file that exists
    # where a new one was to be written.
    except (InputError, segmenter.SegmenterError, splits.SplitError, OSError) as error:
        print(f"error: {error}", file=sys.stderr)
        return EXIT_UNUSABLE


# More resamples than this change no printed digit and would only make a run look hung.
MAX_RESAMPLES = 1_000_000


def _in_range(kind: type, *, minimum: float | None = None, above: float | None = None,
              maximum: float | None = None) -> Callable[[str], Any]:
    """An argparse type: a finite number of `kind` inside the given range."""
    noun = "a whole number" if kind is int else "a number"
    bounds = " and ".join(text for text, bound in (
        (f"at least {minimum}", minimum), (f"greater than {above}", above), (f"at most {maximum}", maximum),
    ) if bound is not None)
    rule = f"{noun}, {bounds}" if bounds else noun

    def parse(text: str) -> Any:
        try:
            value = kind(text)
        except ValueError:
            value = math.nan
        # A whole number is exact at any size; only a float can be infinite or not a number.
        if ((isinstance(value, float) and not math.isfinite(value)) or (minimum is not None and value < minimum)
                or (above is not None and value <= above) or (maximum is not None and value > maximum)):
            raise argparse.ArgumentTypeError(f"must be {rule}, got {text!r}")
        return value

    return parse


def _ratios(text: str) -> dict[str, float]:
    try:
        shares = [float(part) for part in text.split(",")]
    except ValueError:
        shares = []
    if (len(shares) != len(splits.SPLITS) or not all(math.isfinite(share) and share >= 0 for share in shares)
            or abs(sum(shares) - 1) > 1e-6):
        raise argparse.ArgumentTypeError(
            f"must be three numbers for train,validation,test that are not negative and sum to 1, got {text!r}")
    return dict(zip(splits.SPLITS, shares))


def _sha256(text: str) -> str:
    digest = text.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise argparse.ArgumentTypeError("must be 64 hexadecimal characters, as make-splits prints them")
    return digest


# The range of each segmenter option taken by itself, so that the parser refuses a value
# before any video is opened. SegmenterParams checks the same ranges and also the one rule
# that ties two options together (exit_level <= enter_level). A parameter without an
# entry here stops the parser from being built.
_SEGMENT_RANGES: dict[str, dict[str, float]] = {
    "sample_fps": {"above": 0, "maximum": segmenter.MAX_SAMPLE_FPS},
    "frame_width": {"minimum": 1, "maximum": segmenter.MAX_FRAME_SIDE},
    "frame_height": {"minimum": 1, "maximum": segmenter.MAX_FRAME_SIDE},
    "smooth_window_ms": {"minimum": 0, "maximum": segmenter.MAX_SMOOTH_WINDOW_MS},
    "noise_floor": {"above": 0},
    "min_contrast_ratio": {"above": 1},
    "enter_level": {"above": 0, "maximum": 1},
    "exit_level": {"above": 0, "maximum": 1},
    "merge_gap_ms": {"minimum": 0},
    "min_rally_ms": {"minimum": 1},
}


def _parser() -> argparse.ArgumentParser:
    parser = _Parser(prog="python -m volleystat_ml", description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)

    segment = commands.add_parser("segment", help="propose rally intervals for one video (motion-energy baseline)")
    segment.add_argument("video", type=Path)
    segment.add_argument("--video-id", help="identifier written to the output (default: the file name without suffix)")
    segment.add_argument("--out", type=Path, help="write the JSON result here instead of standard output")
    segment.add_argument("--quiet", action="store_true", help="do not print progress")
    for field in dataclasses.fields(segmenter.SegmenterParams):
        segment.add_argument(f"--{field.name.replace('_', '-')}", default=field.default,
                             type=_in_range(type(field.default), **_SEGMENT_RANGES[field.name]),
                             help=f"default {field.default}")
    segment.set_defaults(run=_segment)

    fixed = commands.add_parser(
        "segment-fixed-camera",
        help="EXPERIMENT for a camera that stands still behind the end line: propose rally intervals from the ball "
             "above the players and the whistle",
        description="EXPERIMENT. Proposes rally intervals for a video whose camera stands still behind the end line, "
                    "with free space above the players. It was measured on one match only. It refuses a video whose "
                    "camera pans, zooms or cuts, that is too grainy or that shows no room above the players. "
                    "'segment' stays the default finder. The output has the form that 'segment' writes.")
    fixed.add_argument("video", type=Path)
    fixed.add_argument("--video-id", help="identifier written to the output (default: the file name without suffix)")
    fixed.add_argument("--out", type=Path, help="write the JSON result here instead of standard output")
    fixed.add_argument("--inputs", choices=list(fixed_camera.INPUTS), default=fixed_camera.AUTO,
                       help="what to use of the video (default auto: picture and sound when it has both, else the one it has)")
    fixed.add_argument("--quiet", action="store_true", help="do not print progress; the JSON result still says that this is an experiment")
    fixed.set_defaults(run=_segment_fixed_camera)

    evaluate = commands.add_parser("evaluate", help="compare predicted rally intervals with gold intervals")
    evaluate.add_argument("--gold", type=Path, nargs="+", required=True,
                          help="annotation JSON (V3) or CSV with video_id,start_ms,end_ms (03_RALLI_GOLD)")
    evaluate.add_argument("--pred", type=Path, nargs="+", required=True,
                          help="JSON written by 'segment' or 'segment-fixed-camera', or CSV with video_id,start_ms,end_ms")
    evaluate.add_argument("--tolerance-ms", type=_in_range(int, minimum=0), default=metrics.DEFAULT_TOLERANCE_MS)
    evaluate.add_argument("--resamples", type=_in_range(int, minimum=1, maximum=MAX_RESAMPLES), default=2000,
                          help="bootstrap resamples for the intervals")
    evaluate.add_argument("--seed", type=_in_range(int, minimum=0), default=0, help="seed of the bootstrap generator")
    evaluate.add_argument("--json", action="store_true",
                          help="print JSON instead of text; below 30 gold rallies its ratios are null")
    evaluate.set_defaults(run=_evaluate)

    win = commands.add_parser(
        "evaluate-winner",
        help="measure proposed rally winners against gold winners: selective precision, coverage and calibration")
    win.add_argument("--gold", type=Path, nargs="+", required=True,
                     help="annotation JSON (V3) or CSV in the 03_RALLI_GOLD layout, with winning_side and, for the "
                          "GOLD layer, ground_truth_status")
    win.add_argument("--pred", type=Path, nargs="+", required=True,
                     help="JSON written by an analyzer (as 'segment' writes it), or CSV with "
                          "video_id,start_ms,end_ms,proposed_winner and optionally confidence")
    win.add_argument("--tolerance-ms", type=_in_range(int, minimum=0), default=winner.DEFAULT_TOLERANCE_MS,
                     help="a proposal pairs with a gold rally when start and end are each within this many ms")
    win.add_argument("--high-confidence", type=_in_range(float, minimum=0, maximum=1),
                     default=winner.DEFAULT_HIGH_CONFIDENCE,
                     help="wrong decisions with a confidence at or above this level are counted on their own (default 0.9)")
    win.add_argument("--resamples", type=_in_range(int, minimum=1, maximum=MAX_RESAMPLES), default=2000,
                     help="resamples for the interval of Brier and for the reference of ECE")
    win.add_argument("--seed", type=_in_range(int, minimum=0), default=0, help="seed of the generator behind both")
    win.add_argument("--manifest", type=Path,
                     help="lock manifest; without it the run is a pilot run and is compared with no target")
    win.add_argument("--expect-sha256", type=_sha256, metavar="DIGEST",
                     help="content_sha256 that make-splits printed when the manifest was locked")
    win.add_argument("--out", type=Path,
                     help="CSV to create with one row per outcome that is not a correct decision; an existing file "
                          "is never overwritten")
    win.add_argument("--json", action="store_true",
                     help="print JSON instead of text; a ratio with fewer than 30 in its denominator is null")
    win.set_defaults(run=_evaluate_winner)

    agree = commands.add_parser(
        "agreement", help="measure how well two annotators agree on the same videos (experiment B0)")
    agree.add_argument("--a", type=Path, nargs="+", required=True,
                       help="label files of annotator A: annotation JSON (V3) or CSV in the 03_RALLI_GOLD layout")
    agree.add_argument("--b", type=Path, nargs="+", required=True, help="label files of annotator B, same formats")
    agree.add_argument("--tolerance-ms", type=_in_range(int, minimum=0), default=agreement.DEFAULT_TOLERANCE_MS,
                       help="two rallies pair when start and end are each within this many ms")
    agree.add_argument("--out", type=Path,
                       help="CSV to create with one row per disagreement; an existing file is never overwritten")
    agree.add_argument("--json", action="store_true",
                       help="print JSON instead of text; below 30 compared pairs its agreement rate and kappa are null")
    agree.set_defaults(run=_agreement)

    result = commands.add_parser(
        "check-result",
        help="compare the rallies found in the video of a match with the official score of that match")
    result.add_argument("--result", type=Path, required=True,
                        help="official result JSON (schemas/OFFICIAL_RESULT_V1.json), written by a person from a public score")
    result.add_argument("--pred", type=Path, required=True,
                        help="JSON written by 'segment' or 'segment-fixed-camera', or the saved answer of GET /v1/analyses/{jobId}/rallies")
    result.add_argument("--json", action="store_true",
                        help="print JSON instead of text; what was not compared is null, with the reason")
    result.set_defaults(run=_check_result)

    scouted = commands.add_parser(
        "check-scout",
        help="compare the rallies found in a video, one by one, with the Data Volley scout file (.dvw) of that match")
    scouted.add_argument("--scout", type=Path, required=True,
                         help="scout file whose codes are linked to the video; no name in it is kept, printed or written")
    scouted.add_argument("--pred", type=Path, required=True,
                         help="JSON written by 'segment' or 'segment-fixed-camera', or the saved answer of GET /v1/analyses/{jobId}/rallies")
    scouted.add_argument("--offset-ms", type=_in_range(int, minimum=-scout_check.MAX_OFFSET_MS, maximum=scout_check.MAX_OFFSET_MS), default=0,
                         help="added to every time of the scout file; measure it at a serve in the video, never by trying "
                              "which value agrees best (default 0)")
    scouted.add_argument("--out", type=Path,
                         help="CSV to create with one row per scouted rally; an existing file is never overwritten")
    scouted.add_argument("--json", action="store_true",
                         help="print JSON instead of text; what was not compared is null, with the reason")
    scouted.set_defaults(run=_check_scout)

    validate = commands.add_parser("validate-labels", help="check an annotation JSON file against schema V3 and the domain rules")
    validate.add_argument("file", type=Path)
    validate.add_argument("--duration-ms", type=_in_range(int, minimum=1),
                          help="duration of the annotated video; enables the checks against the end of the video")
    validate.set_defaults(run=_validate_labels)

    make = commands.add_parser("make-splits", help="assign train/validation/test by match group and write a lock manifest")
    make.add_argument("--inventory", type=Path, required=True, help="video inventory CSV (01_VIDEO_ENVANTERI columns)")
    make.add_argument("--previous", type=Path,
                      help="lock manifest of the previous version; every assignment in it is kept and only "
                           "videos and match groups it does not name are assigned")
    make.add_argument("--out", type=Path, required=True, help="lock manifest to create; an existing file is never overwritten")
    make.add_argument("--ratios", type=_ratios, default=dict(splits.DEFAULT_RATIOS),
                      help="train,validation,test shares (default 0.70,0.15,0.15)")
    make.add_argument("--seed", type=_in_range(int), default=0)
    make.add_argument("--locked-at", help="timestamp written to the manifest (default: now, UTC)")
    make.set_defaults(run=_make_splits)

    check = commands.add_parser(
        "check-leakage",
        help="look for a match group or a file hash in two splits, and for a video or a match group whose "
             "split differs between the given files")
    check.add_argument("files", type=Path, nargs="+", metavar="file", help="lock manifest or video inventory CSV")
    check.add_argument("--expect-sha256", type=_sha256, action="append", metavar="DIGEST",
                       help="content_sha256 that make-splits printed when the manifest was locked; exit code 1 "
                            "when the file gives another one. With several files: once for each, in the same order")
    check.set_defaults(run=_check_leakage)
    return parser


def _refuse_out_path(path: Path | None) -> None:
    if path is None:
        return
    if path.is_dir():
        raise InputError(f"--out {path}: is a directory, a file name is needed")
    if not path.parent.is_dir():
        raise InputError(f"--out {path}: the folder does not exist")


def _segment(args: argparse.Namespace) -> int:
    try:
        params = segmenter.SegmenterParams(**{
            field.name: getattr(args, field.name) for field in dataclasses.fields(segmenter.SegmenterParams)
        })
    except ValueError as error:
        raise InputError(str(error)) from error
    # Found here and not after the whole video was decoded.
    _refuse_out_path(args.out)
    result = segmenter.segment_video(args.video, params, progress=None if args.quiet else _progress_printer())
    _write_proposals(args, segmenter, result, {
        "frames": {"processed": result.frames_processed, "expected": result.frames_expected},
        # Raw scores for tuning the parameters. Not a confidence.
        "energy": {"idle": result.idle_energy, "active": result.active_energy, "contrastRatio": result.contrast_ratio},
        "params": dataclasses.asdict(params),
    })
    return EXIT_OK


def _segment_fixed_camera(args: argparse.Namespace) -> int:
    _refuse_out_path(args.out)
    settings = fixed_camera.FinderSettings()
    if not args.quiet:
        print(fixed_camera.EXPERIMENT_NOTE, file=sys.stderr)
    result = fixed_camera.find_rallies(args.video, settings, inputs=args.inputs,
                                       progress=None if args.quiet else _progress_printer("steps"))
    _write_proposals(args, fixed_camera, result, {
        "experiment": fixed_camera.EXPERIMENT_NOTE,
        "inputs": list(result.inputs),
        # Codes for what makes the result weaker than usual.
        "reasons": list(result.reasons),
        "frames": {"processed": result.frames_processed, "expected": result.frames_expected},
        # For a person who looks for the reason of a poor result. Not a confidence.
        "evidence": {"pictureGrain": result.picture_grain, "cameraMovingShare": result.camera_moving_share,
                     "cameraSway": result.camera_sway, "freeShare": result.free_share, "flights": result.flights,
                     "soundShare": result.sound_share, "whistles": result.whistles},
        "params": dataclasses.asdict(settings),
    })
    if not args.quiet:
        print(f"used: {' and '.join(result.inputs)}", file=sys.stderr)
        if result.reasons:
            print(f"weaker because of: {', '.join(result.reasons)}", file=sys.stderr)
    return EXIT_OK


def _write_proposals(args: argparse.Namespace, finder: ModuleType,
                     result: segmenter.SegmentationResult | fixed_camera.FinderResult, details: dict[str, Any]) -> None:
    """Write what a finder proposes in the form that every command with --pred reads."""
    document = {
        "analyzer": {"id": finder.ALGORITHM_ID, "version": finder.ALGORITHM_VERSION, "kind": "BASELINE"},
        "mock": False,
        "videoId": args.video_id or args.video.stem,
        "durationMs": result.duration_ms,
        "status": result.status,
        **details,
        "rallies": [
            {"startMs": interval.start_ms, "endMs": interval.end_ms, "proposedWinner": "UNKNOWN",
             "confidence": None, "uncertaintyReasons": ["NO_WINNER_MODEL"]}
            for interval in result.intervals
        ],
    }
    text = json.dumps(document, indent=2) + "\n"
    if args.out:
        args.out.write_text(text, encoding="utf-8")
    else:
        sys.stdout.write(text)
    if not args.quiet:
        print(f"status {result.status}: {len(result.intervals)} interval(s)", file=sys.stderr)


def _progress_printer(unit: str = "frames"):
    last_tenth = -1

    def report(done: int, total: int) -> None:
        nonlocal last_tenth
        tenth = done * 10 // total
        if tenth != last_tenth:
            last_tenth = tenth
            print(f"{unit} {done}/{total}", file=sys.stderr)

    return report


def _evaluate(args: argparse.Namespace) -> int:
    gold = _load_intervals(args.gold, "gold")
    predicted = _load_intervals(args.pred, "pred")
    shared = sorted(set(gold) & set(predicted))
    if not shared:
        raise InputError("no video id appears in both the gold and the predicted files")
    per_video = {
        video_id: metrics.evaluate_boundaries(gold[video_id], predicted[video_id], args.tolerance_ms)
        for video_id in shared
    }
    total = metrics.pool(per_video.values())
    # A video without gold is not annotated, which is different from "has no rallies",
    # and a video without a prediction file was not analysed. Neither is counted.
    gold_only = sorted(set(gold) - set(predicted))
    predicted_only = sorted(set(predicted) - set(gold))

    intervals = {}
    for name, hits, count in (("precision", total.tp, total.predicted_count), ("recall", total.tp, total.gold_count)):
        if count:
            outcomes = np.array([1.0] * hits + [0.0] * (count - hits))
            intervals[name] = metrics.bootstrap_ci(outcomes, resamples=args.resamples, seed=args.seed)

    if args.json:
        document = total.to_dict()
        document["videos"] = {video_id: evaluation.to_dict() for video_id, evaluation in per_video.items()}
        document["notEvaluated"] = {"goldOnly": gold_only, "predictedOnly": predicted_only}
        document["bootstrap"] = {
            name: {"low": ci.low, "high": ci.high, "confidence": ci.confidence, "resamples": ci.resamples,
                   "degenerate": ci.degenerate, "seed": args.seed, "unit": "rally"}
            for name, ci in intervals.items()
        }
        print(json.dumps(document, indent=2))
        return EXIT_OK

    print(f"Rally boundary evaluation, tolerance +/-{total.tolerance_ms} ms on start and on end")
    print(f"videos evaluated: {len(shared)} ({', '.join(shared)})")
    if gold_only:
        print(f"not evaluated, no prediction file: {', '.join(gold_only)}")
    if predicted_only:
        print(f"not evaluated, no gold file: {', '.join(predicted_only)}")
    print(f"gold rallies: {total.gold_count}   predicted rallies: {total.predicted_count}")
    print(f"TP {total.tp}   FP {total.fp}   FN {total.fn}")
    print(f"precision: {total.tp}/{total.predicted_count} predicted rallies match a gold rally"
          + _ratio(total.precision, total.percentages_reliable))
    print(f"recall:    {total.tp}/{total.gold_count} gold rallies are found"
          + _ratio(total.recall, total.percentages_reliable))
    if total.percentages_reliable:
        print(f"F1:        {_number(total.f1, 3)}")
    else:
        print(f"n = {total.gold_count} gold rallies is below {metrics.MIN_RELIABLE_GOLD}: percentages are not "
              "reliable at this sample size and are not printed. Quote the counts above.")
    for name, ci in intervals.items():
        if ci.degenerate:
            print(f"{name} interval: not informative, every resample gave {ci.low:.3f}")
        else:
            print(f"{name} {ci.confidence:.0%} bootstrap interval: {ci.low:.3f} to {ci.high:.3f}")
    if intervals:
        print(f"  ({args.resamples} resamples of single rallies, seed {args.seed}; rallies of one match are "
              "correlated, so an interval for new matches is wider)")
    print(f"start error over {total.tp} matched pair(s): median {_number(total.median_abs_start_error_ms, 0)} ms, "
          f"p90 {_number(total.p90_abs_start_error_ms, 0)} ms")
    print(f"end error over {total.tp} matched pair(s):   median {_number(total.median_abs_end_error_ms, 0)} ms, "
          f"p90 {_number(total.p90_abs_end_error_ms, 0)} ms")
    print(f"mean interval IoU of matched pairs: {_number(total.mean_iou, 3)}")
    return EXIT_OK


def _number(value: float | None, digits: int) -> str:
    return "not available" if value is None else f"{value:.{digits}f}"


def _ratio(value: float | None, reliable: bool) -> str:
    return f" ({value:.3f})" if reliable and value is not None else ""


# The roles whose files must pass the label rules (order, overlap, duplicates), and how a
# refusal names the file. Predictions are not held to them: a segmenter that proposes a
# rally twice has to be counted, not refused.
# The roles whose categorical labels are compared, so their CSV values must be schema values.
# A gold file of `evaluate` is read for its intervals only.
# The gold of `evaluate-winner` is a role of its own: its winners are scored, so its values are checked.
_WINNER_GOLD = "winner gold"
_COMPARED_ROLES = ("annotator A", "annotator B", _WINNER_GOLD)


def _label_values(role: str) -> dict[str, list[str]]:
    """The values each categorical CSV column may carry: those of the annotation schema,
    and for the winner gold also the ground truth statuses, the review statuses and the
    winner evidence, because each of them decides whether or how a rally is scored."""
    rally = labels.load_schema()["properties"]["rallies"]["items"]["properties"]
    values = {"serving_side": rally["servingSide"]["enum"], "winning_side": rally["winningSide"]["enum"],
              "observation_status": rally["observationStatus"]["enum"]}
    if role == _WINNER_GOLD:
        values["ground_truth_status"] = list(labels.GROUND_TRUTH_STATUSES)
        values["review_status"] = rally["reviewStatus"]["enum"]
        values["winner_evidence"] = list(labels.WINNER_EVIDENCE)
    return values


_LABEL_RULES = {
    "gold": ("the gold annotation is", "the gold intervals are"),
    _WINNER_GOLD: ("the gold annotation is", "the gold intervals are"),
    "annotator A": ("the annotation of annotator A is", "the intervals of annotator A are"),
    "annotator B": ("the annotation of annotator B is", "the intervals of annotator B are"),
}


def _load_intervals(paths: Sequence[Path], role: str) -> dict[str, list[tuple[int, int]]]:
    return {
        video_id: [(rally.start_ms, rally.end_ms) for rally in rallies]
        for video_id, rallies in _load_rallies(paths, role).items()
    }


def _load_rallies(paths: Sequence[Path], role: str) -> dict[str, list[agreement.Rally]]:
    loaded: dict[str, list[agreement.Rally]] = {}
    for path in paths:
        if path.suffix.lower() == ".json":
            video_id, rallies = _rallies_from_json(path, role)
            groups = {video_id: rallies}
        else:
            groups = _rallies_from_csv(path, role)
        for video_id, rallies in groups.items():
            if video_id in loaded:
                raise InputError(f"{path}: video id '{video_id}' was already read from another {role} file")
            loaded[video_id] = rallies
    return loaded


def _named(path: Path, read: Callable[[Path], Any]) -> Any:
    """Call a reader of the splits module and put the file name in front of each problem
    it reports. Several commands read more than one file."""
    try:
        return read(path)
    except splits.SplitError as error:
        raise splits.SplitError([f"{path}: {problem}" for problem in error.problems]) from error


def _read_json(path: Path) -> Any:
    return _parse_json(path, _named(path, splits.read_text))


def _parse_json(path: Path, text: str, **options: Any) -> Any:
    try:
        return json.loads(text, **options)
    except json.JSONDecodeError as error:
        raise InputError(f"{path}: not valid JSON (line {error.lineno}, column {error.colno}): {error.msg}") from error
    except (ValueError, RecursionError) as error:
        # A number with thousands of digits, arrays nested deeper than the parser goes, or a refusal
        # by a hook in `options`.
        raise InputError(f"{path}: not usable JSON: {error}") from error


def _rallies_from_json(path: Path, role: str) -> tuple[str, list[agreement.Rally]]:
    document = _read_json(path)
    if role in _LABEL_RULES:
        # Metrics computed against broken labels are worthless, so labels must validate first.
        problems = labels.validate_annotation(document)
        if problems:
            raise InputError(f"{path}: {_LABEL_RULES[role][0]} not valid:\n  " + "\n  ".join(problems))
    try:
        rallies = [
            agreement.Rally(int(rally["startMs"]), int(rally["endMs"]), rally.get("winningSide"),
                            rally.get("servingSide"), rally.get("observationStatus"),
                            ground_truth_status=rally.get("groundTruthStatus"), review_status=rally.get("reviewStatus"),
                            winner_evidence=rally.get("winnerEvidence"))
            for rally in document["rallies"]
        ]
        video_id = str(document["videoId"])
    except (KeyError, TypeError, ValueError, AttributeError) as error:
        raise InputError(f"{path}: expected an object with videoId and rallies[].startMs/endMs") from error
    _checked([(rally.start_ms, rally.end_ms) for rally in rallies], str(path))
    return video_id, rallies


def _rallies_from_csv(path: Path, role: str) -> dict[str, list[agreement.Rally]]:
    columns, rows, shape_problems = _named(path, lambda source: splits.read_csv(splits.read_text(source)))
    missing = [name for name in ("video_id", "start_ms", "end_ms") if name not in columns]
    if missing:
        raise InputError(f"{path}: missing column(s): {', '.join(missing)}")
    if shape_problems:
        raise InputError(f"{path}: {'; '.join(shape_problems)}")
    groups: dict[str, list[agreement.Rally]] = {}
    row_numbers: dict[str, list[int]] = {}
    value_problems: list[str] = []
    for number, row in enumerate(rows, start=2):
        try:
            start, end = int(row["start_ms"]), int(row["end_ms"])
        except ValueError as error:
            raise InputError(f"{path} row {number}: start_ms and end_ms must be whole milliseconds") from error
        if not row["video_id"]:
            raise InputError(f"{path} row {number}: video_id is empty")
        if role in _COMPARED_ROLES:
            # A misspelt value would be compared as a category of its own, and a misspelt
            # NOT_ANNOTATED would turn a placeholder winner into a disagreement.
            for column, allowed in _label_values(role).items():
                value = (row.get(column) or "").strip()
                if value and value not in allowed:
                    value_problems.append(f"row {number}: {column} must be one of {', '.join(allowed)} or empty, found {value!r}")
        # A column the file does not have and an empty cell both mean "no value given".
        groups.setdefault(row["video_id"], []).append(agreement.Rally(
            start, end, row.get("winning_side"), row.get("serving_side"), row.get("observation_status"),
            ground_truth_status=row.get("ground_truth_status"), review_status=row.get("review_status"),
            winner_evidence=row.get("winner_evidence")))
        row_numbers.setdefault(row["video_id"], []).append(number)
    if value_problems:
        raise InputError(f"{path}: the labels of {role} are not valid:\n  " + "\n  ".join(value_problems))
    if role in _LABEL_RULES:
        # The same rules as for a JSON label file: a rally listed twice or two rallies that
        # overlap would each be counted, and the recall would be taken over too many.
        problems = []
        for video_id, rallies in groups.items():
            per_row, overlaps = labels.interval_problems(
                [(rally.start_ms, rally.end_ms) for rally in rallies],
                lambda index: f"row {row_numbers[video_id][index]}", names=("start_ms", "end_ms"))
            problems += [problem for found in per_row for problem in found] + overlaps
        if problems:
            raise InputError(f"{path}: {_LABEL_RULES[role][1]} not valid:\n  " + "\n  ".join(problems))
    for video_id, rallies in groups.items():
        _checked([(rally.start_ms, rally.end_ms) for rally in rallies], f"{path} (video {video_id})")
    return groups


def _checked(intervals: list[tuple[int, int]], source: str) -> list[tuple[int, int]]:
    for start, end in intervals:
        if not 0 <= start < end:
            raise InputError(f"{source}: interval {start}..{end} does not satisfy 0 <= start < end")
    return intervals


def _agreement(args: argparse.Namespace) -> int:
    first = _load_rallies(args.a, "annotator A")
    second = _load_rallies(args.b, "annotator B")
    shared = sorted(set(first) & set(second))
    if not shared:
        raise InputError("no video id appears in the files of both annotators")
    _refuse_out_path(args.out)
    per_video = {video_id: agreement.compare(first[video_id], second[video_id], args.tolerance_ms)
                 for video_id in shared}
    total = agreement.pool(per_video.values())
    # A video one annotator did not label is not a video with no rallies, so it is listed
    # and takes part in no number.
    only_a = sorted(set(first) - set(second))
    only_b = sorted(set(second) - set(first))
    rows = agreement.disagreement_rows(per_video)
    if args.out is not None:
        # Written before anything is printed: a refused file leaves no report that looks complete.
        with open(args.out, "x", encoding="utf-8", newline="") as handle:
            writer = csv.writer(handle)
            writer.writerow(agreement.DISAGREEMENT_COLUMNS)
            writer.writerows([["" if row[name] is None else row[name] for name in agreement.DISAGREEMENT_COLUMNS]
                              for row in rows])

    if args.json:
        document = total.to_dict()
        document["videos"] = {video_id: result.to_dict() for video_id, result in per_video.items()}
        document["notCompared"] = {"onlyA": only_a, "onlyB": only_b}
        document["disagreementsFile"] = None if args.out is None else str(args.out)
        print(json.dumps(document, indent=2))
        return EXIT_OK

    print(f"Annotator agreement, tolerance +/-{args.tolerance_ms} ms on start and on end")
    print(f"videos compared: {len(shared)} ({', '.join(shared)})")
    if only_a:
        print(f"not compared, labelled by annotator A only: {', '.join(only_a)}")
    if only_b:
        print(f"not compared, labelled by annotator B only: {', '.join(only_b)}")
    print("rallies: " + _rally_counts(total))
    if len(per_video) > 1:
        for video_id, result in per_video.items():
            print(f"  {video_id}: " + _rally_counts(result))
            # Counts only. The differences and ratios of one video are in the JSON output.
            print("    " + "; ".join(_field_counts(title, result.fields[name]) for name, title in _FIELD_TITLES))
    boundaries = total.boundaries
    print(f"start difference over {total.matched} matched pair(s): "
          f"median {_number(boundaries.median_abs_start_error_ms, 0)} ms, "
          f"p90 {_number(boundaries.p90_abs_start_error_ms, 0)} ms")
    print(f"end difference over {total.matched} matched pair(s):   "
          f"median {_number(boundaries.median_abs_end_error_ms, 0)} ms, "
          f"p90 {_number(boundaries.p90_abs_end_error_ms, 0)} ms")
    print(f"mean interval IoU of matched pairs: {_number(boundaries.mean_iou, 3)}")
    for name, title in _FIELD_TITLES:
        _print_field(title, total.fields[name])
    print(f"disagreements for the adjudicator: {len(rows)} row(s)")
    if args.out is not None:
        print(f"wrote {args.out}")
    return EXIT_OK


def _rally_counts(result: agreement.Agreement) -> str:
    return (f"A {result.a_count}   B {result.b_count}   matched pairs {result.matched}   "
            f"only in A {result.only_a}   only in B {result.only_b}")


_FIELD_TITLES = (("winning_side", "winning side"), ("serving_side", "serving side"))


def _field_counts(title: str, field: agreement.FieldAgreement) -> str:
    return f"{title} {field.agree}/{field.compared} agree" if field.compared else f"{title} not compared"


def _print_field(title: str, field: agreement.FieldAgreement) -> None:
    undefined = field.kappa_undefined_reason if field.compared else None
    if not field.compared:
        print(f"{title}: no matched pair has this field from both annotators")
    elif field.percentages_reliable:
        kappa = f"Cohen's kappa {field.kappa:.3f}" if field.kappa is not None else f"Cohen's kappa not defined: {undefined}"
        print(f"{title}: {field.agree}/{field.compared} agree ({field.observed:.3f}); {kappa}")
    else:
        print(f"{title}: {field.agree}/{field.compared} agree")
        # Undefined is not the same as unreliable: a kappa that does not exist is said to
        # not exist at every sample size.
        if undefined is not None:
            print(f"  Cohen's kappa not defined: {undefined}")
    if field.not_comparable:
        print(f"  not comparable, one annotator left the field empty: {field.not_comparable} pair(s)")
    if field.both_empty:
        print(f"  left empty by both annotators: {field.both_empty} pair(s)")
    if field.compared and not field.percentages_reliable:
        what = "the agreement rate is" if undefined is not None else "the agreement rate and Cohen's kappa are"
        verb = "is" if undefined is not None else "are"
        print(f"  n = {field.compared} compared pairs is below {agreement.MIN_RELIABLE}: {what} not reliable "
              f"at this sample size and {verb} not printed. Quote the counts.")


def _validate_labels(args: argparse.Namespace) -> int:
    # A file that can not be read or parsed was not checked at all, which is exit code 2
    # and not a finding of the check.
    problems = labels.validate_annotation(_read_json(args.file), args.duration_ms)
    for problem in problems:
        print(problem)
    if problems:
        print(f"{args.file}: {len(problems)} problem(s)", file=sys.stderr)
        return EXIT_FOUND
    note = "" if args.duration_ms is not None else " (video duration not given, no time checked against the end of the video)"
    print(f"{args.file}: valid{note}")
    return EXIT_OK


def _manifest_problems(manifest: splits.LockManifest) -> list[str]:
    problems = list(manifest.problems)
    if manifest.stored_sha256 is None:
        problems.append("the manifest has no content_sha256 line, so it can not be told whether it was edited")
    elif not manifest.intact:
        problems.append(
            f"the manifest was changed after it was locked: recorded content_sha256 {manifest.stored_sha256}, "
            f"current content gives {manifest.computed_sha256}"
        )
    return problems


def _make_splits(args: argparse.Namespace) -> int:
    videos = _named(args.inventory, splits.read_inventory)
    previous: tuple[splits.Video, ...] = ()
    if args.previous is not None:
        manifest = _named(args.previous, splits.read_lock_manifest)
        problems = _manifest_problems(manifest)
        if problems:
            # Assignments taken from an edited lock would be locked in again as if they were the old ones.
            raise splits.SplitError([f"{args.previous}: {problem}" for problem in problems])
        previous = manifest.videos
    assignment = splits.assign_splits(videos, ratios=args.ratios, seed=args.seed, previous=previous)
    locked_at = args.locked_at or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    digest = splits.write_lock_manifest(args.out, videos, assignment, locked_at=locked_at)
    for split in splits.SPLITS:
        members = [video for video in videos if assignment[video.video_id] == split]
        groups = {video.match_group_id for video in members}
        print(f"{split}: {len(members)} video(s) in {len(groups)} match group(s)")
    if args.previous is not None:
        locked = {video.video_id for video in previous}
        kept = sum(video.video_id in locked for video in videos)
        print(f"kept {kept} video(s) as locked in {args.previous}; assigned {len(videos) - kept} new video(s)")
        gone = sorted(locked - {video.video_id for video in videos})
        if gone:
            print(f"not in the inventory any more, so not in the new lock: {', '.join(gone)}")
    print(f"wrote {args.out}")
    print(f"content_sha256 {digest}")
    return EXIT_OK


def _check_leakage(args: argparse.Namespace) -> int:
    expected = args.expect_sha256 or []
    if expected and len(expected) != len(args.files):
        raise InputError(f"--expect-sha256 was given {len(expected)} time(s) for {len(args.files)} file(s); "
                         "give it once for each file, in the same order")
    # Every file is read before anything is printed, so unusable input leaves no half report.
    reports = []
    for index, path in enumerate(args.files):
        digest = None
        if _named(path, splits.is_lock_manifest):
            manifest = _named(path, splits.read_lock_manifest)
            videos = list(manifest.videos)
            digest = manifest.computed_sha256
            problems = _manifest_problems(manifest)
            if expected and digest != expected[index]:
                problems.append(f"content_sha256 is {digest}, but {expected[index]} was expected")
        elif expected:
            raise InputError(f"{path}: is not a lock manifest, so there is no content_sha256 to compare")
        else:
            videos = _named(path, splits.read_inventory)
            problems = splits.training_violations(videos)
        reports.append((path, videos, digest, problems + splits.find_leakage(videos)))

    found = 0
    for path, videos, digest, problems in reports:
        for problem in problems:
            print(f"{path}: {problem}")
        if digest is not None:
            # Printed on every run so that it can be compared with the digest noted at lock
            # time: a file edited together with its hash line is consistent in itself.
            print(f"{path}: content_sha256 {digest}")
        assigned = sum(1 for video in videos if video.split)
        print(f"{path}: {assigned} of {len(videos)} video(s) have a split; {len(problems)} problem(s)")
        found += len(problems)
    if len(reports) > 1:
        changed = splits.find_changed_splits({str(path): videos for path, videos, _, _ in reports})
        for problem in changed:
            print(problem)
        print(f"{len(reports)} files compared; {len(changed)} problem(s)")
        found += len(changed)
    return EXIT_FOUND if found else EXIT_OK


# --- evaluate-winner ----------------------------------------------------------------------

_PROPOSED_VALUES = (*winner.SIDES, winner.UNKNOWN)
# Keys of the backend's rally list after a user worked on it (GET /v1/analyses/{id}/rallies).
_REVIEWED_LIST_KEYS = ("rallyListVersion", "listConfirmed")
_USER_WORK_KEYS = ("origin", "status", "winner")
_REVIEWED_LIST = "its intervals may carry user corrections, the analyzer's own proposals are needed"


def _whole(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _proposals_from_json(path: Path) -> tuple[str, list[winner.Proposal], tuple[str, str] | None]:
    """Read the proposals of one analyzer output. Returns (video id, proposals, analyzer id and version)."""
    return _proposals_from_document(path, _read_json(path))


def _proposals_from_document(path: Path, document: Any) -> tuple[str, list[winner.Proposal], tuple[str, str] | None]:
    if not isinstance(document, dict):
        raise InputError(f"{path}: expected an object with videoId and rallies[]")
    mock, analyzer = document.get("mock", False), document.get("analyzer")
    if not isinstance(mock, bool):
        raise InputError(f"{path}: 'mock' must be true or false")
    if mock or (isinstance(analyzer, dict) and analyzer.get("kind") == "MOCK"):
        raise InputError(f"{path}: is the output of a mock analyzer; a mock result is not a measurement")
    for key in _REVIEWED_LIST_KEYS:
        if key in document:
            raise InputError(f"{path}: is a reviewed rally list (it carries '{key}'); {_REVIEWED_LIST}")
    video_id, rallies = document.get("videoId"), document.get("rallies")
    if not (isinstance(video_id, str) and video_id and isinstance(rallies, list)):
        raise InputError(f"{path}: expected an object with videoId and rallies[]")
    identity = None
    if analyzer is not None:
        if not (isinstance(analyzer, dict) and all(isinstance(analyzer.get(key), str) and analyzer[key] for key in ("id", "version"))):
            raise InputError(f"{path}: 'analyzer' must carry an id and a version")
        identity = (analyzer["id"], analyzer["version"])

    proposals = []
    for index, rally in enumerate(rallies):
        where = f"{path}: rallies[{index}]"
        if not isinstance(rally, dict):
            raise InputError(f"{where}: expected an object")
        for key in _USER_WORK_KEYS:
            if key in rally:
                raise InputError(f"{where} carries '{key}', so the file is a reviewed rally list; {_REVIEWED_LIST}")
        start, end = rally.get("startMs"), rally.get("endMs")
        if not (_whole(start) and _whole(end)):
            raise InputError(f"{where}: startMs and endMs must be whole milliseconds")
        # A missing key is not an abstention: a misnamed key would turn every decision into UNKNOWN.
        if "proposedWinner" not in rally:
            raise InputError(f"{where}: 'proposedWinner' is missing; write UNKNOWN for an abstention")
        side, confidence = rally["proposedWinner"], rally.get("confidence")
        if not (isinstance(side, str) and side in _PROPOSED_VALUES):
            raise InputError(f"{where}: proposedWinner must be HOME, AWAY or UNKNOWN, found {side!r}")
        # The range test also refuses NaN and the infinities, and compares a huge integer exactly.
        if confidence is not None and not (isinstance(confidence, (int, float)) and not isinstance(confidence, bool)
                                           and 0 <= confidence <= 1):
            raise InputError(f"{where}: confidence must be a number from 0 to 1 or null, found {confidence!r}")
        proposals.append(winner.Proposal(start, end, side, confidence))
    _checked([(proposal.start_ms, proposal.end_ms) for proposal in proposals], str(path))
    return video_id, proposals, identity


def _proposals_from_csv(path: Path) -> dict[str, list[winner.Proposal]]:
    columns, rows, shape_problems = _named(path, lambda source: splits.read_csv(splits.read_text(source)))
    missing = [name for name in ("video_id", "start_ms", "end_ms", "proposed_winner") if name not in columns]
    if missing:
        raise InputError(f"{path}: missing column(s): {', '.join(missing)}")
    for name in columns:
        if name in (*_USER_WORK_KEYS, *_REVIEWED_LIST_KEYS, "rally_list_version", "list_confirmed"):
            raise InputError(f"{path}: carries the column '{name}', so the file is a reviewed rally list; {_REVIEWED_LIST}")
    if shape_problems:
        raise InputError(f"{path}: {'; '.join(shape_problems)}")
    groups: dict[str, list[winner.Proposal]] = {}
    problems: list[str] = []
    for number, row in enumerate(rows, start=2):
        try:
            start, end = int(row["start_ms"]), int(row["end_ms"])
        except ValueError as error:
            raise InputError(f"{path} row {number}: start_ms and end_ms must be whole milliseconds") from error
        if not row["video_id"]:
            raise InputError(f"{path} row {number}: video_id is empty")
        side, text = row["proposed_winner"], row.get("confidence", "")
        valid = True
        if side not in _PROPOSED_VALUES:
            valid = False
            problems.append(f"row {number}: proposed_winner must be HOME, AWAY or UNKNOWN, found {side!r}"
                            + ("" if side else "; write UNKNOWN for an abstention"))
        confidence = None
        if text:
            # A spreadsheet with a Turkish locale writes 0,85. Read as a number it would be refused
            # anyway; the message says what to write instead.
            try:
                confidence = float(text)
            except ValueError:
                confidence = math.nan
            if not (math.isfinite(confidence) and 0 <= confidence <= 1):
                valid = False
                problems.append(f"row {number}: confidence must be a number from 0 to 1 written with a decimal point, "
                                f"or empty, found {text!r}")
        if valid:
            groups.setdefault(row["video_id"], []).append(winner.Proposal(start, end, side, confidence))
    if problems:
        raise InputError(f"{path}: the proposals are not valid:\n  " + "\n  ".join(problems))
    for video_id, proposals in groups.items():
        _checked([(proposal.start_ms, proposal.end_ms) for proposal in proposals], f"{path} (video {video_id})")
    return groups


def _load_proposals(paths: Sequence[Path]) -> tuple[dict[str, list[winner.Proposal]], dict[str, str] | None]:
    """Read every prediction file. Returns the proposals by video id and the analyzer that
    made them, or None when no file names one."""
    loaded: dict[str, list[winner.Proposal]] = {}
    analyzers: list[tuple[str, str] | None] = []
    for path in paths:
        if path.suffix.lower() == ".json":
            video_id, proposals, analyzer = _proposals_from_json(path)
            groups = {video_id: proposals}
        else:
            groups, analyzer = _proposals_from_csv(path), None
        analyzers.append(analyzer)
        for video_id, proposals in groups.items():
            if video_id in loaded:
                raise InputError(f"{path}: video id '{video_id}' was already read from another prediction file")
            loaded[video_id] = proposals
    named = sorted({analyzer for analyzer in analyzers if analyzer is not None})
    # One experiment changes one thing: the numbers of two analyzers do not belong in one ratio.
    if len(named) > 1:
        raise InputError("the prediction files name different analyzers: "
                         + ", ".join(f"{identifier} {version}" for identifier, version in named))
    if named and None in analyzers:
        raise InputError("some prediction files name an analyzer and others do not; "
                         "one evaluation reads the proposals of one analyzer")
    return loaded, ({"id": named[0][0], "version": named[0][1]} if named else None)


def _file_digests(paths: Sequence[Path]) -> list[dict[str, str]]:
    return [{"file": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()} for path in paths]


def _evaluate_winner(args: argparse.Namespace) -> int:
    if args.expect_sha256 is not None and args.manifest is None:
        raise InputError("--expect-sha256 needs --manifest")
    _refuse_out_path(args.out)
    gold = _load_rallies(args.gold, _WINNER_GOLD)
    proposals, analyzer = _load_proposals(args.pred)
    # A gold file without a single rally is a placeholder, not an annotated video. So is one
    # whose every rally is NOT_ANNOTATED: the intervals are there, the winners were never
    # labelled. A video whose winners an annotator looked at and could not tell (UNKNOWN,
    # UNRESOLVABLE) is evaluated: a hard recording stays in the test split.
    def annotates_no_winner(video_id: str) -> bool:
        return bool(gold[video_id]) and all(
            winner.exclusion(rally) == "NOT_ANNOTATED" and winner.hard_case(rally) is None for rally in gold[video_id])

    both = sorted(set(gold) & set(proposals))
    gold_empty = [video_id for video_id in both if not gold[video_id]]
    gold_without_winner = [video_id for video_id in both if annotates_no_winner(video_id)]
    shared = [video_id for video_id in both if video_id not in gold_empty and video_id not in gold_without_winner]
    if not shared:
        if gold_empty or gold_without_winner:
            raise InputError("no gold file of a video in the predicted files annotates a winner: "
                             + ", ".join(gold_empty + gold_without_winner))
        raise InputError("no video id appears in both the gold and the predicted files")
    # A video without gold is not annotated and a video without a prediction file was not
    # analysed. Neither is counted; with a manifest both are named again below.
    gold_only = sorted(set(gold) - set(proposals))
    predicted_only = sorted(set(proposals) - set(gold))

    split = digest = match_groups = None
    of_split: list[str] = []
    if args.manifest is not None:
        manifest = _named(args.manifest, splits.read_lock_manifest)
        problems = _manifest_problems(manifest)
        if problems:
            raise splits.SplitError([f"{args.manifest}: {problem}" for problem in problems])
        digest = manifest.computed_sha256
        if args.expect_sha256 is not None and digest != args.expect_sha256:
            raise InputError(f"--manifest {args.manifest}: content_sha256 is {digest}, but {args.expect_sha256} was expected")
        locked = {video.video_id: video for video in manifest.videos}
        read = sorted(set(gold) | set(proposals))
        strangers = [video_id for video_id in read if video_id not in locked]
        if strangers:
            raise InputError(f"--manifest {args.manifest}: video(s) not in the manifest: {', '.join(strangers)}")
        unsplit = [video_id for video_id in read if not locked[video_id].split]
        if unsplit:
            raise InputError(f"--manifest {args.manifest}: video(s) without a split in the manifest: {', '.join(unsplit)}")
        if len({locked[video_id].split for video_id in read}) > 1:
            raise InputError("the videos are in more than one split ("
                             + ", ".join(f"{video_id}: {locked[video_id].split}" for video_id in read)
                             + "); evaluate one split at a time")
        split = locked[read[0]].split
        of_split = sorted(video.video_id for video in manifest.videos if video.split == split)
        match_groups = len({locked[video_id].match_group_id for video_id in shared})
    missing = [video_id for video_id in of_split if video_id not in shared]
    manifest_only = [video_id for video_id in missing if video_id not in gold and video_id not in proposals]

    per_video = {}
    for video_id in shared:
        try:
            per_video[video_id] = winner.evaluate_video(gold[video_id], proposals[video_id], args.tolerance_ms)
        except winner.ContradictingProposals as error:
            raise InputError(f"video {video_id}: {error}") from error
    evaluation = winner.pool(per_video)
    reasons = winner.pilot_reasons(
        manifest_given=args.manifest is not None, digest_compared=args.expect_sha256 is not None, split=split,
        missing_test_videos=missing if split == "test" else (), tolerance_ms=args.tolerance_ms,
        analyzer_stated=analyzer is not None, automatic_proposals=evaluation.automatic_proposals,
        gold_layer_eligible=evaluation.layers["GOLD"].eligible)
    gate = winner.g3(evaluation.layers["GOLD"]) if not reasons else None
    # The breadth behind the G3 numbers: the videos and matches that hold GOLD-layer rallies.
    gold_videos = [video_id for video_id in shared if any(outcome.layer == "GOLD" for outcome in per_video[video_id].outcomes)]
    gold_groups = None if args.manifest is None else len({locked[video_id].match_group_id for video_id in gold_videos})
    # The breadth behind the intervals: the videos and matches that hold eligible rallies of either layer.
    behind = [video_id for video_id in shared if any(outcome.layer for outcome in per_video[video_id].outcomes)]
    behind_groups = None if args.manifest is None else len({locked[video_id].match_group_id for video_id in behind})

    rows = winner.failure_rows(per_video)
    # HOME or AWAY proposals in videos that were not evaluated: named, so that a run whose
    # evaluated videos carry none is not read as a component that decided nothing.
    left_out = sum(proposal.automatic for video_id in gold_empty + gold_without_winner + predicted_only
                   for proposal in proposals[video_id])
    if args.out is not None:
        # Written before anything is printed: a refused file leaves no report that looks complete.
        with open(args.out, "x", encoding="utf-8", newline="") as handle:
            writer = csv.writer(handle)
            writer.writerow(winner.FAILURE_COLUMNS)
            writer.writerows([["" if row[name] is None else row[name] for name in winner.FAILURE_COLUMNS] for row in rows])

    document = {
        "runKind": "PILOT" if reasons else "GATE_INPUT",
        "reasons": reasons,
        "toleranceMs": args.tolerance_ms,
        "highConfidenceLevel": args.high_confidence,
        "analyzer": analyzer,
        "split": split,
        "manifestSha256": digest,
        "manifestDigestCompared": args.expect_sha256 is not None,
        "videosEvaluated": shared,
        "matchGroups": match_groups,
        **evaluation.to_dict(args.high_confidence, resamples=args.resamples, seed=args.seed),
        "notEvaluated": {"goldOnly": gold_only, "goldEmpty": gold_empty, "goldWithoutWinner": gold_without_winner,
                         "predictedOnly": predicted_only, "manifestOnly": manifest_only,
                         "automaticProposals": left_out},
        "inputs": {"gold": _file_digests(args.gold), "pred": _file_digests(args.pred)},
        "failuresFile": None if args.out is None else str(args.out),
        "g3": {"checked": gate is not None, "reasons": reasons,
               **({**gate.to_dict(), "goldLayerVideos": gold_videos, "goldLayerMatchGroups": gold_groups}
                  if gate is not None else {})},
    }
    if args.json:
        print(json.dumps(document, indent=2))
        return EXIT_OK

    if reasons:
        print("PILOT RUN, NOT A GATE CHECK")
        for reason in reasons:
            print(f"  - {reason}")
    else:
        print(f"INPUT FOR THE G3 DECISION: locked test split {digest}, {len(shared)} video(s) in "
              f"{match_groups} match group(s), all evaluated")
    print(f"Rally winner evaluation, rallies paired at +/-{args.tolerance_ms} ms on start and on end")
    print("analyzer: " + (f"{analyzer['id']} {analyzer['version']}" if analyzer else "not stated"))
    print(f"videos evaluated: {len(shared)} ({', '.join(shared)})")
    if args.manifest is not None:
        compared = "compared with --expect-sha256" if args.expect_sha256 is not None else "not compared with an expected digest"
        print(f"manifest: split {split}, content_sha256 {digest} ({compared}), "
              f"{len(of_split) - len(missing)} of {len(of_split)} videos of the split evaluated")
        if missing:
            def lacks(video_id: str) -> str:
                sides = (["no gold file"] if video_id not in gold else ["the gold file holds no rally"] if not gold[video_id]
                         else ["the gold file annotates no winner"] if annotates_no_winner(video_id) else [])
                return ", ".join(sides + ["no prediction file"] * (video_id not in proposals))

            print(f"not evaluated, in the {split} split of the manifest: "
                  + ", ".join(f"{video_id} ({lacks(video_id)})" for video_id in missing))
    if gold_only:
        def what_gold_lacks(video_id: str) -> str:
            lack = ("the gold file holds no rally" if not gold[video_id]
                    else "the gold file annotates no winner" if annotates_no_winner(video_id) else "")
            return f"{video_id} ({lack})" if lack else video_id

        print(f"not evaluated, no prediction file: {', '.join(what_gold_lacks(video_id) for video_id in gold_only)}")
    if gold_empty and args.manifest is None:
        print(f"not evaluated, the gold file holds no rally: {', '.join(gold_empty)}")
    if gold_without_winner and args.manifest is None:
        print(f"not evaluated, the gold file annotates no winner: {', '.join(gold_without_winner)}")
    if predicted_only:
        print(f"not evaluated, no gold file: {', '.join(predicted_only)}")
    if left_out:
        print(f"not evaluated: {left_out} HOME or AWAY proposal(s) in videos that were not evaluated")
    print(f"gold rallies: {evaluation.gold_rallies}   predicted rallies: {evaluation.predicted_rallies}   "
          f"automatic proposals: {evaluation.automatic_proposals}")
    if evaluation.excluded:
        print(f"gold rallies without a definite winner: {sum(evaluation.excluded.values())} ({_by_reason(evaluation.excluded)})")
    if evaluation.reaching_several:
        print(f"{evaluation.reaching_several} proposal(s) lie within +/-{args.tolerance_ms} ms of two or more gold rallies. "
              "The matcher pairs them by the smallest total error, so a boundary moved by one millisecond, or a "
              "confidence where several pairings are equally good, can move a decision onto a neighbouring rally and "
              "change the counts.")
    measured = evaluation.not_measured_reason is None
    if not measured:
        print(evaluation.not_measured_reason)
    for name, title in _LAYER_TITLES:
        _print_layer(title, evaluation.layers[name], document["layers"][name], measured, args,
                     _hard_cases(evaluation) if name == "GOLD" else None)
    if evaluation.not_scored_ineligible:
        print("not scored, automatic decisions on gold rallies without a definite winner: "
              f"{sum(evaluation.not_scored_ineligible.values())} ({_by_reason(evaluation.not_scored_ineligible)})")
    unpaired = sum(evaluation.unpaired.values())
    if unpaired:
        print(f"not scored, automatic decisions that pair with no gold rally within +/-{args.tolerance_ms} ms: {unpaired} "
              f"({evaluation.unpaired['SECOND_PROPOSAL']} second proposals for a gold rally that another proposal "
              f"pairs with, {evaluation.unpaired['OVERLAPS_GOLD']} overlap a gold rally whose boundary is further off, "
              f"{evaluation.unpaired['NO_GOLD_THERE']} lie where the gold has no rally)")
    confident = evaluation.unscored_high_confidence(args.high_confidence)
    if confident is not None:
        print(f"not scored, with a confidence of {_level(args.high_confidence)} or more: {confident}")
    # Without an eligible rally no layer prints an interval, so there is nothing to describe.
    if measured and behind:
        groups = "" if behind_groups is None else f" in {behind_groups} match group(s)"
        print(f"intervals: 95% Wilson score intervals over rallies from {len(behind)} video(s){groups}. They treat the "
              "rallies as independent draws. Rallies of one match share hall, camera and teams, so an interval for "
              "new matches is wider.")
    if args.out is not None:
        print(f"failures for error analysis: {len(rows)} row(s)")
        print(f"wrote {args.out}")
    if gate is None:
        print("G3 targets: not checked, this is a pilot run")
    else:
        _print_g3(gate, evaluation, len(gold_videos), gold_groups, analyzer, args)
    print("The gate decision is made and signed by a person.")
    return EXIT_OK


_LAYER_TITLES = (("GOLD", "double-agreed or adjudicated labels"), ("SINGLE", "one annotator, or no status given"))


def _by_reason(counts: Any) -> str:
    return ", ".join(f"{count} {reason}" for reason, count in counts.items())


def _quoted(ratio: winner.Ratio, target: float | None = None) -> str:
    """The share in brackets once it may be quoted. Beside a G3 target it never rounds onto
    the other side of that target."""
    if not ratio.reliable:
        return ""
    return f" ({ratio.value:.3f})" if target is None else f" ({winner.against(ratio.value, target)})"


def _level(level: float) -> str:
    """A confidence level as given: 0.90 stays 0.90, 0.995 is not rounded to 0.99."""
    text = f"{level:.2f}"
    return text if float(text) == level else np.format_float_positional(level, trim="-")


def _hard_cases(evaluation: winner.Evaluation) -> str | None:
    """The hard cases of the double-annotated set that the GOLD layer leaves out, counted by
    their status even where an empty winner gives NOT_ANNOTATED as the exclusion reason."""
    unstated = evaluation.gold_rallies - evaluation.status_given
    note = (f"  {unstated} of {evaluation.gold_rallies} gold rallies state no ground_truth_status, so their hard "
            "cases are not known" if evaluation.status_given and unstated else None)
    counts = [evaluation.hard_cases.get(status, 0) for status in winner.HARD_CASES]
    if not any(counts):
        return note
    decided = evaluation.hard_cases_decided
    line = (f"  hard cases of the double-annotated labels, outside this layer: {counts[0]} UNRESOLVABLE, "
            f"{counts[1]} NEEDS_MORE_EVIDENCE"
            + (f"; {decided} of them got an automatic decision, which was not scored" if decided else ""))
    return line if note is None else f"{line}\n{note}"


def _print_layer(title: str, layer: winner.LayerEvaluation, document: dict[str, Any], measured: bool,
                 args: argparse.Namespace, hard_cases: str | None = None) -> None:
    if not layer.eligible:
        print(f"layer {layer.name} ({title}): no eligible rally")
        if hard_cases:
            print(hard_cases)
        return
    print(f"layer {layer.name} ({title}): {layer.eligible} eligible rallies in {layer.videos} video(s)")
    if hard_cases:
        print(hard_cases)
    print(f"  correct {layer.correct}   wrong {layer.wrong}   UNKNOWN {layer.unknown}   not proposed {layer.not_proposed}")
    if not measured:
        return
    small: set[int] = set()

    def note(ratio: winner.Ratio) -> None:
        # Said once for each sample size of the layer.
        if ratio.denominator and not ratio.reliable and ratio.denominator not in small:
            small.add(ratio.denominator)
            print(f"    n = {ratio.denominator} is below {winner.MIN_RELIABLE}: a percentage is not reliable at this "
                  "sample size and is not printed. Quote the counts.")

    def interval(ratio: winner.Ratio, target: float | None = None) -> str:
        if target is None:
            return f"{ratio.interval.low:.3f} to {ratio.interval.high:.3f}"
        return f"{winner.against(ratio.interval.low, target)} to {winner.against(ratio.interval.high, target)}"

    precision, coverage = layer.precision, layer.coverage
    if precision.denominator:
        print(f"  selective precision: {layer.correct}/{layer.auto} automatic decisions are correct"
              + _quoted(precision, winner.G3_MIN_PRECISION))
        print(f"    95% Wilson interval: {interval(precision, winner.G3_MIN_PRECISION)}")
        note(precision)
    else:
        print("  selective precision: not defined, there is no automatic decision on these rallies")
    if layer.unpaired_auto:
        bound = layer.lower_bound_precision
        print(f"  automatic decisions that pair with no gold rally in these videos: {layer.unpaired_auto} (not scored)")
        print(f"    if each were a wrong decision: {bound.numerator}/{bound.denominator}{_quoted(bound, winner.G3_MIN_PRECISION)}, "
              f"95% Wilson interval {interval(bound, winner.G3_MIN_PRECISION)}")
    print(f"  automatic coverage: {layer.auto}/{layer.eligible} eligible rallies got an automatic decision"
          + _quoted(coverage, winner.G3_MIN_COVERAGE))
    print(f"    95% Wilson interval: {interval(coverage, winner.G3_MIN_COVERAGE)}")
    note(coverage)
    print(f"  UNKNOWN from the component: {layer.unknown}/{layer.eligible}" + _quoted(layer.unknown_rate))
    print(f"    95% Wilson interval: {interval(layer.unknown_rate)}")
    print(f"  not proposed: {layer.not_proposed}/{layer.eligible}" + _quoted(layer.not_proposed_rate))
    print(f"    95% Wilson interval: {interval(layer.not_proposed_rate)}")
    for side in winner.SIDES:
        row = [layer.confusion[side, proposed] for proposed in winner.PROPOSED]
        print(f"  gold {side} {sum(row)}: proposed HOME {row[0]}, AWAY {row[1]}, UNKNOWN {row[2]}, not proposed {row[3]}")
    inferred, by_rule = layer.by_observation["INFERRED"][0], layer.rule_constraint
    if inferred or by_rule:
        evidence = ("" if by_rule is None
                    else f" (evidence RULE_CONSTRAINT: {by_rule} of the {layer.evidence_given} that state an evidence)")
        print(f"  gold winners that were inferred and not seen: {inferred} of {layer.eligible} eligible{evidence}. "
              "Such a winner may come from the rule under test.")
    if layer.auto:
        _print_calibration(layer.calibration, document["calibration"], layer.auto, args)


def _print_calibration(calibration: winner.Calibration, document: dict[str, Any], automatic: int,
                       args: argparse.Namespace) -> None:
    level = f"wrong with a confidence of {_level(args.high_confidence)} or more"
    if not calibration.n:
        print(f"  calibration: not measured, {winner.NO_CONFIDENCE}")
        print(f"  {level}: not measured, {winner.NO_CONFIDENCE}")
    else:
        print(f"  calibration over {calibration.n} automatic decisions that carry a confidence "
              f"({calibration.without_confidence} carry none):")
        if calibration.reliable:
            brier, reference = document["brier"], document["eceIfCalibrated"]
            ci = brier["interval"]
            spread = (f"interval not informative, every resample gave {ci['low']:.3f}" if ci["degenerate"]
                      else f"95% bootstrap interval {ci['low']:.3f} to {ci['high']:.3f}")
            print(f"    Brier {brier['value']:.3f}, {spread} ({ci['resamples']} resamples, seed {ci['seed']})")
            print(f"    ECE over {winner.BINS} bins {document['ece']:.3f}; a perfectly calibrated component with these "
                  f"confidences shows {reference['mean']:.3f} on average and {reference['p95']:.3f} or less in 95 of "
                  "100 samples of this size")
            print("    A binned ECE reads high in a small sample. Read it against that reference and against the table.")
        else:
            print(f"    n = {calibration.n} is below {winner.MIN_RELIABLE}: Brier and ECE are not reliable at this "
                  "sample size and are not printed.")
        for row in calibration.bins:
            print(f"    confidence {row.low:.1f} to {row.high:.1f}: {row.n} decisions, mean confidence "
                  f"{row.mean_confidence:.3f}, {row.correct} correct")
        confident, wrong = calibration.high_confidence(args.high_confidence)
        print(f"  {level}: {wrong} of {confident}")
    if calibration.without_confidence:
        print(f"  wrong automatic decisions without a confidence: {calibration.wrong_without_confidence} of "
              f"{calibration.without_confidence}")


def _print_g3(gate: winner.G3, evaluation: winner.Evaluation, videos: int, match_groups: int | None,
              analyzer: dict[str, str] | None, args: argparse.Namespace) -> None:
    layer = evaluation.layers["GOLD"]

    def line(name: str, check: winner.TargetCheck) -> str:
        value = f" ({winner.against(check.ratio.value, check.target)})" if check.checked else ""
        return f"{name} {check.ratio.numerator}/{check.ratio.denominator}{value}: {check.wording}"

    print(f"G3 targets on the GOLD layer: precision at least {winner.G3_MIN_PRECISION:.2f}, "
          f"coverage at least {winner.G3_MIN_COVERAGE:.2f}")
    print("  " + line("precision", gate.precision))
    print("  " + line("coverage", gate.coverage))
    if layer.unpaired_auto:
        print(f"  counting the {layer.unpaired_auto} automatic decisions that pair with no gold rally as wrong: "
              + line("precision", gate.lower_bound))
    met = gate.point_estimates_meet_targets
    print("  " + ("the point estimates meet both targets" if met
                  else "the point estimates do not meet the targets" if met is False
                  else "the targets could not be checked on this sample"))
    print(f"  GOLD-layer rallies from {videos} video(s) in {match_groups} match group(s), paired at +/-{args.tolerance_ms} ms, analyzer "
          f"{analyzer['id']} {analyzer['version']}")
    excluded = sum(evaluation.excluded.values())
    print(f"  gold rallies without a definite winner: {excluded}"
          + (f" ({_by_reason(evaluation.excluded)})" if excluded else ""))
    ineligible, unpaired = sum(evaluation.not_scored_ineligible.values()), sum(evaluation.unpaired.values())
    print(f"  automatic decisions that were not scored: {ineligible + unpaired}"
          + (f" ({ineligible} on gold rallies without a definite winner, {unpaired} that pair with no gold rally)"
             if ineligible + unpaired else ""))
    print("  the intervals treat the rallies as independent draws; an interval that lies above a target does so "
          "only under that assumption")
    print("  video ids were compared by name; file hashes were not verified")


# --- check-result -------------------------------------------------------------------------

# The keys of a rally in the server's list whose values this command reads, and what each may hold.
_LIST_VALUES = {
    "status": ("PROPOSED", "VERIFIED", "UNRESOLVED", "REJECTED"),
    "origin": ("ANALYZER", "USER"),
    "proposedWinner": _PROPOSED_VALUES,
    "winner": (*winner.SIDES, None),
}
# The uncertainty reason of every interval the demo analyzer invents (backend/app/analyzers/demo.py).
_MOCK_REASON = "MOCK_DATA"


def _read_json_once(path: Path) -> tuple[Any, dict[str, str]]:
    """The document in a JSON file and the digest of the bytes it was read from. An input such as a
    pipe can be read only once, and a second read could also find another file."""
    def without_repeats(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
        # json.loads keeps the last value of a key and drops the others without a word.
        found: dict[str, Any] = {}
        for key, value in pairs:
            if key in found:
                raise ValueError(f"the key {key!r} is written more than once in one object")
            found[key] = value
        return found

    data = path.read_bytes()
    text = _named(path, lambda _: splits.decode_text(data))
    return _parse_json(path, text, object_pairs_hook=without_repeats), {"file": str(path), "sha256": hashlib.sha256(data).hexdigest()}


def _is_server_list(document: Any) -> bool:
    if not isinstance(document, dict):
        return False
    rallies = document.get("rallies")
    return (any(key in document for key in _REVIEWED_LIST_KEYS)
            or isinstance(rallies, list) and any(isinstance(rally, dict) and "status" in rally for rally in rallies))


def _duration(path: Path, document: dict[str, Any], key: str) -> int | None:
    value = document.get(key)
    if value is not None and not (_whole(value) and value > 0):
        raise InputError(f"{path}: {key} must be whole milliseconds, found {value!r}")
    return value


def _printable(path: Path, name: str, value: Any) -> None:
    if value is not None and not official.is_text(value):
        raise InputError(f"{path}: {name} must be text of printable characters, found {value!r}")


def _refuse_overlaps(path: Path, rallies: Sequence[official.Rally], numbers: Sequence[int]) -> None:
    """One ball is in play at a time, so counted rallies share no time. The same rally listed twice
    would fill the place of a missed one. `numbers` are the places of the rallies in the file."""
    _, overlaps = labels.interval_problems([(rally.start_ms, rally.end_ms) for rally in rallies],
                                           lambda index: f"rallies[{numbers[index]}]")
    if overlaps:
        raise InputError("\n".join(f"{path}: {problem}" for problem in overlaps))


def _serving_side(where: str, rally: dict[str, Any]) -> str | None:
    """The side that serves, under the name it has in the annotation schema. Neither 'segment' nor the
    server writes one today."""
    side = rally.get("servingSide")
    if side not in (*winner.SIDES, winner.UNKNOWN, None):
        raise InputError(f"{where}: servingSide must be HOME, AWAY, UNKNOWN or null, found {side!r}")
    return side if side in winner.SIDES else None


def _rallies_to_check(path: Path, document: Any) -> tuple[list[official.Rally], int | None, dict[str, Any]]:
    """Read the output of an analyzer or the rally list of the server. Returns the rallies that
    count, the duration of the video, and what the file says about where they come from."""
    if not _is_server_list(document):
        video_id, proposals, analyzer = _proposals_from_document(path, document)
        status = document.get("status")
        for name, value in (("videoId", video_id), ("the id of the analyzer", analyzer and analyzer[0]),
                            ("the version of the analyzer", analyzer and analyzer[1]), ("status", status)):
            _printable(path, name, value)
        rallies = [official.Rally(proposal.start_ms, proposal.end_ms, proposal.proposed_winner if proposal.automatic else None,
                                  server=_serving_side(f"{path}: rallies[{index}]", document["rallies"][index]))
                   for index, proposal in enumerate(proposals)]
        _refuse_overlaps(path, rallies, range(len(rallies)))
        return rallies, _duration(path, document, "durationMs"), {
            "kind": "ANALYZER_OUTPUT", "videoId": video_id,
            "analyzer": None if analyzer is None else {"id": analyzer[0], "version": analyzer[1]},
            "analyzerStatus": status, "rallyListVersion": None, "personWorkedOnList": False,
            "ralliesInFile": len(proposals), "rejectedByPerson": 0, "madeByPerson": 0}

    version, listed, video_id = document.get("rallyListVersion"), document.get("rallies"), document.get("videoId")
    if not (_whole(version) and isinstance(listed, list)):
        raise InputError(f"{path}: expected an object with rallyListVersion and rallies[]; "
                         "save the whole answer of GET /v1/analyses/{jobId}/rallies")
    _printable(path, "videoId", video_id)
    if not listed:
        # The server fails a run that finds no rally, and no correction empties a list. 0 rallies would
        # be a finding about a video that no analyzer has looked at to its end.
        raise InputError(f"{path}: the rally list is empty, so the analysis has not finished, has failed or was cancelled; "
                         "GET /v1/analyses/{jobId} tells which")
    rallies, numbers, rejected, made, touched = [], [], 0, 0, False
    for index, rally in enumerate(listed):
        where = f"{path}: rallies[{index}]"
        if not isinstance(rally, dict):
            raise InputError(f"{where}: expected an object")
        start, end = rally.get("startMs"), rally.get("endMs")
        if not (_whole(start) and _whole(end)):
            raise InputError(f"{where}: startMs and endMs must be whole milliseconds")
        for key, allowed in _LIST_VALUES.items():
            if key not in rally or rally[key] not in allowed:
                found = repr(rally[key]) if key in rally else "no such key"
                raise InputError(f"{where}: {key} must be {' or '.join('null' if value is None else value for value in allowed)}, "
                                 f"found {found}")
        if (rally["status"] == "VERIFIED") != (rally["winner"] is not None):
            raise InputError(f"{where}: a rally has a winner exactly when its status is VERIFIED, "
                             f"found {rally['status']} and {rally['winner'] or 'null'}")
        reasons = rally.get("uncertaintyReasons")
        if isinstance(reasons, list) and _MOCK_REASON in reasons:
            raise InputError(f"{where} carries {_MOCK_REASON}, so the list comes from a mock analyzer; a mock result is not a measurement")
        touched = touched or rally["status"] != "PROPOSED" or rally["origin"] == "USER"
        if rally["status"] == "REJECTED":
            rejected += 1
            continue
        made += rally["origin"] == "USER"
        proposed = rally["proposedWinner"] if rally["proposedWinner"] in winner.SIDES else None
        rallies.append(official.Rally(start, end, rally["winner"] or proposed, winner_from_person=rally["winner"] is not None,
                                      server=_serving_side(where, rally)))
        numbers.append(index)
    _checked([(rally.start_ms, rally.end_ms) for rally in rallies], str(path))
    _refuse_overlaps(path, rallies, numbers)
    return rallies, _duration(path, document, "videoDurationMs"), {
        "kind": "SERVER_RALLY_LIST", "videoId": video_id, "analyzer": None, "analyzerStatus": None, "rallyListVersion": version,
        # A moved or merged rally leaves no other trace than the version of the list, and a new rule for
        # the match moves the version on as well (PUT /v1/matches/{id}/rules). None: the list does not tell.
        "personWorkedOnList": True if touched else None if version else False,
        "ralliesInFile": len(listed), "rejectedByPerson": rejected, "madeByPerson": made}


def _count_rallies(prediction: dict[str, Any], rallies: Sequence[official.Rally]) -> None:
    """Add to what a file says about itself how many of its rallies count, and where their winners come from."""
    from_person = sum(rally.winner_from_person for rally in rallies)
    unknown = sum(rally.winner is None for rally in rallies)
    prediction.update(ralliesCounted=len(rallies), winners={
        "fromPerson": from_person, "fromAnalyzer": len(rallies) - from_person - unknown, "unknown": unknown})


def _print_prediction(prediction: dict[str, Any]) -> None:
    if prediction["kind"] == "ANALYZER_OUTPUT":
        analyzer, status = prediction["analyzer"], prediction["analyzerStatus"]
        print("rallies: proposed by the analyzer " + (f"{analyzer['id']} {analyzer['version']}" if analyzer else "(not named)")
              + (f", status {status}" if status is not None else ""))
        print(f"rallies counted: {prediction['ralliesCounted']}")
    else:
        print(f"rallies: rally list of the server, version {prediction['rallyListVersion']}")
        if prediction["videoId"] is None:
            print("  the list names no video, so this command can not tell whether it belongs to this match")
        print(f"rallies counted: {prediction['ralliesCounted']} of the {prediction['ralliesInFile']} in the list; "
              f"{prediction['rejectedByPerson']} rejected by a person and left out, {prediction['madeByPerson']} made by a person")
        if prediction["personWorkedOnList"]:
            print("  a person worked on this list, and it does not say which rallies were moved or merged: "
                  "its counts describe the list, not the analyzer alone")
        elif prediction["personWorkedOnList"] is None:
            print("  the version of this list moved on after the analysis, and the list does not say why: a person may have moved "
                  "or merged rallies, taken an answer back, or changed only the rule of the match")
    winners = prediction["winners"]
    print(f"winners: {winners['fromPerson']} from a person, {winners['fromAnalyzer']} from the analyzer, {winners['unknown']} unknown")
    if winners["fromPerson"]:
        print("  where the winners of a person agree, that says nothing about the analyzer")


def _check_result(args: argparse.Namespace) -> int:
    def refuse(problems: Sequence[str]) -> NoReturn:
        raise InputError("\n".join(f"{args.result}: {problem}" for problem in problems))

    document, result_digest = _read_json_once(args.result)
    try:
        result = official.read_result(document)
    except official.ResultError as error:
        refuse(error.problems)
    document, pred_digest = _read_json_once(args.pred)
    rallies, duration_ms, prediction = _rallies_to_check(args.pred, document)
    if prediction["videoId"] is not None and prediction["videoId"] != result.video_id:
        raise InputError(f"{args.pred}: is about video '{prediction['videoId']}', but {args.result} describes video '{result.video_id}'")
    if duration_ms is not None:
        late = official.after_the_video(result, duration_ms)
        if late:
            refuse(late)
    check = official.compare(result, rallies)
    _count_rallies(prediction, rallies)
    rules = result.rules

    if args.json:
        print(json.dumps({
            "videoId": result.video_id,
            "videoIdCompared": prediction.pop("videoId") is not None,
            "videoHoldsWholeMatch": result.video_holds_whole_match,
            "source": {"url": result.source_url, "retrievedOn": result.retrieved_on},
            "rules": {"setsToWin": rules.sets_to_win, "setTarget": rules.set_target, "decidingSetTarget": rules.deciding_set_target},
            "prediction": prediction,
            **check.to_dict(),
            "inputs": {"result": result_digest, "pred": pred_digest},
        }, indent=2))
        return EXIT_OK if check.agrees else EXIT_FOUND

    home, away = result.sets_won
    print(f"Check against the official result, video {result.video_id}")
    print(f"official result: {home}-{away} in sets ({', '.join(f'{entry.home}-{entry.away}' for entry in result.sets)}), "
          f"HOME first, read on {result.retrieved_on} at {result.source_url}")
    print(f"rules: {rules.sets_to_win} set(s) win the match; a set ends at {rules.set_target}, set {rules.deciding_set_number} "
          f"at {rules.deciding_set_target}, with a lead of {official.WIN_BY}")
    _print_prediction(prediction)

    if check.outside is None:
        print(f"single sets: not compared, {check.sets[0].not_compared}")
    for entry in check.sets if check.outside is not None else ():
        title = f"set {entry.official.number}, {entry.official.home}-{entry.official.away}"
        if entry.comparison is None:
            print(f"{title}: not compared, {entry.not_compared}")
        else:
            _print_comparison(title, entry.comparison)
        if entry.closest_outside is not None:
            rally, distance_ms, before = entry.closest_outside
            print(f"  the closest rally outside the sets runs from {rally.start_ms} to {rally.end_ms} ms; its middle lies "
                  f"{distance_ms} ms {'before the start' if before else 'after the end'} of this set")
    if check.outside is not None:
        compared = "every set" if check.whole is not None else "the compared sets"
        print(f"rallies outside {compared}: {check.outside}")
        if check.outside_meaning is not None:
            print(f"  {check.outside_meaning}")
    if check.whole is None:
        print(f"whole match: not compared, {check.whole_not_compared}")
    else:
        _print_comparison("whole match", check.whole)

    checks = check.checks()
    differing = [name for name, agrees in checks.items() if not agrees]
    print(f"result: {len(differing)} of the {len(checks)} comparisons that could be made differ: {', '.join(differing)}"
          if differing else f"result: no difference in the {len(checks)} comparison(s) that could be made")
    never = [what for what in ("winners per side", "order") if not any(name.endswith(what) for name in checks)]
    if never:
        print(f"never compared: {', '.join(never)}")
    print("No agreement here proves that a rally starts and ends in the right place. "
          "'evaluate' checks that against gold labels.")
    return EXIT_OK if check.agrees else EXIT_FOUND


def _print_comparison(title: str, comparison: official.Comparison) -> None:
    difference = f"{comparison.difference:+d}" if comparison.difference else "0"
    print(f"{title}: official points {comparison.points}, rallies {comparison.rallies}, difference {difference}")
    print(f"  {comparison.meaning}")
    if comparison.winners is None:
        print(f"  winners per side: not compared, {comparison.winners_not_compared}")
    else:
        same = comparison.winners == (comparison.home, comparison.away)
        print(f"  winners per side: HOME {comparison.winners[0]}, AWAY {comparison.winners[1]}; "
              + ("the same as the official points" if same else f"official HOME {comparison.home}, AWAY {comparison.away}"))
    order = comparison.order
    if order is None:
        print(f"  order: not compared, {comparison.order_not_compared}")
        return
    sources = [f"{agree}/{compared} from {name}" for name, counts in (("a person", order.person), ("the analyzer", order.analyzer))
               if counts is not None for agree, compared in [counts]]
    print(f"  order: {order.agree}/{order.compared} winners are the official ones ({', '.join(sources)})")
    if order.first_difference is not None:
        number, side, rally = order.first_difference
        print(f"    first difference at point {number}: officially {side}, but {rally.winner} in the rally from "
              f"{rally.start_ms} to {rally.end_ms} ms")


# --- check-scout --------------------------------------------------------------------------

# A file with more warnings than this repeats a few causes. --json gives all of them.
MAX_PRINTED_WARNINGS = 20


def _read_scout(path: Path) -> tuple[scout.Scout, dict[str, str]]:
    """The scout file and the digest of its bytes. A scout file usually carries the names of the teams
    in its own name, so no message and no output repeats the path."""
    try:
        data = path.read_bytes()
    except OSError as error:
        raise InputError(f"--scout: the file can not be read: {error.strerror}") from None
    try:
        return scout.read(data), {"sha256": hashlib.sha256(data).hexdigest()}
    except scout.ScoutError as error:
        raise InputError("\n".join(f"--scout: {problem}" for problem in error.problems)) from None


def _check_scout(args: argparse.Namespace) -> int:
    for option, path, use in (("--pred", args.pred, "the rally list belongs here"), ("--out", args.out, "a CSV file is written here")):
        # Any other message about these two options shows their path.
        if path is not None and path.suffix.lower() == ".dvw":
            raise InputError(f"{option}: is a scout file (.dvw), but {use}")
    _refuse_out_path(args.out)
    scouted, scout_digest = _read_scout(args.scout)
    document, pred_digest = _read_json_once(args.pred)
    rallies, duration_ms, prediction = _rallies_to_check(args.pred, document)
    _count_rallies(prediction, rallies)
    no_end = None if duration_ms is not None else (
        "the rally list gives no video duration, so rallies after the end of the video can not be told from missed ones")
    offset_ms = args.offset_ms
    shift = scout_check.look_for_shift(scouted, rallies, offset_ms, duration_ms)
    outside = _outside_the_video(scouted, offset_ms, duration_ms)
    if outside is not None:
        hint = "" if shift.suggested_offset_ms is None else (
            f"; the starts of the predictions point to --offset-ms {shift.suggested_offset_ms}, which fits {shift.suggested_fits} of "
            f"{shift.serves} serves, but only a serve that a person looks up in the video can confirm it")
        raise InputError(f"--scout: {outside}. The file belongs to another video, its times are shifted, or the video shows only "
                         f"a part of the match{hint}")
    result = scout_check.compare(scouted, rallies, offset_ms)
    suggested = None if shift.suggested_offset_ms is None else scout_check.compare(scouted, rallies, shift.suggested_offset_ms)
    # Beside a given offset stands what the file says without it, so that nobody has to take the better of the two on trust.
    without = without_reason = None
    if offset_ms:
        without_reason = _outside_the_video(scouted, 0, duration_ms)
        without = None if without_reason else scout_check.compare(scouted, rallies)
    if args.out is not None:
        # Written before anything is printed: a refused file leaves no report that looks complete.
        with open(args.out, "x", encoding="utf-8", newline="") as handle:
            writer = csv.writer(handle)
            writer.writerow(scout_check.COLUMNS)
            writer.writerows(result.csv_rows())

    if args.json:
        print(json.dumps({
            "scout": {"rallies": len(scouted.rallies), "pointsWithoutRally": scouted.points_without_rally,
                      "cameraLines": scouted.camera_lines,
                      "warnings": [{"line": finding.line, "text": finding.text} for finding in scouted.findings]},
            "prediction": prediction,
            "videoDurationMs": duration_ms,
            "videoEndNotCompared": no_end,
            "offsetMs": offset_ms,
            "withoutOffset": None if without is None else without.summary(),
            "withoutOffsetNotCompared": without_reason if offset_ms else "no offset was given",
            **result.to_dict(),
            "shift": {**shift.to_dict(), "withSuggestion": None if suggested is None else suggested.summary(),
                      "applied": None if suggested is None else False, "caution": None if suggested is None else _shift_caution(shift)},
            "ralliesFile": None if args.out is None else str(args.out),
            "inputs": {"scout": scout_digest, "pred": pred_digest},
        }, indent=2))
        return EXIT_OK if result.agrees else EXIT_FOUND

    print("Check against a Data Volley scout file")
    print(f"scout file: {len(scouted.rallies)} rallies in {len(scouted.sets)} set(s) "
          f"({', '.join(f'{entry.home}-{entry.away}' for entry in scouted.sets)}); HOME is the team that the file marks with *")
    print("  the file names no video id, so this command can not tell whether it belongs to this video")
    if scouted.camera_lines:
        print(f"  it holds the path of {scouted.camera_lines} video(s), which is not shown because a path can carry names")
    if scouted.points_without_rally:
        print(f"  {scouted.points_without_rally} point(s) of the score have no rally in the file")
    if scouted.findings:
        print(f"  warnings: {len(scouted.findings)}")
        for finding in scouted.findings[:MAX_PRINTED_WARNINGS]:
            print(f"    line {finding.line}: {finding.text}")
        if len(scouted.findings) > MAX_PRINTED_WARNINGS:
            print(f"    and {len(scouted.findings) - MAX_PRINTED_WARNINGS} more, all of them in the output of --json")
    _print_prediction(prediction)
    if no_end is not None:
        print(f"  {no_end}")
    if not offset_ms:
        print("offset: 0 ms, the times are used as the file gives them")
    else:
        print(f"offset: {offset_ms} ms, given on the command line and added to every time of the file")
        print("  it counts only when a person measured it at a serve in the video; an offset that was chosen because it agrees "
              "best proves nothing")
        print("  without it: " + (f"not compared, {without_reason}" if without is None else _scout_summary(without)))
    _print_scout_comparison(result)
    _print_shift(shift, result, suggested)
    if args.out is not None:
        print(f"wrote {args.out}")

    checks = result.checks()
    differing = [name for name, agrees in checks.items() if not agrees]
    print(f"result: {len(differing)} of the {len(checks)} comparisons that could be made differ: {', '.join(differing)}"
          if differing else f"result: no difference in the {len(checks)} comparison(s) that could be made")
    never = [name for name in ("starts", "ends", "winners", "servers") if name not in checks]
    if never:
        print(f"never compared: {', '.join(never)}")
    print("No agreement here proves that a rally ends in the right place. 'evaluate' checks that against gold labels.")
    return EXIT_OK if result.agrees else EXIT_FOUND


def _outside_the_video(scouted: scout.Scout, offset_ms: int, duration_ms: int | None) -> str | None:
    """Why an offset can not be right, or None. Rallies outside the video would only look like missed ones."""
    before, after = scout_check.outside_video(scouted, offset_ms, duration_ms)
    places = ([f"{before} of its {len(scouted.rallies)} rallies start before the video"] if before else []) + (
        [f"{after} of its {len(scouted.rallies)} rallies are played after the end of the video ({duration_ms} ms)"] if after else [])
    return f"with an offset of {offset_ms} ms " + " and ".join(places) if places else None


def _scout_summary(result: scout_check.Comparison) -> str:
    counts = result.summary()
    limit = scout_check.START_LIMITS_MS[-1]
    return (f"found {counts['found']}, missed {counts['missed']}, joined {counts['joined']}, split {counts['split']}, extra "
            f"{counts['extra']}; {counts[f'startsWithin{limit}Ms']} of the found ones start within {limit} ms")


def _print_scout_comparison(result: scout_check.Comparison) -> None:
    document = result.to_dict()

    def line(title: str, counts: dict[str, Any]) -> None:
        median = counts["medianStartErrorMs"]
        print(f"{title}: rallies {counts['rallies']}, found {counts['found']}, missed {counts['missed']}, joined {counts['joined']}, "
              f"split {counts['split']}, " + (f"unclear {counts['unclear']}, " if counts["unclear"] else "")
              + (f"not compared {counts['notCompared']}, " if counts["notCompared"] else "")
              + f"extra {counts['extra']}; median start error " + ("not available" if median is None else f"{median:+.0f} ms"))

    for entry in document["sets"]:
        line(f"set {entry['set']}, {entry['home']}-{entry['away']}", entry)
    total, predictions, outside = document["total"], document["predictions"], document["predictions"]["extraOutsideSets"]
    line("whole file", total)
    print(f"predictions: {predictions['counted']}, of which {predictions['found']} found a rally")
    if total["joined"]:
        print(f"  joined: {predictions['joined']} prediction(s) run over {total['joined']} rallies")
    if predictions["split"]:
        pieces, joined = predictions["splitRallies"], predictions["splitRalliesAlsoJoined"]
        print(f"  split: {predictions['split']} predictions are pieces of {pieces} rall{'y' if pieces == 1 else 'ies'}"
              + (f", {joined} of them joined with another one as well" if joined else ""))
    if predictions["extra"]:
        inside = predictions["extra"] - sum(outside.values())
        print(f"  extra: {predictions['extra']} touch no rally: {inside} inside the sets, {outside[scout_check.BEFORE]} before the first "
              f"serve, {outside[scout_check.BETWEEN]} between the sets, {outside[scout_check.AFTER]} after the last point")
        if predictions["extraAfterLastContact"]:
            print(f"    {predictions['extraAfterLastContact']} of them start after the last contact of a rally and before its point was written")
    if predictions["unclear"]:
        print(f"  unclear: {predictions['unclear']} lie where the file does not tell what was played, and are not counted as wrong")
    if total["notCompared"]:
        print(f"not compared: {total['notCompared']} rallies, because the file does not tell when they started; the warnings name the lines")
    if total["unclear"]:
        print(f"unclear rallies: {total['unclear']} have no prediction that starts within {scout_check.START_LIMITS_MS[-1]} ms of their serve. One lies "
              "where they may still have been played, and the file does not tell whether it found them late or follows them")

    start, ends, found = document["startError"], document["ends"], total["found"]
    if not found:
        print("start error: not available, no rally was found")
    else:
        within = ", ".join(f"within {limit} ms {start[f'within{limit}Ms']}/{found}" for limit in scout_check.START_LIMITS_MS)
        print(f"start error over {found} found rallies: median {_number(start['medianAbsMs'], 0)} ms, "
              f"p90 {_number(start['p90AbsMs'], 0)} ms; {within}")
        print(f"  the file gives whole seconds, so up to {start['fileResolutionMs']} ms of each error can come from the file")
        print("ends: no error is given, because the file does not hold the end of a rally. "
              f"Of the {found} found ones {ends['beforeLastContact']} end before the last contact and {ends['afterPointWritten']} after "
              f"the point was written; for the other {ends['between'] + ends['pointTimeUnknown'] + ends['lastContactUnknown']} the file can not tell")
        if ends["beforeLastContact"] or ends["afterPointWritten"]:
            print(f"  of the ends that are proven wrong, {ends['beyondTolerance']} are off by more than {ends['toleranceMs']} ms, and only those "
                  "count as a difference")
    for name in ("winners", "servers"):
        _print_sides(name, document[name])


def _print_sides(name: str, sides: dict[str, Any]) -> None:
    if sides["notCompared"] is not None:
        print(f"{name}: not compared, {sides['notCompared']}")
        return
    shares = [(source, sides[key]) for source, key in (("a person", "fromPerson"), ("the analyzer", "fromAnalyzer")) if sides[key] is not None]
    left_out = [f"{count} {why}" for count, why in ((sides["notPredicted"], f"without a predicted {name[:-1]}"),
                                                    (sides["inDoubtInScoutFile"], "in doubt in the scout file")) if count]
    print(f"{name} of the found rallies: "
          + ", ".join(f"{share['agree']}/{share['compared']} from {source}" for source, share in shares) + " are those of the file"
          + (f"; not compared: {', '.join(left_out)}" if left_out else ""))
    if any(2 * share["agree"] < share["compared"] for _, share in shares):
        print("  more differ than agree: check that HOME is the same team in both files")


def _shift_caution(shift: scout_check.Shift) -> str:
    """What a suggested offset does not prove."""
    later = shift.suggested_offset_ms - shift.offset_ms
    return ("it was not applied. "
            + (f"An analysis that starts every rally {abs(later)} ms {'late' if later > 0 else 'early'} looks the same as a shifted file. "
               if abs(later) <= scout_check.FAR_MS else "")
            + "Look up one serve early in the video and one near the end, and give the offset only if both show it")


def _print_shift(shift: scout_check.Shift, result: scout_check.Comparison, suggested: scout_check.Comparison | None) -> None:
    def names(sets: Sequence[int]) -> str:
        return ", ".join(map(str, sets))

    limit, far = scout_check.START_LIMITS_MS[-1], scout_check.FAR_MS
    print(f"offset check: at {shift.offset_ms} ms {shift.fits} of {shift.serves} serves have a prediction that starts within {limit} ms")
    if 0 < len(shift.sets_against_offset) < len(result.scout.sets):
        print(f"  less than half of the serves of set(s) {names(shift.sets_against_offset)} do: the video may have been cut inside the match, or the "
              "analysis found little there")
    if suggested is None:
        print(f"  the best offset more than {far} ms away from it fits {shift.fits_elsewhere}, so "
              + ("this one is no chance hit, and no other single offset fits the whole file better" if shift.stands_out else
                 "no offset stands out, and the starts do not show that the two files belong together: a file of another match, a video "
                 "that was cut inside the match and an analysis with too few good starts all look like this"))
        return
    print(f"  the start errors point to a constant shift: --offset-ms {shift.suggested_offset_ms} fits {shift.suggested_fits}, and the best offset more "
          f"than {far} ms away from it {shift.fits_elsewhere}")
    if shift.sets_against:
        print(f"  less than half of the serves of set(s) {names(shift.sets_against)} follow it, so it is not one shift "
              "for the whole file: the video may have been cut")
    print(f"  now: {_scout_summary(result)}")
    print(f"  with it: {_scout_summary(suggested)}")
    print(f"  {_shift_caution(shift)}")
