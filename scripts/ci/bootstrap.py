#!/usr/bin/env python3
"""Install the checked-in tool versions without changing system installations."""
import hashlib
import json
import os
from pathlib import Path
import platform
import shlex
import shutil
import subprocess
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[2]


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(block)
    return value.hexdigest()


def install(name, spec, cache):
    target = cache / (name + '-' + spec['sha256'])
    executable = target / spec['executable']
    if executable.is_file() and os.access(executable, os.X_OK):
        return target
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=name + '-', dir=cache) as temporary:
        temporary = Path(temporary)
        archive = temporary / 'archive'
        print('Installing ' + name + ' from ' + spec['url'], flush=True)
        # Retry transient download failures; never retry a checksum mismatch.
        for attempt in range(3):
            try:
                with urllib.request.urlopen(spec['url'], timeout=120) as response, archive.open('wb') as output:
                    shutil.copyfileobj(response, output)
                break
            except OSError:
                if attempt == 2:
                    raise
        if digest(archive) != spec['sha256']:
            raise RuntimeError('SHA-256 mismatch: ' + name)
        extracted = temporary / 'extracted'
        extracted.mkdir()
        if spec['url'].endswith('.zip'):
            subprocess.run(['unzip', '-q', str(archive), '-d', str(extracted)], check=True)
        else:
            subprocess.run(['tar', '-xzf', str(archive), '-C', str(extracted)], check=True)
        if not (extracted / spec['executable']).is_file():
            raise RuntimeError('Archive layout changed: ' + name)
        if target.exists():
            shutil.rmtree(target)
        extracted.rename(target)
    return target


def main():
    machine = {'arm64': 'aarch64', 'AMD64': 'x86_64'}.get(platform.machine(), platform.machine())
    host = platform.system().lower() + '-' + machine
    lock = json.loads((ROOT / 'scripts/ci/tools.lock.json').read_text())
    if host not in lock['hosts']:
        raise SystemExit('Unsupported bootstrap host: ' + host)
    cache = Path(os.environ.get('OKAPI_TOOLS_DIR', Path.home() / '.cache/okapi-tools')).expanduser().resolve()
    tools = {name: install(name, spec, cache) for name, spec in lock['hosts'][host].items()}
    specs = lock['hosts'][host]
    java = tools['java'] / specs['java']['home']
    paths = [str((tools[name] / spec['executable']).parent) for name, spec in specs.items() if name != 'chrome']
    exports = {
        'JAVA_HOME': str(java),
        'KOTLIN_CLI_JAVA_HOME': str(java),
        'CHROME_BIN': str(tools['chrome'] / specs['chrome']['executable']),
        'KOTLIN_CLI_NO_WELCOME_BANNER': '1',
    }
    env_file = ROOT / 'build/ci/env.sh'
    env_file.parent.mkdir(parents=True, exist_ok=True)
    env_file.write_text(''.join('export ' + key + '=' + shlex.quote(value) + '\n' for key, value in exports.items())
                       + 'export PATH=' + shlex.quote(':'.join(paths)) + ':"$PATH"\n')
    print('Environment ready: . ' + str(env_file))


if __name__ == '__main__':
    main()
