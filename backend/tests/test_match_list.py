"""The matches of the caller's account (docs/API_V1.md, section 1; ADR-0126).

An entry repeats what the single routes answer about its match. `checked` compares the two for every part of
every entry, for an app that names itself and for one that does not, and each test here reads the list through it.
"""
import re
import sqlite3
from contextlib import closing

import pytest

from app import admin, media, quotas
from app.analyzers.base import MOCK, AnalyzerInfo
from tests.helpers import (
    OWNER, STRANGER, ScriptedAnalyzer, as_account, card_of, decide, execute, ready_video, request_job, rows, run_pending,
    seed_open_match, serve, tiny_clip, user_id_of,
)
from tests.test_api import create_match, create_upload, set_upload
from tests.test_corrections import add, answer_all, confirm
from tests.test_media import store
from tests.test_quotas import GIB, personal_match, refusal

APP = {"X-VolleyStat-App": "0.11.0"}
PARTS = ("createdAt", "upload", "video", "analysis")
OPEN_UPLOAD = "SELECT id FROM uploads WHERE match_id=? AND status IN ('UPLOADING', 'FINALIZING') ORDER BY rowid DESC LIMIT 1"
NEWEST_VIDEO = "SELECT id FROM videos WHERE match_id=? ORDER BY rowid DESC LIMIT 1"


def listed(client, headers=None):
    response = client.get("/v1/matches", headers=headers)
    assert response.status_code == 200, response.text
    assert set(response.json()) == {"matches"}
    return response.json()["matches"]


def single(client, path, headers, missing=None):
    """The answer of a single route. None for a 404 with the code `missing`."""
    response = client.get(path, headers=headers)
    if missing is not None and response.status_code == 404:
        assert response.json()["error"]["code"] == missing, response.text
        return None
    assert response.status_code == 200, response.text
    return response.json()


def checked(client, storage):
    """The list by match id, as an app that names itself reads it, once every part of it equals its single route."""
    for headers in ({}, APP):
        entries = listed(client, headers)
        for entry in entries:
            upload, video = rows(storage, OPEN_UPLOAD, entry["id"]), rows(storage, NEWEST_VIDEO, entry["id"])
            assert {name: value for name, value in entry.items() if name not in PARTS} == single(
                client, f"/v1/matches/{entry['id']}", headers)
            assert entry["upload"] == (single(client, f"/v1/uploads/{upload[0]['id']}", headers) if upload else None)
            assert entry["video"] == (single(client, f"/v1/videos/{video[0]['id']}", headers) if video else None)
            assert entry["analysis"] == (single(client, f"/v1/videos/{video[0]['id']}/analyses/latest", headers,
                                                missing="ANALYSIS_NOT_FOUND") if video else None)
    return {entry["id"]: entry for entry in entries}


def states(entry):
    """The state of the upload, the video and the analysis of an entry. None where the entry says null."""
    return tuple(entry[part] and entry[part][name] for part, name in (("upload", "status"), ("video", "status"), ("analysis", "state")))


def set_created_at(storage, match_id, moment):
    execute(storage, "UPDATE matches SET created_at=? WHERE id=?", moment, match_id)


# --- which matches ---------------------------------------------------------------------------


def test_an_account_without_a_match_gets_an_empty_list(client):
    assert client.get("/v1/matches").json() == {"matches": []}


def test_the_list_holds_exactly_the_matches_that_the_single_route_shows_the_caller(client, storage, stranger):
    mine = {create_match(client), create_match(client)}
    theirs = {create_match(stranger)}
    # A match from before accounts, a match of a status that no rule opens yet, and an open match the caller organises.
    legacy, unknown = create_match(client), create_match(client)
    execute(storage, "UPDATE matches SET status='LEGACY', owner_user_id=NULL WHERE id=?", legacy)
    execute(storage, "UPDATE matches SET status='PENDING' WHERE id=?", unknown)
    open_match = seed_open_match(storage, OWNER)["match_id"]
    stored = {row["id"] for row in rows(storage, "SELECT id FROM matches")}
    assert stored == mine | theirs | {legacy, unknown, open_match}
    for caller, own in ((client, mine), (stranger, theirs)):
        assert set(checked(caller, storage)) == own
        assert {match_id for match_id in stored if caller.get(f"/v1/matches/{match_id}").status_code == 200} == own


