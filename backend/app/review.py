"""Rallies, review cards, decisions and the report route (docs/API_V1.md, 4, 5 and 7).

A decision is the only thing that writes a rally's status, winner, terminal action or scorer.
The model's proposal stays in its own columns and never moves into those fields by itself.
"""
from __future__ import annotations

import json
from typing import Any, Literal

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field

from . import access, report
from .access import READ, REVIEW
from .analyzers.base import AWAY, HOME
from .analyzers.demo import MOCK_DATA
from .db import new_id, utc_now
from .errors import fail
from .jobs import (
    COMPLETE, LIST_STATES, NEEDS_REVIEW, analyzer_payload, failure_payload, find_job, is_mock, job_payload,
    knows_lists_by_hand, list_confirmed, proposed_count,
)

RALLY_WINNER = "RALLY_WINNER"
# The one operation in rally_corrections that changes no interval (corrections.py writes it).
CONFIRM_LIST = "CONFIRM_LIST"
TERMINAL_ACTION = "TERMINAL_ACTION"
SCORER = "SCORER"
SCORING_ACTIONS = ("ATTACK", "BLOCK", "ACE")

# question type -> (scope, options). The order of the keys is the order of the cards of one rally.
QUESTIONS: dict[str, tuple[str, tuple[str, ...]]] = {
    RALLY_WINNER: ("SCORE", (HOME, AWAY, "NOT_A_RALLY", "UNSURE")),
    TERMINAL_ACTION: ("DETAIL", (*SCORING_ACTIONS, "OPPONENT_ERROR", "UNSURE")),
    SCORER: ("DETAIL", (*(f"JERSEY:{number}" for number in range(1, 100)), "UNKNOWN_PLAYER")),
}
QUESTION_ORDER = tuple(QUESTIONS)
RALLY_STATUS = {HOME: "VERIFIED", AWAY: "VERIFIED", "NOT_A_RALLY": "REJECTED", "UNSURE": "UNRESOLVED", None: "PROPOSED"}

CARD_QUERY = (
    "SELECT c.id, c.job_id, c.rally_id, c.question_type, c.status, c.answer, c.version,"
    " r.sequence, r.clip_start_ms, r.clip_end_ms, r.proposed_winner, r.uncertainty_json"
    " FROM review_cards c JOIN rallies r ON r.id=c.rally_id"
)


class DecisionInput(BaseModel):
    # Unbounded on purpose: any string that is not an option must reach INVALID_SELECTION.
    selection: str
    expectedVersion: int = Field(ge=1, strict=True)
    idempotencyKey: str | None = Field(default=None, min_length=1, max_length=128)


class ReopenInput(BaseModel):
    expectedVersion: int = Field(ge=1, strict=True)


def rally_payload(rally, after: dict[str, int] | None) -> dict[str, Any]:
    scorer = None
    if rally["scorer_jersey"] is not None:
        scorer = {"side": rally["winner"], "jersey": rally["scorer_jersey"]}
    return {
        "id": rally["id"], "sequence": rally["sequence"], "startMs": rally["start_ms"], "endMs": rally["end_ms"],
        # A rally without a proposal behind it was made by the user: added, or cut off by a split.
        "origin": "ANALYZER" if rally["proposal_id"] else "USER",
        "status": rally["status"], "proposedWinner": rally["proposed_winner"], "confidence": rally["confidence"],
        "winner": rally["winner"], "terminalAction": rally["terminal_action"], "scorer": scorer,
        "uncertaintyReasons": json.loads(rally["uncertainty_json"]),
        "scoreAfter": after,
    }


def match_rules(db, match_id: str) -> report.MatchRules:
    """The rule the sets of a match are counted with, read in the caller's transaction."""
    return report.MatchRules.of(db.execute(
        "SELECT sets_to_win, set_target, deciding_set_target FROM matches WHERE id=?", (match_id,)).fetchone())


def scored_rallies(db, job) -> tuple[list[dict[str, Any]], list[dict[str, Any]], report.MatchRules]:
    """Every rally of a job in match order, each with the score after it where the count reaches it,
    the parts of that count (matches and the sets after the last one), and the rule of the match
    it was counted with."""
    rules = match_rules(db, job["match_id"])
    rallies = db.execute("SELECT * FROM rallies WHERE job_id=? ORDER BY sequence", (job["id"],)).fetchall()
    parts, after = report.running_score([dict(rally) for rally in rallies], rules=rules)
    return [rally_payload(rally, after.get(rally["sequence"])) for rally in rallies], parts, rules


