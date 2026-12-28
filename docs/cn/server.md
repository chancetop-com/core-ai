---
description: 使用团队的 Core AI Server，或者自己部署一个；创建、发布 Agent，并从 API 调用。
---

# Server

<span class="legacy-anchor" id="server-上手"></span>

Server 是团队共用的 Agent 平台。你在网页上创建和调试 Agent，发布之后，同事可以在网页、桌面端、CLI、聊天软件里使用，也可以通过 API 调用。

<span class="legacy-anchor" id="已有团队服务"></span>

## 使用团队的 Server {#use-existing}

向管理员要服务地址和账号，用浏览器登录。

### 创建第一个 Agent {#first-agent}

1. 打开 **Registry → Agents**，点 **New Agent**。
2. 填写名称和系统提示词，选择模型。第一次先不加工具。
3. 在 **Chat** 里试几个问题，回到编辑页调整提示词。
4. 满意后点 **Publish**。

编辑中的内容是草稿，只有发布后才会影响其他人、定时任务和 API 调用。

### 添加工具 {#tools}

在 Agent 的编辑页选择它可以用的工具。工具来自这几个地方：

| 来源 | 在哪里管理 |
| --- | --- |
| 内置工具，例如读写文件、搜索网页、运行代码 | 随 Server 提供 |
| MCP 服务 | **Registry → Tools → MCP Servers** |
| 已有的 HTTP 接口 | **Registry → Tools → API Tools** |
| 技能 | **Registry → Skills** |

只添加任务需要的工具。工具越少，Agent 越容易选对。

### 查看运行过程 {#traces}

**Observation → Traces** 记录每一次运行。回答不对或者太慢时，先来这里看：每一步用了多久，调用了哪个工具，返回了什么，消耗了多少 token。

## 让 Agent 自动运行 {#triggers}

都在 **Registry → Triggers** 里设置，运行的是已发布的版本：

| 方式 | 适合 |
| --- | --- |
| **Schedule** | 定时执行，使用 5 段 Cron，例如 `0 9 * * 1` 是每周一 9 点 |
| **Webhook** | 其他系统发生事件时执行 |
| **Channels** | 在 Slack、Telegram 等聊天软件里使用 |

多个步骤需要固定顺序、条件分支或人工审批时，用 **Registry → Workflows** 编排。

<span class="legacy-anchor" id="接入-cli-或应用"></span>

## 从程序调用 {#api}

先在 **Settings** 创建 API key，格式是 `coreai_...`，放在请求头里。

**执行一次任务**：请求会立即返回，再用 `run_id` 查询结果。

```sh
curl -X POST "$SERVER/api/runs/agent/$AGENT_ID/trigger" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"input": "汇总本周支出"}'

curl "$SERVER/api/runs/$RUN_ID" -H "Authorization: Bearer $API_KEY"
```

**多轮对话，实时输出**：先创建会话，订阅事件，再发送消息。

```sh
SESSION_ID=$(curl -s -X POST "$SERVER/api/sessions" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d "{\"agent_id\": \"$AGENT_ID\"}" | jq -r .sessionId)

# 在另一个终端里保持运行，注意方法是 PUT
curl -N -X PUT "$SERVER/api/sessions/events?agent-session-id=$SESSION_ID" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Accept: text/event-stream"

curl -X POST "$SERVER/api/sessions/$SESSION_ID/messages" \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"message": "你好"}'
```

Agent 编辑页的 **API Usage** 会生成填好地址和 ID 的示例，直接复制就能用。

<span class="legacy-anchor" id="自行部署前的检查"></span>

## 自己部署 {#deploy}

需要 Docker 和 Docker Compose。下面的步骤适合本机试用。

**1. 获取配置，创建数据卷**

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
```

**2. 写入自己的设置**

新建 `docker-compose.override.local.yml`，换掉默认密码和加密密钥：

```yaml
services:
  core-ai-server:
    environment:
      SYS_ADMIN_EMAIL: "you@example.com"
      SYS_ADMIN_PASSWORD: "<登录密码>"
      SYS_GATEWAY_SECRET_KEY: "<随机字符串>"
      SYS_SANDBOX_PROVIDER: "none"
```

`SYS_GATEWAY_SECRET_KEY` 用来加密你填写的模型密钥，设定后不要更改。`SYS_SANDBOX_PROVIDER: "none"` 先关闭沙箱，等需要让 Agent 执行命令时再[打开](#sandbox)。

**3. 启动**

```sh
docker compose -f docker-compose.local.yml -f docker-compose.override.local.yml up -d
docker compose -f docker-compose.local.yml logs -f core-ai-server
```

Server 启动时会自动创建和升级数据表。

**4. 登录并添加模型**

打开 `https://localhost:8443`，浏览器会提示证书不受信任，这是本机的自签名证书。用上面的邮箱和密码登录，然后在 **Gateway** 添加服务商和模型。

CLI 连接这个 Server 时也会提示证书，见[连接自签名证书的 Server](cli-troubleshooting.md#self-signed)。

现在可以[创建第一个 Agent](#first-agent) 了。

### 打开沙箱 {#sandbox}

沙箱让 Agent 在隔离的容器里运行命令和处理文件。

- **本机 Docker**：把 `SYS_SANDBOX_PROVIDER` 改成 `docker`，并让 Docker API 能通过 `tcp://host.docker.internal:2375` 访问。这个端口没有认证，只在自己的电脑上使用。
- **Kubernetes**：见[沙箱架构](design-sandbox-architecture.md)。

### 正式使用前 {#production}

- 固定镜像版本，不要使用 `latest`。
- 更换 PostgreSQL 密码，并定期备份数据库。
- 把 `SYS_PUBLIC_URL` 设为用户实际访问的 HTTPS 地址，分享链接和图片都依赖它。
- 部署多个实例时，共用同一套 PostgreSQL，并设置相同的 `SYS_INTERNAL_TOKEN`。还要把 `SYS_SESSION_HOST` 设为它们共用的 Redis 地址。默认值 `local` 只在单个实例里保存网页登录状态，请求换到另一个实例就需要重新登录。

## 常见问题 {#faq}

| 现象 | 处理 |
| --- | --- |
| 启动时报错 `external volume ... not found` | 先执行第 1 步的 `docker volume create` |
| 登录后没有可选的模型 | 在 **Gateway** 添加服务商和模型 |
| 改了 Agent，但定时任务还是旧的效果 | 定时任务运行已发布的版本，需要重新 **Publish** |
| 看不到某个菜单 | 账号没有对应权限，联系管理员 |
| 事件流返回错误 | 确认使用 `PUT` 方法，参数名是 `agent-session-id` |

## 接下来 {#next}

- [用 CLI 调用 Server 上的资源](cli.md#connect-server)
- [Server 架构](design-server-architecture.md)
- [从源码运行（英文）](https://github.com/chancetop-com/core-ai/blob/master/core-ai-server/README.md)
