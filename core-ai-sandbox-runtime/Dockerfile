# Build context is the REPOSITORY ROOT because the SDK lives in sdk/core-ai-session:
#   docker build -f core-ai-sandbox-runtime/Dockerfile -t core-ai-sandbox:latest .
FROM golang:1.22-alpine AS builder
WORKDIR /app
COPY core-ai-sandbox-runtime/go.mod core-ai-sandbox-runtime/go.sum ./
COPY core-ai-sandbox-runtime/VERSION ./
COPY core-ai-sandbox-runtime/*.go ./
RUN CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -ldflags "-X main.runtimeVersion=$(cat VERSION)" -o /core-ai-sandbox-runtime .

FROM python:3.12-slim

# Layer 1: system packages (rarely changes, heavy but cacheable)
RUN apt-get update && apt-get install -y --no-install-recommends \
    bash coreutils findutils grep git curl jq \
    gcc g++ make python3-dev gyp \
    libcairo2 libpango-1.0-0 libpangocairo-1.0-0 \
    libgobject-2.0-0 libgdk-pixbuf-2.0-0 libffi-dev \
    shared-mime-info fonts-noto-cjk fontconfig \
    chromium xvfb xauth libnss3 libxss1 libatk-bridge2.0-0 libgtk-3-0 libgbm1 libasound2 && \
    rm -rf /var/lib/apt/lists/*

# Layer 2: Node.js 24 (mongodb-mcp-server requires >= 22.13; openclaw 2026.9.x requires
# >= 24.16 for its newest releases — on Node 22 npm silently resolves an older openclaw,
# which is why this layer is the gate for picking up new channel/plugin SDK features)
RUN curl -fsSL https://nodejs.org/dist/v24.21.0/node-v24.21.0-linux-x64.tar.gz -o /tmp/node.tar.gz && \
    tar -xzf /tmp/node.tar.gz -C /usr/local --strip-components=1 --no-same-owner && \
    rm /tmp/node.tar.gz

# Layer 3: python deps (changes occasionally)
# Playwright drives the system Chromium (executable_path=/usr/bin/chromium); no browser download.
RUN pip install --no-cache-dir \
    numpy pandas scipy sympy \
    matplotlib seaborn plotly kaleido \
    scikit-learn statsmodels \
    pillow openpyxl nodriver weasyprint playwright==1.64.1

# Layer 3.5: uv (fast Python package manager with uvx runner)
# Using the official binary release instead of pip install to ensure both uv and uvx
# are available in PATH (pip install uv may not install uvx as a separate command).
ARG UV_VERSION=0.11.26
RUN curl -fsSL https://github.com/astral-sh/uv/releases/download/${UV_VERSION}/uv-x86_64-unknown-linux-gnu.tar.gz \
    -o /tmp/uv.tar.gz && \
    tar xzf /tmp/uv.tar.gz -C /usr/local/bin --strip-components=1 && \
    rm /tmp/uv.tar.gz

# npm-installed node-gyp bundles its own gyp; replace Debian's hardcoded path
RUN npm install -g node-gyp && \
    mkdir -p /usr/share/nodejs && \
    rm -rf /usr/share/nodejs/node-gyp && \
    ln -s /usr/local/lib/node_modules/node-gyp /usr/share/nodejs/node-gyp

# Layer 4: OpenClaw Channel Gateway CLI
# Keep in sync with the OCG release the server side targets: proactive send
# (POST /ocg/send) needs OCG >= 1.2.0, and the sandbox only exposes that path
# through the runtime proxy, so the pin, the Go proxy and the server adapter
# ship together. Run `ocg upgrade` inside a running sandbox only as a stopgap.
ARG OCG_VERSION=1.3.3
ARG OCG_CACHE_BUST=0
RUN echo "Installing openclaw-channel-gateway@${OCG_VERSION} cache-bust=${OCG_CACHE_BUST}" && \
    npm install -g openclaw-channel-gateway@${OCG_VERSION} && \
    find /usr/local/lib/node_modules/openclaw-channel-gateway -path '*/node_modules/.bin/*' -type f -exec chmod 755 {} \; && \
    find /usr/local/lib/node_modules/openclaw-channel-gateway -name node-gyp-build -type f -exec chmod 755 {} \;

COPY core-ai-sandbox-runtime/ocg/apply-patch.mjs core-ai-sandbox-runtime/ocg/http-image-content.mjs /tmp/core-ai-ocg-patch/
RUN node /tmp/core-ai-ocg-patch/apply-patch.mjs /usr/local/lib/node_modules/openclaw-channel-gateway && \
    rm -rf /tmp/core-ai-ocg-patch

# Layer 5: gh CLI (version bumps only)
RUN curl -fsSL https://github.com/cli/cli/releases/download/v2.92.0/gh_2.92.0_linux_amd64.tar.gz -o /tmp/gh.tar.gz && \
    tar xzf /tmp/gh.tar.gz -C /tmp && \
    mv /tmp/gh_2.92.0_linux_amd64/bin/gh /usr/local/bin/gh && \
    chmod +x /usr/local/bin/gh && \
    rm -rf /tmp/gh*

# Layer 6: ffmpeg — the drama assembly pipeline runs in this image (design §9.4), and its normalize/
# assemble cache keys pin the MAJOR version (DramaAssemblyService.FFMPEG_MAJOR_VERSION). A distro
# package would follow the base image's Debian release and drift silently under an unchanged cache
# key, so the build pins a static release and FAILS when the major is not the expected one.
# Deliberately the last layer, and it installs its own xz-utils rather than touching layer 1: an
# ffmpeg bump must not invalidate the python / node / uv / gh layers above it.
ARG FFMPEG_MAJOR=8
ARG FFMPEG_URL=https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-n8.1-latest-linux64-gpl-8.1.tar.xz
RUN apt-get update && apt-get install -y --no-install-recommends xz-utils \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL "${FFMPEG_URL}" -o /tmp/ffmpeg.tar.xz \
    && tar xJf /tmp/ffmpeg.tar.xz -C /tmp \
    && mv /tmp/ffmpeg-*/bin/ffmpeg /tmp/ffmpeg-*/bin/ffprobe /usr/local/bin/ \
    && chmod 755 /usr/local/bin/ffmpeg /usr/local/bin/ffprobe \
    && rm -rf /tmp/ffmpeg* \
    && { ffmpeg -version | head -1 | grep -qE "^ffmpeg version n?${FFMPEG_MAJOR}[.]" \
         || { echo "ffmpeg major mismatch: want ${FFMPEG_MAJOR}, got $(ffmpeg -version | head -1)"; exit 1; }; }

