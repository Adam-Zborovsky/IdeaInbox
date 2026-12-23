"""One-time Linux migration. Run after prepare.sh, as the user owning the services."""
import fcntl
import http.client
import json
import os
import shlex
import shutil
import sqlite3
import subprocess
import tempfile
import time
from contextlib import closing
from pathlib import Path

HOME = Path.home()
ROOT = Path(__file__).resolve().parents[1]
STATE = HOME / '.hermes/cron/state'
OLD = STATE / 'idea-inbox.sqlite3'
NEW = ROOT / 'data' / OLD.name
CONFIG = HOME / '.config/ideainbox'
UNITS = HOME / '.config/systemd/user'
API = 'ideainbox.service'
BRIDGE = 'ideainbox-bridge.service'
WORKER = 'ideainbox-worker.service'
TIMER = 'ideainbox-worker.timer'


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def ctl(*args):
    return subprocess.check_output(['systemctl', '--user', *args], text=True).strip()


def wait_idle():
    for _ in range(930):
        state = ctl('show', WORKER, '-p', 'ActiveState', '--value')
        if state == 'inactive':
            return
        require(state != 'failed', 'Worker failed; inspect journal')
        time.sleep(1)
    raise RuntimeError('Worker still busy')


def snapshot(target):
    with closing(sqlite3.connect(OLD.as_uri()+'?mode=rw', uri=True)) as src, closing(sqlite3.connect(target)) as dst:
        require(src.execute('pragma wal_checkpoint(truncate)').fetchone()[0] == 0, 'Busy WAL')
        src.backup(dst)
        for db in (src, dst):
            require(db.execute('pragma integrity_check').fetchall() == [('ok',)], 'Integrity failure')
        tables = src.execute("select name from sqlite_master where type='table'").fetchall()
        for (name,) in tables:
            sql = 'select count(*) from "'+name.replace('"','""')+'"'
            require(src.execute(sql).fetchone() == dst.execute(sql).fetchone(), 'Backup mismatch')
        print('Verified backup:', len(tables), 'tables', flush=True)
    return target


def bridge_host():
    settings = shlex.split(ctl('show', BRIDGE, '-p', 'Environment', '--value'))
    host = next((v.split('=', 1)[1] for v in settings if v.startswith('IDEA_HOST=')), '')
    require(host and '/' not in host and ':' not in host, 'Set IDEA_HOST in the bridge unit')
    return host


def check_api(public):
    token = next(line.split('=', 1)[1].strip() for line in (ROOT/'.env').read_text().splitlines() if line.startswith('IDEA_UPLOAD_TOKEN='))
    for attempt in range(6):
        conn = (http.client.HTTPSConnection(bridge_host(), timeout=10) if public
                else http.client.HTTPConnection('127.0.0.1', 8787, timeout=5))
        try:
            conn.request('GET', '/v1/status', headers={'Authorization':'Bearer '+token, 'User-Agent':'IdeaInbox-Migration/1'})
            res = conn.getresponse()
            if res.status == 200 and json.load(res).get('status') == 'ok':
                print('HTTPS' if public else 'Loopback', '200')
                return
        except (OSError, http.client.HTTPException):
            pass
        finally:
            conn.close()
        time.sleep(1)
    raise RuntimeError('Authenticated status check failed')


