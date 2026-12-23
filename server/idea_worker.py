"""One bounded worker tick. No service installation or scheduling side effects."""
import argparse
import fcntl
import os
import sqlite3
import subprocess
import sys
from contextlib import closing
from pathlib import Path


def tick(path,context):
    here = Path(__file__).resolve().parent
    with path.with_suffix('.worker.lock').open('a') as owner, closing(sqlite3.connect(path)) as conn:
        fcntl.flock(owner,fcntl.LOCK_EX | fcntl.LOCK_NB)
        subprocess.run([sys.executable,str(here/'idea_transcribe.py'),str(path),'--limit','3'],check=True,timeout=300)
        # Only the interpretation subprocess needs the Hermes installation.
        interpreter = os.environ.get('IDEA_HERMES_PYTHON', sys.executable)
        cmd=[interpreter,str(here/'idea_session.py'),str(path),'next']
        if context:
            cmd.extend(['--context',str(context)])
        for _ in range(3):
            result=subprocess.run(cmd,check=True,timeout=180,stdout=subprocess.PIPE,text=True,
                                  cwd=os.environ.get('IDEA_HERMES_CWD'))
            if result.stdout.strip().endswith('idle'):
                break
        counts=dict(conn.execute('SELECT status,count(*) FROM transcripts GROUP BY status'))
        backlog=conn.execute('SELECT count(*) FROM captures c WHERE NOT EXISTS(SELECT 1 FROM idea_batches b WHERE b.capture=c.id)').fetchone()[0]
        questions=conn.execute("SELECT count(*) FROM ideas WHERE state='open' AND question<>''").fetchone()[0]
        print('unprocessed',backlog,'clarifications',questions,'review',counts.get('needs_review',0),'failed',counts.get('failed',0))
        return 1 if counts.get('failed') else 0


if __name__=='__main__':
    os.umask(0o077)
    parser=argparse.ArgumentParser()
    parser.add_argument('database',type=Path)
    parser.add_argument('--context',type=Path)
    args=parser.parse_args()
    raise SystemExit(tick(args.database.resolve(strict=True),args.context))