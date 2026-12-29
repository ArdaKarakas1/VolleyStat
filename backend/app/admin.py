"""Operator commands for the local server: python -m app.admin [--storage PATH] <command>.

signup-code              print a one-time code that opens one registration (valid 7 days)
reset-password USERNAME  print a one-time temporary password and close every session of the account
legacy --list            list the matches stored before server 0.9, which belong to no account
legacy --assign USERNAME --match ID [--match ID]...
                         make the named matches personal matches of USERNAME
legacy --assign USERNAME --all
                         make every one of them a personal match of USERNAME, only on a server
                         with a single account
legacy --delete [--match ID]...
                         delete those matches with their uploads, videos, analyses and bytes
storage --top [N]        list the N accounts (10 without a number) that keep the most personal video,
                         and what all accounts keep together; it changes nothing
backup [--to FOLDER]     copy the database into FOLDER, or into the folder of VOLLEYSTAT_BACKUP_DIR, or into the
                         folder the server was started with
backup --forget FOLDER   stop looking after the copies in a folder whose disk is gone for good
restore --from FILE      make the database of an empty storage folder from a copy
status                   say whether a server runs, what it lacks, which analyses failed, and how old the newest
                         copy is

The commands work on the storage folder of the server (VOLLEYSTAT_STORAGE, or backend/storage).
They may run while the server runs, except restore.
"""
from __future__ import annotations

import argparse
import os
import sqlite3
import sys
import time
from contextlib import suppress
from pathlib import Path

from . import accounts, backup, deletion, jobs, media, quotas, storagelock, sweep
from .db import connector, empty_write_ahead_log, migrate
from .main import VERSION


class _Refused(Exception):
    """A check of the legacy command failed inside its transaction; nothing was changed."""


def default_storage() -> Path:
    return Path(os.environ.get("VOLLEYSTAT_STORAGE") or (Path(__file__).parent.parent / "storage")).resolve()


def legacy_list(db_path: Path) -> int:
    with connector(db_path)() as db:
        found = db.execute(
            "SELECT m.id, m.created_at, m.played_on, m.home_team, m.away_team,"
            " (SELECT COUNT(*) FROM uploads u WHERE u.match_id = m.id) AS uploads,"
            " (SELECT COUNT(*) FROM videos v WHERE v.match_id = m.id) AS videos,"
            " (SELECT COALESCE(SUM(u.expected_size), 0) FROM uploads u WHERE u.match_id = m.id"
            "  AND u.status IN ('UPLOADING', 'FINALIZING', 'COMPLETED')) AS bytes"
            " FROM matches m WHERE m.status = 'LEGACY' ORDER BY m.created_at, m.rowid").fetchall()
    if not found:
        print("Hiçbir hesaba bağlı olmayan maç yok.")
        return 0
    print("  ".join(("Maç kimliği", "Oluşturulma", "Maç günü", "Ev sahibi", "Konuk", "Yükleme", "Video", "Bayt")))
    for row in found:
        print("  ".join(str(value) for value in (row["id"], row["created_at"], row["played_on"] or "-", row["home_team"],
                                                  row["away_team"], row["uploads"], row["videos"], row["bytes"])))
    print(f"Sunucu hiçbir hesaba bağlı olmayan {len(found)} maç için {sum(row['bytes'] for row in found)} bayt tutuyor.")
    return 0


def _legacy_ids(db, wanted: list[str] | None) -> list[str]:
    """The LEGACY matches the command acts on: every one, or the named ones, each of which must be LEGACY."""
    legacy = [row["id"] for row in db.execute("SELECT id FROM matches WHERE status='LEGACY' ORDER BY rowid")]
    if wanted is None:
        return legacy
    for match_id in wanted:
        if match_id not in legacy:
            raise _Refused(f"Match {match_id} is not a legacy match.")
    return list(dict.fromkeys(wanted))


