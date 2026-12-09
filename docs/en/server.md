# Server Guide

`core-ai-server` manages agents, tools, skills and datasets for browser, desktop, CLI and script clients. The Web UI comes from `core-ai-frontend`; execution uses the Java framework.

## Use an existing service {#已有团队服务}

1. Obtain your administrator's service URL, account, available models and resource permissions.
2. Create an Agent in **Agents**, with a name, system prompt and available model. Begin with a simple question.
3. Save the draft, check tools and turn limits, then test in **Chat**. Observe streamed output and final status.
4. Inspect the call in **Traces**. Publishing a version for other users is separate from saving a draft.

These steps depend on identity, models, quota and service configuration. Server was not started or accessed in this documentation task.

## Before deploying {#自行部署前的检查}

| Route | Requirements | Instructions |
| --- | --- | --- |
| Container | Docker / Compose, PostgreSQL 16, Redis 7 | [Compose file](https://github.com/chancetop-com/core-ai/blob/master/docker-compose.local.yml) |
| Source | Java 25, Wrapper 9.3.0, frontend build tooling | [Server source notes](https://github.com/chancetop-com/core-ai/blob/master/core-ai-server/README.md) |

`docker-compose.local.yml` uses external volumes and enables Docker sandboxing. Copy it and provide your own administrator, models, callback URL and test ports. For a basic service, set `SYS_SANDBOX_PROVIDER=none` in the configuration. Pin a confirmed image version; `latest` is not equivalent to a source commit.

## Connect CLI or applications {#接入-cli-或应用}

- [CLI login](cli.md#连接-server): discover authorized resources before calling their schemas.
- REST/SSE: event streaming uses **PUT** with query parameter **`agent-session-id`**.
- Tools and workflows: validate a minimal flow before adding capabilities.
- Deployment checks: volumes, PostgreSQL, Redis, models and sandbox.
