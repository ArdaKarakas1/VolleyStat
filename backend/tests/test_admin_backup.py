"""python -m app.admin backup, restore and status: every line the operator reads. Every name is made up."""
import io
import re
import sqlite3
import sys
import threading
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

import pytest

from app import admin, backup, media, quotas
from app.db import connector, migrate, new_id
from app.main import VERSION
from app.quotas import GIB
from app.storagelock import BACKUP_LOCK_FILE, StorageLock
from tests.helpers import execute, rows, serve, session_for

LETTERS = "[0-9a-f]"


@pytest.fixture
def storage(tmp_path):
    folder = tmp_path / "storage"
    folder.mkdir()
    migrate(folder / backup.DATABASE)
    session_for(folder, "test.kisi")
    return folder


@pytest.fixture
def folder(tmp_path):
    made = tmp_path / "kopyalar"
    made.mkdir()
    return made


@pytest.fixture(autouse=True)
def this_computer(monkeypatch):
    """Two disks, ffprobe and 120 GiB of free space with the usual floor."""
    monkeypatch.setattr(backup, "same_disk", lambda *_: False)
    monkeypatch.setattr(media, "probe_available", lambda: True)
    monkeypatch.setattr(quotas, "free_bytes", lambda _path: 120 * GIB + GIB // 2)
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "20")
    monkeypatch.delenv(backup.SETTING, raising=False)


@pytest.fixture
def command(storage, capsys):
    """Runs a command on the storage and returns its exit code with the lines of both outputs."""
    def run(*arguments, on=storage):
        code = admin.main(["--storage", str(on), *(str(argument) for argument in arguments)])
        output = capsys.readouterr()
        return code, output.out.splitlines(), output.err.splitlines()
    return run