def legacy_assign(db_path: Path, username: str, wanted: list[str] | None) -> int:
    """Give LEGACY matches to one account: the named ones, or every one (`wanted` None, from --all).

    Server 0.8 read no session on the match routes, so nothing on the server tells which account
    uploaded a LEGACY match. --all therefore runs only on a server with a single account: with more,
    it could hand one person's videos to another, and the operator names each match instead."""
    # The checks run in the write transaction that changes the rows, so the server can not change a
    # match between a check and the change.
    with connector(db_path)(write=True) as db:
        user = db.execute("SELECT id FROM users WHERE username=?", (username,)).fetchone()
        if user is None:
            raise _Refused(f"No account has the username {username!r}.")
        if wanted is None:
            count = db.execute("SELECT COUNT(*) FROM users").fetchone()[0]
            if count > 1:
                raise _Refused(f"This server has {count} accounts, so --all could give one person's matches to another."
                               " Name each match with --match; legacy --list shows their teams and dates.")
        chosen = _legacy_ids(db, wanted)
        bound = [db.execute("SELECT id, played_on, home_team, away_team FROM matches WHERE id=?", (match_id,)).fetchone()
                 for match_id in chosen]
        for match_id in chosen:
            db.execute("UPDATE matches SET status='PERSONAL', owner_user_id=? WHERE id=? AND status='LEGACY'",
                       (user["id"], match_id))
        # No quota check: the operator decides, and the number of bytes says what the account now holds.
        marks = ",".join("?" * len(chosen))
        held = db.execute(f"SELECT COALESCE(SUM(expected_size), 0) FROM uploads WHERE match_id IN ({marks})"
                          " AND status IN ('UPLOADING', 'FINALIZING', 'COMPLETED')", chosen).fetchone()[0] if chosen else 0
    for row in bound:
        print("  ".join(str(value) for value in (row["id"], row["played_on"] or "-", row["home_team"], row["away_team"])))
    print(f"Komut {len(chosen)} maçı {username} hesabına bağladı ({held} bayt).")
    return 0


def legacy_delete(db_path: Path, storage: Path, wanted: list[str] | None) -> int:
    files = deletion.MediaFiles(storage)
    with connector(db_path)(write=True) as db:
        chosen = _legacy_ids(db, wanted)
        # The uptime the server stored at its last pass or stop. A running server has run on since its last
        # pass, so a verification looks younger here than it is, never older. A verification without a token
        # is abandoned at once (deletion.finalizing): server 0.8 wrote none.
        at = sweep.stored_uptime(db)
        for match_id in chosen:
            if deletion.finalizing(db, match_id, at):
                raise _Refused(f"Match {match_id} has an upload that is being verified.")
        removed = [deletion.delete_match_rows(db, files, match_id) for match_id in chosen]
        # The bytes go before the commit, as with every deletion. A running analysis of a deleted job
        # stops at its next heartbeat: this is another process and can not reach the worker.
        for each in removed:
            each.unlink()
    empty_write_ahead_log(db_path)
    print(f"Komut {len(chosen)} maçı sildi.")
    return 0


def _gib(size: int) -> str:
    """The size with two decimals and a Turkish comma."""
    return f"{size / quotas.GIB:.2f}".replace(".", ",") + " GiB"


def storage_top(db_path: Path, most: int) -> int:
    """List the accounts with the most personal video, as the quota counts it (quotas.personal_used): the videos
    at the size their uploads declared, and an unfinished upload at its whole size."""
    marks = ",".join("?" * len(quotas.COUNTED))
    with connector(db_path)() as db:
        found = db.execute(
            "SELECT o.username, o.signup_via, SUM(u.expected_size) AS bytes"
            " FROM uploads u JOIN matches m ON m.id = u.match_id JOIN users o ON o.id = m.owner_user_id"
            f" WHERE m.status = 'PERSONAL' AND u.status IN ({marks})"
            " GROUP BY o.id ORDER BY bytes DESC, o.username", quotas.COUNTED).fetchall()
    if not found:
        print("Hiçbir hesap kişisel video tutmuyor.")
        return 0
    print("  ".join(("Kullanıcı adı", "Kayıt yolu", "Kullanılan", "Sınır")))
    for row in found[:most]:
        limit, _unfinished = quotas.personal_quota(row["signup_via"])
        print("  ".join((row["username"], row["signup_via"], _gib(row["bytes"]), f"{limit // quotas.GIB} GiB")))
    print(f"Sunucu {len(found)} hesabın kişisel videoları için {_gib(sum(row['bytes'] for row in found))} ayırdı."
          f" Havuzun sınırı {quotas.PERSONAL_POOL // quotas.GIB} GiB.")
    return 0


# --- copies of the database ---------------------------------------------------------------------------------

# How many failed analyses the status names.
FAILURES_SHOWN = 5

