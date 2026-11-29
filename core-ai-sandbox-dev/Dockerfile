# syntax=docker/dockerfile:1
# Layered dev sandbox image built on top of chancetop/core-ai-sandbox-runtime.
# Build context is the repository root:
#   docker build -f core-ai-sandbox-dev/Dockerfile --build-arg RUNTIME_VERSION=$(cat core-ai-sandbox-runtime/VERSION) -t chancetop/core-ai-sandbox-dev:local .
ARG RUNTIME_VERSION=1.0.61
FROM chancetop/core-ai-sandbox-runtime:${RUNTIME_VERSION}

ARG RUNTIME_VERSION=1.0.61
ARG GO_VERSION=1.22.12
ARG GRADLE_VERSION=9.3.0

# Layer 1: Eclipse Temurin JDK 25 (heaviest, rarely changes)
# core-ai-sandbox-runtime minimalEnv() resets PATH to /usr/local/bin:/usr/bin:/bin,
# so symlinks in /usr/local/bin are required for toolchain binaries to stay visible.
RUN mkdir -p /opt/jdk-25 \
    && curl -fsSL "https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse" -o /tmp/jdk-25.tar.gz \
    && tar -xzf /tmp/jdk-25.tar.gz -C /opt/jdk-25 --strip-components=1 \
    && rm -f /tmp/jdk-25.tar.gz \
    && ln -sf /opt/jdk-25/bin/java /usr/local/bin/java \
    && ln -sf /opt/jdk-25/bin/javac /usr/local/bin/javac \
    && ln -sf /opt/jdk-25/bin/jar /usr/local/bin/jar \
    && ln -sf /opt/jdk-25/bin/jstack /usr/local/bin/jstack

# Layer 2: Go 1.22 toolchain for core-ai-sandbox-runtime and core-ai-sandbox-terminal-gateway
RUN curl -fsSL "https://go.dev/dl/go${GO_VERSION}.linux-amd64.tar.gz" -o /tmp/go.tar.gz \
    && tar -xzf /tmp/go.tar.gz -C /usr/local \
    && rm -f /tmp/go.tar.gz \
    && ln -sf /usr/local/go/bin/go /usr/local/bin/go \
    && ln -sf /usr/local/go/bin/gofmt /usr/local/bin/gofmt

# Layer 3: Build utilities (unzip is required for extracting Gradle below)
RUN apt-get update && apt-get install -y --no-install-recommends \
    unzip zip rsync \
    && rm -rf /var/lib/apt/lists/*

# Layer 4: Gradle 9.3.0 distribution (installed to /opt/gradle-9.3.0 and cached zip for wrapper bootstrap)
RUN mkdir -p /opt/gradle-dists \
    && curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
       -o "/opt/gradle-dists/gradle-${GRADLE_VERSION}-bin.zip" \
    && unzip -q "/opt/gradle-dists/gradle-${GRADLE_VERSION}-bin.zip" -d /opt \
    && ln -sf "/opt/gradle-${GRADLE_VERSION}/bin/gradle" /usr/local/bin/gradle

ENV JAVA_HOME=/opt/jdk-25
ENV GRADLE_HOME=/opt/gradle-${GRADLE_VERSION}
ENV GRADLE_USER_HOME=/workspace/.gradle
ENV GRADLE_OPTS="-Xmx3g -Dorg.gradle.daemon=true -Dorg.gradle.workers.max=4"
ENV GOPATH=/workspace/go
ENV GOMODCACHE=/workspace/go/pkg/mod
ENV GOCACHE=/workspace/home/.cache/go-build
ENV NPM_CONFIG_CACHE=/workspace/home/.cache/npm

# Self-check under the same minimal PATH enforced by runtime minimalEnv()
RUN set -e \
    && export PATH="/usr/local/bin:/usr/bin:/bin" \
    && java_ver="$(java -version 2>&1)" \
    && echo "$java_ver" | grep -qE 'version "25(\.|")' \
    && javac_ver="$(javac -version 2>&1)" \
    && echo "$javac_ver" | grep -qE 'javac 25(\.|$)' \
    && go_ver="$(go version)" \
    && echo "$go_ver" | grep -qE 'go1\.22\.' \
    && gradle_ver="$(GRADLE_USER_HOME=/tmp/gradle-check gradle --version)" \
    && rm -rf /tmp/gradle-check \
    && echo "$gradle_ver" | grep -q "Gradle ${GRADLE_VERSION}" \
    && test -f "/opt/gradle-dists/gradle-${GRADLE_VERSION}-bin.zip" \
    && git --version \
    && gh --version \
    && node --version \
    && python --version

LABEL org.opencontainers.image.title="core-ai-sandbox-dev" \
      ai.core.runtime.version="${RUNTIME_VERSION}" \
      ai.core.go.version="${GO_VERSION}" \
      ai.core.gradle.version="${GRADLE_VERSION}"