def delete_user(storage, username="test.kisi"):
    with connector(storage / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM users WHERE username=?", (username,))


def copy_in(folder):
    return sorted(folder.glob("volleystat-*"))[-1]


def said_of_copies(out):
    """The lines of `status` after the analyses: the folder and the copies."""
    return out[out.index("Başarısız analiz yok.") + 1:]


def described(copy, age="az önce"):
    size = f"{copy.stat().st_size / 1024 ** 2:.2f}".replace(".", ",")
    return f"{copy} ({size} MiB, {age})"


HOLDS = ["Kopyada hesaplar, takımlar, logolar, maçlar ve analiz sonuçları var.",
         "Kopyada videolar, davetler ve davet kodlarının anahtarı yok. Sunucunun diski bozulursa videolar kaybolur ve"
         " kaptanlar davetlerini yeniler."]
NO_COPY = ("Sunucu bu veritabanının hiçbir kopyasını kaydetmemiş. Kopya yoksa ve disk bozulursa bütün hesaplar, takımlar ve"
           " maçlar kaybolur.")
NO_SETTING = "Bu terminalde VOLLEYSTAT_BACKUP_DIR değişkeni boş. Sunucu bu değişken olmadan günlük kopya almaz."
REPLACES = "Sunucu çalışırken bu klasörlere ulaşınca yeni bir kopya alır ve eski kopyaları siler."


def also_in(folder) -> str:
    """The line of `restore` about a folder that the copy knows and the setting does not name."""
    return (f"Bu veritabanının {folder} klasöründe de kopyaları olabilir. Sunucu ancak VOLLEYSTAT_BACKUP_DIR değişkeniyle"
            " açılırsa bu klasöre bakar ve oradaki eski kopyaları siler. Klasör kaybolduysa şu komutu çalıştır: python -m"
            f' app.admin backup --forget "{folder}"')


def not_looked_into(folder) -> list[str]:
    """The lines of `status` about a folder that the copy knew and no server has seen since."""
    return [f"Sunucu geri yüklemeden beri {folder} klasörüne bakmadı. O klasördeki kopyalar silinen bilgileri tutuyor"
            " olabilir.",
            f'  Klasör yerindeyse şu komutu çalıştır: python -m app.admin backup --to "{folder}"',
            f'  Klasör kaybolduysa şu komutu çalıştır: python -m app.admin backup --forget "{folder}"']


# --- backup -------------------------------------------------------------------------------------------------

def test_a_copy_by_hand(storage, folder, command):
    code, out, err = command("backup", "--to", folder)
    assert (code, err) == (0, [])
    assert re.fullmatch(rf"Komut veritabanını kopyaladı: {re.escape(str(folder))}/volleystat-\d{{8}}T\d{{6}}Z-{LETTERS}{{8}}"
                        rf"-0{{16}}\.sqlite3 \(0,\d\d MiB\)", out[0]), out
    assert out[1:] == HOLDS and str(copy_in(folder)) in out[0]


def test_the_setting_names_the_folder_too(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    assert command("backup")[0] == 0 and copy_in(folder)
    monkeypatch.delenv(backup.SETTING)
    assert command("backup") == (1, [], ["Komut kopyayı yazacağı klasörü bilmiyor. Klasörü --to ile ya da"
                                         " VOLLEYSTAT_BACKUP_DIR değişkeniyle ver."])


@pytest.mark.parametrize("empty", ["", "  "])
def test_an_empty_path_is_no_folder(storage, folder, command, monkeypatch, tmp_path, empty):
    """What `--to "$YEDEK"` gives when the terminal does not have the variable. As a path it means the folder of the
    terminal, which is the checkout."""
    monkeypatch.chdir(tmp_path)
    before = sorted(tmp_path.iterdir())
    assert command("backup", "--to", empty)[0] == 1
    with pytest.raises(SystemExit):
        command("backup", "--forget", empty)
    assert sorted(tmp_path.iterdir()) == before
    monkeypatch.setenv(backup.SETTING, str(folder))
    assert command("backup", "--to", empty)[0] == 0 and copy_in(folder)


def test_the_command_uses_the_folder_of_the_server(storage, folder, command, monkeypatch):
    """The setting stands in the terminal of the server and in no other."""
    monkeypatch.setenv(backup.SETTING, str(folder))
    with serve(storage, "none", start_worker=True):
        monkeypatch.delenv(backup.SETTING)
        assert command("backup")[0] == 0
    assert copy_in(folder)


def test_the_command_waits_for_the_copy_of_the_server(storage, folder, command, monkeypatch):
    held = StorageLock(storage, BACKUP_LOCK_FILE)
    held.acquire()
    ending = threading.Timer(0.5, held.release)
    ending.start()
    try:
        assert command("backup", "--to", folder)[0] == 0
    finally:
        ending.join()
    held.acquire()
    monkeypatch.setattr(backup, "LOCK_WAIT_SECONDS", 0.2)
    try:
        assert command("backup", "--to", folder) == (1, [], [admin.REFUSALS["BUSY"]])
    finally:
        held.release()


def test_a_copy_that_stays_is_said(storage, folder, command, monkeypatch):
    command("backup", "--to", folder)
    held = copy_in(folder)
    delete_user(storage)
    real = Path.unlink

    def unlink(self, missing_ok=False):
        if self == held:
            raise PermissionError(13, "Permission denied")
        real(self, missing_ok=missing_ok)

    monkeypatch.setattr(Path, "unlink", unlink)
    code, out, err = command("backup", "--to", folder)
    assert code == 1 and out[1:] == HOLDS and err == [
        f"Komut eski {held} dosyasını silemedi: Permission denied. Dosyayı başka bir program açık tutuyor olabilir. Çalışan"
        " sunucu dosyayı silmeyi yeniden dener."]


def test_an_old_copy_on_another_disk_is_said(storage, folder, command):
    command("backup", "--to", folder)
    old = copy_in(folder)
    away = folder.with_name("birinci")
    folder.rename(away)
    folder.mkdir()
    command("backup", "--forget", folder)
    execute(storage, "INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk)"
                     " VALUES(?,?,'0000000000000000',1,1,1,'0a1b2c3d')", str(folder), old.name)
    delete_user(storage)
    (folder / old.name.replace("-2", "-1", 1)).write_bytes(b"")
    code, out, err = command("backup", "--to", folder)
    assert code == 1 and "Komut silinen bilgileri hâlâ tutan 1 eski kopyayı sildi." in out and err == [
        f"Sunucunun {folder} klasörüne yazdığı 1 eski dosya orada yok. Bu dosyalar o klasörün yerinde daha önce duran başka"
        " bir diskte olabilir. Sen o diski takınca sunucu onları siler. Disk kaybolduysa şu komutu çalıştır: python -m"
        f' app.admin backup --forget "{folder}"']


@pytest.mark.parametrize("words, slow", [
    (("backup", "--to", "k"), "Backups.keep"), (("restore", "--from", "k.sqlite3"), "restore"), (("status",), "Backups.known")])
def test_a_command_that_the_operator_stops_is_one_line(storage, command, monkeypatch, words, slow):
    def stopped(*_args, **_kwargs):
        raise KeyboardInterrupt

    monkeypatch.setattr(f"app.backup.{slow}", stopped)
    code, _out, err = command(*words)
    assert (code, err) == (130, ["Sen komutu bitmeden durdurdun."])


def test_a_folder_in_the_program_is_said(storage, folder, command, monkeypatch):
    monkeypatch.setattr(backup, "in_checkout", lambda asked: asked == folder)
    assert command("backup", "--to", folder)[1][-1] == (
        "Kopya klasörü sunucunun program klasörünün içinde. Program klasörünü silen kişi kopyaları da siler.")


def test_a_storage_that_can_not_be_used_is_one_line(storage, folder, command, monkeypatch):
    def full(*_args, **_kwargs):
        raise OSError(28, "No space left on device")

    monkeypatch.setattr(backup, "restore", full)
    monkeypatch.setattr(admin, "status", full)
    line = [f"Komut {storage} klasörünü kullanamadı: No space left on device"]
    assert command("status") == (1, [], line) == command("restore", "--from", folder / "yok")


def test_an_output_without_the_letters_loses_them_and_nothing_else(storage, folder, monkeypatch):
    """Windows writes the output of a command into a file in the code page of the computer."""
    written = io.BytesIO()
    monkeypatch.setattr(sys, "stdout", io.TextIOWrapper(written, encoding="cp1252", write_through=True))
    assert admin.main(["--storage", str(storage), "backup", "--to", str(folder)]) == 0
    lines = written.getvalue().decode("cp1252").splitlines()
    assert len(lines) == 3 and "veritaban?n?" in lines[0]


def test_a_copy_after_a_deletion_says_what_went(storage, folder, command, monkeypatch):
    command("backup", "--to", folder)
    delete_user(storage)
    monkeypatch.setattr(backup, "same_disk", lambda *asked: asked == (folder, storage))
    code, out, _err = command("backup", "--to", folder)
    assert code == 0 and out[3:] == [
        "Komut silinen bilgileri hâlâ tutan 1 eski kopyayı sildi.",
        "Kopya klasörü ile depolama klasörü aynı diskte görünüyor. Bu disk bozulursa ikisi birlikte kaybolur."]
    assert len(list(folder.iterdir())) == 1


def test_a_folder_that_can_not_take_a_copy(storage, folder, tmp_path, command):
    missing = tmp_path / "yok"
    assert command("backup", "--to", missing) == (1, [], [
        f"{missing} klasörü yok. Klasör başka bir diskteyse o diski tak. Yeni bir klasör istiyorsan önce klasörü oluştur."])
    assert not missing.exists()
    inside = storage / "kopya"
    assert command("backup", "--to", inside) == (1, [], [
        f"{inside} klasörü depolama klasörünün kendisi ya da onun içinde. Depolama klasörü kaybolursa kopyalar da kaybolur."
        " Başka bir klasör seç."])
    empty = tmp_path / "bos"
    empty.mkdir()
    assert command("backup", "--to", folder, on=empty) == (1, [], [f"{empty} klasöründe VolleyStat veritabanı yok."])
    assert list(empty.iterdir()) == []


def test_a_folder_whose_copies_are_gone_is_forgotten_by_hand(storage, folder, command):
    assert command("backup", "--forget", folder) == (1, [], [f"Sunucunun {folder} klasöründe kayıtlı bir kopyası yok."])
    command("backup", "--to", folder)
    assert command("backup", "--forget", folder) == (1, [], [
        f"{folder} klasöründe sunucunun kopyaları duruyor. Bu kopyaları istemiyorsan önce dosyaları sil."])
    copy_in(folder).unlink()
    assert command("backup", "--to", folder) == (1, [], [
        f"Sunucu {folder} klasörüne daha önce dosya yazdı ve klasör şimdi bu dosyaların hiçbirini göstermiyor. Burası takılı"
        " olmayan bir diskin boş yeri olabilir, bu yüzden komut klasöre kopya yazmadı. Dosyalar kaybolduysa önce şu komutu"
        f' çalıştır: python -m app.admin backup --forget "{folder}"'])
    # The copy is a current one now. A deletion tomorrow will not reach it, so the operator has to hear of it today.
    forgotten = f"Komut {folder} klasöründe bulamadığı kopyaların kaydını sildi."
    delete_it = ("Sunucu bu kopyaları artık bu yolda aramaz. Aynı disk şimdi başka bir yolda kopya klasörünse dosyalara dokunma."
                 " Diski kaybettiysen ve sonra bulursan klasördeki adında volleystat geçen bütün dosyaları sil.")
    assert command("backup", "--forget", folder) == (0, [forgotten, delete_it], [])
    assert command("backup", "--to", folder)[0] == 0
    copy_in(folder).unlink()
    delete_user(storage)
    assert command("backup", "--forget", folder) == (0, [
        forgotten, "Bu kopyalardan 1 tanesi bir silmeden önceye ait.", delete_it], [])
    assert command("backup", "--to", folder)[0] == 0


def test_every_reason_has_its_own_line():
    """The two languages take the same values, so no line of the command fails while it says what failed."""
    assert admin.REFUSALS.keys() == backup.Refused.LINES.keys()
    for code, line in admin.REFUSALS.items():
        names = set(re.findall(r"\{(\w+)", backup.Refused.LINES[code]))
        assert set(re.findall(r"\{(\w+)", line)) <= names, code
        values = {name: 3 * 1024 ** 2 if name in ("free", "needed") else name for name in names}
        problem = backup.Refused(code, **values)
        assert "{" not in admin.refused_line(problem) and "{" not in str(problem)
        # One sentence after the other, and no dash that joins two.
        assert not re.search("[–—]| - ", admin.refused_line(problem) + str(problem)), code
    assert "3,00 MiB" in admin.refused_line(backup.Refused("NO_SPACE", folder="k", free=3 * 1024 ** 2, needed=3 * 1024 ** 2))


# --- restore ------------------------------------------------------------------------------------------------

def give_video(storage) -> str:
    """A match of the account with a finished video whose bytes nobody has. Returns the id of its waiting analysis."""
    match_id, upload_id, video_id, job_id = (new_id() for _ in range(4))
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES(?,'Gizli Ev','Gizli Konuk')", match_id)
    execute(storage, "INSERT INTO uploads(id, match_id, file_name, mime_type, expected_size, status, video_id)"
                     " VALUES(?,?,'video.mp4','video/mp4',3,'COMPLETED',?)", upload_id, match_id, video_id)
    execute(storage, "INSERT INTO videos(id, match_id, upload_id, size_bytes, sha256, mime_type, status, storage_key)"
                     " VALUES(?,?,?,3,'aa','video/mp4','READY',?)", video_id, match_id, upload_id, f"media/{upload_id}.bin")
    execute(storage, "INSERT INTO analysis_jobs(id, video_id, match_id, state, analyzer_id, analyzer_version, analyzer_kind,"
                     " created_at) VALUES(?,?,?,'QUEUED','demo','1','MOCK','2026-12-01T10:00:00Z')", job_id, video_id, match_id)
    return job_id


def test_a_restore_says_what_is_missing(storage, folder, tmp_path, command):
    give_video(storage)
    command("backup", "--to", folder)
    copy, after = copy_in(folder), tmp_path / "yeni"
    (after / "media").mkdir(parents=True)
    (after / "media" / "baska.bin").write_bytes(b"abc")
    copied_at = datetime.strptime(copy.name[11:27], "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc)
    code, out, err = command("restore", "--from", copy, on=after)
    assert (code, err) == (0, []) and out == [
        f"Komut veritabanını {after} klasörüne geri yükledi.",
        "Veritabanında 1 hesap, 1 maç ve 1 video kaydı var.",
        f"Kopyanın zamanı: {copied_at:%Y-%m-%dT%H:%M:%SZ} (UTC). Kişilerin daha sonra ekledikleri kopyada yok."
        " Kişilerin daha sonra sildikleri kopyada duruyor olabilir.",
        "Komut 1 videonun dosyasını bu klasörde bulamadı. Sunucu bu videoları artık gönderemez. Analiz sonuçları"
        " veritabanında duruyor.",
        "media klasöründe kopyanın tanımadığı 1 dosya var. Komut bu dosyalara dokunmadı.",
        "Herkes yeniden giriş yapar. Kopyadan sonra şifresini değiştiren kişi eski şifresiyle girer.",
        "Kaptanlar davetlerini yeniler. Kullanılmamış kayıt kodları artık geçmez.",
        also_in(folder)]
    # No line about a rehearsal: the folder holds a video, so it is the storage of a server, and it must not go.
    assert rows(after, "SELECT username FROM users") == [{"username": "test.kisi"}]
    assert command("restore", "--from", copy, on=after) == (1, [], [
        f"{after} klasöründe volleystat.sqlite3 dosyası var. Komut var olan bir veritabanının üstüne yazmaz. Boş bir klasör"
        " seç ya da adı volleystat.sqlite3 ile başlayan dosyaları başka bir yere taşı."])


def dated(copy, year) -> Path:
    """The same copy as if it was made in another year."""
    made = copy.with_name(copy.name.replace(copy.name[11:15], year, 1))
    made.write_bytes(copy.read_bytes())
    with closing(sqlite3.connect(made)) as db, db:
        db.execute("UPDATE backup_state SET copied_at = ? || substr(copied_at, 5)", (year,))
    return made


def test_a_restore_of_an_older_copy_names_the_newer_one(storage, folder, tmp_path, command):
    command("backup", "--to", folder)
    newer = copy_in(folder)
    older = dated(newer, "2020")
    # A clock that ran ahead dated this one. Nobody can say that it is newer.
    (folder / newer.name.replace(newer.name[11:15], "2090", 1)).write_bytes(newer.read_bytes())
    after = tmp_path / "yeni"
    out = command("restore", "--from", older, on=after)[1]
    assert out[-3:] == [
        f"Daha yeni tarihli bir kopya var: {newer}. O kopyayı istiyorsan sunucuyu başlatmadan"
        f" {after / 'volleystat.sqlite3'} dosyasını sil ve bu komutu o kopyayla yeniden çalıştır. Kopya sunucunun kopya"
        " klasöründeyse biri bir şey silene kadar sunucu ona dokunmaz. Bir oyuncunun takımdan ayrılması da silme sayılır."
        " Ondan sonra sunucu o kopyayı da siler.",
        also_in(folder),
        f"Bu bir denemeyse deneme sunucusuna asıl kopya klasörünü verme ve denemeden sonra {after} klasörünü sil, çünkü asıl"
        " sunucu bu klasördeki bilgileri silemez."]
    # With no other one beside it, it is still nobody's newer copy.
    assert "yeni tarihli" not in "".join(command("restore", "--from", newer, on=tmp_path / "ikinci")[1])


def test_a_restore_warns_of_what_the_server_will_remove(storage, folder, tmp_path, command, monkeypatch):
    """A newer copy that does not know a deletion of the restored database: it comes from the days after another restore.
    And a folder that is not there can hold newer copies."""
    command("backup", "--to", folder)
    away = tmp_path / copy_in(folder).name
    away.write_bytes(copy_in(folder).read_bytes())
    delete_user(storage)
    command("backup", "--to", folder)
    made = copy_in(folder)
    dated(made, "2020")
    made.unlink()
    other = away.rename(folder / away.name)
    missing = tmp_path / "ayar"
    monkeypatch.setenv(backup.SETTING, str(missing))
    chosen = next(path for path in folder.iterdir() if path != other)
    after = tmp_path / "yeni"
    assert command("restore", "--from", chosen, on=after)[1][-4:-1] == [
        f"Daha yeni tarihli bir kopya var: {other}. O kopyayı istiyorsan sunucuyu başlatmadan"
        f" {after / 'volleystat.sqlite3'} dosyasını sil ve bu komutu o kopyayla yeniden çalıştır. O kopyada bu veritabanından"
        " silinen bilgiler duruyor olabilir. Kopya sunucunun kopya klasöründeyse sunucu açılınca onu siler.",
        f"Komut {missing} kopya klasörünü bulamadı ve oradaki kopyalara bakamadı. O klasörde daha yeni bir kopya olabilir.",
        also_in(folder)]


def test_a_folder_that_no_server_looked_into_is_said(storage, folder, tmp_path, command, monkeypatch):
    """The other disk of the operator lies in a drawer when the database is restored. Nobody knows what its copies hold,
    and no line says that they hold nothing."""
    second = tmp_path / "ikinci"
    second.mkdir()
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup", "--to", second)
    command("backup")
    second.rename(tmp_path / "cekmecede")
    after = tmp_path / "yeni"
    out = command("restore", "--from", copy_in(folder), on=after)[1]
    assert out[-3:-1] == [
        f"Komut {second} kopya klasörünü bulamadı ve oradaki kopyalara bakamadı. O klasörde daha yeni bir kopya olabilir.",
        also_in(second)]
    assert also_in(folder) not in out
    storage.rename(tmp_path / "eski")
    # Before the server starts, the command reads the folder of the setting itself.
    seen = [f"Kopya klasörü: {folder}", f"En yeni kopya: {described(copy_in(folder))}"]
    assert said_of_copies(command("status", on=after)[1]) == [*seen, *not_looked_into(second)]
    folder.rename(tmp_path / "ayar")
    assert said_of_copies(command("status", on=after)[1]) == [
        seen[0], f"{folder} klasörü şu anda yok, diski takılı olmayabilir.", NO_COPY, *not_looked_into(second),
        *not_looked_into(folder)]
    (tmp_path / "ayar").rename(folder)
    looking = backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION)
    looking.run_once()
    delete_user(after)
    # The copy that is known counts all the same.
    assert said_of_copies(command("status", on=after)[1])[2:] == [
        "Silinen bilgileri hâlâ tutan kopya: 1", f"  {folder}: 1",
        "Sunucu çalışırken bu klasörlere ulaşınca yeni bir kopya alır ve eski kopyaları siler.", *not_looked_into(second)]
    looking.run_once()
    said = said_of_copies(command("status", on=after)[1])
    assert said == [f"Kopya klasörü: {folder}", f"En yeni kopya: {described(copy_in(folder))}", *not_looked_into(second)]
    # What the lines name does what they say.
    assert command("backup", "--forget", second, on=after)[0] == 0
    assert said_of_copies(command("status", on=after)[1])[2:] == ["Silinen bilgileri hâlâ tutan kopya: 0"]


def test_a_folder_of_another_system_can_be_forgotten(storage, folder, command, monkeypatch):
    """The old server ran on Windows. This system would take the path for a name in its own folder."""
    command("backup", "--to", folder)
    execute(storage, "UPDATE backup_state SET unseen_folders = ?", r'["D:\\volleystat"]')
    lines = not_looked_into(r"D:\volleystat")
    assert said_of_copies(command("status")[1])[-3:] == lines
    assert command("backup", "--forget", r"D:\volleystat") == (0, [
        r"Komut D:\volleystat klasöründe bulamadığı kopyaların kaydını sildi.",
        "Sunucu bu kopyaları artık bu yolda aramaz. Aynı disk şimdi başka bir yolda kopya klasörünse dosyalara dokunma."
        " Diski kaybettiysen ve sonra bulursan klasördeki adında volleystat geçen bütün dosyaları sil."], [])
    assert said_of_copies(command("status")[1])[-1] == "Silinen bilgileri hâlâ tutan kopya: 0"
    # Every other name is one of this system.
    copy_in(folder).unlink()
    monkeypatch.chdir(folder.parent)
    assert command("backup", "--forget", folder.name)[:2] == (0, [
        f"Komut {folder} klasöründe bulamadığı kopyaların kaydını sildi.",
        "Sunucu bu kopyaları artık bu yolda aramaz. Aynı disk şimdi başka bir yolda kopya klasörünse dosyalara dokunma."
        " Diski kaybettiysen ve sonra bulursan klasördeki adında volleystat geçen bütün dosyaları sil."])


def test_a_restore_of_a_folder_names_its_newest_copy(storage, folder, tmp_path, command):
    after = tmp_path / "yeni"
    line = f"{folder} bir klasör. --from ile klasördeki kopya dosyasını ver."
    assert command("restore", "--from", folder, on=after) == (1, [], [line])
    command("backup", "--to", folder)
    newest = copy_in(folder)
    (folder / newest.name.replace(newest.name[11:15], "2090", 1)).write_bytes(b"")
    (folder / newest.name.replace(newest.name[11:15], "2020", 1)).write_bytes(b"")
    assert command("restore", "--from", folder, on=after) == (1, [], [f"{line} Klasördeki en yeni kopya: {newest}"])
    assert not after.exists()


def test_a_restore_of_an_empty_server_names_the_copy_of_the_other_one(storage, folder, tmp_path, command):
    """Somebody started a new server on the folder before the restore, and its copy is the newest file there."""
    command("backup", "--to", folder)
    real, fresh, after = copy_in(folder), tmp_path / "taze", tmp_path / "yeni"
    fresh.mkdir()
    migrate(fresh / backup.DATABASE)
    command("backup", "--to", folder, on=fresh)
    empty = next(path for path in folder.iterdir() if path != real)
    line = f"Bu kopyada hiç hesap yok. Aynı klasörde başka bir depolama klasörünün kopyası da var: {real.name}"
    assert line in command("restore", "--from", empty, on=after)[1]
    assert "hiç hesap yok" not in "".join(command("restore", "--from", real, on=tmp_path / "ikinci")[1])


def test_a_restore_that_is_refused(storage, folder, tmp_path, command):
    command("backup", "--to", folder)
    copy, after = copy_in(folder), tmp_path / "yeni"
    after.mkdir()
    server = StorageLock(after)
    server.acquire()
    try:
        assert command("restore", "--from", copy, on=after) == (1, [], [
            f"{after} klasöründe bir sunucu çalışıyor. Önce sunucuyu durdur."])
    finally:
        server.release()
    with closing(sqlite3.connect(copy)) as db, db:
        db.execute("UPDATE backup_state SET server_version='9.0.0'")
    assert command("restore", "--from", copy, on=after) == (1, [], [
        f"{copy} dosyasını sunucunun 9.0.0 sürümü yazdı. Buradaki sunucu {VERSION} sürümünde. Önce sunucuyu güncelle."])
    assert command("restore", "--from", folder / "yok", on=after) == (1, [], [f"{folder / 'yok'} dosyası yok."])


# --- status -------------------------------------------------------------------------------------------------

def test_the_status_of_a_new_server(storage, command):
    assert command("status") == (0, [
        f"Depolama klasörü: {storage}",
        f"Sunucu sürümü: {VERSION}",
        "Bu klasörde şu anda hiçbir sunucu çalışmıyor.",
        "Boş disk alanı: 120,50 GiB. Sunucu bu terminaldeki ayarla bu alanın 20 GiB kadarını yeni videolara vermez.",
        "Komut ffprobe programını buldu.",
        "Analizör ayarı (VOLLEYSTAT_ANALYZER): boş. Sunucuyu --analyzer seçeneğiyle başlattıysan komut o seçimi göremez.",
        "Bekleyen analiz: 0. Süren analiz: 0.",
        "Başarısız analiz yok.",
        NO_SETTING, NO_COPY], [])
    # Asking made no lock file and changed no mark.
    assert not (storage / "server.lock").exists()


def test_the_status_of_a_server_in_trouble(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    monkeypatch.setenv("VOLLEYSTAT_ANALYZER", "demo")
    monkeypatch.setattr(media, "probe_available", lambda: False)
    monkeypatch.setattr(quotas, "free_bytes", lambda _path: 5 * GIB)
    with serve(storage, "none", start_worker=True):
        pass
    give_video(storage)
    failed = give_video(storage)
    execute(storage, "UPDATE analysis_jobs SET state='FAILED', failure_code='VIDEO_UNREADABLE',"
                     " failure_message='Gizli bir yol: /home/x', finished_at='2026-12-01T11:00:00Z' WHERE id=?", failed)
    for number in range(6):
        older = give_video(storage)
        execute(storage, "UPDATE analysis_jobs SET state='FAILED', failure_code='VIDEO_UNREADABLE', finished_at=?"
                         " WHERE id=?", f"2026-12-01T10:0{number}:00Z", older)
    command("backup")
    line = described(copy_in(folder))
    delete_user(storage)
    folder.rename(folder.with_name("cekmecede"))
    # The operator asks in a terminal without the settings of the server.
    monkeypatch.delenv(backup.SETTING)
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "1")
    server = StorageLock(storage)
    server.acquire()
    try:
        code, out, err = command("status")
    finally:
        server.release()
    assert (code, err) == (0, []) and out[2:] == [
        "Bu klasörde şu anda bir sunucu çalışıyor.",
        "Boş disk alanı: 5,00 GiB. Alan 20 GiB sınırının altında olduğu için sunucu yeni video kabul etmez.",
        "Komut ffprobe programını bulamadı. Sunucu ffprobe olmadan hiçbir videoyu denetleyemez ve analiz edemez.",
        "Analizör ayarı (VOLLEYSTAT_ANALYZER): demo. Sunucuyu --analyzer seçeneğiyle başlattıysan komut o seçimi göremez.",
        "Bekleyen analiz: 1. Süren analiz: 0.",
        "Son başarısız analizler:",
        f"  2026-12-01T11:00:00Z  VIDEO_UNREADABLE  {failed}",
        *out[9:13],
        f"Çalışan sunucunun kopya klasörü: {folder}",
        f"{folder} klasörü şu anda yok, diski takılı olmayabilir.",
        f"Kayıtlı en yeni kopya: {line}. Komut bu dosyayı şu anda bulamadı.",
        "Silinen bilgileri hâlâ tutan kopya: 1",
        f"  {folder}: 1",
        REPLACES]
    # The newest five of the seven.
    assert [failure.split()[0] for failure in out[9:13]] == [f"2026-12-01T10:0{number}:00Z" for number in (5, 4, 3, 2)]
    assert not [word for word in ("test.kisi", "Gizli", "media/", "/home/x") if word in "\n".join(out)]
    # The file of the lock stays behind when a server stops.
    assert command("status")[1][2] == "Bu klasörde şu anda hiçbir sunucu çalışmıyor."


def test_the_status_of_a_setting_that_is_wrong(storage, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, "kopyalar")
    code, out, _err = command("status")
    assert code == 0 and out[-2] == ("VOLLEYSTAT_BACKUP_DIR değişkeni klasörün tam yolunu ister. Değişkenin şimdiki değeri:"
                                     " kopyalar")


def test_the_status_of_a_floor_that_is_wrong(storage, command, monkeypatch):
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "çok")
    code, out, _err = command("status")
    assert code == 0 and out[3] == (
        "Boş disk alanı: 120,50 GiB. VOLLEYSTAT_DISK_FLOOR_GIB değişkeni GiB olarak bir tam sayı ister, bu yüzden sunucu bu"
        " terminalde açılmaz. Değişkenin şimdiki değeri: çok")
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "200")
    assert command("status")[1][3] == (
        "Boş disk alanı: 120,50 GiB. Alan bu terminaldeki 200 GiB sınırının (VOLLEYSTAT_DISK_FLOOR_GIB) altında, bu yüzden"
        " sunucu bu ayarla yeni video kabul etmez.")
    # The server runs with a floor of its own.
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "30")
    with serve(storage, "none", start_worker=True):
        monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "çok")
        assert command("status")[1][3] == (
            "Boş disk alanı: 120,50 GiB. Sunucu bu alanın 30 GiB kadarını yeni videolara vermez.")
    # It stopped, and the next one takes the floor of the terminal that starts it.
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "10")
    assert "bu terminaldeki ayarla bu alanın 10 GiB" in command("status")[1][3]