# The operator reads these in the worst hour of the server, so they speak the language of the other lines here. The
# server's log says the same in English (backup.Refused.LINES).
REFUSALS = {
    "NOT_FULL_PATH": "{setting} değişkeni klasörün tam yolunu ister. Değişkenin şimdiki değeri: {folder}",
    "INSIDE_STORAGE": "{folder} klasörü depolama klasörünün kendisi ya da onun içinde. Depolama klasörü kaybolursa"
                      " kopyalar da kaybolur. Başka bir klasör seç.",
    "FOLDER_MISSING": "{folder} klasörü yok. Klasör başka bir diskteyse o diski tak. Yeni bir klasör istiyorsan önce"
                      " klasörü oluştur.",
    "NOT_THE_FOLDER": "Sunucu {folder} klasörüne daha önce dosya yazdı ve klasör şimdi bu dosyaların hiçbirini göstermiyor."
                      " Burası takılı olmayan bir diskin boş yeri olabilir, bu yüzden komut klasöre kopya yazmadı."
                      " Dosyalar kaybolduysa önce şu komutu çalıştır: python -m app.admin backup --forget {quoted}",
    "OTHER_DISK": "Sunucunun {folder} klasörüne yazdığı {count} eski dosya orada yok. Bu dosyalar o klasörün yerinde daha"
                  " önce duran başka bir diskte olabilir. Sen o diski takınca sunucu onları siler. Disk kaybolduysa şu"
                  " komutu çalıştır: python -m app.admin backup --forget {quoted}",
    "OTHER_STORAGE": "{folder} klasöründeki kopyalar {storage} depolama klasörüne ait ve o klasör hâlâ duruyor. Komut bu"
                     " kopyalara dokunmadı. Bu depolama klasörü için --to ile başka bir kopya klasörü seç. {storage}"
                     " klasörünü artık kullanmıyorsan o klasörün adını değiştir.",
    "STAYS": "Komut eski {file} dosyasını silemedi: {reason}. Dosyayı başka bir program açık tutuyor olabilir. Çalışan"
             " sunucu dosyayı silmeyi yeniden dener.",
    "NO_SPACE": "{folder} klasörünün diskinde {free} boş yer var. Kopya {needed} yer ister. Diskte yer aç ya da başka bir"
                " klasör seç.",
    "DAMAGED": "{file} veritabanı ya da onun yeni kopyası denetimden geçmedi ({reason}). Veritabanı ya da {folder}"
               " klasörünün diski bozuk olabilir. Komut klasörde duran en yeni kopyaya dokunmadı.",
    "COPY_DAMAGED": "{folder} klasöründeki yeni kopya denetimden geçmedi ve komut onu sildi. Komut klasörde daha önce duran"
                    " en yeni kopyaya dokunmadı.",
    "BUSY": "Sunucu ya da başka bir komut şu anda kopya alıyor. Komutu biraz sonra yeniden çalıştır.",
    "FAILED": "Komut {folder} klasörünü kullanamadı: {reason}",
    "NO_FILE": "{file} dosyası yok.",
    "NOT_A_COPY": "{file} dosyası bir VolleyStat veritabanı değil.",
    "UNUSABLE": "Komut {file} dosyasını kullanamadı: {reason}",
    "NEWER": "{file} dosyasını sunucunun {version} sürümü yazdı. Buradaki sunucu {own} sürümünde. Önce sunucuyu güncelle.",
    "HAS_DATABASE": "{storage} klasöründe {file} dosyası var. Komut var olan bir veritabanının üstüne yazmaz. Boş bir"
                    " klasör seç ya da adı volleystat.sqlite3 ile başlayan dosyaları başka bir yere taşı.",
    "IN_USE": "{storage} klasöründe bir sunucu çalışıyor. Önce sunucuyu durdur.",
    "NOT_KNOWN": "Sunucunun {folder} klasöründe kayıtlı bir kopyası yok.",
    "STILL_THERE": "{folder} klasöründe sunucunun kopyaları duruyor. Bu kopyaları istemiyorsan önce dosyaları sil.",
}
# Where `status` says it otherwise: it asked only, and it wrote nothing.
SEEN = {
    "FOLDER_MISSING": "{folder} klasörü şu anda yok, diski takılı olmayabilir.",
    "NOT_THE_FOLDER": "{folder} klasörü sunucunun oraya yazdığı dosyaların hiçbirini göstermiyor. Sunucu bu klasöre kopya"
                      " yazmaz. Doğru diski tak. Dosyalar kaybolduysa şu komutu çalıştır: python -m app.admin backup --forget"
                      " {quoted}",
}