def test_a_match_that_the_operator_gives_to_the_account_joins_its_list(storage):
    with serve(storage, None) as client:
        match_id = create_match(client)
        execute(storage, "UPDATE matches SET status='LEGACY', owner_user_id=NULL WHERE id=?", match_id)
        # The app tells such a match from a deleted one by this answer: the server holds it, for no account.
        refused = client.get(f"/v1/matches/{match_id}")
        assert (refused.status_code, refused.json()["error"]["code"]) == (403, "NOT_A_MEMBER")
        assert checked(client, storage) == {}
        assert admin.main(["--storage", str(storage), "legacy", "--assign", OWNER, "--match", match_id]) == 0
        assert set(checked(client, storage)) == {match_id}


def test_a_deleted_match_leaves_the_list_and_its_upload_is_gone_for_the_phone_that_sends(client, storage):
    """Two phones of one account: one deletes the match while the other sends its video."""
    match_id = create_match(client)
    upload_id = create_upload(client, match_id, size=5).json()["uploadId"]
    assert client.put(f"/v1/uploads/{upload_id}/chunks?offset=0", content=b"abc").status_code == 200
    assert states(checked(client, storage)[match_id]) == ("UPLOADING", None, None)
    assert client.delete(f"/v1/matches/{match_id}").status_code == 204
    assert checked(client, storage) == {}
    # What the sending phone asks next. It must be able to tell each of these from a lost connection.
    for gone in (client.get(f"/v1/uploads/{upload_id}"), client.post(f"/v1/uploads/{upload_id}/complete"),
                 client.put(f"/v1/uploads/{upload_id}/chunks?offset=3", content=b"de")):
        assert (gone.status_code, gone.json()["error"]["code"]) == (404, "UPLOAD_NOT_FOUND")
    gone = client.get(f"/v1/matches/{match_id}")
    assert (gone.status_code, gone.json()["error"]["code"]) == (404, "MATCH_NOT_FOUND")


# --- order and size --------------------------------------------------------------------------


def test_the_newest_match_comes_first_also_within_one_second(client, storage):
    first, second, third, fourth = (create_match(client) for _ in range(4))
    for match_id, moment in ((first, "2026-12-29 16:18:51"), (second, "2026-12-30 09:00:00"), (third, "2026-12-29 16:18:51"),
                             (fourth, "2026-12-29 16:18:50")):
        set_created_at(storage, match_id, moment)
    # The time has one second of resolution, so the match that was stored later stands first within one.
    assert [(entry["id"], entry["createdAt"]) for entry in listed(client)] == [
        (second, "2026-12-30T09:00:00Z"), (third, "2026-12-29T16:18:51Z"), (first, "2026-12-29T16:18:51Z"),
        (fourth, "2026-12-29T16:18:50Z")]


def test_created_at_is_the_moment_the_server_stored_the_match(client):
    create_match(client)
    entry, = listed(client)
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", entry["createdAt"])
    # Only the list says it: the single route answers what it answered before.
    assert "createdAt" not in client.get(f"/v1/matches/{entry['id']}").json()


def test_a_match_that_holds_bytes_is_listed_however_many_empty_ones_came_later(client, storage):
    """Nothing limits how many empty matches an account makes, and refused uploads leave some. The match that fills
    the quota must stay in reach, because deleting it is the only way to free the quota."""
    owner_id = user_id_of(storage)
    oldest = create_match(client)
    set_created_at(storage, oldest, "2026-01-01 00:00:00")
    uploading, verifying, quarantined = (create_match(client) for _ in range(3))
    create_upload(client, uploading, size=10)
    set_upload(storage, create_upload(client, verifying, size=10).json()["uploadId"], status="FINALIZING")
    store(client, b"not a video at all", match_id=quarantined)
    given_up = create_match(client)
    assert client.delete(f"/v1/uploads/{create_upload(client, given_up, size=10).json()['uploadId']}").status_code == 204
    with closing(sqlite3.connect(storage / "volleystat.sqlite3")) as db, db:
        db.executemany("INSERT INTO matches(id, home_team, away_team, status, owner_user_id) VALUES(?,'Takım A','Takım B','PERSONAL',?)",
                       [(f"empty-{number:03}", owner_id) for number in range(199)])
    # The contract names 200 empty ones: these, and the match whose upload was given up.
    held = [quarantined, verifying, uploading]
    empty = [f"empty-{number:03}" for number in reversed(range(199))]
    assert [entry["id"] for entry in listed(client)] == [*empty, given_up, *held]
    # A match that holds bytes takes no place of an empty one, and it stays where its time puts it.
    set_upload(storage, create_upload(client, oldest, size=10).json()["uploadId"], next_offset=3)
    recording = create_match(client)
    create_upload(client, recording, size=10)
    assert [entry["id"] for entry in listed(client)] == [recording, *empty, given_up, *held, oldest]
    # One more empty one, and only the oldest empty one goes.
    newest = create_match(client)
    assert [entry["id"] for entry in listed(client)] == [newest, recording, *empty, *held, oldest]