def rally_payloads(db, job) -> list[dict[str, Any]]:
    return scored_rallies(db, job)[0]


def card_payload(card, mock: bool) -> dict[str, Any]:
    scope, options = QUESTIONS[card["question_type"]]
    if card["question_type"] == RALLY_WINNER:
        suggested = card["proposed_winner"] if card["proposed_winner"] in (HOME, AWAY) else None
        reasons = json.loads(card["uncertainty_json"])
    else:
        # No model proposes an action or a scorer. The clip of a mock job is still invented.
        suggested = None
        reasons = [MOCK_DATA] if mock else []
    return {
        "id": card["id"], "rallyId": card["rally_id"], "rallySequence": card["sequence"],
        "questionType": card["question_type"], "scope": scope,
        "clipStartMs": card["clip_start_ms"], "clipEndMs": card["clip_end_ms"],
        "suggestedValue": suggested, "uncertaintyReasons": reasons,
        "options": list(options),
        "status": card["status"], "answer": card["answer"], "version": card["version"],
    }


def find_card(db, card_id: str):
    card = db.execute(CARD_QUERY + " WHERE c.id=?", (card_id,)).fetchone()
    if not card:
        fail("CARD_NOT_FOUND", "Review card does not exist", 404)
    return card


def _check_version(card, expected: int) -> None:
    if card["version"] != expected:
        fail("REVIEW_STALE_VERSION", "The card changed since it was read; fetch it again", 409, currentVersion=card["version"])


def _audit(db, card, action: str, new_value: str | None, decision_id: str | None = None,
           idempotency_key: str | None = None, response: dict[str, Any] | None = None,
           correction_id: str | None = None) -> None:
    db.execute(
        "INSERT INTO review_decisions(id, job_id, rally_id, card_id, question_type, action, previous_value, new_value,"
        " idempotency_key, response_json, created_at, correction_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
        (decision_id or new_id(), card["job_id"], card["rally_id"], card["id"], card["question_type"], action,
         card["answer"], new_value, idempotency_key, json.dumps(response) if response else None, utc_now(), correction_id),
    )


def _drop_cards(db, rally_id: str, question_types: tuple[str, ...], correction_id: str | None = None) -> None:
    """Remove cards whose question no longer applies. Their history stays in the audit table."""
    for question_type in question_types:
        card = db.execute(
            "SELECT * FROM review_cards WHERE rally_id=? AND question_type=?", (rally_id, question_type)
        ).fetchone()
        if card is None:
            continue
        if card["answer"] is not None:
            _audit(db, card, "REMOVED", None, correction_id=correction_id)
        db.execute("DELETE FROM review_cards WHERE id=?", (card["id"],))


def _add_card(db, card, question_type: str) -> None:
    # OR IGNORE: a card that already exists keeps its answer and its version.
    db.execute(
        "INSERT OR IGNORE INTO review_cards(id, job_id, rally_id, question_type) VALUES(?,?,?,?)",
        (new_id(), card["job_id"], card["rally_id"], question_type),
    )


def _set_answer(db, card, selection: str | None, correction_id: str | None = None) -> None:
    """Write an answer (None reopens the card) and keep the rally and its dependent cards consistent.

    `correction_id` marks the audit rows of answers that go away because of a rally correction.
    """
    rally_id = card["rally_id"]
    if card["question_type"] == RALLY_WINNER:
        winner = selection if selection in (HOME, AWAY) else None
        previous = card["answer"] if card["answer"] in (HOME, AWAY) else None
        db.execute("UPDATE rallies SET status=?, winner=? WHERE id=?", (RALLY_STATUS[selection], winner, rally_id))
        if winner != previous:
            # An action and a scorer describe a point of one side; they say nothing once that side changes.
            _drop_cards(db, rally_id, (TERMINAL_ACTION, SCORER), correction_id)
            db.execute("UPDATE rallies SET terminal_action=NULL, scorer_jersey=NULL WHERE id=?", (rally_id,))
            if winner is not None:
                _add_card(db, card, TERMINAL_ACTION)
    elif card["question_type"] == TERMINAL_ACTION:
        action = selection if selection in (*SCORING_ACTIONS, "OPPONENT_ERROR") else None
        db.execute("UPDATE rallies SET terminal_action=? WHERE id=?", (action, rally_id))
        if action in SCORING_ACTIONS:
            _add_card(db, card, SCORER)
        else:
            # An opponent error has no scorer on the winning side, and an unknown action can not have one yet.
            _drop_cards(db, rally_id, (SCORER,), correction_id)
            db.execute("UPDATE rallies SET scorer_jersey=NULL WHERE id=?", (rally_id,))
    else:
        jersey = int(selection.removeprefix("JERSEY:")) if selection and selection.startswith("JERSEY:") else None
        db.execute("UPDATE rallies SET scorer_jersey=? WHERE id=?", (jersey, rally_id))
    db.execute(
        "UPDATE review_cards SET status=?, answer=?, version=version+1 WHERE id=?",
        ("ANSWERED" if selection is not None else "OPEN", selection, card["id"]),
    )


