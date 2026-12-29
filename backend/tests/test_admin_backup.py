"""python -m app.admin backup, restore and status: every line the operator reads. Every name is made up."""
import re
import sqlite3
from contextlib import closing
from datetime import datetime, timezone

import pytest

from app import admin, backup, media, quotas
from app.db import connector, migrate, new_id
from app.main import VERSION
from app.quotas import GIB
from app.storagelock import StorageLock
from tests.helpers import execute, rows, session_for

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


HOLDS = ["Kopya hesapları, takımları, logoları, maçları ve analiz sonuçlarını içerir.",
         "Kopya videoları ve davet kodlarının anahtarını içermez. Sunucunun diski bozulursa videolar kaybolur ve kaptanlar"
         " davetlerini yeniler."]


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


def test_a_copy_after_a_deletion_says_what_went(storage, folder, command, monkeypatch):
    command("backup", "--to", folder)
    delete_user(storage)
    monkeypatch.setattr(backup, "same_disk", lambda *_: True)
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
        f"{inside} klasörü depolama klasörünün içinde duruyor. Depolama klasörü kaybolursa kopyalar da kaybolur."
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
        f"Sunucu {folder} klasörüne daha önce kopya yazdı ve klasör şimdi hiçbir kopya göstermiyor. Burası takılı olmayan"
        " bir diskin boş yeri olabilir, bu yüzden komut klasöre kopya yazmadı. Kopyalar kaybolduysa önce şu komutu"
        f' çalıştır: python -m app.admin backup --forget "{folder}"'])
    delete_user(storage)
    assert command("backup", "--forget", folder) == (0, [
        f"Sunucu {folder} klasöründeki kopyaları artık izlemiyor.",
        "Bu kopyalardan 1 tanesi silinen bilgileri hâlâ tutuyor. Diski bulursan bu dosyaları elle sil."], [])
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
        "Kaptanlar davetlerini yeniler. Kullanılmamış kayıt kodları artık geçmez."]
    assert rows(after, "SELECT username FROM users") == [{"username": "test.kisi"}]
    assert command("restore", "--from", copy, on=after) == (1, [], [
        f"{after} klasöründe volleystat.sqlite3 dosyası var. Komut var olan bir veritabanının üstüne yazmaz. Boş bir klasör"
        " seç ya da bu dosyayı başka bir yere taşı."])


def test_a_restore_of_an_older_copy_names_the_newer_one(storage, folder, tmp_path, command):
    command("backup", "--to", folder)
    older = copy_in(folder)
    newer = folder / older.name.replace(older.name[11:15], "2090")
    newer.write_bytes(older.read_bytes())
    after = tmp_path / "yeni"
    assert command("restore", "--from", older, on=after)[1][-1] == (
        f"Aynı klasörde daha yeni bir kopya var: {newer.name}. O kopyayı istiyorsan sunucuyu başlatmadan"
        f" {after / 'volleystat.sqlite3'} dosyasını sil ve bu komutu o kopyayla yeniden çalıştır.")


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
        "Boş disk alanı: 120,50 GiB. Sunucu bu alanın 20 GiB kadarını yeni videolara vermez.",
        "Komut ffprobe programını buldu.",
        "Analizör ayarı (VOLLEYSTAT_ANALYZER): boş. Sunucuyu --analyzer seçeneğiyle başlattıysan komut o seçimi göremez.",
        "Bekleyen analiz: 0. Süren analiz: 0.",
        "Başarısız analiz yok.",
        "VOLLEYSTAT_BACKUP_DIR değişkeni bu komutun ortamında boş. Sunucu bu değişken olmadan her gün kopya almaz.",
        "Veritabanının kayıtlı hiçbir kopyası yok. Disk bozulursa bütün hesaplar, takımlar ve maçlar kaybolur."], [])
    # Asking made no lock file and changed no mark.
    assert not (storage / "server.lock").exists()


def test_the_status_of_a_server_in_trouble(storage, folder, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    monkeypatch.setenv("VOLLEYSTAT_ANALYZER", "demo")
    monkeypatch.setattr(media, "probe_available", lambda: False)
    monkeypatch.setattr(quotas, "free_bytes", lambda _path: 5 * GIB)
    give_video(storage)
    failed = give_video(storage)
    execute(storage, "UPDATE analysis_jobs SET state='FAILED', failure_code='VIDEO_UNREADABLE',"
                     " failure_message='Gizli bir yol: /home/x', finished_at='2026-12-01T11:00:00Z' WHERE id=?", failed)
    command("backup")
    newest = copy_in(folder)
    size = f"{newest.stat().st_size / 1024 ** 2:.2f}".replace(".", ",")
    delete_user(storage)
    folder.rename(folder.with_name("cekmecede"))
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
        f"Kopya klasörü: {folder}. Klasör şu anda yok, diski takılı olmayabilir.",
        f"En yeni kopya: {newest} ({size} MiB, az önce)",
        "Silinen bilgileri hâlâ tutan kopya: 1",
        f"  {folder}: 1",
        "Sunucu çalışırken ve bu klasörler yerindeyken yeni bir kopya alır ve eskilerini siler."]
    assert not [word for word in ("test.kisi", "Gizli", "media/", "/home/x") if word in "\n".join(out)]
    # The file of the lock stays behind when a server stops.
    assert command("status")[1][2] == "Bu klasörde şu anda hiçbir sunucu çalışmıyor."


def test_the_status_of_a_setting_that_is_wrong(storage, command, monkeypatch):
    monkeypatch.setenv(backup.SETTING, "kopyalar")
    code, out, _err = command("status")
    assert code == 0 and out[-2] == ("VOLLEYSTAT_BACKUP_DIR değişkeni klasörün tam yolunu ister. Değişkenin şimdiki değeri:"
                                     " kopyalar")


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
