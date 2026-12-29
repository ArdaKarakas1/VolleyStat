"""A rally list that a person makes on a run that failed (docs/API_V1.md, sections 3 and 9; ADR-0124).

The runs fail because a scripted analyzer is told to. The times, the decisions and the scores are
made up by the tests and describe no real match.
"""
import pytest
from fastapi.testclient import TestClient

from app import jobs
from app.analyzers.base import MOCK, AnalyzerError, AnalyzerInfo
from tests.helpers import (
    NO_SESSION, SPANS as SHORT_SPANS, STRANGER, As, BlockingAnalyzer, ScriptedAnalyzer, as_account, card_of, cards, decide, execute,
    one_match, proposals, ready_video, request_job, rows, run_pending, serve, wait_for_state,
)
from tests.test_api import create_match
from tests.test_corrections import (
    add, answer, answer_all, audit, code, confirm, corrections, job_of, listing, merge_previous, move, rally, report_of,
    spans, split, version,
)
from tests.test_media import store

# How an app names itself. Only an app that does so is told of a list made by hand.
APP = {"X-VolleyStat-App": "0.11.0"}
VIDEO_MS = 60_000
NOTHING_FOUND = {"code": "NO_RALLIES_FOUND", "message": "The analyzer found no rally in this video"}


def minute(client, make_clip, match_id=None):
    video = store(client, make_clip("minute.mp4", size="320x180", seconds=60), match_id=match_id)
    assert video["status"] == "READY"
    return video


def ended_job(client, video_id, state="FAILED"):
    """Ask for an analysis of the video, let the run end and return the job."""
    job_id = request_job(client, video_id)["id"]
    assert run_pending(client) == 1
    job = job_of(client, job_id)
    assert job["state"] == state, job
    return job


def stored_file(storage, video_id):
    return storage / rows(storage, "SELECT storage_key FROM videos WHERE id=?", video_id)[0]["storage_key"]


def latest(client, video_id):
    return client.get(f"/v1/videos/{video_id}/analyses/latest").json()


def error(response):
    return response.status_code, code(response), response.json()["error"]["details"]


def older_app(client):
    """The same account and server on an app that does not name itself: 0.10.2 and every app before it."""
    return TestClient(client.app, headers={"Authorization": client.headers["Authorization"]})


@pytest.fixture
def failed(storage, make_clip):
    """A client that names its app, a video whose only run found no rally, the id of that job, and the storage folder."""
    with serve(storage, ScriptedAnalyzer(result=[])) as client:
        client.headers.update(APP)
        video = minute(client, make_clip)
        yield client, video, ended_job(client, video["id"])["id"], storage


# --- the first rally ------------------------------------------------------------------------


def test_a_person_starts_the_list_of_a_run_that_found_nothing(failed):
    client, video, job_id, storage = failed
    before = job_of(client, job_id)
    assert (before["state"], before["canAddRallies"], before["rallyListVersion"]) == ("FAILED", True, 0)
    assert (spans(client, job_id), listing(client, job_id)["videoDurationMs"]) == ([], VIDEO_MS)

    response = add(client, job_id, 10_000, 18_000)
    assert response.status_code == 201, response.text
    answered = response.json()
    assert (answered["reportRevision"], answered["removed"]) == (1, [])
    assert [(item["sequence"], item["startMs"], item["endMs"], item["origin"], item["status"], item["proposedWinner"], item["confidence"])
            for item in answered["affected"]] == [(1, 10_000, 18_000, "USER", "PROPOSED", "UNKNOWN", None)]
    # The run ended when it ended, and its failure still says that no analyzer found this rally.
    after = answered["job"]
    assert after == job_of(client, job_id) == latest(client, video["id"])
    assert {key: after[key] for key in ("state", "failure", "finishedAt", "stage", "progress", "mock", "listConfirmed")} == {
        "state": "NEEDS_REVIEW", "failure": NOTHING_FOUND, "finishedAt": before["finishedAt"], "stage": None, "progress": None,
        "mock": False, "listConfirmed": False}
    assert (after["rallyListVersion"], after["canAddRallies"], after["analyzer"]) == (1, True, before["analyzer"])
    assert after["counts"] == {"rallies": 1, "proposed": None, "reviewOpen": 1, "reviewTotal": 1}

    card, = cards(client, job_id)
    assert (card["questionType"], card["status"], card["suggestedValue"], card["uncertaintyReasons"]) == ("RALLY_WINNER", "OPEN", None, [])
    assert (card["clipStartMs"], card["clipEndMs"]) == (12_000, 20_000)
    record, = corrections(storage)
    assert (record["operation"], record["job_id"], record["list_version_after"], record["before_json"]) == ("ADD", job_id, 1, "[]")
    assert rows(storage, "SELECT 1 FROM rally_proposals") == []