def _change(db, card, selection: str | None, action: str, idempotency_key: str | None) -> dict[str, Any]:
    decision_id = new_id()
    _set_answer(db, card, selection)
    still_open = db.execute(
        "SELECT COUNT(*) FROM review_cards WHERE job_id=? AND question_type=? AND status='OPEN'", (card["job_id"], RALLY_WINNER)
    ).fetchone()[0]
    # Cards exist only on jobs with a rally list, so the job is in one of these two states.
    # A winner decides which rallies count and for whom, so it moves the rally list on: a list the
    # user confirmed earlier is no longer the list that was confirmed. An action or a scorer is not.
    db.execute(
        "UPDATE analysis_jobs SET revision=revision+1, rally_list_version=rally_list_version+?, state=? WHERE id=?",
        (int(card["question_type"] == RALLY_WINNER), NEEDS_REVIEW if still_open else COMPLETE, card["job_id"]),
    )
    job = find_job(db, card["job_id"])
    response = {
        "decisionId": decision_id,
        "card": card_payload(find_card(db, card["id"]), is_mock(job)),
        "job": job_payload(db, job),
        "reportRevision": job["revision"],
    }
    # The stored response is what a retry with the same idempotency key gets back.
    _audit(db, card, action, selection, decision_id, idempotency_key, response if idempotency_key else None)
    return response


