FROM debian:bookworm-slim

ARG TARGETARCH

RUN set -eu; \
    case "$TARGETARCH" in \
      amd64) sha256=20dea21410eeaba302e0785194caf571075ae2a1b1ab44ed8c0c01df842ca92f ;; \
      arm64) sha256=88473e915f1a965afe058a457a8e10d3ae23c2d552f87dd805e226204b57edbf ;; \
      *) echo "Unsupported FlowPorts architecture: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl; \
    rm -rf /var/lib/apt/lists/*; \
    workdir="$(mktemp -d)"; \
    archive="$workdir/flowport.tar.gz"; \
    curl -fsSL --retry 3 -o "$archive" \
      "https://flowport.pages.dev/releases/1.0.0/flowport_1.0.0_linux_${TARGETARCH}.tar.gz?build=1c8b6294e873a0315a41296546622ad09b88ab43"; \
    printf '%s  %s\n' "$sha256" "$archive" | sha256sum -c -; \
    tar -xzf "$archive" -C "$workdir"; \
    binary="$(find "$workdir" -type f -name collectway -print -quit)"; \
    test -n "$binary"; \
    install -m 0755 "$binary" /usr/local/bin/collectway; \
    mkdir -p /var/lib/flowport; \
    rm -rf "$workdir"

EXPOSE 8080 8081 1515/udp 1515/tcp
ENTRYPOINT ["/usr/local/bin/collectway"]
CMD ["-data-dir", "/var/lib/flowport", "-admin-listen", "0.0.0.0:8080", "-ingest-listen", "0.0.0.0:8081"]
