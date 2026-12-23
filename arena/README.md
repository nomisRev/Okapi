# arena: the suites of HttpArena, on this working tree

[HttpArena](https://github.com/http-arena/HttpArena) measures HTTP frameworks, checks them against the RFCs and attacks them. This
directory runs its scripts, unchanged, on the code that is checked out here. Nothing is pushed, and nothing is sent to HttpArena.

```sh
arena/run validate                                  # does every endpoint answer as it asks? Half a minute
arena/run spec                                      # Http11Probe and h2spec. Two minutes, and more the first time
arena/run bench                                     # every profile. Ten minutes with the pauses of its defaults
arena/run bench typed-http baseline,json-tls        # some of them
arena/run bench ktor baseline,json-tls              # another framework of HttpArena, in the same conditions
arena/run resilience                                # every attack. About 45 minutes, on all the CPUs of Docker
arena/run resilience typed-http large-upload        # one of them
arena/run shell                                     # a shell in the machine, to look around
```

It needs Docker, and nothing else on the machine. The first run downloads and builds the load generators.
The results are in `build/arena/results` and `build/arena/results-hosts/mac`, as the JSON files of HttpArena.

The settings of its scripts are read from the environment: `RUNS=1 COOLDOWN_TEST=2 COOLDOWN_RUN=2 arena/run bench` for a quick look,
`RES_CONNS=4096 RES_DURATION=20 arena/run resilience` for a smaller attack. They are listed in `scripts/lib/common.sh` and
`scripts/resilience.sh` of HttpArena.

## How it works

- `src/` is the entry: the endpoints that HttpArena asks for, written as an application of this library. `run` packages it.
- `entry/` is what goes into `frameworks/typed-http` of HttpArena: its `meta.json` says which profiles, attacks and suites apply.
- `machine/` is a Linux host in a container. The scripts expect one: they pin CPUs, read cgroups and share the network of the host, which
  Docker on a Mac does not give them. The container has a Docker daemon, a network and a cgroup tree of its own, and a checkout of
  HttpArena at one commit, `HTTPARENA` in its `Dockerfile`.
- `machine/mac.sh` is the host profile of the benchmark: half of the CPUs for the server and half for the load, and the connections and the rates
  of HttpArena divided by eight, as the CPUs are.

**Never run the scripts of HttpArena with the Docker daemon of your own machine.** `benchmark.sh` begins and ends with `docker volume prune -f` and
`docker image prune -f`. The machine keeps its images in the volume `typed-http-arena`, and `docker volume rm typed-http-arena` frees it.

## How to read the numbers

- A benchmark here compares two versions of this library, or two frameworks, on one laptop. It is not a number of the leaderboard, where the server has 64 CPUs.
  Run both sides one after the other, more than once, and look at the spread.
- The attacks run against a server with one CPU and 4 GB, as HttpArena runs them. There the CPU is a core with its two threads, and here it is one CPU of the virtual machine.
- `/parse` reads JSON, a form and a multipart body, so `json-*`, `hashdos` and `multipart-flood` reach a parser. `decompression-bomb` and
  `decomp-codec-bypass` do not: the library decompresses nothing, and their `application/octet-stream` is refused with 415 before it is read.
- An attack that says `hung`, or a recovery of `dead`, can be the size of the heap. The JVM takes a quarter of the 4 GB, which is 32 KiB for each of 32768
  connections. `bodyMemory` of `nettyServer` keeps the bodies of requests under a quarter of that, and answers 503 past it. Before it, `large-upload` ended the
  server: out of memory, an event loop of Netty ends and is not started again. What else fills a heap, such as large responses that nobody reads, has no such
  limit. `-XX:+ExitOnOutOfMemoryError` ends the process then, for whatever starts it again.
- A single attack runs in a minute or two. Look at one before you run them all.
- `json` fails one check of `validate`: `JsonElement` of kotlinx.serialization reads documents that are not JSON, `[nul]` as `["nul"]`.
  No other Kotlin entry takes part in that profile.
- `json-comp` is compressed by Netty's `HttpContentCompressor`, which the entry adds to the pipeline. The library has no compression.

## What is left for a real entry

- The library has to be released: HttpArena builds an entry from its `Dockerfile`, with the version of the framework pinned, and not from a jar
  that lies next to it.
- `meta.json` needs the `repo`, a maintainer and `"enabled": true`.
- Compressed bodies at `/parse`, and `json` without the failing check, or without the profile.
- Not covered: static files, the database profiles, WebSocket, gRPC, HTTP/3 and the gateways. The library has none of them.
