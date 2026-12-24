"""python -m app.admin storage --top: which accounts fill the disk of the server. Every name is made up."""
import sqlite3
from contextlib import closing

import pytest

from app import admin
from app.db import migrate, new_id
from app.quotas import GIB
from tests.helpers import execute, session_for, user_id_of
from tests.test_migration_accounts import back_to_before_accounts


def give_video(storage, username, size, status="COMPLETED", match_status="PERSONAL"):
    """A match of the account with one upload of `size` bytes. No byte of it is on the disk."""
    match_id = new_id()
    execute(storage, "INSERT INTO matches(id, home_team, away_team, status, owner_user_id) VALUES(?,'A','B',?,?)",
            match_id, match_status, user_id_of(storage, username))
    execute(storage, "INSERT INTO uploads(id, match_id, file_name, mime_type, expected_size, status)"
                     " VALUES(?,?,'mac.mp4','video/mp4',?,?)",
            new_id(), match_id, size, status)


@pytest.fixture
def filled(storage):
    """Four accounts with personal video, one without, and uploads that count for nobody."""
    migrate(storage / "volleystat.sqlite3")
    for username, signup_via in (("test.az", "INVITE"), ("test.cok", "SIGNUP_CODE"), ("test.bos", "OPEN"),
                                 ("test.bir", "OPEN_MATCH"), ("test.iki", "OPEN")):
        session_for(storage, username, signup_via)
    give_video(storage, "test.az", GIB // 2)
    # Two matches of one account, one of them with an upload that still runs: it counts at its whole size.
    give_video(storage, "test.cok", 4 * GIB)
    give_video(storage, "test.cok", 5 * GIB // 2, status="UPLOADING")
    give_video(storage, "test.bir", 2 * GIB, status="FINALIZING")
    give_video(storage, "test.iki", 2 * GIB)
    # An upload that ended without a video, and a match that is not personal: the quota counts neither of them.
    give_video(storage, "test.bos", 3 * GIB, status="ABORTED")
    give_video(storage, "test.bos", 3 * GIB, match_status="LEGACY")
    return storage


def run(storage, *arguments) -> int:
    return admin.main(["--storage", str(storage), "storage", *arguments])


HEAD = "Kullanıcı adı  Kayıt yolu  Kullanılan  Sınır"
LINES = ["test.cok  SIGNUP_CODE  6,50 GiB  8 GiB", "test.bir  OPEN_MATCH  2,00 GiB  4 GiB", "test.iki  OPEN  2,00 GiB  4 GiB",
         "test.az  INVITE  0,50 GiB  4 GiB"]
POOL = "Sunucu 4 hesabın kişisel videoları için 11,00 GiB ayırdı. Havuzun sınırı 40 GiB."


def test_the_accounts_come_by_the_size_of_their_video(filled, capsys):
    assert run(filled, "--top") == 0
    assert capsys.readouterr().out.splitlines() == [HEAD, *LINES, POOL]


def test_a_shorter_list_still_says_what_everybody_uses(filled, capsys):
    assert run(filled, "--top", "1") == 0
    assert capsys.readouterr().out.splitlines() == [HEAD, LINES[0], POOL]


def test_ten_accounts_come_without_a_number(filled, capsys):
    for number in range(8):
        session_for(filled, f"test.ek{number}")
        give_video(filled, f"test.ek{number}", GIB)
    assert run(filled, "--top") == 0
    out = capsys.readouterr().out.splitlines()
    assert len(out) == 12 and out[-1].startswith("Sunucu 12 hesabın kişisel videoları için 19,00 GiB ayırdı.")


def test_a_server_without_personal_video_says_so(storage, capsys):
    migrate(storage / "volleystat.sqlite3")
    session_for(storage, "test.bos")
    assert run(storage, "--top") == 0
    assert capsys.readouterr().out == "Hiçbir hesap kişisel video tutmuyor.\n"


def test_the_command_writes_nothing(filled):
    """Another connection sees whether anybody committed a change (PRAGMA data_version)."""
    with closing(sqlite3.connect(filled / "volleystat.sqlite3")) as other:
        def seen():
            return other.execute("PRAGMA data_version").fetchone(), list(other.iterdump()), sorted(filled.iterdir())

        before = seen()
        assert run(filled, "--top") == 0
        assert seen() == before


def test_the_storage_of_a_server_before_accounts_answers_too(filled, capsys):
    """The operator may ask right after an update, before the new server opened the storage once."""
    back_to_before_accounts(filled)
    assert run(filled, "--top") == 0
    assert capsys.readouterr().out == "Hiçbir hesap kişisel video tutmuyor.\n"


def test_a_folder_without_a_server_is_not_made_into_one(tmp_path, capsys):
    """A mistyped --storage would otherwise leave an empty database behind and say that nobody has a video."""
    for folder in (tmp_path / "yok", tmp_path):
        assert run(folder, "--top") == 1
        said = capsys.readouterr()
        assert said.out == "" and str(folder) in said.err and len(said.err.splitlines()) == 1
    assert list(tmp_path.iterdir()) == []


@pytest.mark.parametrize("arguments", [[], ["--top", "0"], ["--top", "-1"], ["--top", "çok"]])
def test_a_wrong_number_is_refused(filled, capsys, arguments):
    with pytest.raises(SystemExit) as refused:
        run(filled, *arguments)
    assert refused.value.code == 2 and capsys.readouterr().out == ""
