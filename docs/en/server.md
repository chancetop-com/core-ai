---
description: Use your team's Core AI Server or host your own, create and publish agents, and call them from an API.
---

# Server

<span class="legacy-anchor" id="server-guide"></span>

Server is an agent platform your team shares. You create and test agents in the web console. Once you publish an agent, colleagues can use it on the web, in the desktop app, in the CLI, in chat apps or through the API.

<span class="legacy-anchor" id="已有团队服务"></span>

## Use your team's Server {#use-existing}

Ask your administrator for the address and an account, then sign in with a browser.

### Create your first agent {#first-agent}

1. Open **Registry → Agents** and select **New Agent**.
2. Enter a name and system prompt, then choose a model. Skip tools for now.
3. Try a few questions in **Chat**, then go back and adjust the prompt.
4. When you are happy with it, select **Publish**.

Your edits are a draft. They reach other people, schedules and API calls only after you publish.

### Add tools {#tools}

On the agent's edit page, choose the tools it can use. They come from these places:

| Source | Where to manage it |
| --- | --- |
| Built-in tools, such as reading and writing files, web search and running code | Included with Server |
| MCP servers | **Registry → Tools → MCP Servers** |
| Existing HTTP APIs | **Registry → Tools → API Tools** |
| Skills | **Registry → Skills** |

Add only the tools the task needs. The fewer there are, the easier it is for the agent to pick the right one.

### See what happened in a run {#traces}

**Observation → Traces** records every run. When an answer is wrong or slow, start here: you can see how long each step took, which tool was called, what it returned and how many tokens it used.

## Run agents automatically {#triggers}

Set these up in **Registry → Triggers**. They run the published version:

| Trigger | Good for |
| --- | --- |
| **Schedule** | Running at set times with a 5-field cron expression. `0 9 * * 1` is Mondays at 9:00 |
| **Webhook** | Running when something happens in another system |
| **Channels** | Using the agent in chat apps such as Slack and Telegram |

When steps need a fixed order, branches or human approval, build them in **Registry → Workflows**.

<span class="legacy-anchor" id="接入-cli-或应用"></span>

## Call it from your code {#api}

Create an API key in **Settings**. It looks like `coreai_...` and goes in the request header.

**Run a task once**: the request returns immediately. Use `run_id` to get the result.

```sh
curl -X POST "$SERVER/api/runs/agent/$AGENT_ID/trigger" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"input": "Summarize this week'\''s expenses"}'

curl "$SERVER/api/runs/$RUN_ID" -H "Authorization: Bearer $API_KEY"
```

**Hold a conversation with live output**: create a session, subscribe to its events, then send messages.

```sh
SESSION_ID=$(curl -s -X POST "$SERVER/api/sessions" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d "{\"agent_id\": \"$AGENT_ID\"}" | jq -r .sessionId)

# Keep this running in another terminal. Note that the method is PUT
curl -N -X PUT "$SERVER/api/sessions/events?agent-session-id=$SESSION_ID" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Accept: text/event-stream"

curl -X POST "$SERVER/api/sessions/$SESSION_ID/messages" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"message": "Hello"}'
```

**API Usage** on the agent's edit page generates these commands with your address and IDs filled in.

<span class="legacy-anchor" id="自行部署前的检查"></span>

## Host your own {#deploy}

You need Docker and Docker Compose. These steps are for trying Server on your own machine.

**1. Get the files and create the data volume**

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
```

**2. Add your settings**

Create `docker-compose.override.local.yml` to replace the default password and encryption key:

```yaml
services:
  core-ai-server:
    environment:
      SYS_ADMIN_EMAIL: "you@example.com"
      SYS_ADMIN_PASSWORD: "<sign-in password>"
      SYS_GATEWAY_SECRET_KEY: "<random string>"
      SYS_SANDBOX_PROVIDER: "none"
```

`SYS_GATEWAY_SECRET_KEY` encrypts the model keys you enter, so don't change it later. `SYS_SANDBOX_PROVIDER: "none"` keeps the sandbox off until you want agents to run commands. You can [turn it on](#sandbox) then.

**3. Start**

```sh
docker compose -f docker-compose.local.yml -f docker-compose.override.local.yml up -d
docker compose -f docker-compose.local.yml logs -f core-ai-server
```

Server creates and upgrades its database tables when it starts.

**4. Sign in and add a model**

Open `https://localhost:8443`. The browser warns about the certificate because it is self-signed on your machine. Sign in with the email and password above, then add a provider and model in **Gateway**.

The CLI asks about the certificate as well when it connects to this Server, see [Connect to a Server with a self-signed certificate](cli-troubleshooting.md#self-signed).

Now you can [create your first agent](#first-agent).

### Turn on the sandbox {#sandbox}

The sandbox lets agents run commands and work with files in isolated containers.

- **Docker on your machine**: change `SYS_SANDBOX_PROVIDER` to `docker`, and make the Docker API reachable at `tcp://host.docker.internal:2375`. That port has no authentication, so use it only on your own computer.
- **Kubernetes**: see [sandbox architecture (Chinese)](/cn/design-sandbox-architecture).

### Before production {#production}

- Pin an image version instead of `latest`.
- Change the PostgreSQL password and back up the database regularly.
- Set `SYS_PUBLIC_URL` to the HTTPS address people actually use. Shared links and images depend on it.
- When you run several instances, connect them to the same PostgreSQL and give them the same `SYS_INTERNAL_TOKEN`. Also set `SYS_SESSION_HOST` to the address of a Redis they share. The default, `local`, keeps browser sign-ins inside one instance, so users are signed out when a request reaches another.

## Common problems {#faq}

| Problem | Fix |
| --- | --- |
| Startup fails with `external volume ... not found` | Run the `docker volume create` command in step 1 |
| There are no models to choose after signing in | Add a provider and model in **Gateway** |
| A schedule still behaves the old way after you edit the agent | Schedules run the published version, so **Publish** again |
| A menu item is missing | Your account lacks the permission. Ask your administrator |
| The event stream returns an error | Use the `PUT` method and the parameter name `agent-session-id` |

## Next steps {#next}

- [Call Server resources from the CLI](cli.md#connect-server)
- [Server architecture](design-server-architecture.md)
- [Run from source](https://github.com/chancetop-com/core-ai/blob/master/core-ai-server/README.md)