@pytest.mark.parametrize("why", jobs.FAILURE_CODES)
def test_every_failure_leaves_the_way_open(storage, make_clip, why):
    """The code says why the analyzer stopped. Whether a person can follow the match in the video is another matter."""
    with serve(storage, ScriptedAnalyzer(error=AnalyzerError(why, "The run stopped"))) as client:
        client.headers.update(APP)
        job_id = ended_job(client, minute(client, make_clip)["id"])["id"]
        assert job_of(client, job_id)["canAddRallies"] is True
        job = add(client, job_id, 10_000, 18_000).json()["job"]
        assert (job["state"], job["failure"]) == ("NEEDS_REVIEW", {"code": why, "message": "The run stopped"})


def test_a_refused_first_rally_leaves_the_failed_job_as_it_was(failed):
    client, _, job_id, storage = failed
    before = job_of(client, job_id)
    for start, end in ((5_000, 5_000), (-1, 5_000), (50_000, VIDEO_MS + 1)):
        assert error(add(client, job_id, start, end)) == (422, "INVALID_INTERVAL", {"videoDurationMs": VIDEO_MS})
    assert error(add(client, job_id, 1_000, 5_000, expected=1)) == (409, "RALLY_LIST_STALE", {"currentListVersion": 0})
    assert job_of(client, job_id) == before and corrections(storage) == []


def test_a_first_rally_that_fails_half_way_leaves_the_job_failed(failed, monkeypatch):
    client, _, job_id, storage = failed
    before = job_of(client, job_id)

    def broken(*args, **kwargs):
        raise RuntimeError("the disk is full")

    # The rally and its card are written by now, and the job is not in its new state yet.
    monkeypatch.setattr("app.corrections._renumber", broken)
    with pytest.raises(RuntimeError):
        add(client, job_id, 10_000, 18_000)
    monkeypatch.undo()
    assert job_of(client, job_id) == before
    assert (spans(client, job_id), cards(client, job_id), corrections(storage)) == ([], [], [])


def test_two_phones_that_start_the_list_at_once_start_one_list(failed):
    client, _, job_id, _ = failed
    assert add(client, job_id, 10_000, 18_000, expected=0).status_code == 201
    # The second phone saw the empty list, and so did the repeat of a request whose answer was lost.
    for start, end in ((10_000, 18_000), (30_000, 35_000)):
        assert error(add(client, job_id, start, end, expected=0)) == (409, "RALLY_LIST_STALE", {"currentListVersion": 1})
    assert spans(client, job_id) == [(10_000, 18_000)]


def test_only_a_first_rally_opens_a_failed_job(failed):
    client, _, job_id, _ = failed
    # There is no rally to move, split or merge, and an empty list is not a match that somebody checked.
    assert error(confirm(client, job_id)) == (409, "JOB_NOT_REVIEWABLE", {"state": "FAILED"})
    assert job_of(client, job_id)["state"] == "FAILED"


def test_a_job_whose_run_has_not_ended_or_was_cancelled_takes_no_rally(storage, make_clip):
    analyzer = ScriptedAnalyzer(result=[])
    with serve(storage, analyzer) as client:
        client.headers.update(APP)
        video = minute(client, make_clip)
        job_id = request_job(client, video["id"])["id"]
        for state in ("QUEUED", "PROCESSING", "CANCELLED"):
            execute(storage, "UPDATE analysis_jobs SET state=? WHERE id=?", state, job_id)
            job = job_of(client, job_id)
            assert (job["state"], job["canAddRallies"], job["counts"]["proposed"]) == (state, False, 0)
            assert error(add(client, job_id, 10_000, 18_000, expected=0)) == (409, "JOB_NOT_REVIEWABLE", {"state": state})
        assert corrections(storage) == []