def refused_line(problem: backup.Refused, lines: dict[str, str] = REFUSALS) -> str:
    sizes = {name: _mib(problem.values[name]) for name in ("free", "needed") if name in problem.values}
    return lines.get(problem.code, REFUSALS[problem.code]).format(**{**problem.values, **sizes})


def _mib(size: int) -> str:
    return f"{size / 1024 ** 2:.2f}".replace(".", ",") + " MiB"


def _ago(seconds: float) -> str:
    for length, unit in ((24 * 3600, "gün"), (3600, "saat"), (60, "dakika")):
        if seconds >= length:
            return f"{int(seconds // length)} {unit} önce"
    return "az önce"


def _settings_of_the_server(db_path: Path) -> tuple[Path | None, int] | None:
    """The backup folder and the disk floor that the server was started with last, or None when none ran yet. This
    terminal may lack the settings that the server has."""
    with connector(db_path)() as db:
        row = db.execute("SELECT backup_folder, disk_floor FROM server_run WHERE id = 1").fetchone()
    return None if row is None else (Path(row["backup_folder"]) if row["backup_folder"] else None, row["disk_floor"])


def backup_now(db_path: Path, storage: Path, named: str | None) -> int:
    folder = backup.backup_folder(named, storage) if named is not None else backup.configured_folder(storage)
    if folder is None and named is None:
        folder = (_settings_of_the_server(db_path) or (None,))[0]
    if folder is None:
        print(f"Komut kopyayı yazacağı klasörü bilmiyor. Klasörü --to ile ya da {backup.SETTING} değişkeniyle ver.",
              file=sys.stderr)
        return 1
    kept = backup.Backups(storage, connector(db_path), VERSION).keep(folder, at_once=True, wait=backup.LOCK_WAIT_SECONDS)
    print(f"Komut veritabanını kopyaladı: {kept.made.path} ({_mib(kept.made.size)})")
    print("Kopyada hesaplar, takımlar, logolar, maçlar ve analiz sonuçları var.")
    print("Kopyada videolar, davetler ve davet kodlarının anahtarı yok. Sunucunun diski bozulursa videolar kaybolur ve"
          " kaptanlar davetlerini yeniler.")
    if kept.outdated:
        print(f"Komut silinen bilgileri hâlâ tutan {kept.outdated} eski kopyayı sildi.")
    if backup.same_disk(folder, storage):
        print("Kopya klasörü ile depolama klasörü aynı diskte görünüyor. Bu disk bozulursa ikisi birlikte kaybolur.")
    if backup.in_checkout(folder):
        print("Kopya klasörü sunucunun program klasörünün içinde. Program klasörünü silen kişi kopyaları da siler.")
    if kept.problem is not None:
        print(refused_line(kept.problem), file=sys.stderr)
        return 1
    return 0


def backup_forget(db_path: Path, storage: Path, named: str) -> int:
    copies = backup.Backups(storage, connector(db_path), VERSION)
    # A server on another system can have written the folder down, and this one would take D:\ for a name in its own.
    folder = Path(named) if Path(named) in copies.unseen() else Path(os.path.abspath(named))
    outdated = copies.forget(folder)
    print(f"Komut {folder} klasöründe bulamadığı kopyaların kaydını sildi.")
    if outdated:
        print(f"Bu kopyalardan {outdated} tanesi bir silmeden önceye ait.")
    # Said for current ones too: the next deletion makes old ones of them, and nobody will tell the operator then. A disk
    # with a new letter is not lost, and what lies on it can be the only copies there are.
    print("Sunucu bu kopyaları artık bu yolda aramaz. Aynı disk şimdi başka bir yolda kopya klasörünse dosyalara dokunma."
          " Diski kaybettiysen ve sonra bulursan klasördeki adında volleystat geçen bütün dosyaları sil.")
    return 0


