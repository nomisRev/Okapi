# A host profile of HttpArena, for the virtual machine of Docker on a Mac: HOST_PROFILE=mac, the results in results-hosts/mac/.
#
# The server gets the first half of the CPUs and the load generators the second half. The connections are those of the real
# host divided by eight, as the CPUs are. The numbers compare two frameworks, or two versions of one, on this machine.
# They are not those of the leaderboard.

LOADGEN_DOCKER=true
SKIP_H3_LOADGEN=true

_MAC_CPUS=$(nproc)
_MAC_HALF=$((_MAC_CPUS / 2))
_MAC_SERVER="0-$((_MAC_HALF - 1))"
GCANNON_CPUS="$_MAC_HALF-$((_MAC_CPUS - 1))"
export GCANNON_CPUS

THREADS="$_MAC_HALF"
ASYNC_THREADS="$_MAC_HALF"
H2THREADS="$_MAC_HALF"
H3THREADS="$_MAC_HALF"

# The rates of the profiles that hold one: 1M requests a second and 8 Gbit/s are for 64 CPUs.
ZRK_RATE_LATENCY_1M="${ZRK_RATE_LATENCY_1M:-125000}"
ZRK_RATE_8GBIT="${ZRK_RATE_8GBIT:-6250}"

PROFILES[baseline]="1|0|$_MAC_SERVER|512|"
PROFILES[limited-conn]="1|10|$_MAC_SERVER|512|"
PROFILES[json]="1|25|$_MAC_SERVER|512|json"
PROFILES[json-comp]="1|0|$_MAC_SERVER|512|json-compressed"
PROFILES[json-tls]="1|0|$_MAC_SERVER|512|json-tls"
PROFILES[8gbit]="1|0|$_MAC_SERVER|64|8gbit"
PROFILES[baseline-h2]="1|0|$_MAC_SERVER|128|h2"
PROFILES[baseline-h2c]="1|0|$_MAC_SERVER|128|h2c"
PROFILES[json-h2c]="1|0|$_MAC_SERVER|128|json-h2c"
PROFILES[latency-1m]="1|0|$_MAC_SERVER|128|latency-1m"
PROFILES[latency-10k]="1|0|$_MAC_SERVER|128|latency-10k"
PROFILES[uneven-con]="1|0|$_MAC_SERVER|8000|uneven-con"
PROFILES[async]="1|0|$_MAC_SERVER|4000|async"

PROFILE_ORDER=(
    baseline limited-conn
    json json-comp json-tls
    8gbit
    baseline-h2 baseline-h2c json-h2c
    latency-1m latency-10k
    uneven-con
    async
)
