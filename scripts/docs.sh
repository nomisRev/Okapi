#!/bin/sh
# The documentation site: `scripts/docs.sh serve` while writing, `scripts/docs.sh build` for what GitHub Pages publishes (in build/site).
# MkDocs runs in a virtual environment of its own, in build/docs-venv, made with uv.
set -eu
cd "$(dirname "$0")/.."
venv=build/docs-venv
if [ ! -x "$venv/bin/mkdocs" ]; then
  uv venv -q "$venv"
  uv pip install -q --python "$venv/bin/python" -r docs/requirements.txt
fi
case "${1:-serve}" in
  serve) exec "$venv/bin/mkdocs" serve ;;
  build) exec "$venv/bin/mkdocs" build --strict --site-dir build/site ;;
  *) echo "usage: scripts/docs.sh [serve|build]" >&2; exit 2 ;;
esac