def restore(source: Path, storage: Path) -> int:
    if source.is_dir():
        newest = backup.newest_copy(source)
        print(f"{source} bir klasör. --from ile klasördeki kopya dosyasını ver." + (
            f" Klasördeki en yeni kopya: {newest}" if newest is not None else ""), file=sys.stderr)
        return 1
    found = backup.restore(source, storage, VERSION)
    print(f"Komut veritabanını {storage} klasörüne geri yükledi.")
    print(f"Veritabanında {found.accounts} hesap, {found.matches} maç ve {found.videos} video kaydı var.")
    if not found.accounts and found.another is not None:
        print(f"Bu kopyada hiç hesap yok. Aynı klasörde başka bir depolama klasörünün kopyası da var: {found.another}")
    if found.copied_at is not None:
        print(f"Kopyanın zamanı: {found.copied_at} (UTC). Kişilerin daha sonra ekledikleri kopyada yok. Kişilerin daha"
              " sonra sildikleri kopyada duruyor olabilir.")
    if found.missing_videos:
        # A phone may still hold its own recording, so nobody can say here that the app plays none of them.
        print(f"Komut {found.missing_videos} videonun dosyasını bu klasörde bulamadı. Sunucu bu videoları artık"
              " gönderemez. Analiz sonuçları veritabanında duruyor.")
    if found.unknown_files:
        print(f"media klasöründe kopyanın tanımadığı {found.unknown_files} dosya var. Komut bu dosyalara dokunmadı.")
    print("Herkes yeniden giriş yapar. Kopyadan sonra şifresini değiştiren kişi eski şifresiyle girer.")
    print("Kaptanlar davetlerini yeniler. Kullanılmamış kayıt kodları artık geçmez.")
    for newer, then in ((found.stays, "Kopya sunucunun kopya klasöründeyse biri bir şey silene kadar sunucu ona dokunmaz."
                                      " Bir oyuncunun takımdan ayrılması da silme sayılır. Ondan sonra sunucu o kopyayı da"
                                      " siler."),
                        (found.goes, "O kopyada bu veritabanından silinen bilgiler duruyor olabilir. Kopya sunucunun kopya"
                                     " klasöründeyse sunucu açılınca onu siler.")):
        if newer is not None:
            print(f"Daha yeni tarihli bir kopya var: {newer}. O kopyayı istiyorsan sunucuyu başlatmadan"
                  f" {storage / backup.DATABASE} dosyasını sil ve bu komutu o kopyayla yeniden çalıştır. {then}")
    for folder in found.unseen:
        print(f"Komut {folder} kopya klasörünü bulamadı ve oradaki kopyalara bakamadı. O klasörde daha yeni bir kopya"
              " olabilir.")
    for folder in found.elsewhere:
        print(f"Bu veritabanının {folder} klasöründe de kopyaları olabilir. Sunucu ancak {backup.SETTING} değişkeniyle"
              " açılırsa bu klasöre bakar ve oradaki eski kopyaları siler. Klasör kaybolduysa şu komutu çalıştır: python -m"
              f" app.admin backup --forget {backup.quoted(folder)}")
    if found.videos == found.missing_videos and not found.unknown_files:
        # A folder with videos is the storage of a server and no place of a rehearsal. Nobody may read here that it can go.
        print(f"Bu bir denemeyse deneme sunucusuna asıl kopya klasörünü verme ve denemeden sonra {storage} klasörünü sil,"
              " çünkü asıl sunucu bu klasördeki bilgileri silemez.")
    return 0


def _point_to_a_copy(storage: Path) -> None:
    """In the hour the copies are made for, the operator should not have to look for them."""
    newest = None
    with suppress(backup.Refused, OSError):
        folder = backup.configured_folder(storage)
        newest = backup.newest_copy(folder) if folder is not None else None
    if newest is not None:
        print(f"En yeni kopya: {newest}. Veritabanını geri yüklemek için README dosyasındaki Yedek ve geri yükleme bölümünü"
              " izle.", file=sys.stderr)


