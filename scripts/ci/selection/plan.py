"""Select PR jobs from both sides of the merge diff. Unknown inputs run everything."""
import json
import os
import posixpath
import subprocess
import sys

SUITES = ('jvm', 'browser', 'web', 'native')
SPECIAL = ('docs', 'openapi', 'wasi', 'root', 'components', 'plain', 'crypto')
ALL = set(SUITES + SPECIAL)
TARGETS = {
    'jvm': {'jvm'}, 'macosArm64': {'native'}, 'js': {'web'},
    'wasmJs': {'browser', 'web'}, 'wasmWasi': {'wasi', 'root', 'web'},
}
PRODUCTS = {'jvm': 'jvm', 'macos': 'macosArm64', 'js': 'js',
            'wasm-js': 'wasmJs', 'wasm-wasi': 'wasmWasi'}


def git(*args):
    return subprocess.check_output(['git', *args]).decode()


def manifest(ref, path):
    import yaml
    return yaml.safe_load(git('show', f'{ref}:{path}'))


def module_jobs(module):
    for key in module:
        if key.split('@')[0] not in ('product', 'settings', 'aliases', 'plugins', 'pluginInfo',
                                     'repositories', 'dependencies', 'test-dependencies'):
            raise ValueError(f'Unsupported module setting {key}')
    product = module['product']
    if isinstance(product, str):
        product = {'type': product}
    kind = product['type'].split('/')[0]
    targets = product['platforms'] if kind == 'kmp' else [PRODUCTS[kind]]
    # Other native targets (e.g. kmp-jwt's iOS variants) keep the native gate.
    jobs = set()
    for target in targets:
        if target not in TARGETS and not target.startswith(('ios', 'linux', 'mingw', 'androidNative')):
            raise ValueError(f'Unsupported target {target}')
        jobs.update(TARGETS.get(target, {'native'}))
    if not jobs:
        raise ValueError('Missing targets')
    return jobs


def dependencies(name, module):
    # Include exported dependencies, test fixtures, platform aliases and KSP processors.
    for key, entries in module.items():
        target = key.partition('@')[2]
        if key.split('@')[0] in ('dependencies', 'test-dependencies'):
            for entry in entries:
                dep = next(iter(entry)) if isinstance(entry, dict) else entry
                if dep.startswith('.'):
                    yield posixpath.normpath(posixpath.join(name, dep)), target
        if key.split('@')[0] == 'settings':
            for dep in entries.get('kotlin', {}).get('ksp', {}).get('processors', []):
                if dep.startswith('.'):
                    yield posixpath.normpath(posixpath.join(name, dep)), ''


def model(ref):
    project = manifest(ref, 'project.yaml')
    names = project.pop('modules')
    # Toolchain tasks and Dokka identify modules by name even in nested layouts.
    paths = {posixpath.basename(path): path for path in names}
    if len(paths) != len(names):
        raise ValueError('Ambiguous module names')
    modules = {name: manifest(ref, name + '/module.yaml') for name in names}
    jobs = {name: module_jobs(module) for name, module in modules.items()}
    # test-openapi.sh invokes the shared schema module directly, including after its rename.
    schema = 'http-api-description' if 'http-api-description' in paths else 'http-json-schema'
    for name in ('example', 'http-openapi', 'http-asyncapi', schema, 'http-oidc-tests'):
        jobs[paths[name]].add('openapi')
    # package.py stages these modules for the server and contract components.
    for name in ('http-engine-tests', 'http-jwt', 'http-oauth'):
        jobs[paths[name]].update(('wasi', 'components'))
    # publication.py stages http for both archives. Only the authenticated
    # example adds kmp-jwt and the provider. Other wasmWasi targets still build.
    jobs[paths['http']].update(('wasi', 'components', 'plain', 'crypto'))
    for name in ('kmp-jwt', 'cryptography-provider-wasi'):
        jobs[paths[name]].update(('wasi', 'components', 'crypto'))
    site = modules[paths['docs-samples']]['plugins']['dokka-mkdocs-site']
    for name in ['docs-samples', *site['modules']]:
        jobs[paths[name]].add('docs')
    # A suite runs if any of its inputs changes. Walk edges towards dependencies,
    # never from a changed dependency into its unrelated sibling dependencies.
    pending = list(jobs)
    while pending:
        name = pending.pop()
        for dep, target in dependencies(name, modules[name]):
            extra = jobs[name] - jobs[dep]
            if target in TARGETS:
                extra &= TARGETS[target] | set(SPECIAL)
            if extra:
                jobs[dep].update(extra)
                pending.append(dep)
    return project, names, jobs