def router(connect, current_user) -> APIRouter:
    api = APIRouter()

    @api.get("/v1/analyses/{job_id}/rallies")
    def list_rallies(job_id: str, caller=Depends(current_user)):
        with connect() as db:
            access.require(db, caller, "job", job_id, READ)
            job = find_job(db, job_id)
            media = db.execute("SELECT media_json FROM videos WHERE id=?", (job["video_id"],)).fetchone()
            rallies, parts, rules = scored_rallies(db, job)
            return {
                "rallies": rallies,
                "rallyListVersion": job["rally_list_version"], "listConfirmed": list_confirmed(job),
                # The bound of every interval a correction may name.
                "videoDurationMs": int(json.loads(media["media_json"])["durationMs"]),
                # The matches and set scores of this version of the list: what the user compares with
                # the match before confirming. The report counts the same parts.
                "matches": parts,
                # The rule those sets were counted with, read in the same transaction.
                "rules": rules.payload(),
            }

    @api.get("/v1/analyses/{job_id}/review-cards")
    def list_cards(job_id: str, scope: Literal["SCORE", "DETAIL", "ALL"] = "SCORE", caller=Depends(current_user)):
        with connect() as db:
            access.require(db, caller, "job", job_id, READ)
            job = find_job(db, job_id)
            rows = db.execute(CARD_QUERY + " WHERE c.job_id=?", (job_id,)).fetchall()
        cards = [card_payload(row, is_mock(job)) for row in rows]
        cards = [card for card in cards if scope in ("ALL", card["scope"])]
        cards.sort(key=lambda card: (card["rallySequence"], QUESTION_ORDER.index(card["questionType"])))
        answered = sum(card["status"] == "ANSWERED" for card in cards)
        return {"cards": cards, "position": {"answered": answered, "total": len(cards)}}

    @api.post("/v1/review-cards/{card_id}/decisions")
    def decide(card_id: str, payload: DecisionInput, caller=Depends(current_user)):
        with connect(write=True) as db:
            access.session_user(db, caller)
            if payload.idempotencyKey is not None:
                # Looked up before the card: a later decision may have removed the card or moved its version.
                earlier = db.execute(
                    "SELECT job_id, response_json FROM review_decisions WHERE idempotency_key=? ORDER BY rowid LIMIT 1",
                    (payload.idempotencyKey,),
                ).fetchone()
                if earlier:
                    # The stored row decides who may see its answer, whatever card the request names:
                    # keys are server-wide, so a key another account used answers 403. A decision row
                    # always has its job, because the rows go only with their job.
                    access.require(db, caller, "job", earlier["job_id"], REVIEW)
                    stored = json.loads(earlier["response_json"])
                    answered = stored["card"]
                    # A decision moves its card exactly one version on, so the stored answer also tells
                    # which version its request expected.
                    if (answered["id"], answered["answer"], answered["version"] - 1) != (
                            card_id, payload.selection, payload.expectedVersion):
                        # Replaying the old answer here would report a decision as stored that never was.
                        fail("IDEMPOTENCY_KEY_REUSED", "This idempotency key already belongs to another decision", 409)
                    return stored
            # Before the version and selection checks: a stranger must not learn the card's version.
            access.require(db, caller, "card", card_id, REVIEW)
            card = find_card(db, card_id)
            _check_version(card, payload.expectedVersion)
            if payload.selection not in QUESTIONS[card["question_type"]][1]:
                fail("INVALID_SELECTION", "Selection is not one of the options of this card", 422)
            if card["answer"] == payload.selection:
                # Nothing to decide: the card already holds this answer. No version moves and nothing is
                # recorded, so a tap on the answer that is already there does not undo a confirmed list.
                job = find_job(db, card["job_id"])
                return {"decisionId": None, "card": card_payload(card, is_mock(job)), "job": job_payload(db, job),
                        "reportRevision": job["revision"]}
            return _change(db, card, payload.selection, "DECISION", payload.idempotencyKey)

    @api.post("/v1/review-cards/{card_id}/reopen")
    def reopen(card_id: str, payload: ReopenInput, caller=Depends(current_user)):
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "card", card_id, REVIEW)
            card = find_card(db, card_id)
            _check_version(card, payload.expectedVersion)
            if card["status"] == "OPEN":
                # Nothing to undo: no version bump, no revision bump and no audit row.
                job = find_job(db, card["job_id"])
                return {"card": card_payload(card, is_mock(job)), "job": job_payload(db, job), "reportRevision": job["revision"]}
            response = _change(db, card, None, "REOPEN", None)
            # The reopen is recorded in the audit table, but the contract returns no decisionId for it.
            del response["decisionId"]
            return response

    @api.get("/v1/matches/{match_id}/report")
    def match_report(match_id: str, caller=Depends(current_user), by_hand_known: bool = Depends(knows_lists_by_hand)):
        with connect() as db:
            # REPORT_NOT_AVAILABLE below goes to the owner only.
            match = access.require(db, caller, "match", match_id, READ)
            # Read with the rallies: a rule changed after this transaction belongs to the next report.
            rules = report.MatchRules.of(match)
            # A newer job that is still running, failed or was cancelled does not hide an earlier result.
            # A list that a person made on a failed run is a result only for a reader that can say so.
            job = db.execute(
                "SELECT * FROM analysis_jobs WHERE match_id=? AND state IN (?,?) AND (? OR failure_code IS NULL)"
                " ORDER BY rowid DESC LIMIT 1", (match_id, *LIST_STATES, by_hand_known),
            ).fetchone()
            if not job:
                fail("REPORT_NOT_AVAILABLE", "No analysis of this match has produced rallies yet", 404)
            rallies = [
                dict(rally) for rally in db.execute(
                    "SELECT sequence, status, proposed_winner, winner, terminal_action, scorer_jersey,"
                    " proposal_id IS NULL AS user_created FROM rallies WHERE job_id=? ORDER BY sequence", (job["id"],))
            ]
            proposed = proposed_count(db, job)
            # A confirmation is recorded with the corrections, and it is the one record that changes no interval.
            corrections = db.execute("SELECT COUNT(*) FROM rally_corrections WHERE job_id=? AND operation != ?",
                                     (job["id"], CONFIRM_LIST)).fetchone()[0]
        confirmed = list_confirmed(job)
        return {
            "matchId": match_id, "jobId": job["id"], "revision": job["revision"],
            "analyzer": analyzer_payload(job), "mock": is_mock(job),
            # Set when the run of that analyzer failed. A person made every rally of the list then.
            "failure": failure_payload(job),
            # `corrections`: how many times the user added, moved, split or merged. Above zero, the
            # intervals of this report are no longer the analyzer's alone.
            "rallyList": {"confirmed": confirmed, "confirmedAt": job["list_confirmed_at"] if confirmed else None,
                          "corrections": corrections},
            # No analyzer finds every rally, whatever its kind. The list is complete only by the
            # user's own confirmation, and the invented intervals of a demo job can not be confirmed.
            **report.build_report(rallies, rules=rules, rallies_may_be_missing=is_mock(job) or not confirmed, proposed=proposed),
        }

    return api