# --- the quota -------------------------------------------------------------------------------


@pytest.fixture
def roomy_disk(monkeypatch):
    # The tests of the quota declare gigabytes and send none, so the disk of the runner must not decide.
    monkeypatch.setattr(quotas, "free_bytes", lambda _path: 1024 * GIB)


def test_every_byte_of_the_quota_belongs_to_a_listed_match(client, storage, roomy_disk):
    owner_id = user_id_of(storage)
    # The states that count, the two that count nothing, and a match that belongs to no account.
    for status in ("UPLOADING", "COMPLETED", "ABORTED", "DELETED"):
        personal_match(storage, owner_id, 3 * GIB, status)
    personal_match(storage, owner_id, 3 * GIB, "UPLOADING", match_status="LEGACY")
    execute(storage, "INSERT INTO videos(id, match_id, upload_id, size_bytes, sha256, mime_type, status)"
                     " SELECT 'v-' || id, match_id, id, expected_size, 'x', mime_type, 'QUARANTINED' FROM uploads WHERE status='COMPLETED'")
    execute(storage, "UPDATE uploads SET video_id='v-' || id WHERE status='COMPLETED'")
    held = sum(entry[part]["sizeBytes"] for entry in checked(client, storage).values() for part in ("upload", "video") if entry[part])
    assert held == 6 * GIB
    assert refusal(create_upload(client, create_match(client), size=3 * GIB))["usedBytes"] == held


def test_a_full_quota_is_free_again_after_deleting_the_listed_match(client, storage, link_account, roomy_disk):
    """A new phone knows no match. The list is what lets it end the upload that another phone left unfinished."""
    invited = link_account()
    left = create_match(invited)
    create_upload(invited, left, size=3 * GIB)
    wanted = create_match(invited)
    assert refusal(create_upload(invited, wanted, size=GIB))["reason"] == "UNFINISHED_UPLOAD"
    entries = checked(invited, storage)
    assert {match_id: states(entry) for match_id, entry in entries.items()} == {
        left: ("UPLOADING", None, None), wanted: (None, None, None)}
    assert invited.delete(f"/v1/matches/{left}").status_code == 204
    assert create_upload(invited, wanted, size=GIB).status_code == 201


# --- every state -----------------------------------------------------------------------------


def test_every_state_of_an_upload_and_of_a_checked_file_equals_its_single_route(client, storage, make_clip, monkeypatch):
    match_id = create_match(client)

    def now():
        return states(checked(client, storage)[match_id])

    assert now() == (None, None, None)
    # Given up, or closed by the sweep after a day without a chunk: the match stays and holds nothing.
    given_up = create_upload(client, match_id, size=4).json()["uploadId"]
    assert client.put(f"/v1/uploads/{given_up}/chunks?offset=0", content=b"ab").status_code == 200
    assert now() == ("UPLOADING", None, None)
    assert checked(client, storage)[match_id]["upload"]["nextOffset"] == 2
    assert client.delete(f"/v1/uploads/{given_up}").status_code == 204
    assert now() == (None, None, None)

    # An account with an operator code may have two open uploads for one match. The newest one is named.
    create_upload(client, match_id, size=8)
    clip, seen = tiny_clip(make_clip), []
    probe = media.probe_video

    def read_the_list_while_the_file_is_checked(*arguments):
        seen.append(now())
        return probe(*arguments)

    monkeypatch.setattr(media, "probe_video", read_the_list_while_the_file_is_checked)
    video = store(client, clip, match_id=match_id)
    assert seen == [("FINALIZING", None, None)]
    # The older of the two is still open beside the video.
    assert now() == ("UPLOADING", "READY", None)
    assert client.delete(f"/v1/uploads/{checked(client, storage)[match_id]['upload']['uploadId']}").status_code == 204
    assert now() == (None, "READY", None)

    # A second video of the match is the one the entry names, whatever became of its file.
    monkeypatch.setattr(media, "probe_video", probe)
    store(client, b"not a video at all", match_id=match_id)
    assert now() == (None, "QUARANTINED", None)

    def no_ffprobe(*_arguments, **_options):
        raise FileNotFoundError("ffprobe")

    monkeypatch.setattr(media.subprocess, "run", no_ffprobe)
    unchecked = store(client, clip, match_id=match_id)
    assert now() == (None, "STORED_UNVALIDATED", None)
    assert client.delete(f"/v1/videos/{unchecked['id']}").status_code == 204
    assert now() == (None, "QUARANTINED", None)
    assert client.delete(f"/v1/videos/{checked(client, storage)[match_id]['video']['id']}").status_code == 204
    assert checked(client, storage)[match_id]["video"]["id"] == video["id"]
    assert client.delete(f"/v1/videos/{video['id']}").status_code == 204
    assert now() == (None, None, None)