def test_a_stranger_learns_nothing_about_a_failed_job(failed):
    client, _, job_id, storage = failed
    before = job_of(client, job_id)
    request = {"json": {"startMs": 1_000, "endMs": 5_000, "expectedListVersion": 0}}
    stranger = as_account(client, storage, STRANGER)
    assert error(stranger.post(f"/v1/analyses/{job_id}/rallies", **request)) == (403, "NOT_A_MEMBER", {})
    assert error(As(client, NO_SESSION).post(f"/v1/analyses/{job_id}/rallies", **request))[:2] == (401, "AUTH_REQUIRED")
    assert job_of(client, job_id) == before


# --- the work on a list made by hand ----------------------------------------------------------


def test_a_match_marked_by_hand_ends_in_a_measured_report(failed):
    client, _, job_id, _ = failed
    for start, end in ((40_000, 45_000), (10_000, 18_000), (25_000, 33_000)):
        assert add(client, job_id, start, end).status_code == 201
    assert [(item["sequence"], item["startMs"], item["origin"]) for item in listing(client, job_id)["rallies"]] == [
        (1, 10_000, "USER"), (2, 25_000, "USER"), (3, 40_000, "USER")]
    draft = report_of(client, job_id)
    assert draft["rallies"] == {"proposed": None, "total": 3, "userCreated": 3, "verified": 0, "rejected": 0, "unresolved": 0, "open": 3}
    assert (draft["jobId"], draft["failure"], draft["mock"], draft["rallyList"]["corrections"]) == (job_id, NOTHING_FOUND, False, 3)
    # Nobody has named a winner, so there is no count and no 0.
    assert (draft["teams"]["home"]["points"], draft["score"]["status"]) == ({"value": None, "status": "UNKNOWN"}, "UNKNOWN")

    answer(client, job_id, 1, "HOME", "ATTACK", "JERSEY:7")
    answer(client, job_id, 2, "AWAY")
    assert job_of(client, job_id)["state"] == "NEEDS_REVIEW"
    answer(client, job_id, 3, "HOME")
    assert job_of(client, job_id)["state"] == "COMPLETE"
    assert report_of(client, job_id)["ralliesMayBeMissing"] is True

    confirmed = confirm(client, job_id)
    assert confirmed.status_code == 200 and confirmed.json()["job"]["listConfirmed"] is True
    report = report_of(client, job_id)
    assert (report["score"]["status"], one_match(report["score"])["sets"]) == ("MEASURED", [{"number": 1, "home": 2, "away": 1, "complete": False}])
    assert (report["ralliesMayBeMissing"], report["verificationStatus"]) == (False, "VERIFIED")
    assert report["players"] == [{"side": "HOME", "jersey": 7, "points": 1, "attackPoints": 1, "blockPoints": 0, "aces": 0}]
    # A confirmed list says that the rallies are right. It does not make them the analyzer's.
    assert (report["rallies"]["proposed"], report["failure"], job_of(client, job_id)["failure"]) == (None, NOTHING_FOUND, NOTHING_FOUND)


def test_a_list_made_by_hand_follows_the_rules_of_every_list(failed):
    client, _, job_id, _ = failed
    assert add(client, job_id, 10_000, 30_000).status_code == 201
    first = rally(client, job_id, 1)["id"]
    assert error(add(client, job_id, 29_999, 35_000)) == (409, "RALLY_OVERLAP", {"rallyId": first})
    assert split(client, job_id, 1, 18_000).status_code == 200
    assert add(client, job_id, 40_000, 45_000).status_code == 201
    answer_all(client, job_id, ["HOME", "AWAY", "HOME"])
    assert confirm(client, job_id).status_code == 200

    # A changed end asks for the winner again, and the confirmation of the list before it no longer counts.
    moved = move(client, job_id, 3, 40_000, 47_000).json()["job"]
    assert (moved["state"], moved["listConfirmed"], moved["counts"]) == (
        "NEEDS_REVIEW", False, {"rallies": 3, "proposed": None, "reviewOpen": 1, "reviewTotal": 3})
    assert merge_previous(client, job_id, 2).status_code == 200
    assert spans(client, job_id) == [(10_000, 30_000), (40_000, 47_000)]
    assert job_of(client, job_id)["failure"] == NOTHING_FOUND


