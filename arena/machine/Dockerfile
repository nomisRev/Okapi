# The Linux host that HttpArena's scripts expect, as one container: a Docker daemon, a network and a cgroup tree of its own.
FROM ubuntu:24.04

RUN apt-get update && apt-get install -y --no-install-recommends \
        bash bc ca-certificates curl docker-buildx docker.io file gawk git golang-go iproute2 iptables jq \
        netcat-openbsd openssl procps python3 sudo util-linux xxd \
    && rm -rf /var/lib/apt/lists/*

# The scripts of one commit, without the site. A newer commit is a change here, and the numbers before it are not comparable.
ARG HTTPARENA=3433ebf3eb09a8be177a36f4fe1f0b130abbd6f9
RUN git init -q /arena && cd /arena \
    && git remote add origin https://github.com/http-arena/HttpArena.git \
    && git sparse-checkout set certs data docker frameworks requests scripts \
    && git fetch -q --depth 1 --filter=blob:none origin "$HTTPARENA" \
    && git checkout -q FETCH_HEAD \
    && mkdir -p site/data results results-hosts frameworks/typed-http

COPY mac.sh /arena/scripts/lib/hosts/mac.sh
COPY start /usr/local/bin/start
WORKDIR /arena
ENTRYPOINT ["start"]