def status(db_path: Path, storage: Path) -> int:
    """What the operator can not see in the app. It names no person, no team and no video."""
    print(f"Depolama klasörü: {storage}")
    print(f"Sunucu sürümü: {VERSION}")
    running = storagelock.in_use(storage)
    print("Bu klasörde şu anda bir sunucu çalışıyor." if running
          else "Bu klasörde şu anda hiçbir sunucu çalışmıyor.")
    last = _settings_of_the_server(db_path)
    _disk_status(storage, last[1] if running and last is not None else None)
    print("Komut ffprobe programını buldu." if media.probe_available() else
          "Komut ffprobe programını bulamadı. Sunucu ffprobe olmadan hiçbir videoyu denetleyemez ve analiz edemez.")
    print(f"Analizör ayarı (VOLLEYSTAT_ANALYZER): {os.environ.get('VOLLEYSTAT_ANALYZER') or 'boş'}. Sunucuyu --analyzer"
          " seçeneğiyle başlattıysan komut o seçimi göremez.")
    with connector(db_path)() as db:
        waiting, going = (db.execute("SELECT COUNT(*) FROM analysis_jobs WHERE state=?", (state,)).fetchone()[0]
                          for state in jobs.ACTIVE_STATES)
        failed = db.execute("SELECT finished_at, failure_code, id FROM analysis_jobs WHERE state=?"
                            " ORDER BY finished_at DESC, rowid DESC LIMIT ?", (jobs.FAILED, FAILURES_SHOWN)).fetchall()
    print(f"Bekleyen analiz: {waiting}. Süren analiz: {going}.")
    print("Son başarısız analizler:" if failed else "Başarısız analiz yok.")
    for row in failed:
        print("  ".join(("", row["finished_at"] or "-", row["failure_code"] or "-", row["id"])))
    _backup_status(db_path, storage, running, last)
    return 0


def _disk_status(storage: Path, floor: int | None) -> None:
    """The free space against the floor of the server that runs. Without one (None), the floor of this terminal has to
    do, and the line says so."""
    free = quotas.free_bytes(storage)
    print(f"Boş disk alanı: {_gib(free)}.", end=" ")
    if floor is not None:
        print(f"Sunucu bu alanın {floor // quotas.GIB} GiB kadarını yeni videolara vermez." if free >= floor else
              f"Alan {floor // quotas.GIB} GiB sınırının altında olduğu için sunucu yeni video kabul etmez.")
        return
    try:
        floor = quotas.settings()
    except ValueError:
        print("VOLLEYSTAT_DISK_FLOOR_GIB değişkeni GiB olarak bir tam sayı ister, bu yüzden sunucu bu terminalde açılmaz."
              f" Değişkenin şimdiki değeri: {os.environ.get('VOLLEYSTAT_DISK_FLOOR_GIB')}")
        return
    print(f"Sunucu bu terminaldeki ayarla bu alanın {floor // quotas.GIB} GiB kadarını yeni videolara vermez."
          if free >= floor else
          f"Alan bu terminaldeki {floor // quotas.GIB} GiB sınırının (VOLLEYSTAT_DISK_FLOOR_GIB) altında, bu yüzden sunucu"
          " bu ayarla yeni video kabul etmez.")


def _backup_status(db_path: Path, storage: Path, running: bool, last: tuple[Path | None, int] | None) -> None:
    """Which folder gets the copies, whether the server can write there, and what the folders hold."""
    said = set()

    def say(problem: backup.Refused | None) -> None:
        line = refused_line(problem, {**REFUSALS, **SEEN}) if problem is not None else None
        if line is not None and line not in said:
            said.add(line)
            print(line)

    copies_of_it = backup.Backups(storage, connector(db_path), VERSION)
    folder = None
    if running and last is not None:
        folder = last[0]
        print(f"Çalışan sunucunun kopya klasörü: {folder}" if folder is not None else
              f"Çalışan sunucu {backup.SETTING} değişkeni olmadan açıldı ve günlük kopya almıyor.")
    else:
        try:
            folder = backup.configured_folder(storage)
            print(f"Kopya klasörü: {folder}" if folder is not None else
                  f"Bu terminalde {backup.SETTING} değişkeni boş. Sunucu bu değişken olmadan günlük kopya almaz." + (
                      f" Sunucu son açılışta {last[0]} klasörünü kullandı." if last is not None and last[0] else ""))
        except backup.Refused as problem:
            say(problem)
    unseen = copies_of_it.unseen()
    if folder is not None:
        problem = copies_of_it.obstacle(folder)
        say(problem)
        if problem is None:
            # This command reads the folder itself.
            unseen = backup.beside(folder, unseen)
    mark, known = copies_of_it.known()
    if folder is not None:
        known = sorted(known + copies_of_it.unknown(folder), key=lambda copy: copy.name, reverse=True)
    later = backup.newer(known, time.time())
    _newest_status([copy for copy in known if copy.whole and copy not in later])
    if later:
        print(f"Bu veritabanından daha yeni bilgi taşıyabilen kopya: {len(later)}. En yenisi: {later[0].path}")
        print("Biri bir şey silene kadar sunucu bu kopyalara dokunmaz. Bir oyuncunun takımdan ayrılması da silme sayılır."
              " Ondan sonra sunucu bu kopyaları da siler. Onlardan birini istiyorsan README dosyasındaki Yedek ve geri yükleme"
              " bölümünü izle.")
    outdated = [copy for copy in known if copy.mark != mark]
    # A 0 would be a guess as long as nobody looked into one of the folders.
    if outdated or known and not unseen:
        print(f"Silinen bilgileri hâlâ tutan kopya: {len(outdated)}")
    full = True
    for path in dict.fromkeys(copy.folder for copy in outdated):
        print(f"  {path}: {sum(copy.folder == path for copy in outdated)}")
        problem = copies_of_it.obstacle(path)
        say(problem)
        full = full and problem is not None and problem.code == "NO_SPACE"
    if outdated:
        print("Sen diskte yer açınca çalışan sunucu yeni bir kopya alır ve eski kopyaları siler." if full else
              "Sunucu çalışırken bu klasörlere ulaşınca yeni bir kopya alır ve eski kopyaları siler.")
    for path in unseen:
        print(f"Sunucu geri yüklemeden beri {path} klasörüne bakmadı. O klasördeki kopyalar silinen bilgileri tutuyor"
              " olabilir.")
        print(f"  Klasör yerindeyse şu komutu çalıştır: python -m app.admin backup --to {backup.quoted(path)}")
        print(f"  Klasör kaybolduysa şu komutu çalıştır: python -m app.admin backup --forget {backup.quoted(path)}")
    for path in dict.fromkeys(copy.folder for copy in known if not copy.whole and copy.mark == mark):
        print(f"Bir kopya {path} klasöründe henüz tamamlanmadı. Kopya yarım kaldıysa çalışan sunucu klasöre ulaşınca yarım"
              " dosyayı siler.")