def test_every_state_of_an_analysis_equals_its_single_route(storage, make_clip):
    analyzer = ScriptedAnalyzer(reports=(("DETECTING_RALLIES", 3, 10, "frame"),))
    with serve(storage, analyzer) as client:
        video = ready_video(client, make_clip)

        def analysis():
            return checked(client, storage)[video["matchId"]]["analysis"]

        assert analysis() is None
        first = request_job(client, video["id"])
        assert (analysis()["state"], analysis()["counts"]["rallies"]) == ("QUEUED", 0)
        seen = []

        def read_the_list_while_it_runs(*arguments, analyze=analyzer.analyze):
            result = analyze(*arguments)
            seen.append(analysis())
            return result

        analyzer.analyze = read_the_list_while_it_runs
        assert run_pending(client) == 1
        assert [(job["state"], job["progress"]) for job in seen] == [("PROCESSING", {"done": 3, "total": 10, "unit": "frame"})]
        assert (analysis()["state"], analysis()["counts"]) == (
            "NEEDS_REVIEW", {"rallies": 4, "proposed": 4, "reviewOpen": 4, "reviewTotal": 4})

        decide(client, card_of(client, first["id"], 1), "HOME")
        assert (analysis()["state"], analysis()["counts"]["reviewOpen"]) == ("NEEDS_REVIEW", 3)
        answer_all(client, first["id"], ["HOME", "AWAY", "HOME", "HOME"])
        assert (analysis()["state"], analysis()["listConfirmed"]) == ("COMPLETE", False)
        assert confirm(client, first["id"]).status_code == 200
        assert analysis()["listConfirmed"] is True
        # A new rule lapses the confirmation. The list must not go on saying that the person confirmed.
        rules = {"setsToWin": 2, "setTarget": 21, "decidingSetTarget": 15}
        stored = {name: client.get(f"/v1/matches/{video['matchId']}").json()["rules"][name] for name in rules}
        assert client.put(f"/v1/matches/{video['matchId']}/rules", json={**rules, "expectedRules": stored}).status_code == 200
        assert (analysis()["state"], analysis()["listConfirmed"]) == ("COMPLETE", False)

        # A later run stands before the reviewed list, as it does for a phone that asks about the video.
        cancelled = request_job(client, video["id"])["id"]
        assert client.post(f"/v1/analyses/{cancelled}/cancel").status_code == 200
        assert (analysis()["id"], analysis()["state"]) == (cancelled, "CANCELLED")
        analyzer.result = []
        request_job(client, video["id"])
        assert run_pending(client) == 1
        assert (analysis()["state"], analysis()["canAddRallies"]) == ("FAILED", False)