COPY --from=builder /core-ai-sandbox-runtime /usr/local/bin/core-ai-sandbox-runtime
# argv[0] dispatch: scripts call the hub CLI as `core-ai-sandbox`
RUN ln -sf /usr/local/bin/core-ai-sandbox-runtime /usr/local/bin/core-ai-sandbox

# Layer 7: session hub SDK (design §5.7) — baked in so a script can reach this session's
# agent-configured capabilities through the loopback proxy without holding any credential.
# Installed system-wide (scripts run as root with a minimal env, and $HOME is /tmp at runtime),
# and versioned with the runtime so X-Core-AI-Client identifies the exact image.
COPY core-ai-sandbox-runtime/VERSION /tmp/core-ai-session-sdk/VERSION
COPY sdk/core-ai-session /tmp/core-ai-session-sdk
RUN RUNTIME_VERSION="$(cat /tmp/core-ai-session-sdk/VERSION)" \
    && sed -i "s/^version = \"0.0.0\"/version = \"${RUNTIME_VERSION}\"/" /tmp/core-ai-session-sdk/pyproject.toml \
    && pip install --no-cache-dir --no-user "httpx>=0.27" /tmp/core-ai-session-sdk \
    && python -c "import core_ai_session; print('core-ai-session SDK', core_ai_session.sdk_version())" \
    && rm -rf /tmp/core-ai-session-sdk

# Isolate audit dependencies while retaining access to the bundled session SDK.
COPY core-ai-sandbox-runtime/seo-audit-requirements.txt /opt/restaurant-local-seo-requirements.txt
RUN python -m venv --system-site-packages /opt/restaurant-local-seo \
    && /opt/restaurant-local-seo/bin/python -m pip install --no-user --no-cache-dir -r /opt/restaurant-local-seo-requirements.txt \
    && /opt/restaurant-local-seo/bin/python -c "import core_ai_session, yaml, bs4, lxml, requests, httpx, PIL, nodriver, openpyxl, shiv, fuzzywuzzy, Levenshtein; print('SEO audit dependencies ready')" \
    && PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 PUPPETEER_SKIP_DOWNLOAD=true npm install -g --cache /tmp/seo-build-cache @seomator/seo-audit@5.1.0 \
    && node -e "const p=require('/usr/local/lib/node_modules/@seomator/seo-audit/package.json'); if(p.version!=='5.1.0') process.exit(1)" \
    && node -e "const DB=require('/usr/local/lib/node_modules/@seomator/seo-audit/node_modules/better-sqlite3'); const db=new DB(':memory:'); db.prepare('SELECT 1').get(); db.close()" \
    && seomator --help >/dev/null \
    && rm -rf /tmp/seo-build-cache

# python:3.12-slim has pyvenv.cfg which makes pip refuse --user installs
RUN rm -f /usr/local/pyvenv.cfg

# npm runs at runtime via npx; suppress harmless fchown/fund/audit WARNs
ENV NPM_CONFIG_LOGLEVEL=error
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
ENV NPM_CONFIG_FUND=false
ENV NPM_CONFIG_AUDIT=false
ENV NPM_CONFIG_PREFER_IPV4=true
ENV NPM_CONFIG_TIMEOUT=180000
ENV NPM_CONFIG_FETCH_TIMEOUT=300000
ENV NPM_CONFIG_FETCH_RETRIES=3

# xvfb display for non-headless browser automation
ENV DISPLAY=:99

# Install tini as container PID 1 to reap zombie child processes cleanly without Go Wait4 races.
RUN apt-get update && apt-get install -y --no-install-recommends tini && \
    rm -rf /var/lib/apt/lists/*

RUN mkdir -p /root/ocg-work

WORKDIR /root/ocg-work
EXPOSE 8080
ENTRYPOINT ["/usr/bin/tini", "--", "/usr/local/bin/core-ai-sandbox-runtime"]
