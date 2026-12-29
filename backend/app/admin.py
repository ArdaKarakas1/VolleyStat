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
backup [--to FOLDER]     copy the database into FOLDER, or into the folder of VOLLEYSTAT_BACKUP_DIR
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
    "INSIDE_STORAGE": "{folder} klasörü depolama klasörünün içinde duruyor. Depolama klasörü kaybolursa kopyalar da"
                      " kaybolur. Başka bir klasör seç.",
    "FOLDER_MISSING": "{folder} klasörü yok. Klasör başka bir diskteyse o diski tak. Yeni bir klasör istiyorsan önce"
                      " klasörü oluştur.",
    "NOT_THE_FOLDER": "Sunucu {folder} klasörüne daha önce kopya yazdı ve klasör şimdi hiçbir kopya göstermiyor. Burası"
                      " takılı olmayan bir diskin boş yeri olabilir, bu yüzden komut klasöre kopya yazmadı. Kopyalar"
                      " kaybolduysa önce şu komutu çalıştır: python -m app.admin backup --forget \"{folder}\"",
    "OTHER_STORAGE": "{folder} klasöründeki kopyalar {storage} depolama klasörüne ait ve o klasör hâlâ duruyor. Komut bu"
                     " kopyalara dokunmadı. Başka bir kopya klasörü seç ya da eski depolama klasörünü kaldır.",
    "NO_SPACE": "{folder} klasörünün diskinde {free} boş yer var. Kopya {needed} yer ister.",
    "DAMAGED": "{file} veritabanının kopyası denetimden geçmedi ({reason}). Veritabanı ya da {folder} klasörünün diski"
               " bozuk olabilir. Komut eski kopyalara dokunmadı.",
    "COPY_DAMAGED": "{folder} klasöründeki yeni kopya denetimden geçmedi. Komut yeni kopyayı sildi ve eski kopyalara"
                    " dokunmadı.",
    "BUSY": "Sunucu ya da başka bir komut şu anda kopya alıyor. Komutu biraz sonra yeniden çalıştır.",
    "FAILED": "Komut {folder} klasörünü kullanamadı: {reason}",
    "NO_FILE": "{file} dosyası yok.",
    "NOT_A_COPY": "{file} dosyası bir VolleyStat veritabanı değil.",
    "UNUSABLE": "Komut {file} dosyasını kullanamadı: {reason}",
    "NEWER": "{file} dosyasını sunucunun {version} sürümü yazdı. Buradaki sunucu {own} sürümünde. Önce sunucuyu güncelle.",
    "HAS_DATABASE": "{storage} klasöründe {file} dosyası var. Komut var olan bir veritabanının üstüne yazmaz. Boş bir"
                    " klasör seç ya da bu dosyayı başka bir yere taşı.",
    "IN_USE": "{storage} klasöründe bir sunucu çalışıyor. Önce sunucuyu durdur.",
    "NOT_KNOWN": "Sunucunun {folder} klasöründe kayıtlı bir kopyası yok.",
    "STILL_THERE": "{folder} klasöründe sunucunun kopyaları duruyor. Bu kopyaları istemiyorsan önce dosyaları sil.",
}


def refused_line(problem: backup.Refused) -> str:
    sizes = {name: _mib(problem.values[name]) for name in ("free", "needed") if name in problem.values}
    return REFUSALS[problem.code].format(**{**problem.values, **sizes})


def _mib(size: int) -> str:
    return f"{size / 1024 ** 2:.2f}".replace(".", ",") + " MiB"


def _ago(seconds: float) -> str:
    for length, unit in ((24 * 3600, "gün"), (3600, "saat"), (60, "dakika")):
        if seconds >= length:
            return f"{int(seconds // length)} {unit} önce"
    return "az önce"


def backup_now(db_path: Path, storage: Path, named: str | None) -> int:
    folder = backup.backup_folder(named, storage) if named is not None else backup.configured_folder(storage)
    if folder is None:
        print(f"Komut kopyayı yazacağı klasörü bilmiyor. Klasörü --to ile ya da {backup.SETTING} değişkeniyle ver.",
              file=sys.stderr)
        return 1
    kept = backup.Backups(storage, connector(db_path), VERSION).keep(folder, at_once=True, wait=backup.LOCK_WAIT_SECONDS)
    print(f"Komut veritabanını kopyaladı: {kept.made.path} ({_mib(kept.made.size)})")
    print("Kopya hesapları, takımları, logoları, maçları ve analiz sonuçlarını içerir.")
    print("Kopya videoları ve davet kodlarının anahtarını içermez. Sunucunun diski bozulursa videolar kaybolur ve"
          " kaptanlar davetlerini yeniler.")
    if kept.outdated:
        print(f"Komut silinen bilgileri hâlâ tutan {kept.outdated} eski kopyayı sildi.")
    if backup.same_disk(folder, storage):
        print("Kopya klasörü ile depolama klasörü aynı diskte görünüyor. Bu disk bozulursa ikisi birlikte kaybolur.")
    return 0


