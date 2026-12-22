import json
import sqlite3
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from contextlib import closing
import idea_session as ideas
import idea_ballot as inputs


class Session(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name)/'ideas.db'
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.executescript("create table transcripts(id text primary key,text,status,language);insert into transcripts values('one','Research watch apps. Make it accessible.','ready','en');")
        self.items = [dict(quote='Research watch apps.', title='Watch apps', mode='research', question='', finding='Compare hands-on reports', plan='Check hardware'),dict(quote='Make it accessible.', title='Accessibility',mode='investigate',question='Which project?',finding='',plan='')]

    def run_once(self):
        return ideas.process(self.db,lambda *args: json.dumps(self.items))

    def test_split_and_resolve(self):
        self.assertTrue(self.run_once())
        self.assertFalse(self.run_once())
        rows = ideas.open_items(self.db)
        self.assertEqual(rows[0]['question'],'Which project?')
        ideas.answer(self.db,rows[0]['id'],'The watch app')
        self.assertEqual(len(ideas.open_items(self.db)),1)
        self.items = [dict(self.items[1],question='',finding='Test large controls')]
        self.assertTrue(self.run_once())
        self.assertEqual(len(ideas.open_items(self.db)),2)
        self.assertFalse(self.run_once())

    def test_reject_fabrication(self):
        for bad in [dict(quote='Not in audio'),dict(mode='execute'),dict(question='Why?',plan='Build')]:
            with self.assertRaises(ValueError):
                ideas.validate(dict(self.items[0],**bad),'Research watch apps.')

    def test_publication_opt_in(self):
        self.run_once()
        self.assertEqual(inputs.idea_ballot(self.path)['items'],[])
        row = ideas.open_items(self.db)[0]
        ideas.share(self.db,row['id'])
        ballot = inputs.idea_ballot(self.path)
        self.assertEqual(ballot['items'][0]['question'],'Which project?')
        self.assertNotIn('Make it accessible.',json.dumps(ballot))
        self.assertNotIn('finding',json.dumps(ballot))
        self.assertEqual(inputs.idea_ballot(self.path.with_name('missing'))['status'],'unavailable')

    def test_accidental_recording_returns_empty_without_junk_cards(self):
        self.db.execute("DELETE FROM transcripts")
        self.db.execute("INSERT INTO transcripts VALUES('oops','Oops wrong button, cancel that.','ready','en')")
        self.items = []
        self.assertTrue(self.run_once())
        self.assertEqual(ideas.open_items(self.db), [])
        # Marked processed in idea_batches so worker does not loop on it
        self.assertFalse(self.run_once())