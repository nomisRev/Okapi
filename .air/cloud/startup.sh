#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
# Air uses a managed Linux image. Install its OS-level browser/build prerequisites.
if [[ $(uname -s) != Linux || $(uname -m) != x86_64 ]]; then
  echo 'This Air bootstrap requires Linux x86_64.' >&2
  exit 1
fi
if ! command -v apt-get >/dev/null; then
  echo 'The managed image needs an apt-based distribution for this bootstrap.' >&2
  exit 1
fi
sudo apt-get update
# Ubuntu 24.04 renamed ALSA to libasound2t64; older managed images use libasound2.
asound=libasound2
if apt-cache show libasound2t64 >/dev/null 2>&1; then asound=libasound2t64; fi
sudo env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
  ca-certificates curl git python3 tar unzip build-essential pkg-config \
  libnss3 libnspr4 libatk1.0-0 libatk-bridge2.0-0 libcups2 libdrm2 \
  libxkbcommon0 libxcomposite1 libxdamage1 libxfixes3 libxrandr2 libgbm1 \
  "$asound" libpango-1.0-0 libcairo2 fonts-liberation
python3 scripts/ci/bootstrap.py
source build/ci/env.sh
scripts/ci/configure-browser.sh
python3 scripts/ci/check_browser.py
# Air starts the agent in a separate process. Replace our block on every launch,
# including when a snapshot is resumed with a different checkout path.
python3 - "$PWD/build/ci/env.sh" <<'PY'
from pathlib import Path
import re, shlex, sys
rc = Path.home() / '.bashrc'
text = rc.read_text() if rc.exists() else ''
text = re.sub(r'\n?# BEGIN OKAPI ENV\n.*?# END OKAPI ENV\n?', '\n', text, flags=re.S)
rc.write_text(text.rstrip() + '\n\n# BEGIN OKAPI ENV\n. ' + shlex.quote(sys.argv[1]) + '\n# END OKAPI ENV\n')
PY
# A missing daemon is an environment failure, never permission to skip tests.
if ! docker info >/dev/null; then
  echo 'Air must provide a working Docker daemon for the required integration tests.' >&2
  exit 1
fi
./kotlin --version
node --version
bun --version
deno --version
"$CHROME_BIN" --version
printf '\nReady. Run scripts/ci/test.sh linux. CI supplies the macOS test gate.\n'