def _newest_status(copies: list[backup.Copy]) -> None:
    """The newest copy, and whether it can be seen. The table alone would name a copy whose disk died."""
    if not copies:
        print("Sunucu bu veritabanının hiçbir kopyasını kaydetmemiş. Kopya yoksa ve disk bozulursa bütün hesaplar, takımlar"
              " ve maçlar kaybolur.")
        return
    now = time.time()
    dated = [copy for copy in copies if not backup.from_the_future(copy, now)]
    if not dated:
        print(f"Kayıtlı bütün kopyalar gelecekteki bir tarihi taşıyor: {copies[0].path}. Bilgisayarın saati ya kopya"
              " alınırken yanlıştı ya da şimdi yanlış.")
        return
    seen = next((copy for copy in dated if copy.path.is_file()), None)
    if seen != dated[0]:
        print(f"Kayıtlı en yeni kopya: {_described(dated[0], now)}. Komut bu dosyayı şu anda bulamadı.")
    if seen is not None:
        print(f"En yeni kopya: {_described(seen, now)}")


def _described(copy: backup.Copy, now: float) -> str:
    return f"{copy.path} ({_mib(copy.size)}, {_ago(now - copy.at)})"


def _count(text: str) -> int:
    if not (text.isascii() and text.isdigit() and int(text) > 0):
        raise argparse.ArgumentTypeError(f"{text!r} is not a whole number of 1 or more")
    return int(text)


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        # Output that Windows writes into a file can lack the letters of a line. The line loses them, and the command
        # does not end between two lines.
        sys.stdout.reconfigure(errors="replace")
    parser = argparse.ArgumentParser(prog="python -m app.admin", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--storage", type=Path, default=None, help="Storage folder of the server")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("signup-code", help="Print a one-time code that opens one registration")
    reset = commands.add_parser("reset-password", help="Print a temporary password and close every session")
    reset.add_argument("username")
    legacy = commands.add_parser("legacy", help="List, assign or delete the matches that belong to no account")
    action = legacy.add_mutually_exclusive_group(required=True)
    action.add_argument("--list", action="store_true", help="List the matches that belong to no account")
    action.add_argument("--assign", metavar="USERNAME", help="Make them personal matches of this account")
    action.add_argument("--delete", action="store_true", help="Delete them with their uploads, videos and bytes")
    legacy.add_argument("--match", metavar="ID", action="append", help="Act on this match only (repeatable)")
    legacy.add_argument("--all", action="store_true",
                        help="With --assign: every match that belongs to no account (a server with one account only)")
    disk = commands.add_parser("storage", help="List the accounts that keep the most personal video")
    disk.add_argument("--top", metavar="N", type=_count, nargs="?", const=10, required=True,
                      help="How many accounts to list (10 without a number)")
    copy = commands.add_parser("backup", help="Copy the database into a folder")
    where = copy.add_mutually_exclusive_group()
    where.add_argument("--to", metavar="FOLDER", help=f"The folder (default: {backup.SETTING})")
    where.add_argument("--forget", metavar="FOLDER", help="Stop looking after the copies in this folder")
    commands.add_parser("restore", help="Make the database of an empty storage folder from a copy").add_argument(
        "--from", dest="source", metavar="FILE", type=Path, required=True, help="The copy")
    commands.add_parser("status", help="Say what the server lacks and how old the newest copy is")
    args = parser.parse_args(argv)
    if args.command == "legacy":
        if args.list and args.match:
            legacy.error("--match can not be used with --list")
        if args.all and args.assign is None:
            legacy.error("--all goes only with --assign")
        if args.assign is not None and not args.match and not args.all:
            legacy.error("--assign needs --match ID for each match, or --all on a server with one account")
        if args.all and args.match:
            legacy.error("--all can not be used with --match")
    if args.command == "backup":
        # What a variable gives that this terminal does not have. An empty path means the folder of the terminal, and
        # that is the checkout.
        if args.forget is not None and not args.forget.strip():
            copy.error("--forget needs a folder")
        args.to = args.to if args.to is not None and args.to.strip() else None
    storage = (args.storage or default_storage()).resolve()
    if args.command == "storage":
        # A mistyped folder must not become an empty server that says nobody keeps a video.
        db_path = storage / "volleystat.sqlite3"
        if not db_path.is_file():
            print(f"The folder {storage} holds no VolleyStat database.", file=sys.stderr)
            return 1
        # Storage of an earlier server gets its new tables here, as the next start of the server would give them.
        migrate(db_path)
        return storage_top(db_path, args.top)
    if args.command in ("backup", "restore", "status"):
        try:
            if args.command == "restore":
                return restore(args.source.absolute(), storage)
            db_path = storage / backup.DATABASE
            if not db_path.is_file():
                print(f"{storage} klasöründe VolleyStat veritabanı yok.", file=sys.stderr)
                _point_to_a_copy(storage)
                return 1
            migrate(db_path)
            if args.command == "status":
                return status(db_path, storage)
            if args.forget is not None:
                return backup_forget(db_path, storage, args.forget)
            return backup_now(db_path, storage, args.to)
        except KeyboardInterrupt:
            # These three can take a while. What the command began is gone by now, or the next one removes it.
            print("Sen komutu bitmeden durdurdun.", file=sys.stderr)
            return 130
        except backup.Refused as problem:
            print(refused_line(problem), file=sys.stderr)
            if problem.code == "DAMAGED":
                _point_to_a_copy(storage)
        except OSError as error:
            print(f"Komut {storage} klasörünü kullanamadı: {error.strerror or error}", file=sys.stderr)
        except sqlite3.Error as error:
            print(f"Komut {storage} klasöründeki veritabanını okuyamadı: {error}" if args.command != "restore" else
                  f"Komut {storage} klasörünü kullanamadı: {error}", file=sys.stderr)
            # SQLite calls only a damaged file a DatabaseError. A locked one, for instance, has a class of its own.
            if args.command != "restore" and type(error) is sqlite3.DatabaseError:
                _point_to_a_copy(storage)
        return 1
    storage.mkdir(parents=True, exist_ok=True, mode=0o700)
    db_path = storage / "volleystat.sqlite3"
    if args.command == "signup-code":
        print("Kayıt kodu (7 gün geçerli, bir kayıt açar):")
        print(accounts.issue_operator_code(db_path, "SIGNUP"))
        return 0
    if args.command == "legacy":
        migrate(db_path)
        try:
            if args.list:
                return legacy_list(db_path)
            if args.assign is not None:
                return legacy_assign(db_path, args.assign, None if args.all else args.match)
            return legacy_delete(db_path, storage, args.match)
        except _Refused as refusal:
            print(str(refusal), file=sys.stderr)
            return 1
    temporary = accounts.reset_password(db_path, args.username)
    if temporary is None:
        print(f"No account has the username {args.username!r}.", file=sys.stderr)
        return 1
    print("Geçici şifre (kişi giriş yaptıktan sonra uygulama yeni bir şifre önerir):")
    print(temporary)
    return 0


if __name__ == "__main__":
    sys.exit(main())