def test_answers_and_their_reopening_keep_the_failure(failed):
    client, _, job_id, storage = failed
    add(client, job_id, 10_000, 18_000)
    done = decide(client, card_of(client, job_id, 1), "HOME")["job"]
    assert (done["state"], done["failure"], done["counts"]["proposed"]) == ("COMPLETE", NOTHING_FOUND, None)
    card = card_of(client, job_id, 1)
    reopened = client.post(f"/v1/review-cards/{card['id']}/reopen", json={"expectedVersion": card["version"]}).json()["job"]
    assert (reopened["state"], reopened["failure"], reopened["canAddRallies"]) == ("NEEDS_REVIEW", NOTHING_FOUND, True)
    assert [row["action"] for row in audit(storage)] == ["DECISION", "REOPEN"]


def test_a_rule_change_recounts_a_list_made_by_hand(failed):
    client, video, job_id, _ = failed
    add(client, job_id, 10_000, 18_000)
    decide(client, card_of(client, job_id, 1), "HOME")
    assert confirm(client, job_id).status_code == 200
    before = version(client, job_id)
    fivb, other = ({"setsToWin": wins, "setTarget": target, "decidingSetTarget": 15} for wins, target in ((3, 25), (2, 21)))
    changed = client.put(f"/v1/matches/{video['matchId']}/rules", json={**other, "expectedRules": fivb})
    assert changed.status_code == 200, changed.text
    now = listing(client, job_id)
    assert (now["rules"]["setTarget"], now["rallyListVersion"], now["listConfirmed"]) == (21, before + 1, False)


def test_a_run_that_has_ended_can_not_be_cancelled_by_way_of_its_list(failed):
    client, _, job_id, _ = failed
    add(client, job_id, 10_000, 18_000)
    assert error(client.post(f"/v1/analyses/{job_id}/cancel")) == (409, "JOB_FINISHED", {"state": "NEEDS_REVIEW"})


def test_a_restart_and_the_worker_leave_a_list_made_by_hand_alone(failed):
    client, _, job_id, storage = failed
    add(client, job_id, 10_000, 18_000)
    decide(client, card_of(client, job_id, 1), "AWAY")
    before = (job_of(client, job_id), listing(client, job_id))
    assert run_pending(client) == 0
    # The next start brings the storage up to date. It takes the rallies of early versions for proposals,
    # and these are none: a person made every one of them.
    for analyzer in ("none", ScriptedAnalyzer(result=proposals())):
        with serve(storage, analyzer) as restarted:
            restarted.headers.update(APP)
            assert run_pending(restarted) == 0
            assert (job_of(restarted, job_id), listing(restarted, job_id)) == before
            assert report_of(restarted, job_id)["rallies"]["proposed"] is None
            assert add(restarted, job_id, 20_000, 22_000, expected=99).status_code == 409
    assert rows(storage, "SELECT 1 FROM rally_proposals") == []


def test_the_rallies_a_person_made_are_not_the_invented_ones_of_a_demo(storage, make_clip):
    demo = ScriptedAnalyzer(error=AnalyzerError("VIDEO_UNREADABLE", "No frame"), info=AnalyzerInfo("scripted-demo", "t1", MOCK))
    with serve(storage, demo) as client:
        client.headers.update(APP)
        job = ended_job(client, minute(client, make_clip)["id"])
        assert job["mock"] is True
        added = add(client, job["id"], 10_000, 18_000).json()["job"]
        assert (added["mock"], added["analyzer"]["kind"]) == (False, "MOCK")
        decide(client, card_of(client, job["id"], 1), "HOME")
        assert card_of(client, job["id"], 1, "TERMINAL_ACTION")["uncertaintyReasons"] == []
        assert confirm(client, job["id"]).status_code == 200
        report = report_of(client, job["id"])
        assert (report["mock"], report["ralliesMayBeMissing"], report["score"]["status"]) == (False, False, "MEASURED")


# --- the video ------------------------------------------------------------------------------


