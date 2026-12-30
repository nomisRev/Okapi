#!/usr/bin/env bash
set -euo pipefail
# Ubuntu 23.10+ restricts user namespaces for binaries outside its packaged
# Chrome path. Grant the pinned executable its own profile, as Chromium advises:
# https://chromium.googlesource.com/chromium/src/+/main/docs/security/apparmor-userns-restrictions.md
restriction=/proc/sys/kernel/apparmor_restrict_unprivileged_userns
if [[ $(uname -s) != Linux || ! -r $restriction ]]; then exit 0; fi
if [[ $(cat "$restriction") != 1 ]]; then exit 0; fi
profile=$(mktemp)
trap 'rm -f "$profile"' EXIT
python3 - "$CHROME_BIN" > "$profile" <<'PY'
from pathlib import Path
import re, sys
binary = str(Path(sys.argv[1]).resolve(strict=True))
# AppArmor treats glob characters specially even inside quoted paths.
if not re.fullmatch(r'[/a-zA-Z0-9_. +\-]+', binary):
    raise SystemExit('Chrome cache path contains unsupported AppArmor characters')
print('abi <abi/4.0>,\ninclude <tunables/global>\n')
print('profile okapi-chrome "' + binary + '" flags=(unconfined) {\n  userns,\n}')
PY
sudo install -m 644 "$profile" /etc/apparmor.d/okapi-chrome
sudo apparmor_parser -r /etc/apparmor.d/okapi-chrome
