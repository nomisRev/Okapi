# Kotlin inline and HotSpot compilation

## 1. Inspect both builds

Read the [Kotlin inline contract](https://kotlinlang.org/docs/inline-functions.html).
Rebuild consumers, especially for public inline functions. Existing callers can retain old
copies. Compare helper body, lambda expansion, and unrelated changes as independent variants.
Try `noinline` on one parameter at a time to keep it as a function value. `crossinline`
restricts non-local returns. It can still capture state and generate a wrapper.

Run `javap` against your own build outputs. Replace the class names with those actually
generated for each build. Single quotes protect Kotlin's dollar signs from the shell.

```sh
javap -classpath "$CLASSES" -c -p -l http.HttpClient
javap -classpath "$CLASSES" -c -p -l 'http.HttpClient$exchange$2'
javap -classpath "$CLASSES" -c -p -l 'http.HttpClient$1'
```

Inspect the outer method, caller, suspend lambda, continuation and benchmark callback.
Find `Function2.invoke`, state labels, spill fields, allocations, copies, boxing and the
branch on `COROUTINE_SUSPENDED`. Tail calls can avoid a state machine. A `new` instruction
may be eliminated by escape analysis. Compare actual allocation counters. Record bytecode
indices (BCIs) with method and descriptor. Source line numbers can refer to inlined code.

## 2. Capture decisions and traps

Use the same JDK and workload as the timing run, in a fresh diagnostic fork. Set `CP` and
`MAIN` to the benchmark classpath and entry point. Append the normal workload arguments.
Give each run its own log. Check [JDK 25 options](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html)
for the VM in use.

```sh
java -XX:+PrintFlagsFinal -version | grep -E 'InlineSize|InlineLevel|FreqInline|TypeProfile'
java -Dkotlinx.coroutines.debug=off -XX:+UnlockDiagnosticVMOptions \
  -XX:+PrintCompilation -XX:+PrintInlining -XX:+LogCompilation \
  -XX:LogFile=build/compilation-%p.xml -cp "$CP" "$MAIN" "$@" > build/inlining.log 2>&1
```

- Match compilation ID, tier, caller and BCI. Separate normal entry from on-stack replacement
  (OSR, `%`) and earlier C1 compilations from later C2 decisions. Look for actual inline success,
  size refusals, receiver profiles, methods made non-entrant and recompilation.
- In the XML, distinguish runtime `uncommon_trap` events with JVM frames from potential exits
  described in compiler tasks. Attribute events to the innermost `jvms` frame and inspect
  the inlined caller chain. Match timestamps to phase boundaries measured from VM startup.
  A trap establishes a broken assumption. It gives no duration for the slowdown.
- Use forced inline or exclusion only as a diagnostic control. Confirm the directive actually
  matched in the compilation log. Re-run the unmodified JVM before recommending a change.
  There is no single bytecode cutoff for every site or VM.

## 3. Separate receiver changes from first suspension

The old loop ran 800,000 immediate calls and 400,000 yielding calls with a new engine and a
new benchmark operation. Keep a single operation and vary one factor. Run each from a fresh
JVM. These outcomes describe the typed-http experiment on HotSpot 25.0.5.

| Switch after warm-up | Engine `class_check` | Suspension `unstable_if` |
|---|---|---|
| Same engine, new client | No | No |
| New engine class, still immediate | Yes | No |
| Same engine, first yield | No | Yes |
| New class and first yield | Yes | Yes |
| New class, yielding throughout | Yes | No |

Map each check back to its instruction. The outer recording handler can stay monomorphic
while the inner engine receiver changes. A different continuation class or timed callback
can also trigger a class check. Repeat with new instances of the same class and one, two
and many classes. Vary middleware depth independently of receiver diversity. Mix handlers
from the start and compare early batches with late CPU and allocation. Keep the same work
per request. Repeat with inherited OpenTelemetry.

## 4. Interpret the result

- In the combined inline patch `HttpClient.invoke` grew from 52 to 563 bytecodes. The generated
  `withContext` block grew from 265 to 419 and C2 rejected the larger block at the measured
  site. Forcing it inline did not reliably recover time. A split version kept the scoped job
  and moved stream work out of the byte path. C2 accepted a 239-byte whole-response block
  and rejected a 490-byte typed block. Verify the decision again for each caller.
- The direct reader saved 216 B per plain whole response in the steady loop. The short
  handler switch still regressed. With steady middleware, late CPU improved in 17 of 18 plain
  pairs. Keep transition cost visible for applications that frequently change workloads.
- Seven warm-up rounds of 50,000 typed GETs gave eager versus compact medians of 169.1
  versus 203.6 ns. With 63 warm-up rounds the same jars measured 167.4 versus 150.8 ns.
  Both campaigns measured 1192 versus 952 B. Warm-up sensitivity alone cannot identify
  the compiler decision that caused it.

Read each historical report from typed-http. The reports describe experimental builds.

```sh
git show 4474d2f:experiments/coroutines/inline.md
git show 4474d2f:experiments/coroutines/hotspot.md
git show 4474d2f:experiments/coroutines/handlers.md
git show 4474d2f:experiments/coroutines/mutex.md
```