def test_a_video_whose_bytes_are_gone_takes_no_first_rally(failed):
    client, video, job_id, storage = failed
    path = stored_file(storage, video["id"])
    content = path.read_bytes()
    path.unlink()
    assert job_of(client, job_id)["canAddRallies"] is latest(client, video["id"])["canAddRallies"] is False
    assert error(add(client, job_id, 10_000, 18_000)) == (409, "VIDEO_FILE_MISSING", {})
    assert job_of(client, job_id)["state"] == "FAILED"

    path.write_bytes(content)
    assert job_of(client, job_id)["canAddRallies"] is True
    assert add(client, job_id, 10_000, 18_000).status_code == 201
    # A list that is there is corrected as every other one, whatever became of the file.
    path.unlink()
    assert job_of(client, job_id)["canAddRallies"] is True
    assert add(client, job_id, 20_000, 28_000).status_code == 201


@pytest.mark.parametrize("what", ["video", "match"])
def test_a_list_made_by_hand_leaves_with_its_video_and_with_its_match(failed, what):
    client, video, job_id, storage = failed
    add(client, job_id, 10_000, 18_000)
    decide(client, card_of(client, job_id, 1), "HOME")
    address = f"/v1/videos/{video['id']}" if what == "video" else f"/v1/matches/{video['matchId']}"
    assert client.delete(address).status_code == 204
    gone = client.post(f"/v1/analyses/{job_id}/rallies", json={"startMs": 20_000, "endMs": 28_000, "expectedListVersion": 1})
    assert error(gone) == (404, "ANALYSIS_NOT_FOUND", {})
    for table in ("analysis_jobs", "rallies", "review_cards", "rally_corrections", "review_decisions"):
        assert rows(storage, f"SELECT 1 FROM {table}") == [], table


def test_a_failed_job_whose_video_was_deleted_takes_no_rally(failed):
    client, video, job_id, _ = failed
    assert client.delete(f"/v1/videos/{video['id']}").status_code == 204
    gone = client.post(f"/v1/analyses/{job_id}/rallies", json={"startMs": 10_000, "endMs": 18_000, "expectedListVersion": 0})
    assert error(gone) == (404, "ANALYSIS_NOT_FOUND", {})


# --- other jobs of the video ------------------------------------------------------------------


def test_only_the_newest_job_of_a_video_takes_a_first_rally(storage, make_clip):
    """The app reads the newest job of a video. A list on an older one would be work that nobody finds again."""
    analyzer = ScriptedAnalyzer(result=[])
    with serve(storage, analyzer) as client:
        client.headers.update(APP)
        video = minute(client, make_clip)
        older = ended_job(client, video["id"])["id"]
        newer = request_job(client, video["id"])["id"]

        def refused(state):
            assert job_of(client, older)["canAddRallies"] is False
            assert error(add(client, older, 10_000, 18_000)) == (409, "JOB_NOT_CURRENT", {"jobId": newer, "state": state})

        refused("QUEUED")
        execute(storage, "UPDATE analysis_jobs SET state='PROCESSING' WHERE id=?", newer)
        refused("PROCESSING")
        execute(storage, "UPDATE analysis_jobs SET state='QUEUED' WHERE id=?", newer)
        assert run_pending(client) == 1
        refused("FAILED")
        assert job_of(client, newer)["canAddRallies"] is True

        assert add(client, newer, 10_000, 18_000).status_code == 201
        refused("NEEDS_REVIEW")
        assert spans(client, older) == [] and spans(client, newer) == [(10_000, 18_000)]


def test_a_cancelled_retry_stands_before_the_run_that_failed(failed):
    client, video, job_id, _ = failed
    newer = request_job(client, video["id"])["id"]
    assert client.post(f"/v1/analyses/{newer}/cancel").status_code == 200
    assert error(add(client, job_id, 10_000, 18_000)) == (409, "JOB_NOT_CURRENT", {"jobId": newer, "state": "CANCELLED"})
    # The way out opens again with the next run that fails.
    assert add(client, ended_job(client, video["id"])["id"], 10_000, 18_000).status_code == 201


def test_the_refusal_names_the_newest_job_of_the_video(failed):
    """The app goes on with the job that the refusal names. One between the two would refuse the rally again."""
    client, video, job_id, _ = failed
    between = ended_job(client, video["id"])["id"]
    newest = ended_job(client, video["id"])["id"]
    for older in (job_id, between):
        assert error(add(client, older, 10_000, 18_000)) == (409, "JOB_NOT_CURRENT", {"jobId": newest, "state": "FAILED"})
    assert add(client, newest, 10_000, 18_000).status_code == 201


