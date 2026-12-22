"""Explicit live-model integration test. Only synthetic speech, no production data."""
import http.client
import json
import secrets
import sqlite3
import subprocess
import sys
import tempfile
import threading
import uuid
from contextlib import closing
from pathlib import Path

from idea_ingest import make_server
from idea_ballot import idea_ballot


def main():
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        db = root/'trial.sqlite3'
        audio = root/'sample.m4a'
        subprocess.run(['ffmpeg','-v','error','-f','lavfi','-i',
                        'flite=text=Research voice recording applications for my smart watch. Compare the options and make a plan.:voice=slt',
                        '-ar','44100','-c:a','aac','-b:a','64k',str(audio)],check=True)
        token = secrets.token_urlsafe(32)
        capture = str(uuid.uuid4())
        with make_server(str(db),token) as server:
            thread = threading.Thread(target=server.serve_forever,daemon=True)
            thread.start()
            try:
                for expected in (201,200):
                    with closing(http.client.HTTPConnection(*server.server_address,timeout=12)) as conn:
                        conn.request('PUT','/v1/ideas/'+capture,audio.read_bytes(),{
                            'Content-Type':'audio/mp4','Authorization':'Bearer '+token,
                            'X-Idea-Source':'watch','X-Captured-At':'2026-12-22T17:00:00.123Z'})
                        result = conn.getresponse()
                        assert result.status==expected, result.status
                        assert json.load(result)=={'id':capture,'status':'received'}
                        print('Receipt',result.status,flush=True)
            finally:
                server.shutdown()
                thread.join()
        def cli(name,*args):
            subprocess.run([sys.executable,str(Path(__file__).with_name('idea_'+name+'.py')),str(db),*args],check=True,timeout=160)
        cli('transcribe')
        with closing(sqlite3.connect(db)) as conn:
            text,status = conn.execute('SELECT text,status FROM transcripts').fetchone()
            print('Synthetic speech:',text,status,flush=True)
            assert status=='ready' and 'record' in text.lower()
            context = root/'context.txt'
            context.write_text('Current smartwatch: Galaxy Watch8 Classic Bluetooth, Wear OS. Compare offline voice note capture and phone sync.')
            cli('worker','--context',str(context))
            key,mode,plan,question = conn.execute('SELECT id,mode,plan,question FROM ideas').fetchone()
            print('Synthetic assessment:',mode,plan,question)
            assert mode=='research' and plan
            assert idea_ballot(db)['items']==[]
            cli('session','share','--id',key)
            ballot = idea_ballot(db)
            assert len(ballot['items'])==1 and text not in json.dumps(ballot)
            print('Synthetic preview:',ballot)
            cli('session','next')
            assert conn.execute('SELECT count(*) FROM ideas').fetchone()==(1,)


if __name__=='__main__':
    main()