def main():
    os.umask(0o077)
    os.chdir(ROOT)
    require(ROOT == HOME/'apps/IdeaInbox/server', 'Unexpected deployment path')
    require((ROOT/'.venv/bin/python').is_file() and (ROOT/'tmp').is_dir(), 'Run prepare.sh first')
    require('IdeaInbox/server/data/idea-inbox.sqlite3' in (HOME/'apps/Paperband/deploy/edition_inputs.py').read_text(), 'Update Paperband reader first')
    for item in ('.env', 'config/context.txt', 'data/idea-inbox.sqlite3', 'tmp/probe', '.venv/bin/python'):
        subprocess.run(['git','check-ignore','-q','--',item],check=True)
    for src in (OLD, CONFIG/'.env', CONFIG/'context.txt'):
        require(src.is_file() and not src.is_symlink(), 'Missing or linked source: '+str(src))
    for dest in (ROOT/'.env', ROOT/'config/context.txt', *[ROOT/d for d in ('data','config','tmp')]):
        require(not dest.is_symlink(), 'Unexpected link')
    require(not any((ROOT/'data').iterdir()) and not (ROOT/'.env').exists() and not (ROOT/'config/context.txt').exists(), 'Target not empty')
    bridge_host()  # Validate the existing destination before stopping services.
    dropins = {}
    for service in (API, WORKER, BRIDGE):
        dest = UNITS/(service+'.d')/'90-ideainbox.conf'
        require(not dest.exists() and not ctl('show',service,'-p','DropInPaths','--value'), 'Unexpected override')
        dropins[dest] = ROOT/'deploy'/(service+'.conf')
        require(dropins[dest].is_file(), 'Missing service template')
    for unit in (API, BRIDGE, TIMER):
        require(ctl('is-active',unit)=='active', 'Unexpected initial state')
    base = HOME/'.local/state/ideainbox-backups'
    base.mkdir(mode=0o700, parents=True, exist_ok=True)
    backup = Path(tempfile.mkdtemp(dir=base, prefix='migration-'))
    print('Private recovery directory:', backup, flush=True)
    require(len({x.stat().st_dev for x in (backup, OLD, ROOT/'data', CONFIG)}) == 1, 'Atomic moves require same filesystem')
    for unit in (API, WORKER, BRIDGE, TIMER):
        shutil.copy2(UNITS/unit, backup/unit)
    moved = []
    installed = []
    def move(a,b):
        require(not b.exists(), 'Destination exists: '+str(b))
        a.rename(b)
        moved.append((a,b))
    try:
        ctl('stop', TIMER)
        wait_idle()
        ctl('stop', BRIDGE)
        ctl('stop', API)
        snapshot(backup/'snapshot.sqlite3')
        for f in (OLD, Path(str(OLD)+'-wal'), Path(str(OLD)+'-shm'), OLD.with_suffix('.worker.lock')):
            if f.exists():
                move(f,backup/f.name)
        shutil.copyfile(backup/'snapshot.sqlite3',ROOT/'data/staging.sqlite3')
        (ROOT/'data/staging.sqlite3').rename(NEW)
        move(CONFIG/'.env',ROOT/'.env')
        move(CONFIG/'context.txt',ROOT/'config/context.txt')
        for f in (ROOT/'.env', ROOT/'config/context.txt', NEW):
            f.chmod(0o600)
        if (CONFIG/'bridge.py').is_file():
            move(CONFIG/'bridge.py',backup/'legacy-bridge.py')
        for dest,src in dropins.items():
            dest.parent.mkdir(mode=0o700,exist_ok=True)
            with dest.open('x') as output:
                installed.append(dest)
                output.write(src.read_text())
        ctl('daemon-reload')
        for unit in (API,WORKER,BRIDGE):
            require(str(ROOT/'.venv/bin/python') in ctl('show',unit,'-p','ExecStart','--value'), 'Override not loaded')
        ctl('start',API)
        check_api(False)
        ctl('start',WORKER)
        require(ctl('show',WORKER,'-p','Result','--value')=='success','Worker check failed')
        ctl('start',BRIDGE)
        check_api(True)
        ctl('start',TIMER)
        for unit in (API,BRIDGE,TIMER):
            require(ctl('is-active',unit)=='active','Service not active')
    except BaseException:
        print('Migration failed. Recovery files:',backup,flush=True)
        if installed:
            ctl('stop',TIMER,BRIDGE)
            ctl('stop',WORKER,API)
            # Preserve any writes accepted after the bridge reopened, including WAL.
            if NEW.exists():
                with closing(sqlite3.connect(NEW)) as db:
                    require(db.execute('pragma wal_checkpoint(truncate)').fetchone()[0]==0,'Busy rollback database')
                for suffix in ('-wal','-shm'):
                    old_sidecar=backup/(OLD.name+suffix)
                    if old_sidecar.exists():
                        old_sidecar.rename(backup/('original'+suffix))
                (backup/OLD.name).rename(backup/'original.sqlite3')
                NEW.rename(backup/OLD.name)
        for dest in installed:
            dest.rename(backup/dest.parent.name)
        for src,dst in reversed(moved):
            if dst.exists():
                dst.rename(src)
        for f in (NEW, Path(str(NEW)+'-wal'), Path(str(NEW)+'-shm'), NEW.with_suffix('.worker.lock'), NEW.parent/'staging.sqlite3'):
            if f.exists():
                f.rename(backup/('staged-'+f.name))
        ctl('daemon-reload')
        ctl('start',API,BRIDGE,TIMER)
        raise
    if not any(CONFIG.iterdir()):
        CONFIG.rmdir()
    print('Verified migration:', NEW)


if __name__ == '__main__':
    with Path(__file__).open('rb') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        main()