def test_the_status_beside_a_server_without_the_setting(storage, folder, command, monkeypatch):
    """The setting of this terminal says nothing about the server that runs."""
    with serve(storage, "none", start_worker=True):
        monkeypatch.setenv(backup.SETTING, str(folder))
        assert said_of_copies(command("status")[1]) == [
            "Çalışan sunucu VOLLEYSTAT_BACKUP_DIR değişkeni olmadan açıldı ve günlük kopya almıyor.", NO_COPY]
    assert said_of_copies(command("status")[1]) == [f"Kopya klasörü: {folder}", NO_COPY]


def test_the_status_names_the_folder_of_the_last_server(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    with serve(storage, "none", start_worker=True):
        monkeypatch.delenv(backup.SETTING)
    assert said_of_copies(command("status")[1])[0] == f"{NO_SETTING} Sunucu son açılışta {folder} klasörünü kullandı."


def test_the_status_of_a_folder_that_shows_none_of_its_copies(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup")
    copy = copy_in(folder)
    line = described(copy)
    copy.unlink()
    assert said_of_copies(command("status")[1]) == [
        f"Kopya klasörü: {folder}",
        f"{folder} klasörü sunucunun oraya yazdığı dosyaların hiçbirini göstermiyor. Sunucu bu klasöre kopya yazmaz. Doğru"
        f' diski tak. Dosyalar kaybolduysa şu komutu çalıştır: python -m app.admin backup --forget "{folder}"',
        f"Kayıtlı en yeni kopya: {line}. Komut bu dosyayı şu anda bulamadı.",
        "Silinen bilgileri hâlâ tutan kopya: 0"]


def test_the_status_counts_old_copies_that_the_table_does_not_know(storage, folder, command, monkeypatch):
    """The disk is back that the operator forgot, and no server looked at it yet."""
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup")
    old = copy_in(folder)
    away = folder.with_name("birinci")
    folder.rename(away)
    folder.mkdir()
    command("backup", "--forget", folder)
    delete_user(storage)
    unfinished = away / f"{backup._UNFINISHED}{old.name.split('-')[2]}-0a1b2c3d.raw"
    folder.rmdir()
    away.rename(folder)
    line = f"En yeni kopya: {described(old)}"
    assert said_of_copies(command("status")[1]) == [
        f"Kopya klasörü: {folder}", line, "Silinen bilgileri hâlâ tutan kopya: 1", f"  {folder}: 1", REPLACES]
    (folder / unfinished.name).write_bytes(b"")
    assert said_of_copies(command("status")[1])[-1] == (
        f"Bir kopya {folder} klasöründe henüz tamamlanmadı. Kopya yarım kaldıysa çalışan sunucu klasöre ulaşınca yarım dosyayı"
        " siler.")
    # Asking wrote nothing down.
    assert rows(storage, "SELECT * FROM backup_copies") == []


@pytest.mark.parametrize("passed", [False, True])
def test_the_status_of_newer_copies_after_a_restore(storage, folder, tmp_path, command, monkeypatch, passed):
    """Before and after the first look of the server. They hold nothing that is deleted, and they are no copies of what
    the server has now."""
    command("backup", "--to", folder)
    made = copy_in(folder)
    older, _between, newest = (dated(made, year) for year in ("2020", "2021", "2022"))
    made.unlink()
    wrong, after = older.rename(tmp_path / older.name), tmp_path / "yeni"
    command("restore", "--from", wrong, on=after)
    monkeypatch.setenv(backup.SETTING, str(folder))
    # The first storage is gone, so nobody else owns the copies.
    storage.rename(tmp_path / "eski")
    if passed:
        backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION).run_once()
        own = next(copy.path for copy in backup.Backups(after, connector(after / backup.DATABASE), VERSION).known()[1]
                   if not copy.later)
    assert said_of_copies(command("status", on=after)[1]) == [
        f"Kopya klasörü: {folder}",
        f"En yeni kopya: {described(own)}" if passed else NO_COPY,
        f"Bu veritabanından daha yeni bilgi taşıyabilen kopya: 2. En yenisi: {newest}",
        "Biri bir şey silene kadar sunucu bu kopyalara dokunmaz. Bir oyuncunun takımdan ayrılması da silme sayılır. Ondan sonra"
        " sunucu bu kopyaları da siler. Onlardan birini istiyorsan README dosyasındaki Yedek ve geri yükleme bölümünü izle.",
        "Silinen bilgileri hâlâ tutan kopya: 0"]
    delete_user(after)
    said = said_of_copies(command("status", on=after)[1])
    assert f"  {folder}: {3 if passed else 2}" in said and not [line for line in said if "daha yeni bilgi" in line]


@pytest.mark.parametrize("passed", [False, True])
def test_the_status_offers_no_copy_from_the_future(storage, folder, tmp_path, command, monkeypatch, passed):
    """A restore, and beside it a copy that a wrong clock dated 2090."""
    command("backup", "--to", folder)
    made = copy_in(folder)
    older, ahead = dated(made, "2020"), dated(made, "2090")
    made.unlink()
    wrong, after = older.rename(tmp_path / older.name), tmp_path / "yeni"
    command("restore", "--from", wrong, on=after)
    monkeypatch.setenv(backup.SETTING, str(folder))
    storage.rename(tmp_path / "eski")
    if passed:
        backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION).run_once()
        assert ahead.is_file() and len(list(folder.iterdir())) == 2
    said = said_of_copies(command("status", on=after)[1])
    assert not [line for line in said if "daha yeni bilgi" in line] and said[1] == (
        f"En yeni kopya: {described(next(path for path in folder.iterdir() if path != ahead))}" if passed else
        f"Kayıtlı bütün kopyalar gelecekteki bir tarihi taşıyor: {ahead}. Bilgisayarın saati ya kopya alınırken yanlıştı ya da"
        " şimdi yanlış.")