def test_a_retry_that_finds_rallies_brings_the_list_of_the_analyzer(storage, make_clip):
    analyzer = ScriptedAnalyzer(result=[])
    with serve(storage, analyzer) as client:
        client.headers.update(APP)
        video = minute(client, make_clip)
        older = ended_job(client, video["id"])["id"]
        analyzer.result = proposals(((10_000, 18_000), (30_000, 35_000)))
        newer = ended_job(client, video["id"], state="NEEDS_REVIEW")
        assert (newer["failure"], newer["counts"]["proposed"], newer["canAddRallies"]) == (None, 2, True)
        assert error(add(client, older, 1_000, 5_000)) == (409, "JOB_NOT_CURRENT", {"jobId": newer["id"], "state": "NEEDS_REVIEW"})
        assert (report_of(client, older)["jobId"], report_of(client, older)["failure"]) == (newer["id"], None)


def test_a_list_from_an_earlier_run_stands_before_a_new_one(storage, make_clip):
    """The report follows the newest list, so a rally added to the failed run would hide the list somebody reviewed."""
    analyzer = ScriptedAnalyzer(result=proposals(((10_000, 18_000),)))
    with serve(storage, analyzer) as client:
        client.headers.update(APP)
        video = minute(client, make_clip)
        reviewed = ended_job(client, video["id"], state="NEEDS_REVIEW")["id"]
        decide(client, card_of(client, reviewed, 1), "HOME")
        analyzer.result = []
        newer = ended_job(client, video["id"])
        assert newer["canAddRallies"] is False
        assert error(add(client, newer["id"], 30_000, 35_000)) == (409, "JOB_NOT_CURRENT", {"jobId": reviewed, "state": "COMPLETE"})
        assert report_of(client, newer["id"])["jobId"] == reviewed
        # The list that stands is corrected as before.
        assert add(client, reviewed, 30_000, 35_000).status_code == 201


def test_the_jobs_of_another_video_do_not_matter(storage, make_clip):
    analyzer = ScriptedAnalyzer(result=[])
    with serve(storage, analyzer) as client:
        client.headers.update(APP)
        match_id = create_match(client)
        first, second = (minute(client, make_clip, match_id=match_id) for _ in range(2))
        job_id = ended_job(client, first["id"])["id"]
        request_job(client, second["id"])
        assert add(client, job_id, 10_000, 18_000).status_code == 201


# --- a new analysis ----------------------------------------------------------------------------


def test_a_new_analysis_never_replaces_a_list_made_by_hand(failed):
    client, video, job_id, storage = failed
    address = f"/v1/videos/{video['id']}/analyses"
    # A run without a list is tried again as before.
    retried = client.post(address, headers={"Idempotency-Key": "retry-1"})
    assert retried.status_code == 202 and retried.json()["id"] != job_id
    assert run_pending(client) == 1
    by_hand = retried.json()["id"]
    assert add(client, by_hand, 10_000, 18_000).status_code == 201

    for headers in ({}, {"Idempotency-Key": "retry-1"}, {"Idempotency-Key": "retry-2"}, {"Idempotency-Key": "retry-2"}):
        again = client.post(address, headers=headers)
        assert (again.status_code, again.json()) == (200, job_of(client, by_hand)), headers
    decide(client, card_of(client, by_hand, 1), "HOME")
    assert (client.post(address).json()["id"], client.post(address).json()["state"]) == (by_hand, "COMPLETE")
    assert run_pending(client) == 0 and len(rows(storage, "SELECT 1 FROM analysis_jobs")) == 2
    assert spans(client, by_hand) == [(10_000, 18_000)]


def test_a_server_without_an_analyzer_takes_the_rallies_of_a_run_that_failed_before(failed):
    client, video, job_id, storage = failed
    with serve(storage, "none") as bare:
        bare.headers.update(APP)
        address = f"/v1/videos/{video['id']}/analyses"
        assert error(bare.post(address))[:2] == (503, "MODEL_NOT_CONFIGURED")
        assert job_of(bare, job_id)["canAddRallies"] is True
        assert add(bare, job_id, 10_000, 18_000).status_code == 201
        # The request gets the list that is there. No analyzer is needed for that.
        again = bare.post(address)
        assert (again.status_code, again.json()["id"], again.json()["state"]) == (200, job_id, "NEEDS_REVIEW")


