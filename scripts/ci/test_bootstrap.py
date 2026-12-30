"""Exercise the installer with tiny local archives; no network or project build."""
import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

from bootstrap import install


class BootstrapTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.archive = self.root / 'tool.zip'
        with zipfile.ZipFile(self.archive, 'w') as archive:
            info = zipfile.ZipInfo('bin/tool')
            info.external_attr = 0o100755 << 16
            archive.writestr(info, '#!/bin/sh\necho pinned\n')
        self.spec = {
            'url': self.archive.as_uri(),
            'sha256': hashlib.sha256(self.archive.read_bytes()).hexdigest(),
            'executable': 'bin/tool',
        }
        self.cache = self.root / 'cache'

    def test_bad_checksum_never_installs(self):
        self.spec['sha256'] = '0' * 64
        with self.assertRaisesRegex(RuntimeError, 'SHA-256 mismatch'):
            install('test', self.spec, self.cache)
        self.assertEqual(list(self.cache.iterdir()), [])

    def test_resuming_needs_no_download_and_repairs_missing_executable(self):
        target = install('test', self.spec, self.cache)
        self.assertTrue((target / 'bin/tool').stat().st_mode & 0o111)
        self.archive.rename(self.root / 'saved.zip')
        self.assertEqual(install('test', self.spec, self.cache), target)
        (self.root / 'saved.zip').rename(self.archive)
        (target / 'bin/tool').unlink()
        install('test', self.spec, self.cache)
        self.assertTrue((target / 'bin/tool').exists())

    def test_wrong_archive_layout_never_installs(self):
        self.spec['executable'] = 'missing'
        with self.assertRaisesRegex(RuntimeError, 'Archive layout changed'):
            install('test', self.spec, self.cache)
        self.assertEqual(list(self.cache.iterdir()), [])
