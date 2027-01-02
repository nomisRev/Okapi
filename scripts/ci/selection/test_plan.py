"""A small project keeps selector tests independent of the changes under review."""
import unittest
from unittest.mock import patch

import plan


class SelectionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        jvm = {'product': 'jvm/lib'}
        kmp = {'product': {'type': 'kmp/lib', 'platforms': list(plan.TARGETS)}}
        modules = {
            'http': kmp, 'http-json-schema': kmp, 'http-asyncapi': kmp,
            'http-openapi': {**kmp, 'dependencies': [{'../http-json-schema': 'exported'}]},
            'http-jwt': kmp, 'http-oauth': kmp,
            'http-engine-tests': kmp, 'kmp-jwt': kmp, 'cryptography-provider-wasi': kmp,
            'http-fetch': {'product': {'type': 'kmp/lib', 'platforms': ['js', 'wasmJs']}},
            'kmp-config/core': {'product': {'type': 'kmp/lib', 'platforms': ['jvm', 'macosArm64']}},
            'http-netty': {**jvm, 'dependencies': [{'../http': 'exported'}]},
            'http-app': {'product': {'type': 'kmp/lib', 'platforms': ['jvm', 'macosArm64', 'js', 'wasmJs']},
                         'test-dependencies@jvm': ['../http-netty']},
            'http-oidc-tests': {**jvm, 'test-dependencies': ['../http-netty']},
            'http-ksp': jvm,
            'example': {**jvm, 'settings': {'kotlin': {'ksp': {'processors': ['../http-ksp']}}}},
            'docs-samples': {**jvm, 'plugins': {'dokka-mkdocs-site': {'modules': ['http-netty', 'http-ksp']}}},
        }

        cls.modules = modules
        cls.jobs = cls.model(modules)

    @staticmethod
    def model(modules):
        def read(ref, path):
            if path == 'project.yaml':
                return {'modules': list(modules)}
            return modules[path.removesuffix('/module.yaml')]

        with patch.object(plan, 'manifest', side_effect=read):
            return plan.model('HEAD')[2]

    def test_nested_modules_use_their_paths_for_dependencies_and_names_for_tasks(self):
        modules = self.modules.copy()
        for name in ('example', 'docs-samples', 'http-openapi', 'http-ksp'):
            modules['group/' + name] = modules.pop(name)
        modules['group/http-api-description'] = modules.pop('http-json-schema')
        modules['group/http-openapi'] = {**modules['group/http-openapi'],
                                         'dependencies': ['../http-api-description']}
        jobs = self.model(modules)
        for name in ('example', 'docs-samples', 'http-openapi', 'http-ksp'):
            self.assertEqual(self.jobs[name], jobs['group/' + name])
        self.assertEqual(self.jobs['http-json-schema'], jobs['group/http-api-description'])
        self.assertEqual({'openapi'}, plan.classify('group/http-openapi/viewers/run.sh', jobs))

    def test_duplicate_module_names_are_ambiguous(self):
        with self.assertRaises(ValueError):
            self.model({**self.modules, 'other/http': self.modules['http']})

    def test_suites(self):
        for path, expected in {
            'issues/30-server-app.md': set(),
            'tools/review/design/30-server-app.md': set(),
            'docs/engines.md': {'docs'},
            'scripts/test-live.sh': {'web'},
            'http-app/module.yaml': set(plan.SUITES),
            'http-netty/src/Server.kt': {'jvm', 'docs', 'openapi'},
            'http-fetch/src/AppEngine.kt': {'browser', 'web'},
            'http-openapi/viewers/probe.mjs': {'openapi'},
            'http-ksp/src/Processor.kt': {'jvm', 'docs', 'openapi'},
            'http/src/Request.kt': plan.ALL,
            'http/src@jvm/Request.kt': {'jvm', 'wasi', 'root', 'components', 'plain', 'crypto', 'docs', 'openapi'},
            'kmp-config/core/src@macosArm64/Env.kt': {'native'},
            'wasi/tests/consumers/gradle/test.py': {'wasi', 'plain', 'crypto'},
            'wasi/tests/consumers/toolchain/project.yaml': {'wasi', 'plain', 'crypto'},
            'wasi/tests/consumers/toolchain-crypto/app/src/Main.kt': {'wasi', 'crypto'},
            'wasi/tests/hosts/test.py': {'wasi', 'components', 'plain', 'crypto'},
            'wasi/examples/wasi-http/src/TrustedKey.kt': {'wasi', 'components', 'plain', 'crypto'},
            'wasi/tests/wasi-http-tests/test.py': {'wasi', 'components', 'plain', 'crypto'},
            'wasi-bindings/world.wit': {'wasi', 'components', 'plain', 'crypto'},
            'wasi-crypto/module.yaml': {'wasi', 'components', 'crypto'},
            'wasi/wasi-crypto/module.yaml': {'wasi', 'components', 'crypto'},
            'engines/http-wasi/src/Host.kt': {'wasi', 'components', 'plain', 'crypto'},
            'tools/wasi-package/package.py': plan.ALL,
            'kotlin': plan.ALL,
            '.github/workflows/tests.yml': plan.ALL,
            'new-build-input': plan.ALL,
        }.items():
            with self.subTest(path=path):
                self.assertEqual(expected, plan.classify(path, self.jobs))

    def test_wasi_includes_all_root_targets_and_staged_fixtures(self):
        for path in ('http-json-schema/src/Schema.kt', 'kmp-jwt/test/Es256.kt',
                     'http-engine-tests/module.yaml', 'cryptography-provider-wasi/backend/Cargo.lock'):
            self.assertIn('wasi', plan.classify(path, self.jobs))

    def test_root_only_wasi_targets_do_not_start_the_runtime_matrix(self):
        self.assertIn('wasi', self.jobs['http-json-schema'])
        self.assertNotIn('components', self.jobs['http-json-schema'])
        self.assertIn('components', self.jobs['http-engine-tests'])

    def test_publications_ignore_tests_but_the_demo_stages_signing_fixtures(self):
        for path in ('http/test/RequestTest.kt', 'kmp-jwt/test/JwtTest.kt'):
            selected = plan.classify(path, self.jobs)
            self.assertIn('root', selected)
            self.assertFalse(selected & {'components', 'plain', 'crypto'})
        for fixture in ('Es256.kt', 'Rs256.kt'):
            self.assertIn('components', plan.classify('kmp-jwt/test/' + fixture, self.jobs))

    def test_only_published_modules_need_a_consumer(self):
        for name, wanted in [('http', {'plain', 'crypto'}), ('kmp-jwt', {'crypto'}),
                             ('cryptography-provider-wasi', {'crypto'}), ('http-engine-tests', set())]:
            self.assertEqual(wanted, self.jobs[name] & {'plain', 'crypto'})

    def test_unconditional_runs_and_unknown_graphs(self):
        self.assertEqual(plan.ALL, plan.plan(None))
        with patch.object(plan, 'git', side_effect=ValueError('missing base')):
            self.assertEqual(plan.ALL, plan.plan('base'))
        with self.assertRaises(ValueError):
            plan.module_jobs({'product': {'type': 'kmp/lib', 'platforms': ['unknown']}})

    def simulate(self, paths, old, new):
        with patch.object(plan, 'git', return_value='\0'.join(paths) + '\0') as git, \
                patch.object(plan, 'model', side_effect=[old, new]):
            selected = plan.affected('base', 'merge')
            git.assert_called_once_with('diff', '--no-renames', '--name-only', '-z', 'base', 'merge')
            return selected

    def test_registration_alone_and_removed_target(self):
        empty = ({}, [], {})
        added = ({}, ['app'], {'app': set(plan.SUITES)})
        self.assertEqual(set(plan.SUITES), self.simulate(['project.yaml'], empty, added))
        removed = ({}, ['app'], {'app': {'wasi'}})
        self.assertEqual({'wasi'}, self.simulate(['project.yaml'], removed, empty))

    def test_both_ends_of_rename_and_changed_dependencies(self):
        old = ({}, ['app'], {'app': {'native', 'wasi'}})
        new = ({}, ['app'], {'app': {'jvm'}})
        self.assertEqual({'native', 'wasi', 'jvm', 'docs'},
                         self.simulate(['app/module.yaml', 'docs/renamed'], old, new))

    def test_global_project_changes_run_everything(self):
        self.assertEqual(plan.ALL, self.simulate(['project.yaml'], ({}, [], {}), ({'plugins': []}, [], {})))
