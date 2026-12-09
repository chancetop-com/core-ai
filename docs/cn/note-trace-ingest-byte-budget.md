# Trace Ingest 队列字节预算 — Decision Note

| 项目 | 内容 |
|---|---|
| 状态 | DRAFT；简单修复的一页决策记录，不是完整 tech design |
| 日期 | 2026-11-24 |
| 关联问题 | Q5（`LocalSpanProcessor` 队列容量） |
| 关联文档 | `design-trace-payload-boundary.md`（Q4）、`docs/validation/2026-11-24-uat-runtime-metrics-and-heap-review.md` P3 |
| 结论 | 观测旁路必须同时受“条数”和“字节”约束；超限丢 span 并计数，绝不阻塞主线程 |

## 1. 问题

`LocalSpanProcessor` 的 ingest 队列上限是 10,000 条（`LocalSpanProcessor.java:44-50`）。队列项是 `ReadableSpan`，单条 LLM span 可能携带数 MB 的 `langfuse.observation.input`。11-01 ~ 11-04 UAT 实测：PG 写入变慢时，队列积压把 4 GB 堆顶到 99.83%。

条数不是容量：10,000 条 × 12 MB 的潜在占用远超堆；反之 10,000 条小 span 很安全。需要字节预算。

## 2. 不变量

1. 观测旁路不能反噬主服务堆：`queuedBytes <= INGEST_QUEUE_MAX_BYTES`。
2. 队列满时丢 span，不阻塞、不抛异常到主路径；丢弃必须计数。
3. trace 创建队列（`TRACE_EXECUTOR`）与 span 队列分离，不能被 span 积压拖死。
4. 单条 span 超过 `MAX_SPAN_BYTES` 时，直接丢弃（或交给 Design B 的截断），不进入队列。
5. 预算可配置；未配置时使用安全默认值。

## 3. 设计

### 3.1 估算 span 字节

在 `onEnd(ReadableSpan span)` 入队前估算：

```
bytes = span.getName().length()
      + Σ(attribute key.length + attribute value string length)
      + 固定 overhead
```

- 只估算字符串/数值属性的近似堆占用；不序列化 protobuf（那本身会分配）。
- 估算值随队列项一起保存，出队时扣减。
- 单条 `bytes > MAX_SPAN_BYTES`（建议 1 MB）→ 丢弃 + `dropped_oversize`，不进入队列。

### 3.2 队列预算

- `AtomicLong queuedBytes`；`onEnd` 时 `queuedBytes.addAndGet(bytes)`，worker 完成后 `addAndGet(-bytes)`。
- 入队条件：`queue.size() < capacity && queuedBytes + bytes <= INGEST_QUEUE_MAX_BYTES`。
- 超限：丢弃当前 span（drop-newest），`DROPPED_SPANS` 和 `DROPPED_BYTES` 计数；日志采样（每 64 条一次）。
- 默认值：`INGEST_QUEUE_MAX_BYTES = 64 MB`（提案）；`MAX_SPAN_BYTES = 1 MB`（提案）。
- 与 Design B 的关系：B0 把 span input 限到 256 KB 后，单条通常远小于 1 MB；Q5 是最后的兜底。

### 3.3 丢弃策略

- 丢弃**新到的** span，而不是清空队列：已入队的 span 更接近被查看的 trace，且清空会造成二次分配。
- trace 创建队列单独计数/预算（建议 8 MB），不共享 span 预算。
- 不阻塞、不重试；丢弃计数暴露给 `RuntimeStatsService`（已有 `droppedSpans()`，新增 `droppedBytes()` / `queuedBytes()`）。

### 3.4 指标

| 指标 | 类型 | 用途 |
|---|---|---|
| `span_ingest_queue_bytes` | gauge | 当前队列字节 |
| `span_ingest_queue_capacity_bytes` | gauge | 预算 |
| `span_ingest_dropped_total` | counter | 已有；按原因细分 |
| `span_ingest_dropped_bytes_total` | counter | 丢弃字节 |
| `span_ingest_oversize_total` | counter | 单条超限 |
| `span_ingest_estimate_ms` | histogram | 估算成本 |

## 4. 测试与验收

1. 入队 100 条 × 1 MB → `queuedBytes <= 64 MB`；超出部分计数；主线程不阻塞。
2. 单条 2 MB → 直接 `oversize` 丢弃，不进入队列。
3. worker 完成后 `queuedBytes` 归零；并发入队/出队无负数。
4. trace 创建队列不受 span 队列影响。
5. 压测：下游 PG 延迟 5s，持续 1 分钟；堆增长不超过预算 + 常量。

## 5. 待确认

- 预算默认值 64 MB / 单条 1 MB 是否合适（取决于 Pod 堆和 trace 量）。
- 丢弃策略 drop-newest vs drop-oldest；本 note 建议 drop-newest。
- 是否需要在丢弃时保留 trace 创建事件（是，独立队列）。
