#!/usr/bin/env python3
"""The JVM classpath of a module's tests, for tools that the Kotlin Toolchain does not run (Jazzer, PIT).

    python3 -I scripts/jvm-classpath.py http          # main classes, test classes, then the jars, joined by ':'
    python3 -I scripts/jvm-classpath.py http --main   # the module's own classes alone

It reads `./kotlin show dependencies` for the jars, which the Toolchain keeps in a Maven layout, and the classes from
build/artifacts. Run the module's JVM tests once before, so that they are compiled.
"""
import os, re, subprocess, sys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
module = sys.argv[1]
classes = lambda suffix: os.path.join(root, 'build', 'artifacts', 'CompiledJvmArtifact', module + suffix, 'kotlin-output')
if '--main' in sys.argv:
    print(classes('jvm'))
    sys.exit()

cache = os.path.expanduser('~/Library/Caches/JetBrains/Kotlin/.m2.cache')
shown = subprocess.run([os.path.join(root, 'kotlin'), 'show', 'dependencies', '-m', module, '-p', 'jvm', '--include-tests', '--scope', 'runtime'],
                       cwd=root, capture_output=True, text=True, check=True).stdout
coordinate = re.compile(r'([\w.\-]+):([\w.\-]+):([\w.\-]+)(?: -> ([\w.\-]+))?')
jars = []
for line in shown.splitlines():
    # `http:jvmTest:group:artifact:version` declares; the line below it is what was resolved.
    if re.search(r'\b' + re.escape(module) + r':\w+Test?:', line) or ':jvm:' in line or ':common:' in line:
        continue
    found = coordinate.search(line)
    if not found:
        continue
    group, artifact, version, resolved = found.groups()
    version = resolved or version
    jar = os.path.join(cache, *group.split('.'), artifact, version, f'{artifact}-{version}.jar')
    if os.path.exists(jar) and jar not in jars:
        jars.append(jar)
print(':'.join([classes('jvm'), classes('jvmTest')] + jars))