def test_a_server_that_never_ran_an_analysis_makes_no_list(storage, make_clip):
    with serve(storage, "none") as client:
        client.headers.update(APP)
        video = ready_video(client, make_clip)
        assert error(client.post(f"/v1/videos/{video['id']}/analyses"))[:2] == (503, "MODEL_NOT_CONFIGURED")
        assert client.get(f"/v1/videos/{video['id']}/analyses/latest").status_code == 404


def test_the_answer_of_a_run_that_was_given_up_can_not_reach_a_list_made_by_hand(storage, make_clip):
    """The worker writes only to the job it holds. A job that failed is held by nobody."""
    analyzer = BlockingAnalyzer(polls=False)
    with serve(storage, analyzer, start_worker=True) as client:
        client.headers.update(APP)
        video = ready_video(client, make_clip)
        job_id = request_job(client, video["id"])["id"]
        assert analyzer.started.wait(10)
        execute(storage, "UPDATE analysis_jobs SET state='FAILED', failure_code='JOB_TIMEOUT', failure_message='x', run_token=NULL WHERE id=?", job_id)
        assert add(client, job_id, 100, 400).status_code == 201
        before = job_of(client, job_id)
        analyzer.release.set()
        follower = store(client, stored_file(storage, video["id"]).read_bytes())
        done = request_job(client, follower["id"])["id"]
        assert wait_for_state(client, done, "NEEDS_REVIEW")["counts"]["proposed"] == len(SHORT_SPANS)
        assert job_of(client, job_id) == before and spans(client, job_id) == [(100, 400)]


# --- an app that does not know such lists ---------------------------------------------------------


def test_an_app_that_does_not_name_itself_reads_the_run_as_it_ended(failed):
    """Up to 0.10.2 the app says of every job with a list that the server proposed its rallies. It has a true
    sentence for a run that failed, so that is what it reads."""
    client, video, job_id, _ = failed
    older = older_app(client)
    asked = lambda: (older.get(f"/v1/analyses/{job_id}"), older.get(f"/v1/videos/{video['id']}/analyses/latest"))
    before = [response.json() for response in asked()]
    assert [job["state"] for job in before] == ["FAILED", "FAILED"]

    add(client, job_id, 10_000, 18_000)
    decide(client, card_of(client, job_id, 1), "HOME")
    assert job_of(client, job_id)["state"] == "COMPLETE"
    # Its retry button asks for a new analysis, and it gets the job that stands.
    for response in (*asked(), older.post(f"/v1/videos/{video['id']}/analyses")):
        assert response.status_code == 200
        assert response.json() == {**job_of(client, job_id), "state": "FAILED"}
    report = f"/v1/matches/{video['matchId']}/report"
    assert client.get(report).status_code == 200
    assert error(older.get(report)) == (404, "REPORT_NOT_AVAILABLE", {})


@pytest.mark.parametrize("version", ["0.10.3", "1.0.0-test", ""])
def test_the_header_counts_and_not_the_version_in_it(failed, version):
    """An app before 0.10.3 sends no header at all. So whoever sends one can read the list, whatever stands in it."""
    client, video, job_id, _ = failed
    add(client, job_id, 10_000, 18_000)
    named = TestClient(client.app, headers={"Authorization": client.headers["Authorization"], "X-VolleyStat-App": version})
    assert latest(named, video["id"])["state"] == "NEEDS_REVIEW"
    assert named.get(f"/v1/matches/{video['matchId']}/report").status_code == 200


def test_an_app_that_does_not_name_itself_keeps_every_other_job_and_report(storage, make_clip):
    with serve(storage, ScriptedAnalyzer()) as client:
        video = ready_video(client, make_clip)
        job = ended_job(client, video["id"], state="NEEDS_REVIEW")
        add(client, job["id"], 900, 950)
        named = As(client, APP)
        for address in (f"/v1/analyses/{job['id']}", f"/v1/videos/{video['id']}/analyses/latest", f"/v1/matches/{video['matchId']}/report"):
            assert client.get(address).json() == named.get(address).json(), address
        assert job_of(client, job["id"])["counts"]["proposed"] == len(SHORT_SPANS)
