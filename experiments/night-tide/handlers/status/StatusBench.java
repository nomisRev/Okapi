package bench;

import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(java.util.concurrent.TimeUnit.NANOSECONDS)
public class StatusBench {
    private final Calls calls = new Calls();

    @Benchmark public Object constant() { return calls.constant(); }
    @Benchmark public Object known() { return calls.known(); }
    @Benchmark public Object unknown() { return calls.unknown(); }
    @Benchmark public boolean parse() { return calls.parse(); }
    @Benchmark public Object netty() { return calls.netty(); }
    @Benchmark @OperationsPerInvocation(256)
    public int mixed() { return calls.mixed(); }
    @Benchmark @OperationsPerInvocation(256)
    public int declared() { return calls.declared(); }
    @Benchmark @OperationsPerInvocation(256)
    public int success() { return calls.success(); }
    @Benchmark @OperationsPerInvocation(256)
    public int failure() { return calls.failure(); }
}
