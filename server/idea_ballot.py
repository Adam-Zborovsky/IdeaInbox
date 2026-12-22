"""Read-only preview for consumers of explicitly shared ideas."""
import re
import sqlite3
from contextlib import closing

PRIVATE = re.compile(r'(?i)https?://|www\.|@|(?:\d[ -]?){5}|\b(?:otp|password|passcode|pin|secret|token|verification|login|code|2fa|magic link)\b|סיסמ|קוד|אימות|[\w-]{40,}')


def safe(value):
    if not isinstance(value, str) or PRIVATE.search(value):
        return None
    return ' '.join(value.split())[:160]


def read_db(path, sql, args=()):
    with closing(sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)) as c:
        return c.execute(sql, args).fetchall()


def idea_ballot(path):
    try:
        rows = read_db(path, "SELECT id,title,question,mode,count(*) OVER() FROM ideas WHERE state='open' AND shared=1 ORDER BY question<>'' DESC,rowid DESC LIMIT 3")
    except sqlite3.Error:
        return {'status': 'unavailable'}
    items = []
    for key, title, question, mode, _ in rows:
        if safe(title) and (not question or safe(question)) and re.fullmatch('[a-f0-9]{32}', key):
            items.append({'id': key[:8], 'title': safe(title), 'question': safe(question),
                          'type': 'research' if mode == 'research' else 'investigate'})
    return {'status': 'ok', 'items': items, 'remaining': rows[0][4] - len(items) if rows else 0}