def test_a_list_made_by_hand_reads_as_a_failed_run_for_an_app_that_does_not_name_itself(storage, make_clip):
    with serve(storage, ScriptedAnalyzer(result=[])) as client:
        video = ready_video(client, make_clip)
        job_id = request_job(client, video["id"])["id"]
        assert run_pending(client) == 1

        def seen():
            named = checked(client, storage)[video["matchId"]]["analysis"]
            nameless, = listed(client)
            return named["state"], nameless["analysis"]["state"], named["canAddRallies"]

        assert seen() == ("FAILED", "FAILED", True)
        assert add(client, job_id, 100, 400).status_code == 201
        assert seen() == ("NEEDS_REVIEW", "FAILED", True)
        analysis = checked(client, storage)[video["matchId"]]["analysis"]
        # Nobody knows what the failed run would have found, so the number of its proposals is no 0.
        assert (analysis["counts"]["proposed"], analysis["failure"]["code"]) == (None, "NO_RALLIES_FOUND")
        answer_all(client, job_id, ["HOME"])
        assert confirm(client, job_id).status_code == 200
        assert seen() == ("COMPLETE", "FAILED", True)
        assert checked(client, storage)[video["matchId"]]["analysis"]["listConfirmed"] is True


def test_a_demo_list_says_in_the_list_too_that_its_rallies_are_invented(storage, make_clip):
    with serve(storage, ScriptedAnalyzer(info=AnalyzerInfo("scripted", "t1", MOCK))) as client:
        video = ready_video(client, make_clip)
        request_job(client, video["id"])
        assert run_pending(client) == 1
        assert checked(client, storage)[video["matchId"]]["analysis"]["mock"] is True


def test_a_video_without_its_file_stays_in_the_list(storage, make_clip):
    """A restore brings no video back: the row of the video stays, its upload counts as deleted (ADR-0125)."""
    analyzer = ScriptedAnalyzer(result=[])
    with serve(storage, analyzer) as client:
        video = ready_video(client, make_clip)
        request_job(client, video["id"])
        assert run_pending(client) == 1
        assert checked(client, storage)[video["matchId"]]["analysis"]["canAddRallies"] is True
        for file in (storage / "media").iterdir():
            file.unlink()
        execute(storage, "UPDATE uploads SET status='DELETED', video_id=NULL")
        entry = checked(client, storage)[video["matchId"]]
        assert (states(entry), entry["analysis"]["canAddRallies"]) == ((None, "READY", "FAILED"), False)
        # The list does not name the missing file, the content route does. A new analysis is taken, and its run then ends.
        missing = client.get(f"/v1/videos/{video['id']}/content")
        assert (missing.status_code, missing.json()["error"]["code"]) == (409, "VIDEO_FILE_MISSING")
        request_job(client, video["id"])
        assert run_pending(client) == 1
        entry = checked(client, storage)[video["matchId"]]
        assert (states(entry), entry["analysis"]["failure"]["code"]) == ((None, "READY", "FAILED"), "VIDEO_UNREADABLE")


def test_an_entry_names_nothing_of_another_match_or_account(storage, make_clip):
    """Three matches with a video each, two of them of one account, in different states of their analysis."""
    with serve(storage, ScriptedAnalyzer()) as client:
        stranger = as_account(client, storage, STRANGER)
        reviewed, plain, foreign = ready_video(client, make_clip), ready_video(client, make_clip), ready_video(stranger, make_clip)
        request_job(client, reviewed["id"])
        request_job(stranger, foreign["id"])
        assert run_pending(client) == 2
        mine, theirs = checked(client, storage), checked(stranger, storage)
        assert {match_id: states(entry) for match_id, entry in mine.items()} == {
            reviewed["matchId"]: (None, "READY", "NEEDS_REVIEW"), plain["matchId"]: (None, "READY", None)}
        assert {match_id: states(entry) for match_id, entry in theirs.items()} == {foreign["matchId"]: (None, "READY", "NEEDS_REVIEW")}


@pytest.mark.parametrize("headers", [{}, APP])
def test_an_entry_has_these_fields_and_no_others(client, storage, headers):
    create_match(client, name="Salı maçı", playedOn="2026-12-29", venue="Okul salonu", kind="OFFICIAL")
    entry, = listed(client, headers)
    # No player, no score, no file name and no checksum the phone sent: the list says nothing the single routes do not.
    assert entry == {
        "id": entry["id"], "homeTeamName": "Takım A", "awayTeamName": "Takım B", "name": "Salı maçı", "playedOn": "2026-12-29",
        "venue": "Okul salonu", "kind": "OFFICIAL", "status": "PERSONAL",
        "rules": {"setsToWin": 3, "setTarget": 25, "decidingSetTarget": 15, "winBy": 2, "decidingSetNumber": 5},
        "createdAt": entry["createdAt"], "upload": None, "video": None, "analysis": None}