def classify(path, jobs):
    if path.startswith(('.agents/', 'issues/', 'tools/review/')) or path in ('PLAN.md', 'AGENTS.md', 'CLAUDE.md'):
        return set()
    if path.startswith('docs/') or path in ('mkdocs.yml', 'scripts/docs_links.py', 'scripts/docs.sh'):
        return {'docs'}
    if path in ('scripts/test-live.sh', 'scripts/test-web.mjs', 'scripts/run-js.mjs', 'scripts/run-wasi.mjs'):
        return {'web'}
    if path.startswith(('scripts/test-openapi.', 'scripts/check-openapi.',
                        'scripts/test-asyncapi.', 'scripts/check-asyncapi.', 'scripts/check-binary.',
                        'scripts/parse-asyncapi.')):
        return {'openapi'}
    # export.py reads the plain project's project.yaml for both variants.
    if path.startswith(('wasi/tests/consumers/toolchain/', 'wasi/tests/consumers/gradle/')):
        return {'wasi', 'plain', 'crypto'}
    if path.startswith('wasi/tests/consumers/toolchain-crypto/'):
        return {'wasi', 'crypto'}
    # These are staged by Python outside the root Toolchain project.
    if path.startswith(('wasi/examples/', 'wasi/tests/', 'http-wasi/', 'engines/http-wasi/',
                        'wasi-bindings/', 'wasi-crypto/', 'wasi-dispatcher/', 'tools/wasi-wit/',
                        'wasi/wasi-bindings/', 'wasi/wasi-crypto/', 'wasi/wasi-dispatcher/')):
        staged = {'wasi', 'components', 'crypto'}
        if not path.startswith(('wasi-crypto/', 'wasi/wasi-crypto/')):
            staged.add('plain')
        for name, suites in jobs.items():
            if path.startswith(name + '/'):
                staged.update(suites)
        return staged
    if path.startswith('tools/'):
        return ALL
    for name, suites in jobs.items():
        if path.startswith(name + '/'):
            relative = path[len(name) + 1:]
            folder = relative.split('/')[0]
            module = posixpath.basename(name)
            if module == 'http-openapi' and folder == 'viewers':
                return {'openapi'}
            source, _, target = folder.partition('@')
            # package.stage copies src* for the published modules. The demo
            # additionally copies two signing fixtures directly out of test/.
            if source == 'test' and module in ('http', 'kmp-jwt', 'http-engine-tests'):
                suites = suites - {'plain', 'crypto'}
                if module != 'kmp-jwt' or relative not in ('test/Es256.kt', 'test/Rs256.kt'):
                    suites = suites - {'components'}
            if source in ('src', 'test') and target in TARGETS:
                # Publications include every variant. Keep specialized checks.
                return suites & (TARGETS[target] | set(SPECIAL))
            return suites
    return ALL


def affected(base, head):
    paths = set(git('diff', '--no-renames', '--name-only', '-z', base, head).split('\0')) - {''}
    if not paths:
        return ALL
    before, old_names, previous = model(base)
    after, new_names, current = model(head)
    # Only module registration changes are local. Reordering or changing plugins,
    # repositories, etc. can affect every build.
    common = set(old_names) & set(new_names)
    if before != after or [n for n in old_names if n in common] != [n for n in new_names if n in common]:
        return ALL
    jobs = {name: previous.get(name, set()) | current.get(name, set())
            for name in previous.keys() | current.keys()}
    selected = set()
    for name in set(old_names) ^ set(new_names):
        selected.update(jobs[name])
    for path in paths - {'project.yaml'}:
        selected.update(classify(path, jobs))
    return selected


def plan(base, head='HEAD'):
    if not base:
        return ALL
    try:
        return affected(base, head)
    except Exception as error:
        print(f'Cannot prove which jobs are unaffected ({error}). Running everything.', file=sys.stderr)
        return ALL


if __name__ == '__main__':
    selected = plan(os.environ.get('PR_BASE'))
    print('Selected jobs:', sorted(selected))
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        print('suites=' + json.dumps([s for s in SUITES if s in selected]), file=output)
        for job in SPECIAL:
            print(f'{job}={json.dumps(job in selected)}', file=output)
