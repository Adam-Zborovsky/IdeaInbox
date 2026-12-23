#!/usr/bin/env bash
# Only installs in the project venv. Does not touch live services.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
export IDEA_HERMES_PYTHON="$HOME/.hermes/hermes-agent/venv/bin/python"
export IDEA_HERMES_CWD="$HOME/.hermes/hermes-agent"
export HERMES_HOME="$HOME/.hermes" PYTHONNOUSERSITE=1
unset VIRTUAL_ENV PYTHONPATH PYTHONHOME
for tool in uv ffmpeg ffprobe prlimit; do command -v "$tool" >/dev/null; done
test -x "$IDEA_HERMES_PYTHON"
for file in .env config/context.txt data/idea-inbox.sqlite3 tmp/probe .venv/bin/python; do
    git check-ignore -q -- "$file" || { echo "Not ignored: $file"; exit 1; }
done
for dir in data config tmp .venv; do [[ ! -L $dir ]] || exit 1; done
[[ ! -e data/idea-inbox.sqlite3 && ! -e .env ]] || { echo 'Already migrated or staged; refusing to modify live environment.'; exit 1; }
mkdir -p data config tmp
chmod 700 data config tmp
export TMPDIR="$PWD/tmp"
if [[ ! -e .venv ]]; then uv venv --python 3.11 .venv; fi
.venv/bin/python -I -c 'import pathlib,sys; assert sys.prefix!=sys.base_prefix and pathlib.Path(sys.prefix).resolve()==pathlib.Path(".venv").resolve() and sys.version_info[:2]==(3,11)'
uv pip install --python "$PWD/.venv/bin/python" -r requirements.txt
uv pip check --python "$PWD/.venv/bin/python"
.venv/bin/python -m unittest discover -s .
.venv/bin/python idea_smoke.py
printf 'Preflight passed. No services changed. Next: .venv/bin/python deploy/migrate.py\n'