def test_the_status_of_a_folder_without_room(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup")
    delete_user(storage)
    monkeypatch.setattr(backup.Backups, "_room", lambda *_: (3 * 1024 ** 2, 1024 ** 2))
    assert said_of_copies(command("status")[1]) == [
        f"Kopya klasörü: {folder}",
        f"{folder} klasörünün diskinde 1,00 MiB boş yer var. Kopya 3,00 MiB yer ister. Diskte yer aç ya da başka bir klasör"
        " seç.",
        f"En yeni kopya: {described(copy_in(folder))}",
        "Silinen bilgileri hâlâ tutan kopya: 1",
        f"  {folder}: 1",
        "Sen diskte yer açınca çalışan sunucu yeni bir kopya alır ve eski kopyaları siler."]


def test_the_status_names_a_copy_that_is_there(storage, folder, tmp_path, command):
    """The newest copy lies on a disk that is away. An older one can be used now."""
    command("backup", "--to", folder)
    here, away = copy_in(folder), tmp_path / "ikinci"
    # Only the first one is the year. The random parts of the name can start with a 2 as well.
    here = here.rename(folder / here.name.replace("-2", "-1", 1))
    execute(storage, "UPDATE backup_copies SET copied_at = copied_at - 7200, name = ?", here.name)
    away.mkdir()
    command("backup", "--to", away)
    newest = copy_in(away)
    line = described(newest)
    away.rename(tmp_path / "cekmecede")
    assert said_of_copies(command("status")[1])[1:] == [
        f"Kayıtlı en yeni kopya: {line}. Komut bu dosyayı şu anda bulamadı.",
        f"En yeni kopya: {described(here, '2 saat önce')}",
        "Silinen bilgileri hâlâ tutan kopya: 0"]


def test_the_status_beside_a_clock_that_ran_ahead(storage, folder, command):
    command("backup", "--to", folder)
    copy = copy_in(folder)
    ahead = copy.rename(folder / copy.name.replace(copy.name[11:15], "2090", 1))
    execute(storage, "UPDATE backup_copies SET copied_at = 3800000000, name = ?", ahead.name)
    assert said_of_copies(command("status")[1])[1] == (
        f"Kayıtlı bütün kopyalar gelecekteki bir tarihi taşıyor: {ahead}. Bilgisayarın saati ya kopya alınırken yanlıştı ya da"
        " şimdi yanlış.")


def test_the_status_of_a_copy_that_did_not_come_to_its_end(storage, folder, command):
    """The file holds every row of the database, so it counts among what a deletion has to reach."""
    execute(storage, "INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk)"
                     " VALUES(?,'.volleystat-unfinished-0a1b2c3d-0a1b2c3d.raw',?,1,0,0,'0a1b2c3d')", str(folder),
            backup.NO_DELETION)
    begun = folder / ".volleystat-unfinished-0a1b2c3d-0a1b2c3d.raw"
    begun.write_bytes(b"")
    execute(storage, "INSERT INTO backup_state(id, storage_id) VALUES(1, '0a1b2c3d')")
    assert said_of_copies(command("status")[1])[1:] == [
        NO_COPY,
        "Silinen bilgileri hâlâ tutan kopya: 0",
        f"Bir kopya {folder} klasöründe henüz tamamlanmadı. Kopya yarım kaldıysa çalışan sunucu klasöre ulaşınca yarım dosyayı"
        " siler."]
    delete_user(storage)
    assert said_of_copies(command("status")[1])[1:] == [
        NO_COPY, "Silinen bilgileri hâlâ tutan kopya: 1", f"  {folder}: 1", REPLACES]
    # Asking removed nothing.
    assert begun.is_file()


def test_a_lost_database_points_to_its_copy(storage, folder, tmp_path, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup")
    line = (f"En yeni kopya: {copy_in(folder)}. Veritabanını geri yüklemek için README dosyasındaki Yedek ve geri yükleme"
            " bölümünü izle.")
    empty = tmp_path / "bos"
    for words in (("status",), ("backup",)):
        assert command(*words, on=empty) == (1, [], [f"{empty} klasöründe VolleyStat veritabanı yok.", line])
    (storage / backup.DATABASE).write_bytes(b"x" * 5000)
    for words in (("status",), ("backup",)):
        code, out, err = command(*words)
        assert (code, out) == (1, []) and len(err) == 2 and err[1] == line
    monkeypatch.setenv(backup.SETTING, str(tmp_path / "yok"))
    assert len(command("status")[2]) == 1


def test_a_damaged_page_points_to_the_copy_too(storage, folder, command, monkeypatch):
    """The file still opens, and the check of the copy finds the damage."""
    monkeypatch.setenv(backup.SETTING, str(folder))
    command("backup")
    newest = copy_in(folder)
    monkeypatch.setattr(backup, "_damage", lambda _db: "row 1 missing from index")
    code, _out, err = command("backup")
    assert code == 1 and len(err) == 2 and str(newest) in err[1]


def test_what_the_command_says_of_a_damaged_copy_stays_true_on_a_full_disk(storage, folder, command, monkeypatch):
    """The disk of the copies damages the new file, after old ones made room for it."""
    for year in ("2020", "2021"):
        command("backup", "--to", folder)
        dated(copy_in(folder), year)
    newest, room = copy_in(folder), backup.Backups._room
    monkeypatch.setattr(backup.Backups, "_room", lambda self, folder: (
        room(self, folder)[0], room(self, folder)[0] - 1 if len(list(folder.iterdir())) == 3 else 10 ** 12))
    real = backup._damage
    for bad, line in (
        (".raw", f"{storage / 'volleystat.sqlite3'} veritabanı ya da onun yeni kopyası denetimden geçmedi (kötü bayt). Veritabanı"
                 f" ya da {folder} klasörünün diski bozuk olabilir. Komut klasörde duran en yeni kopyaya dokunmadı."),
        (".new", f"{folder} klasöründeki yeni kopya denetimden geçmedi ve komut onu sildi. Komut klasörde daha önce duran en"
                 " yeni kopyaya dokunmadı.")):
        monkeypatch.setattr(backup, "_damage", lambda db: (
            "kötü bayt" if db.execute("PRAGMA database_list").fetchone()[2].endswith(bad) else real(db)))
        code, out, err = command("backup", "--to", folder)
        assert (code, out, err[0]) == (1, [], line) and newest.is_file()
    # The first try took the oldest one.
    assert len(list(folder.iterdir())) == 2


def test_the_status_of_a_folder_without_a_readable_database(storage, tmp_path, command):
    empty = tmp_path / "bos"
    assert command("status", on=empty) == (1, [], [f"{empty} klasöründe VolleyStat veritabanı yok."])
    assert not empty.exists()
    broken = tmp_path / "bozuk"
    broken.mkdir()
    (broken / backup.DATABASE).write_bytes(b"x" * 5000)
    code, out, err = command("status", on=broken)
    assert (code, out) == (1, []) and err == [
        f"Komut {broken} klasöründeki veritabanını okuyamadı: file is not a database"]


@pytest.mark.parametrize("seconds, text", [(-5, "az önce"), (59, "az önce"), (60, "1 dakika önce"), (3599, "59 dakika önce"),
                                           (7200, "2 saat önce"), (86399, "23 saat önce"), (86400, "1 gün önce")])
def test_the_age_of_a_copy(seconds, text):
    assert admin._ago(seconds) == text