def backup_forget(db_path: Path, storage: Path, named: str) -> int:
    folder = Path(os.path.abspath(named))
    outdated = backup.Backups(storage, connector(db_path), VERSION).forget(folder)
    print(f"Sunucu {folder} klasöründeki kopyaları artık izlemiyor.")
    if outdated:
        print(f"Bu kopyalardan {outdated} tanesi silinen bilgileri hâlâ tutuyor. Diski bulursan bu dosyaları elle sil.")
    return 0


def restore(source: Path, storage: Path) -> int:
    found = backup.restore(source, storage, VERSION)
    print(f"Komut veritabanını {storage} klasörüne geri yükledi.")
    print(f"Veritabanında {found.accounts} hesap, {found.matches} maç ve {found.videos} video kaydı var.")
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
    if found.newer is not None:
        print(f"Aynı klasörde daha yeni bir kopya var: {found.newer}. O kopyayı istiyorsan sunucuyu başlatmadan"
              f" {storage / backup.DATABASE} dosyasını sil ve bu komutu o kopyayla yeniden çalıştır.")
    return 0


def status(db_path: Path, storage: Path) -> int:
    """What the operator can not see in the app. It names no person, no team and no video."""
    print(f"Depolama klasörü: {storage}")
    print(f"Sunucu sürümü: {VERSION}")
    print("Bu klasörde şu anda bir sunucu çalışıyor." if storagelock.in_use(storage)
          else "Bu klasörde şu anda hiçbir sunucu çalışmıyor.")
    free, floor = quotas.free_bytes(storage), quotas.settings()
    print(f"Boş disk alanı: {_gib(free)}. " + (
        f"Sunucu bu alanın {floor // quotas.GIB} GiB kadarını yeni videolara vermez." if free >= floor else
        f"Alan {floor // quotas.GIB} GiB sınırının altında olduğu için sunucu yeni video kabul etmez."))
    print("Komut ffprobe programını buldu." if media.probe_available() else
          "Komut ffprobe programını bulamadı. Sunucu ffprobe olmadan hiçbir videoyu denetleyemez ve analiz edemez.")
    print(f"Analizör ayarı (VOLLEYSTAT_ANALYZER): {os.environ.get('VOLLEYSTAT_ANALYZER') or 'boş'}. Sunucuyu --analyzer"
          " seçeneğiyle başlattıysan komut o seçimi göremez.")
    with connector(db_path)() as db:
        waiting, running = (db.execute("SELECT COUNT(*) FROM analysis_jobs WHERE state=?", (state,)).fetchone()[0]
                            for state in jobs.ACTIVE_STATES)
        failed = db.execute("SELECT finished_at, failure_code, id FROM analysis_jobs WHERE state=?"
                            " ORDER BY finished_at DESC, rowid DESC LIMIT ?", (jobs.FAILED, FAILURES_SHOWN)).fetchall()
    print(f"Bekleyen analiz: {waiting}. Süren analiz: {running}.")
    print("Son başarısız analizler:" if failed else "Başarısız analiz yok.")
    for row in failed:
        print("  ".join(("", row["finished_at"] or "-", row["failure_code"] or "-", row["id"])))
    _backup_status(db_path, storage)
    return 0


def _backup_status(db_path: Path, storage: Path) -> None:
    try:
        folder = backup.configured_folder(storage)
        if folder is None:
            print(f"{backup.SETTING} değişkeni bu komutun ortamında boş. Sunucu bu değişken olmadan her gün kopya almaz.")
        else:
            print(f"Kopya klasörü: {folder}" + ("" if folder.is_dir() else ". Klasör şu anda yok, diski takılı olmayabilir."))
    except backup.Refused as problem:
        print(refused_line(problem))
    mark, copies = backup.Backups(storage, connector(db_path), VERSION).known()
    if not copies:
        print("Veritabanının kayıtlı hiçbir kopyası yok. Disk bozulursa bütün hesaplar, takımlar ve maçlar kaybolur.")
        return
    newest = copies[0]
    print(f"En yeni kopya: {newest.path} ({_mib(newest.size)}, {_ago(time.time() - newest.at)})")
    outdated = [copy for copy in copies if copy.mark != mark]
    print(f"Silinen bilgileri hâlâ tutan kopya: {len(outdated)}")
    for path in dict.fromkeys(copy.folder for copy in outdated):
        print(f"  {path}: {sum(copy.folder == path for copy in outdated)}")
    if outdated:
        print("Sunucu çalışırken ve bu klasörler yerindeyken yeni bir kopya alır ve eskilerini siler.")


def _count(text: str) -> int:
    if not (text.isascii() and text.isdigit() and int(text) > 0):
        raise argparse.ArgumentTypeError(f"{text!r} is not a whole number of 1 or more")
    return int(text)


def main(argv: list[str] | None = None) -> int:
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
                return 1
            migrate(db_path)
            if args.command == "status":
                return status(db_path, storage)
            if args.forget is not None:
                return backup_forget(db_path, storage, args.forget)
            return backup_now(db_path, storage, args.to)
        except backup.Refused as problem:
            print(refused_line(problem), file=sys.stderr)
        except sqlite3.Error as error:
            print(f"Komut {storage} klasöründeki veritabanını okuyamadı: {error}", file=sys.stderr)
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
