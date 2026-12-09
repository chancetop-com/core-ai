# Agent Sandbox 原生能力 Adopt 设计

> 状态：设计稿（2026-11-03 修订，未实施）
> 修订：修正 claim `env` 语义、P0a/P0b 拆分、v1.0.9 目标、P3 TTL/attach/archive、D8 token 下发与终端 ticket。
> 范围：`core-ai-server` 的 `agent-sandbox` provider（`ai.core.server.sandbox.agentsandbox`）、sandbox runtime、env 仓库中的 SandboxTemplate / SandboxWarmPool manifest
> 上游：[kubernetes-sigs/agent-sandbox](https://github.com/kubernetes-sigs/agent-sandbox)，文档 <https://agent-sandbox.sigs.k8s.io/docs/>
> 证据标记：**[已确认]** 代码 / 集群只读查询 / 上游文档直接证据；**[推断]** 间接证据；**[待验证]** 需进一步确认

---

## 0. 结论摘要

1. **[已确认] 版本锁死是根因，目标版本 pin 到 v1.0.9。** UAT 与 prod 都运行 `agent-sandbox-controller:v0.3.10`，CRD 只 serve `v1alpha1`；上游 **v1.0.0 已移除 v1alpha1**，最新补丁为 v1.0.9。代码在 4 处硬编码 `v1alpha1`。v1beta1 才有的 `operatingMode`、claim `env`、`service`、`failedPodPolicy`、template `volumeClaimTemplates` / `envVarsInjectionPolicy` 当前都用不上；`networkPolicy` 是例外，v0.3.10 的 template CRD 已经支持。
2. **[已确认] NetworkPolicy 名义存在、实际未生效。** controller 托管的策略只允许 `app=sandbox-router` 入站、禁止私网出站；集群没有部署 sandbox-router，server 直连 podIP，沙箱还要回调 server / kube-dns——若策略生效，现有链路会全断。`az aks show` 显示 `networkPolicy: none`、`networkPlugin: azure`，kube-system 也没有 NPM / Calico / Cilium DaemonSet，所以策略当前是 inert 的。**P0 因此拆成 P0a（平台启用策略引擎）和 P0b（manifest）；启用引擎会 reimage 所有 node pool，不是 revert 一个 manifest。** 另外现策略的 ingress 漏了 terminal-gateway，direct CR pod 也没有 `core-ai/component` 标签。
3. **[已确认] Resume 是自研方案，可分层但不能直接照搬原生 Suspend。** runtime `/snapshot` tar.gz + 对象存储 + Mongo epoch + `LazySandbox.restoreSnapshot()`。上游 Snapshots（含内存）依赖 GKE `podsnapshot.gke.io` + gVisor，**AKS 不可用**；AKS 上可用的原生替代是 `volumeClaimTemplates`（PVC）+ `operatingMode: Suspended`，但 suspend 会删除 pod（丢 `/tmp`），且 claim/CR 的 `shutdownTime`、manager TTL、attach/status、archive 流程都要一起改，否则 suspended 沙箱会在约 75 分钟内被删掉。
4. 其余缺口：claim `env` 会强制冷启动而不是回到 warm pool、direct CR pod 不在 template NetworkPolicy 范围内、Java 里维护第二份 pod spec、自建清理与 controller 重复、runtime 无鉴权且 pre-bind 端点全开、无 RuntimeClass / securityContext、配额与会话绑定是 pod 内存 / Redis 自管状态。
5. **优先级**：P0a 平台启用策略引擎（关键路径，外部依赖）与 P1 controller 升级可并行；P0b 策略 manifest 与 P2 runtime 鉴权 / 安全基线紧随（P2 不依赖 P1）；P3 Resume 分层依赖 P1；P4 warm pool 弹性与多 template 最后。每项取舍的理由、放弃的备选和重新评估条件见第 3 章（D1–D13）。

---

## 1. 现状

### 1.1 集群（UAT `uat-ai`，2026-11-03 只读查询）

| 项 | 值 |
|---|---|
| controller | UAT 与 prod 均为 `registry.k8s.io/agent-sandbox/agent-sandbox-controller:v0.3.10`；`dev-ai` 与 `uat-ai` 同集群 |
| CRD | `sandboxes.agents.x-k8s.io`、`sandboxclaims.extensions.agents.x-k8s.io`、`sandboxtemplates.extensions.agents.x-k8s.io`、`sandboxwarmpools.extensions.agents.x-k8s.io`：served=`v1alpha1`，stored=`["v1alpha1"]` |
| SandboxTemplate | `core-ai-sandbox`：`chancetop/core-ai-sandbox-runtime:latest`，limits 500m/2Gi，requests 100m/256Mi，`/tmp` emptyDir 10Gi，`/skill` 50Mi，`nodeSelector envpool=aiapp`，`networkPolicyManagement: Managed`，无 securityContext / runtimeClassName / ephemeral-storage |
| SandboxWarmPool | `core-ai-sandbox`：`replicas: 3`，`status.readyReplicas: 3`，无 HPA / KEDA |
| NetworkPolicy | `core-ai-sandbox-network-policy`（owner=SandboxTemplate）：ingress 仅 `app=sandbox-router`；egress `0.0.0.0/0` except RFC1918 + 169.254/16，以及 `::/0` except `fc00::/7` |
| **AKS policy engine** | **`networkProfile.networkPolicy: none`，`networkPlugin: azure`**；kube-system 无 NPM / Calico / Cilium DaemonSet，因此上面的 NetworkPolicy 当前不生效 |
| sandbox-router | 未部署 |
| terminal-gateway | `app=terminal-gateway`，用 ticket 里的 `podIP:8080` 直连 runtime `/terminal/ws`，不经过 core-ai-server |
| direct CR pod | 只有 `agents.x-k8s.io/sandbox-name-hash`，没有 `core-ai/component=sandbox`（该标签只在 Sandbox CR metadata 上） |
| server env | `SYS_SANDBOX_SNAPSHOT_ENABLED=true`（live deployment；env 仓库未同步，见下） |

> **env 仓库漂移**：live template 有 `networkPolicyManagement: Managed`，live deployment 有 `SYS_SANDBOX_SNAPSHOT_ENABLED=true`，但 `fbr-env-project/azure/{dev,uat}/kube/resource/app/ai/*-sandbox-pool.yml` 和 ConfigMap/Deployment 里都没有这两项。P0/P3 如果只改仓库，重新 apply 前必须先做一次仓库与集群对账，否则字段会丢。

### 1.2 代码

| 组件 | 职责 | 自研 / 原生 |
|---|---|---|
| `AgentSandboxClient` / `AgentSandboxExtensionsClient` | 手写 REST 调 K8s API，`trustAll`，轮询 GET 等待就绪 | 自研（上游无 Java SDK） |
| `AgentSandboxProvider.acquire` | 无自定义 image/env → `SandboxClaim`（warm pool）；否则 → 直接建 `Sandbox` CR | 混合 |
| `SandboxCRSpecBuilder` | 在 Java 里拼完整 pod spec（direct 路径） | 自研，和 template 重复 |
| `SandboxClaimSpecBuilder` | `sandboxTemplateRef` + `warmpool` + `lifecycle{Delete, shutdownTime}` | 原生（v1alpha1 形态） |
| `renew` | patch `shutdownTime` | 原生 |
| `AgentSandboxCleanupService` | 列出过期 CR / claim 并删除 | 自研，与 controller 重复 |
| `SandboxManager` | 内存 `activeSandboxes`、per-pod / per-user 配额、TTL | 自研 |
| `SandboxRedisStore` | session → sandboxId 绑定 | 自研 |
| `SandboxSnapshotService` + runtime `/snapshot` | 文件系统快照与恢复（resume） | 自研 |
| Go runtime | `/execute`、`/files/*`、`/snapshot*`、`/terminal/ws`、`/bind`，无鉴权 | 自研 |
| NodePort Service（本地开发） | 自建 Service，`findNodePort` 通过 list 查找 | 自研 |
| `SandboxCleanupJob` | 每 5 分钟触发；传给 `AgentSandboxCleanupService` 的 fallback 是 `DEFAULT_TIMEOUT_SECONDS=1800`，比 provider 的 4500s 短 | 自研 |
| `SandboxStatus` | 只有 PENDING / CREATING / READY / EXECUTING / ERROR / TERMINATED，没有 SUSPENDED | 自研 |
| `TerminalTicket` | sid/sbid/cid/ip/port/iat/exp/nonce，没有 runtime token | 自研，P2 需扩展 |
| `SandboxCRSpecBuilder` podTemplate | 只写 `spec`，不写 `metadata.labels`；direct CR pod 因此只有 `agents.x-k8s.io/sandbox-name-hash` | 自研，P0 需补标签或换 selector |

---

## 2. 上游能力对照（v1beta1 / v1.0.9）

| 能力 | 上游 | core-ai 现状 | 差距 |
|---|---|---|---|
| API 版本 | `v1beta1`（v1alpha1 已移除），目标 pin v1.0.9 | 硬编码 `v1alpha1` | 无法升级 controller |
| 暂停 / 恢复 | `Sandbox.spec.operatingMode: Running \| Suspended` | 释放 + tar 快照 + 重建 | 见 §4.3；suspend 删除 pod，`/tmp` 会丢 |
| claim 生命周期 | `SandboxClaim.spec.lifecycle.shutdownTime` 到期时由 claim controller **删除 Sandbox 资源** | claim lifetime ≈ 4500s | P3 需按 T2 延长/清理，否则 suspended 沙箱活不到 24h |
| 持久存储 | `volumeClaimTemplates`；`shutdownPolicy: Retain \| Delete \| DeleteForeground`；template 级 PVC 仅 v1beta1 | 仅 emptyDir；`/workspace` 在容器可写层 | 无持久化 |
| 快照（含内存） | `PodSnapshotSandboxClient` / `podsnapshot.gke.io`，仅 GKE + gVisor | 自研 tar 快照 | AKS 不可用，**不 adopt** |
| claim 注入 env | `SandboxClaim.spec.env` + template `envVarsInjectionPolicy`；**上游明确：设置 env 的 claim 强制冷启动，不能注入已预热的 pod** | 带 env 即走 direct CR | 可统一 pod spec，但**仍会冷启动**，不能恢复 warm pool |
| claim 附加元数据 | `additionalPodMetadata`（标签需 allowlist 前缀） | 只在 claim 自身打标签 | 可选 |
| Service | `Sandbox.spec.service: true` | 本地开发自建 NodePort | 可托管 |
| 失败恢复 | `failedPodPolicy: Retain \| Recreate` | 连接异常 → ERROR → 重建新沙箱 | 身份丢失 |
| 网络策略 | template `networkPolicy` + `networkPolicyManagement`；v0.3.10 已支持自定义 `networkPolicy` | 托管默认策略与实际流量不符；direct CR 不覆盖；AKS `networkPolicy: none`，策略不生效 | 见 §4.1，P0a/P0b |
| 隔离 | `runtimeClassName`（gVisor / Kata） | 无 | AKS 可用 Kata |
| warm pool 弹性 | `SandboxWarmPool.replicas` 可交给 HPA / KEDA | 固定 3 | 无弹性 |
| warm pool 滚动 | `updateStrategy: OnReplenish \| Recreate` | `:latest`，无受控滚动 | 镜像不可追溯 |
| Runtime API | sandboxd：gRPC `Start`(流式 + PTY) / `Execute` / `WriteStdin` / `SendSignal` / `ResizeTTY`、`WatchDir`；REST `/v1/files`、`/v1/health`、`/v1/metadata` | 自研协议 | 协议不兼容 |
| Runtime 鉴权 | `--auth-token-sha256`，每个沙箱一个 token | 无 | 安全缺口 |
| Router | sandbox-router（HTTP / gRPC 反代，`x-sandbox-id`） | 未部署，server 直连 | 内网直连可接受；router 会剥掉 `Authorization` |
| 指标 | controller metrics、`SandboxWarmPool.status.readyReplicas` | 自研 fleet 统计，不读 pool 状态 | pool 耗尽无信号 |

---

## 3. 关键决策与理由

本章说明每个取舍：为什么这样选、放弃了哪些备选、代价是什么、什么条件下要重新评估。第 4 章的具体设计都以这里为依据。

### 总原则

1. **基础设施的事实以 K8s 为准。** 沙箱的形态（pod spec、网络、生命周期）应声明在 CRD 和 template 上，交给 controller 收敛；server 只负责"要一个什么样的沙箱"和业务语义。依据：现在两份事实来源已经发生漂移（§4.4 的 pod spec 差异、§4.1 策略与实际流量不符），每多一份自研状态，就多一类对账问题。
2. **只 adopt 在 AKS 上真正可用的能力。** 上游部分能力绑定 GKE（Snapshots）。依据：在不可用的平台上做适配层只会增加维护成本，没有收益。
3. **有上游没有的业务能力时，保留自研，只对齐接口模型。** runtime 的 snapshot、hub bind、MCP、终端是 core-ai 特有的；能对齐的是鉴权、协议风格这类模型，不是整体替换。
4. **先修有现实风险的，再做提效的。** 安全缺口排在体验优化前面。

### D1：P0 拆成 P0a（平台启用策略引擎）和 P0b（manifest），不先做 P1

- **决策**：网络策略单独作为 P0，在升级之前完成；但 P0 不是“改一个 manifest”，而是两段：
  - **P0a**：平台侧确认并启用 AKS network policy engine（`networkPolicy: none` → Calico / Cilium），这是关键路径，周期不受本项目控制；
  - **P0b**：template 自定义 `networkPolicy` + direct CR 的等价策略 + dev 全链路回归。
- **备选**：随 P1 升级一起改 template；或维持现状，仅依赖“没有策略引擎所以不生效”这种事实上的不设防。
- **理由**：
  - 这是当前**最直接、可利用面最大**的安全风险：沙箱可以执行任意代码，且当前策略未生效，它能访问集群内所有服务（Mongo、Redis、其他 namespace）。runtime 无鉴权是另一个现实风险，见 D8/P2。
  - `az aks show` 已确认 `networkPolicy: none`、`networkPlugin: azure`，kube-system 没有 NPM / Calico / Cilium；因此“策略未生效”不再是 [推断]，而是 [已确认]。
  - template 的 `networkPolicy` 字段 v0.3.10 已经支持（CRD schema 有 `networkPolicy`），**P0b 不依赖 controller 升级**；但 P0a 的 node pool reimage 是平台维护窗口，不是 revert 一个 manifest。
  - 和 P1 混在一起，出问题时无法区分是策略过严、节点 reimage 还是 API 迁移导致的。
- **代价**：
  - P0a 会同时 reimage 所有 node pool（Azure 文档明确），需要低峰窗口和回滚方案；Cilium 还要升级 dataplane。Azure NPM 2028 退役，建议直接评估 Calico 或 Cilium，不要选 NPM。
  - 策略过严会断 DNS、terminal、MCP、hub 回调；P0b 必须先在 dev 全量回归。
- **重新评估**：如果平台确认策略引擎已启用且策略实际生效，P0a 降级为一次验证，P0b 直接进入“按实际流量修正策略”。

### D2：升级到 v1.0.9，而不是停在 v0.3.10

- **决策**：按上游路径升级到 **v1.0.9**（2026-10-29 的最新补丁），不是笼统的 v1.0.x。
- **备选**：保持 v0.3.10，在自研层补能力；或先升到 v1.0.0 再逐个小版本跟。
- **理由**：
  - v1.0.0 已经**移除** v1alpha1。停在旧版本意味着拿不到任何修复和新字段，而且越晚升级，跨的版本越多。
  - 本文需要的原生能力（`operatingMode`、claim `env`、`failedPodPolicy`、`service`、`shutdownPolicy` 枚举）都只在 v1beta1 中。不升级，P3/P4 都只能继续自研。
  - v1.0.9 修了直接命中本文的 warm-pool / suspend 问题：warm adoption 后多建第二个 Sandbox（#2010）、claim 卡在 `Ready=False`（#1944）、suspend 时误报 `Finished=True` 导致 claim TTL 误触发（#2079）。不 pin 补丁版本会在 P3/P4 踩这些已知 bug。
  - 升级必须经过 v0.5.x 的存储迁移（上游强制），没有捷径，越早做，存量对象越少。
- **代价**：一次停机窗口（见 D3）；所有 manifest 和 4 处 API 常量都要改。

### D3：升级前排空沙箱，而不是让 server 同时兼容两个 API 版本

- **决策**：升级窗口内停止新建沙箱，等存量自然过期后再升级；顺序固定为：
  1. 排空（等待 provider lifetime，即 `timeout + 600s`，默认 4500s ≈ 75 分钟）；
  2. controller 升到 v0.5.2；
  3. **先部署说 v1beta1 的 server**（此时 v1alpha1 仍 served，避免 v1.0 切掉端点后 server 还在调 v1alpha1）；
  4. 运行 v0.5 迁移，确认 4 个 CRD 的 `status.storedVersions` 只剩 `v1beta1`；
  5. 升到 v1.0.9，清理 webhook 残留。
- **备选**：server 同时支持 v1alpha1 / v1beta1，按 CRD served 版本动态选择。
- **理由**：
  - 沙箱生命周期很短（默认 timeout 3900s，K8s deadline 4500s），排空约 75 分钟；而双版本兼容的代码只在升级那一次有用，之后就是死代码。
  - 快照开关在 UAT 已开启，会话文件状态在释放时被 capture，排空不丢 `/workspace` 和 `/tmp`（但 P3 开启 Suspend 后 `/tmp` 语义会变，见 §4.3）。
  - v0.5.x 期间 controller 自带 conversion webhook，存量对象由上游负责转换，不需要 server 参与；但 server 的 v1beta1 代码必须先于 v1.0 CRD 上线。
- **代价**：窗口内无法新建沙箱，需要选择低峰时段并提前公告；controller 是集群级资源，`dev-ai` 与 `uat-ai` 同集群，排空必须覆盖两个 namespace（或接受 dev 沙箱中断）；`shutdownPolicy: Delete` 必须和 v1beta1 代码同一次发布，否则窗口内创建的 direct CR 默认 Retain，过期后只停不删。

### D4：Resume 做分层，而不是全部替换成原生 Suspend，也不 adopt 上游 Snapshots

- **决策**：短期空闲用 `operatingMode: Suspended` + PVC，长期空闲继续用自研 tar 快照（§4.3）。
- **备选 A**：全部改用 Suspend + PVC，删除自研快照。
- **备选 B**：adopt 上游 Snapshots（文件系统 + 内存）。
- **备选 C**：维持现状，只用 tar 快照。
- **理由**：
  - **排除 B**：上游 Snapshots 依赖 GKE Autopilot + gVisor + `podsnapshot.gke.io`，AKS 上不存在。
  - **排除 A**：Suspend 会一直保留 PVC。会话数量会持续累积（UAT 单个用户一小时就创建了 8 个会话），PVC 按容量计费，长期空闲的会话全部保留 PVC 不可接受；而 tar 快照放在 blob 上成本低得多，且已经有 epoch CAS 和 14 天保留策略，经过了验证。
  - **排除 C**：tar 快照的恢复耗时与包大小成正比，还要先冷启动一个沙箱；但大部分恢复发生在短时间间隔内（用户离开一会儿再回来），这正是 Suspend 最擅长的场景：同一个 PVC 直接重新挂载，不需要传输数据。
  - 两层都**不保留进程状态**；但“文件还在”只在 `/workspace`（PVC）上成立。Suspend 会删除 pod，`/tmp`（当前 `HOME`）是 emptyDir，会丢。要么把 `HOME` 移到 `/workspace`，要么明确接受 `~` 下的文件在 suspend 后消失。
  - Suspend 不是只 patch `operatingMode`：claim/CR 的 `shutdownTime`、`SandboxManager` 的 TTL、`AgentSandboxCleanupService`、attach/status、archive 都要一起改，否则 suspended 沙箱会在约 75 分钟内被删掉，PVC 也保不住。
- **代价**：多一个状态（SUSPENDED）和两个阈值需要调；引入 PVC 及其挂载延迟；`/tmp` 语义变化需要产品和终端文档确认。
- **重新评估**：如果迁移到 GKE，或 AKS 提供 pod 级 checkpoint，可以重新考虑 B；如果压测显示 Azure Disk 挂载延迟接近 tar 恢复耗时，Suspend 层就没有意义，退回 C。如果无法接受 `/tmp` 丢失，Suspend 层只能用于“文件都在 `/workspace`”的 agent。

### D5：可持久化的会话用"warm pool 自带 PVC"，而不是绕开 warm pool

- **决策**：§4.3 中选 (b)，warm pool 成员预建 PVC。
- **备选**：(a) 需要持久化的会话直接建 CR，不走 warm pool。
- **理由**：一旦 `/workspace` 改用 PVC，几乎所有会话都"需要持久化"。选 (a) 就等于整个系统失去 warm pool，回到每次冷启动——这正是当初引入 warm pool 要解决的问题。claim 带 `volumeClaimTemplates` 会强制冷启动（上游文档明确说明），所以 PVC 必须在 pool 层面预建。template 级 `volumeClaimTemplates` 是 v1beta1 能力（v0.3.10 的 template CRD 没有该字段），所以这条依赖 P1。
- **代价**：空闲的 pool 成员也占用 PVC；成员回收时 PVC 的处理需要验证；Azure Disk 是 RWO + zonal，pool 成员在哪个 zone 预建 PVC，suspend 后 resume 就只能回到同一个 zone，容量不足时会 unschedulable。
- **重新评估**：如果 dev 验证发现 pool 预建 PVC 的回收行为不可控，退回 (a)，但只对显式开启持久化的 agent 使用；如果 zonal resume 不可接受，改用 Azure Files（RWX，但小文件 IO 慢），或接受跨 zone 重建 + tar 恢复。

### D6：pod spec 只保留在 template 中，删除 `SandboxCRSpecBuilder`

- **决策**：自定义 image 通过"每种 image 一个 template + pool"实现；过渡期后删除 Java 中拼 pod spec 的代码。
- **备选**：保留 direct CR 路径，只把它和 template 的差异对齐。
- **理由**：
  - 两份 spec 已经漂移（`/tmp` 内存盘 100Mi vs 磁盘 10Gi、request 等于 limit vs 256Mi），说明"手动保持一致"在实践中做不到。对齐一次之后还会再漂移。
  - direct CR 拿不到 warm pool、不在 template 的 NetworkPolicy 范围内、不受 template 安全基线约束——后面每加一项基线（P0、P2），direct 路径都要再补一遍。
  - 新增 image 本来就应该经过评审（它决定沙箱里能跑什么），走 env 仓库的 PR 正好提供这个评审点。
  - 带 env 的场景在 v1beta1 中可以通过 claim `env` 解决 **pod spec 的来源问题**，不再需要 direct CR；但上游明确 claim 设置 env 会强制冷启动，所以它不能恢复 warm pool。env 是 agent 级、稳定值时，应该做成 template 变体；env 是 per-session 值时，只能接受冷启动（claim 或过渡期 direct CR）。
- **代价**：新增一个 image 需要提 env 仓库的 PR，不能在 agent 配置里即时生效；带 per-session env 的会话仍然冷启动。
- **重新评估**：如果自定义 image 的使用频率很高、变化很快，再考虑一个受控的动态 template 创建流程（server 创建 template，而不是直接创建 CR）。

### D7：不把 runtime 替换成 sandboxd，只采纳它的鉴权模型

- **决策**：保留自研 runtime，增加每个沙箱独立 token 的鉴权，行为对齐 sandboxd。
- **备选**：迁移到上游 Runtime API / sandboxd。
- **理由**：
  - sandboxd 没有 core-ai 依赖的 snapshot / restore、hub bind、MCP 进程管理、技能物化；迁移要么把这些都补到 sandboxd 里（相当于 fork），要么运行两个 daemon，复杂度都比现在高。
  - 本文要解决的真实缺口是**无鉴权**，而不是协议形态。鉴权只需要很小的改动。
  - 对齐鉴权行为（只传 sha256、`/health` 豁免、401），为以后协议对齐保留了可能，不会形成新的分歧。
- **代价**：上游 SDK（Python / Go / TS）不能直接用于我们的 runtime。
- **重新评估**：如果需要对外提供兼容上游或 E2B 的 SDK 接口（见 `sandbox-e2b-compatibility-2026.md`），再评估在 runtime 中实现 Runtime API 子集。

### D8：token 以首次 `/bind` 下发为主，Secret + sha256 只用于冷启动过渡

- **决策**：
  - **主方案**：server 生成 per-sandbox token，首次 `/bind` 时通过独立 `auth_token` 字段下发给 runtime（不复用 hub 的 `cst_` token）；runtime 只在内存保存 token 的 sha256，之后的请求校验 `Authorization: Bearer`。`/bind` 只在未 bind 时接受匿名请求，后续 rebind 必须带 Bearer。
  - **过渡方案**：direct CR 或明确冷启动的 claim 才用 Secret/env 注入 sha256；不做共享 token，不把原文放进 env。
  - **启动状态**：runtime 未 bind 时只放行 `/health` 和 `/bind`，其余端点（`/execute`、`/files/*`、`/snapshot*`、`/terminal/ws`、`/mcp*`、`/ocg/*`）一律拒绝。
- **备选**：在 template 中写死一个共享 token；或者把 token 原文放进 env；或者完全依赖 P0 网络策略不做鉴权。
- **理由**：
  - 共享 token 等于没有隔离：任何一个沙箱泄露 token，所有沙箱都能被访问。上游明确建议"每个沙箱一个 token"。
  - env 和命令行参数会被广泛复制（`kubectl describe`、日志、`/proc`），上游建议只传摘要。
  - warm pool 的 pod 在 claim 之前就已经创建，创建时不可能知道 token 归属；并且上游明确 claim `env` 会强制冷启动，所以“claim env 注入 token”不能作为 warm pool 的主方案。
  - trust-on-first-use 的窗口由 P0 网络策略（只允许 server / terminal-gateway 访问 8080）兜住；但 pre-bind 端点必须锁死，否则攻击者不需要抢 token，直接 `/execute` 就行。
- **代价**：server 重启或 sandbox 重新 bind 时要有幂等的重新下发逻辑；终端网关必须能拿到 token（加密 ticket 或 server 侧换取，见 §4.6）；如果攻击者能在 P0 生效前访问 pod，TOFU 仍然可被抢。

### D9：不部署 sandbox-router

- **决策**：server 继续直连 `podIP:8080` / `serviceFQDN`。
- **备选**：部署 router，所有流量经它转发；这也和托管默认策略（只允许 router 入站）相匹配。
- **理由**：
  - 流量全部在集群内网，router 只是多一跳和一个单点。
  - router 会剥掉 `Authorization` 头（上游文档明确说明），与 D7/D8 的 token 鉴权直接冲突。
  - router 的主要价值是给集群外的 SDK 提供统一入口，我们目前没有这个需求。
- **代价**：需要自己写 ingress 策略（§4.1），不能直接用托管默认值。
- **重新评估**：出现外部直连沙箱的需求（例如端口预览 URL）时。

### D10：保留自研清理，但降为兜底

- **决策**：`AgentSandboxCleanupService` 只处理 controller 处理不了的情况，并输出计数。
- **备选**：直接删除，完全交给 controller 的 `shutdownTime`。
- **理由**：controller 自身也会出问题（升级窗口、崩溃、`shutdownTime` 字段缺失或格式错误）；遗留的沙箱按 2Gi 内存占着节点资源。保留兜底的成本只是每 5 分钟一次 list。加计数之后可以用数据判断它是否还有存在的必要。
- **注意**：`SandboxCleanupJob` 现在传给 `AgentSandboxCleanupService` 的 fallback 是 `SandboxConstants.DEFAULT_TIMEOUT_SECONDS=1800`，比 provider 的 4500s 短；如果 `shutdownTime` 缺失，会在创建后 30 分钟就删除。P3 的 SUSPENDED 沙箱必须按 T2 处理，不能被这条 fallback 误删。
- **重新评估**：升级后连续数周兜底计数为 0，可以删除。

### D11：全局配额按 K8s 标签计数，而不是用 Redis 计数器

- **决策**：per-user 配额按 `core-ai/user-id` 标签 list claim 和 CR，短 TTL 缓存。
- **备选**：用 Redis INCR / DECR 维护一个全局计数。
- **理由**：Redis 计数依赖每次 acquire / release 都正确配对；server 崩溃、release 失败、K8s 侧过期删除都会让计数漂移，又需要对账。K8s 上的对象本身就是真实存在的沙箱，按标签计数天然准确。缓存用来控制 API server 压力。
- **代价**：每次 acquire 多一次 list 请求（缓存命中时没有）；并发创建时有短暂的超额窗口，可以接受（配额是软限制）。
- **实现约束**：
  - 查询用的 `core-ai/user-id` 值必须复用 `SandboxClaimSpecBuilder.sanitizeLabel` 的规则（`@` → `_`、63 字符截断），否则 `emma@company.com` 这类用户永远查不到。
  - P4 把资源规格交给 template 后，`SandboxManager.enforceQuota` 不能再按 `config.memoryLimitMb`（默认 2048）算内存；需要 image/template → memory 的映射，否则多 template（如 4g）会算错。
  - 计数对象要明确：pending 的 claim 也算占用配额（防止并发超建），还是只算 `status.sandbox != null`；两种口径要和 per-pod 上限的语义对齐。

### D12：`networkEnabled` 按 template 区分，而不是为每个沙箱动态创建 NetworkPolicy

- **决策**：无公网的沙箱使用单独的 template + pool。
- **备选**：根据 `SandboxConfig.networkEnabled`，在创建沙箱时为它单独生成一个 NetworkPolicy。
- **理由**：动态策略对象需要 server 管理它们的生命周期，又会产生孤儿和对账问题（违背总原则 1）；template 级的策略由 controller 托管，随 template 生效。网络形态本来就是少数几种，用 template 来表达足够。
- **代价**：多维护一个 template 和 pool。

### D13：Kata 只做评估，不默认开启

- **决策**：P2 中评估 AKS Pod Sandboxing（Kata），不默认启用。
- **理由**：Kata 需要单独的节点池，冷启动更慢，并且与 FUSE、ffmpeg 等现有工具的兼容性未知。在 P0（网络）和 P2（鉴权、非 root、去掉 capabilities）完成后，内核级隔离是加固的下一层，而不是当前最大的缺口。
- **重新评估**：如果开始运行不可信用户上传的代码或面向外部租户，Kata 的优先级应提前。

---

## 4. 缺口与目标设计

### 4.1 P0：网络策略

**问题**

- **已确认** AKS `networkProfile.networkPolicy: none`、`networkPlugin: azure`，kube-system 没有 NPM / Calico / Cilium；当前 NetworkPolicy 对象只是 inert 的声明，不是保护。
- 托管策略的 ingress 只放行 `app=sandbox-router`，但 router 未部署，server 直连 `podIP:8080`；terminal-gateway 也直接拨 `podIP:8080` 的 `/terminal/ws`，同样不在 allowlist。
- egress 禁止私网，而沙箱需要访问 kube-dns 和 core-ai-server（hub 回调，默认 `http://core-ai-server:8080`）。
- direct CR 创建的 pod 只有 `agents.x-k8s.io/sandbox-name-hash`，没有 `agents.x-k8s.io/sandbox-template-ref-hash`，也没有 `core-ai/component=sandbox`（后者只在 CR metadata 上），不在 template 策略范围内。
- `SandboxConfig.networkEnabled` 没有映射到任何 K8s 对象。
- `sandbox_hosted` MCP 进程在沙箱内运行，可能会有内网出站（例如内部 ClickHouse / Elasticsearch）；需要按实际 MCP 清单审计，不能默认只有公网。

**目标**

1. **P0a（平台）**：确认并启用 AKS network policy engine。`networkPolicy: none` 不能在项目侧绕过；`az aks update --network-policy calico`（或 Cilium）会同时 reimage 所有 node pool，需要维护窗口和回滚方案。Azure NPM 2028 退役，不建议选 NPM。注意 FBRDevAKSCluster 同时承载 `dev-ai` 和 `uat-ai`（prod 是独立集群），引擎启用是集群级，不能只对 dev 生效；维护窗口要覆盖 UAT，prod 单独排期。
2. **P0b（manifest）**：在 template 中显式声明 `networkPolicy`，替代托管默认值。v0.3.10 的 template CRD 已有该字段，不依赖 controller 升级；**[待验证]** v0.3.10 controller 是否完全按自定义规则生成共享策略（默认策略的生成行为已在 UAT 确认），dev 要先验证这一点。

```yaml
spec:
  networkPolicyManagement: Managed
  networkPolicy:
    ingress:
      - from:
          - podSelector: { matchLabels: { app: core-ai-server } }
          - podSelector: { matchLabels: { app: terminal-gateway } }
        ports: [{ port: 8080, protocol: TCP }]
    egress:
      - to:   # kube-dns
          - namespaceSelector: { matchLabels: { kubernetes.io/metadata.name: kube-system } }
            podSelector: { matchLabels: { k8s-app: kube-dns } }
        ports: [{ port: 53, protocol: UDP }, { port: 53, protocol: TCP }]
      - to:   # core-ai-server（hub 回调）
          - podSelector: { matchLabels: { app: core-ai-server } }
        ports: [{ port: 8080, protocol: TCP }]
      - to:   # 公网
          - ipBlock:
              cidr: 0.0.0.0/0
              except: [10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16]
          - ipBlock:
              cidr: ::/0
              except: [fc00::/7]
```

3. **direct CR 的等价策略**（P1 迁移前必须存在）：NetworkPolicy 选 pod，不能选 CR metadata。用 `Exists` 覆盖所有 sandbox pod（含 direct）：

```yaml
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: core-ai-sandbox-direct-policy
spec:
  podSelector:
    matchExpressions:
      - { key: agents.x-k8s.io/sandbox-name-hash, operator: Exists }
  policyTypes: [Ingress, Egress]
  # ingress / egress 规则与上面的 template 规则一致
```

  另一个选择是给 `SandboxCRSpecBuilder.buildPodTemplate()` 加 `metadata.labels`（例如 `core-ai/component: sandbox`），但那是代码改动，P0 就不再是纯 env 仓库。

4. `networkEnabled=false` 的沙箱：后续按 template 区分（无公网 egress 的 template + pool），不在单个沙箱上动态生成策略。
5. 审计 sandbox-hosted MCP 的内网依赖，把必要目标显式加入 egress；P0 验收里逐项回归。

**验收**：dev 启用策略后，execute、文件上传下载、hub 回调、MCP、终端、快照、OCG 全链路回归通过；沙箱内 `curl` 访问 Mongo / Redis / 其他 namespace 失败；DNS 解析正常；terminal-gateway 能建立 WS；server 能正常调用 `/execute`（P2 的 pre-bind 锁定是另一个阶段）。

### 4.2 P1：controller 升级与 v1beta1 迁移

**升级路径**（上游强制）：v0.3.10 → **v0.5.2** → 运行 v0.5 迁移，确认 4 个 CRD 的 `status.storedVersions` 只剩 `v1beta1` → **v1.0.9**。Helm 安装需先单独 apply `helm/crds/`；kubectl 顺序安装的升级后清理 `agent-sandbox-webhook-service`、`agent-sandbox-webhook-certs`、namespaced Role/RoleBinding 等残留（见上游 migration guide）。

**部署顺序**（不能只写“升级 controller”）：

1. 排空沙箱（dev-ai + uat-ai；最长 provider lifetime 4500s ≈ 75 分钟）；
2. controller 升到 v0.5.2；
3. 部署说 v1beta1 的 server（v1alpha1 仍 served，避免 v1.0 切掉端点后 server 还在调 v1alpha1）；
4. 运行迁移、确认 `storedVersions` 只剩 `v1beta1`；
5. controller 升到 v1.0.9，清理 webhook 残留。

**代码改动**

| 位置 | 改动 |
|---|---|
| `AgentSandboxClient` / `AgentSandboxExtensionsClient` / 两个 SpecBuilder | `API_VERSION` 改为 `v1beta1`；抽成一个常量 |
| `SandboxClaimSpecBuilder` | v1beta1 claim spec **只有 `warmPoolRef{name}`**、`lifecycle`、`additionalPodMetadata`、`env`、`volumeClaimTemplates`；`sandboxTemplateRef`/`warmpool` 不再存在。改为 `warmPoolRef`；如果不用 claim env，不要设置 `env`。 |
| `AgentSandboxExtensionsClient.SandboxClaimSpec` | 模型同步改为 `warmPoolRef`，补 `env` / `volumeClaimTemplates` 的字段（即使暂不使用，避免反序列化丢失）。 |
| `SandboxCRSpecBuilder` | 显式设置 `shutdownPolicy: Delete`——**v1beta1 默认是 `Retain`**，不写的话过期沙箱只停不删；删除 `replicas: 1`（`operatingMode` 不是它的替代，默认 `Running`，只有 suspend 才需要显式设置）。 |
| `SandboxCRSpecBuilder` podTemplate | P0 需要时补 `metadata.labels`（例如 `core-ai/component: sandbox`），否则 direct CR pod 只能靠 `sandbox-name-hash` 选。 |
| `AgentSandboxClient.SandboxStatus` | 补 `nodeName`（`service` 已有） |
| `SandboxClaimStatus.sandbox` | 补 `serviceFQDN` |
| Service（可选） | template / Sandbox 设置 `service: true`，优先用 `status.serviceFQDN` 而不是 podIP；P3 resume 时地址更稳定。 |
| 就绪判断 | `waitForReady` 和 `getStatus` 统一以 `Ready` condition 为准，podIPs 只作 fallback；suspended 不能落回 CREATING（见 §4.3）。 |
| `SandboxTemplate` | 如需 claim env，设置 `envVarsInjectionPolicy: Allowed`；不需要 claim env 时保持默认 `Disallowed`，避免误用。 |

**兼容性**：升级期间存量 claim / CR 会被 v0.5 的 conversion webhook 转换；`AgentSandboxKind.fromId` 按名字前缀判断类型，不受影响。本文选择排空，因此 server 不需要同时处理两个版本；如果不排空，才需要双版本兼容。`shutdownPolicy: Delete` 必须和 v1beta1 代码同一次发布，否则窗口内创建的 direct CR 默认 Retain，过期后只停不删。

**为什么是 v1.0.9**：它修了 warm adoption 后多建第二个 Sandbox（#2010）、claim 卡在 `Ready=False`（#1944）、suspend 误报 `Finished=True` 触发 claim TTL（#2079）等直接命中 P3/P4 的问题。不要只写 v1.0.x。

### 4.3 P3：Resume 分层（原生 Suspend + 自研快照）

**现状**：release 前 `captureBeforeRelease` 把 `/tmp`、`/skill`、`/workspace` 打包上传到 blob，Mongo 用 epoch 做 CAS；再次使用时 `LazySandbox.ensureReady()` 新建沙箱并调用 `restoreLatest`。冷启动加恢复的耗时与包大小成正比；进程状态不保留；快照默认保留 14 天。

**AKS 上的原生能力**：`volumeClaimTemplates` + `operatingMode: Suspended`。Suspend 后 pod 删除、PVC 和 Sandbox 身份保留；切回 `Running` 时同名 pod 重新挂载 PVC。内存状态同样不保留，与现方案一致。**template 级 `volumeClaimTemplates` 是 v1beta1 能力，P3 依赖 P1。**

**目标：两层**

```
活跃 ──idle T1──▶ Suspended（PVC 保留，无 pod）──idle T2──▶ Archived（tar → blob，删除 Sandbox + PVC）
  ▲                    │ patch operatingMode=Running            │ 新建 + restoreLatest（现有逻辑）
  └────────────────────┴────────────────────────────────────────┘
```

| 层 | 触发 | 恢复方式 | 成本 |
|---|---|---|---|
| Suspended | 会话 idle 超过 T1（例如 15 分钟） | patch `operatingMode: Running`，等待 Ready | 一个 PVC |
| Archived | Suspended 超过 T2（例如 24 小时），或用户 / 存储配额压力 | 现有 tar 快照流程 | blob 存储 |

**设计要点**

1. **`/workspace` 用 PVC，`/tmp` 的语义要重新定义。** 推荐把 `HOME` 也移到 `/workspace`（否则 `~` 下的文件在 suspend 后丢失）；`/skill` 可重新物化，`/tmp` 作为纯临时目录。若坚持 `HOME=/tmp`，必须明确接受 suspend 丢 `/tmp`，并修正 D4 和终端设计文档里“文件还在”的措辞。tar 快照在 Archived 时只打包 PVC 内容；如果 `HOME` 仍在 `/tmp`，则必须在进入 Suspended 之前 capture `/tmp`，否则 archive 的数据不完整。
2. **warm pool 冲突**：claim 带 `volumeClaimTemplates` 会强制冷启动。两种办法：
   - (a) 可持久化的会话不走 warm pool，直接建 CR（仅过渡期可行；P1 删除 direct CR 后不再可用）；
   - (b) warm pool template 自带 PVC（每个 pool 成员预建一个 PVC）。

   推荐 (b)，需在 dev 验证预建 PVC 的成本和回收行为。注意 Azure Disk 是 RWO + zonal：pool 成员在哪个 zone 预建 PVC，resume 就只能回到同一个 zone。
3. **Azure Disk 约束**：RWO、zonal、attach 耗时 10–30 秒 **[待验证]**；`StorageClass` 需 `volumeBindingMode: WaitForFirstConsumer`。备选 Azure Files（RWX、无 zone 绑定，但小文件 IO 慢）。dev 先压测两者的恢复耗时。
4. **TTL 必须按 T2 重算，不能沿用 claim/CR 的 4500s。** 上游语义：`SandboxClaim.spec.lifecycle.shutdownTime` 到期时，claim controller 会删除 Sandbox 资源（PVC 随之 GC），`operatingMode: Suspended` 不会阻止。因此：
   - suspend 时把 claim 的 `spec.lifecycle.shutdownTime`（或 direct CR 的 `spec.shutdownTime`）patch 到 `now + T2`；
   - `AgentSandboxCleanupService` 对 SUSPENDED 使用 T2，不能被 `SandboxCleanupJob` 传入的 1800s fallback 误删；
   - `SandboxManager.cleanupExpired` 不按普通 TTL release SUSPENDED；如果保留在 `activeSandboxes`，要暂停它的 TTL 计时；如果不保留，则依赖 K8s 状态和 Redis 绑定恢复；
   - 进入 Archived 时才删除 claim/CR，从而 GC PVC。
5. **attach/status 必须能 resume，而不是新建。** 当前 `attachClaim` 在 `podIPs` 为空时返回 `Optional.empty()`，`LazySandbox.ensureReady()` 会 `manager.acquire()` 新建沙箱；`getClaimStatus/getDirectStatus` 对 suspended 返回 `CREATING`。需要：
   - `AgentSandboxClient.SandboxSpec` 补 `operatingMode`；attach 时查 `claim.status.sandbox.name` 对应的 Sandbox CR，若 `Suspended` 或 condition `Suspended=True`，patch `Running` 并等待 Ready；
   - `SandboxClaimStatus` 没有 `operatingMode`，必须通过 Sandbox CR 查，不能只看 claim；
   - `getStatus` 返回 SUSPENDED（或在 `SandboxManager` 内部状态区分），不能落回 CREATING；
   - `SandboxStatus` 枚举补 `SUSPENDED`，并明确前端/事件是否展示；如果不想改公共枚举，至少让 `LazySandbox` 识别“可 resume 的 delegate”，不要走 acquire。
   - resume 路径跳过 `restoreSnapshot()`，不推进 epoch，避免用旧 tar 覆盖 PVC；只有新建沙箱才 restore。
   - resume 后 runtime 是新进程，hub binding / auth token 都要重新下发；server 用保存的 token 幂等重绑，TOFU 窗口重新出现（仍由 P0b 网络策略兜住）。
6. **archive 需要 live pod。** Suspended 没有 pod，`/snapshot` 不可用。推荐 archive 流程：`resume → capture（现有 /snapshot）→ delete claim/CR`；或者在接受额外成本的前提下，进入 Suspended 前先 capture。archive 扫描器按 `core-ai/session-id` / `core-ai/user-id` 标签列 claim，读 Sandbox 的 `Suspended` condition `LastTransitionTime` 判断是否超过 T2。
7. **终端 attach**：`SandboxTerminalService` 在 mint ticket 前解析 runtime；遇到 SUSPENDED 先 resume 再连接，仍然不碰 epoch；`TerminalTicket` 的 ip/port 要在 resume 之后重新解析。
8. **开关与回滚**：`sys.sandbox.suspend.enabled` 默认关闭。但如果 template 永久加了 `volumeClaimTemplates`，关闭开关也会改变调度/成本/持久化行为，不能宣称“与现在完全一致”。要真正可回滚，需要 ephemeral / PVC 两套 template + pool，由开关选择 pool（和 D12 的 template 区分思路一致）；否则明确说回滚是 revert template manifest。
9. **状态归属**：`SandboxManager.activeSandboxes` 区分 RUNNING / SUSPENDED；配额只统计 RUNNING 的内存；SUSPENDED 另设每用户 PVC 数量/容量上限。
10. **epoch 语义不变**：Suspend 不产生快照、不推进 epoch；进入 Archived 时才走现有 `captureBeforeRelease`。

**不 adopt**：上游 Snapshots（GKE `podsnapshot.gke.io` + gVisor），在 AKS 上不可用。

**验收**：dev 中 suspend → resume 同一 sandboxId；PVC 内容保留；`/tmp` 行为符合选定方案；server 重启后 attach 仍能 resume；suspended 超过 T2 自动 archive；claim/CR/PVC 最终被清理；terminal 在 resume 后可用。

### 4.4 P1/P4：warm pool 与 pod spec 单一来源

**问题**

- `hasCustomConfig`：只要带 env 就走 direct CR。这里要区分两个目标：**(a) 让 pod spec 只有一个来源**，**(b) 让带 env 的会话回到 warm pool**。上游明确 claim `env` 会强制冷启动，所以 (a) 可以做到，(b) 做不到。
- direct CR 路径由 `SandboxCRSpecBuilder` 在 Java 里维护第二份 pod spec，已经和 template 不一致：

| 配置项 | `SandboxCRSpecBuilder` | UAT template |
|---|---|---|
| `/tmp` | `emptyDir` Memory 100Mi | 磁盘 10Gi |
| memory request | 等于 limit | 256Mi |
| `imagePullPolicy` | `Always` | 默认 |
| nodeSelector / priorityClass | 来自 `sys.sandbox.*` 属性 | 写在 template |

**目标**

1. **pod spec 单一来源**：如果决定用 claim `env`，template 必须设 `envVarsInjectionPolicy: Allowed`，`SandboxClaimSpecBuilder` 才能写 `spec.env`；此时 claim 会从 template 冷启动，pod spec 仍由 template 管理。如果不用 claim env，保持默认 `Disallowed`，不要写 `spec.env`。不要把“写入 claim env”宣传成“回到 warm pool”。
2. **自定义 image 改为 template 注册表**：每种 image 一个 `SandboxTemplate` + `SandboxWarmPool`（pool 可设 `replicas: 0`）。server 侧维护 image → pool 的映射（配置或 Mongo），按 image 选择 claim 的 `warmPoolRef`。没有对应 template 的 image 拒绝创建，或者回退到 direct CR（过渡期保留，带 deprecation 日志）。
3. **env 策略**：agent 级、稳定值的 env 做成 template 变体；per-session 的 env 只能接受冷启动（claim 或过渡期 direct CR）。如果 env 含 secret，优先走 runtime `/bind` 或 server 侧注入，不要把 secret 放进 claim env。
4. 过渡期结束后删除 `SandboxCRSpecBuilder`、`SandboxPodPlacement` 和 `sys.sandbox.priorityClass` / `sys.sandbox.nodeSelector`，pod spec 只存在于 env 仓库的 template 中。**如果 P1 窗口允许，建议在 P1 就直接删除 direct CR**，避免 v1beta1 的 direct 路径改一遍、P4 又删一遍。
5. 资源规格（memory / cpu）同样由 template 决定。如需多档规格，就增加 template（例如 `core-ai-sandbox-4g`），不在单个沙箱上覆盖。配额计算要同步改成 template → memory 的映射，不能继续用 `config.memoryLimitMb`。

**弹性（P4）**

- `SandboxWarmPool.replicas` 接 HPA 或 KEDA。`status.readyReplicas` 不是 HPA 原生指标，需要 Prometheus adapter / KEDA scaler；信号可以用 `readyReplicas / replicas` 或 claim 创建速率。dev 可用 KEDA scale-to-zero。
- template 镜像固定版本 tag，`updateStrategy: OnReplenish`，避免 `:latest` 推上去后 UAT 立即生效、无法追溯。注意 `OnReplenish` 不会替换已存在的 stale unclaimed sandbox；需要受控滚动时用 `Recreate`。
- 多 template 的运维成本要计入：每个 image / 规格 / 网络模式都是一个 template + pool；没有对应的容量规划时，warm pool 的 `replicas: 0` 会退化成冷启动。

### 4.5 P1：生命周期与清理

- **controller 为主，自研清理兜底**：`AgentSandboxCleanupService` 保留，但只处理异常情况（例如 `shutdownTime` 缺失或解析失败），并输出计数指标；正常过期交给 controller。升级后监控一周，确认兜底计数接近 0。
- **fallback 时间要修正**：`SandboxCleanupJob` 现在传 `SandboxConstants.DEFAULT_TIMEOUT_SECONDS=1800`，而 provider lifetime 是 4500s；`shutdownTime` 缺失时会提前 30 分钟删除。至少在改 cleanup 时把这个值改成配置的 timeout + grace，并让 SUSPENDED 走 T2（见 §4.3）。
- **`failedPodPolicy: Recreate`**：template 和 CR 都设置。pod 失败时保留身份，配合 PVC 后文件不会丢失。`AgentSandbox.isConnectionError` → ERROR → 重建新沙箱的路径保留，作为 controller 也无法恢复时的兜底。注意 template 变更只影响新 pod，已 claim 的 sandbox 不会重建。
- **`shutdownPolicy: Delete`**：v1beta1 默认 `Retain`，direct CR 必须显式设置，并且和 v1beta1 代码同一次发布；否则过期 sandbox 只停 pod，CR 会一直留着。
- **就绪等待**：`waitForReady` 保持 1–2 秒轮询即可；K8s watch 能降延迟，但要自己处理 `resourceVersion`、断线重连和超时，收益不大。建议把 watch 列为后续可选优化，不阻塞 P1。无论轮询还是 watch，都以 `Ready` condition 为准，podIPs 只作 fallback。

### 4.6 P2：Runtime 鉴权与安全基线

**不替换 runtime**：自研 runtime 承载了 snapshot、hub bind、MCP、终端等上游没有的能力，整体替换成 sandboxd 的收益不足。只采纳上游的鉴权模型。

**Token 下发**

1. **主路径：首次 `/bind` 下发。** server 生成 per-sandbox 32 字节 token；runtime 首次 `/bind` 时接收，只在内存保存 sha256；后续请求校验 `Authorization: Bearer`，用常量时间比较，`/bind` 只接受一次。server 保存 token 原文（优先 K8s Secret；或加密后存 Mongo / Redis），用于重连时幂等下发；runtime 侧永远只存摘要。注意现有 `binding.Token` 是 hub 会话 token（`cst_`），runtime 鉴权 token 要用独立字段（如 `auth_token`），不要复用。首次 bind 设置 token；后续 hub rebind 必须带 Bearer，只更新 hub binding，不更换 token。
2. **未 bind 时锁死端点。** runtime 只放行 `/health` 和 `/bind`；`/execute`、`/files/*`、`/snapshot*`、`/terminal/ws`、`/mcp*`、`/ocg/*` 在 bind 前一律 401/403。否则攻击者不需要抢 token，直接调用 `/execute` 就能执行任意代码。鉴权默认开启；只有显式 `SANDBOX_AUTH_DISABLED=true`（仅本地开发）才关闭，避免 token 下发失败时静默降级。
3. **过渡路径**：direct CR 或明确冷启动的 claim 才用 Secret + `SANDBOX_AUTH_TOKEN_SHA256` env 注入；Secret 的 ownerReference 指向 Sandbox/claim。claim `env` 是 `name/value` 明文，不支持 `valueFrom.secretKeyRef`，所以只能放 sha256，原文留在 Secret。warm pool 的已预热 pod 不能走这条路——上游明确 claim `env` 会强制冷启动。
4. **终端网关**：不要把明文 runtime token 放进 `TerminalTicket`——ticket 是浏览器可见的 query 参数。用 `TICKET_SECRET` 派生的密钥把 token 加密后放进 ticket，gateway 解密后使用；或者 gateway 用 `sbid` 向 server 换取短期 token。gateway 在拨 `ws://.../terminal/ws` 时带上 `Authorization`。`SandboxClient`、`SandboxSnapshotClient` 同样带 token。
5. 对齐上游 sandboxd 的鉴权行为（只传 sha256、`/health` 豁免、401），方便以后对齐 Runtime API。
6. **顺序约束**：`LazySandbox.ensureReady()` 现在是 `acquire → restoreSnapshot → postAcquireHook（hub bind）`。P2 必须把 auth token 的 `/bind` 提前到 restore 之前，否则 `/snapshot/restore` 会被 401；hub binding 可以仍留在 postAcquireHook。`SandboxSnapshotClient`、`SandboxClient` 的所有调用都发生在 auth bind 之后。

**安全基线**

7. template `securityContext`：`runAsNonRoot`、`allowPrivilegeEscalation: false`、`capabilities.drop: [ALL]`、`seccompProfile: RuntimeDefault`。注意 Dockerfile 现在是 root（`/root/ocg-work`、无 `USER`），`runAsNonRoot` 需要新建用户、改目录属主、`fsGroup`，并回归所有 skill/工具；这是一项独立的镜像工作，不是 template 上一个字段。
8. `resources.limits.ephemeral-storage`（`/workspace` 在可写层或 PVC 上）；`automountServiceAccountToken: false`（v1beta1 对 template-provisioned sandbox 默认就是 false，显式写更清晰）。
9. 隔离：评估 AKS Pod Sandboxing（Kata），在 template 设置 `runtimeClassName: kata-vm-isolation`，需要单独的节点池。先在 dev 评估冷启动耗时和兼容性（FUSE、ffmpeg 等）。

**依赖关系**：P2 的 token 主路径不依赖 P1（v0.3.10 的 claim 没有 `env`，但 `/bind` 本来就不需要）；template securityContext 也不依赖 P1。P2 只依赖 P0b 的网络边界，因此可以和 P1 并行，不必排在 P1 后面。

**sandbox-router**：暂不部署。server 和沙箱都在集群内网，直连已经足够；router 会剥掉 `Authorization`，与 token 鉴权冲突。只有出现外部直连沙箱的需求（例如端口预览 URL）时再引入。

### 4.7 P4：状态与可观测性

- **全局配额**：`SandboxManager.enforceQuota` 的 per-user 统计只覆盖本 pod 内存。改为按标签 `core-ai/user-id=<id>` list claim 和 CR 计数（可短 TTL 缓存），per-pod 上限保留在内存中。查询值必须复用 `SandboxClaimSpecBuilder.sanitizeLabel`；P4 资源规格交给 template 后，内存配额要按 template → memory 映射，不能继续用 `config.memoryLimitMb`。
- **SUSPENDED 配额**：RUNNING 只算内存；SUSPENDED 单独设每用户 PVC 数量/容量上限，避免 suspend 层把存储打满。
- **会话绑定**：CR / claim 上已经有 `core-ai/session-id` 标签。Redis 绑定保留作快速路径；Redis 未命中时按标签反查，减少 Redis 与集群状态不一致造成的孤儿。
- **fleet 统计**：`AgentSandboxFleetReader` 增加读取 `SandboxWarmPool.status.{replicas, readyReplicas}`，Runtime 面板显示 pool 余量；`readyReplicas == 0` 持续 N 分钟时告警。`readyReplicas` 不是 HPA 原生指标，HPA/KEDA 需要 adapter。
- **清理兜底计数**：`AgentSandboxCleanupService` 输出删除计数；升级后连续数周为 0 才考虑删除。
- 采集 controller metrics（上游 `/docs/metrics/`）到现有监控，包括 suspend/resume 次数和延迟（v1.0.9 新增的生命周期指标）。

---

## 5. 实施计划

| 阶段 | 内容 | 依赖 | 风险 |
|---|---|---|---|
| **P0a** | 平台确认并启用 AKS network policy engine（Calico / Cilium）；dev-ai 与 uat-ai 同集群，prod 单独排期 | 平台维护窗口 | 所有 node pool 同时 reimage；选择 Cilium 还涉及 dataplane 升级；窗口要覆盖 UAT |
| **P0b** | template 显式 `networkPolicy`（含 terminal-gateway）；direct CR 的 `sandbox-name-hash Exists` 策略；MCP 内网依赖审计 | P0a，env 仓库对账 | 策略过严导致 DNS / terminal / MCP / hub 回调中断，先在 dev 全量回归 |
| **P1** | controller v0.3.10 → v0.5.2 → v1.0.9；代码切到 v1beta1；claim 改 `warmPoolRef`；CR 设 `shutdownPolicy: Delete`；`failedPodPolicy`；`service` 评估 | 无（可与 P0a 并行） | 升级窗口：先排空 75 分钟；`storedVersions` 未清理时 v1.0 升级会被拒绝；server 代码必须先于 v1.0 CRD 上线 |
| **P2** | runtime `/bind` token；pre-bind 端点锁死；TerminalTicket 加密 token；template 安全基线；Kata 评估 | P0b（网络边界），**不依赖 P1** | 非 root 运行需要改镜像并回归 skill / 工具；TOFU 窗口依赖网络策略 |
| **P3** | `/workspace` PVC；Suspend 层；T2 TTL / cleanup；attach/resume；SUSPENDED 状态；archive 流程 | P1 | Azure Disk 挂载延迟、zonal 调度、PVC 成本；`/tmp` 语义变化；先压测 |
| **P4** | template 注册表与多 pool；HPA / KEDA；全局配额；pool 指标；固定镜像 tag | P1 / P3 | 多 template 的运维成本；adapter 和容量规划 |

**并行关系**：P0a 与 P1 互不依赖，可以并行启动；P0b 等 P0a；P2 等 P0b 但不等 P1；P3/P4 等 P1。这样“无鉴权”和“无网络策略”两个风险都不会被 controller 升级的排期拖住。

每个阶段独立开关，可单独回滚：P2 由显式鉴权开关控制，默认开启（只有 `SANDBOX_AUTH_DISABLED=true` 才关闭）；P3 由 `sys.sandbox.suspend.enabled` 控制，但要真正回到现状需要 ephemeral / PVC 两套 template+pool（见 §4.3）。

---

## 6. 已确认与待确认

**已确认（本次核对）**

1. AKS `networkPolicy: none`、`networkPlugin: azure`；kube-system 没有 NPM / Calico / Cilium。当前 NetworkPolicy 不生效，P0a 是平台工作。
2. v1beta1 `SandboxClaimSpec` 只有 `warmPoolRef`、`lifecycle`、`additionalPodMetadata`、`env`、`volumeClaimTemplates`；`sandboxTemplateRef`/`warmpool` 不存在。claim 设置 `env` 会强制冷启动，不能注入已预热的 pool 成员。
3. prod 的 controller 也是 `v0.3.10`，CRD 只 serve `v1alpha1`，与 UAT 一致。
4. `SandboxTemplate.networkPolicy` 在 v0.3.10 CRD 中已经存在；template 级 `volumeClaimTemplates`、`envVarsInjectionPolicy`，以及 `Sandbox.spec.operatingMode`、`service`、`failedPodPolicy` 需要 v1beta1；`Sandbox.spec.volumeClaimTemplates` 在 v0.3.10 已有，但 template 级没有。
5. 上游最新补丁是 v1.0.9（2026-10-29），包含 warm-pool adoption 和 suspend 的关键修复。

**仍待确认**

1. P0a 选 Calico 还是 Cilium，以及 node pool reimage 的维护窗口和回滚方案。
2. Suspend 层的 T1 / T2 默认值，以及每个用户 SUSPENDED 沙箱的 PVC 数量/容量上限。
3. `/tmp` 语义：把 `HOME` 移到 `/workspace`，还是接受 suspend 后 `~` 下文件丢失；这会影响 D4 和终端设计文档的措辞。
4. PVC 用 Azure Disk 还是 Azure Files，取决于 §4.3 的压测结果。
5. 是否有外部直连沙箱的需求（决定是否需要 sandbox-router）。
6. SUSPENDED 是否要在前端/事件中显式展示，还是透明 resume。
7. sandbox-hosted MCP 是否有内网出站目标，需要列入 P0b 的 egress 规则。

## 7. 参考

- 上游文档：<https://agent-sandbox.sigs.k8s.io/docs/>；API：`/docs/api/`；Runtime API：`/docs/api/runtime/`；迁移：`/docs/getting_started/api-migration-guide/`；Snapshots：`/docs/sandbox/snapshots/`；Lifecycle：`/docs/sandbox/lifecycle/`
- v1.0.9 release notes：<https://github.com/kubernetes-sigs/agent-sandbox/releases/tag/v1.0.9>
- AKS network policy：<https://learn.microsoft.com/en-us/azure/aks/use-network-policies>
- 相关文档：`design-sandbox-architecture.md`、`design-sandbox-snapshot.md`、`.core-ai/reports/sandbox-e2b-compatibility-2026.md`、`docs/superpowers/specs/2026-08-28-sandbox-interactive-terminal-design.md`
