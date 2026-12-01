# Schema 握手改为按窗口拉取

日期：2026-12-01。状态：平台侧已改完并本地验证（单测 + 假终端实跑），终端固件与终端接入指南尚未跟进。

## 问题

真机 `1051DB398BD0` 在握手时反复连接失败：连上约 1 秒后发 `device.hello`，平台随即请求 command Schema，终端也已经把 13870 字节、19 片的 Schema 流排好发送，但第一条稍大的分片就撞上 `esp-aes: Failed to allocate memory`，TLS 写失败，连接被掐断（1006），平台拿不到完整 Schema，8 秒后终端重连再来一遍。

根因不是某一帧太大（单片只有 772 字节），而是**整份 Schema 一次性排队**：终端内部 RAM 只剩 8551 字节、最大连续块 2560 字节，19 片连帧头带 TLS 记录约 14.6KB，全部压进发送队列后内部堆被切碎（出错时 largest 只剩 1152），硬件 AES 再要一块内部缓冲就分不出来了。旧版 Schema 只有 11927 字节时勉强过得去，Schema 涨到 13870 字节就顶穿。

旧流程把节奏完全交给终端：平台发一次 `device.schema.get{kind}`，终端就得把整份 Schema 的分片推定，平台只能等；中途断了下一轮从第 0 片重来，没有任何窗口或续传语义。内存紧张的终端无法在这种流程下可靠完成握手。

## 新时序

Schema 由平台按窗拉取，终端只发被请求的那几片：

```text
平台 → 终端   {"id":"w0","name":"device.schema.get","body":{"kind":"command","from":0,"count":2}}
终端 → 平台   {"name":"device.schema.begin","body":{"kind":"command","hash":"…","length":13870,"chunks":19}}   ← 仅首窗
终端 → 平台   0x31 分片 0、1
终端 → 平台   {"id":"w0","ok":true}
平台 → 终端   {"id":"w1","name":"device.schema.get","body":{"kind":"command","from":2,"count":2}}
终端 → 平台   0x31 分片 2、3
终端 → 平台   {"id":"w1","ok":true}
……
平台 → 终端   {"id":"w9","name":"device.schema.get","body":{"kind":"command","from":18,"count":2}}
终端 → 平台   0x31 分片 18（最后一窗不足 count 时发剩下的）
终端 → 平台   {"id":"w9","ok":true}
```

约定：

- `from` 从 0 开始、按分片序号计；`count` 是本次请求最多允许发送的分片数。
- `device.schema.begin` 只在 `from=0` 时发送，声明整份 Schema 的 total length、chunks 与 hash；后续窗口沿用该声明。
- 每窗先发分片，可再回请求结果 `{id, ok}`。**窗口完成以分片到齐为准**：平台收满本窗应发的分片就推进下一窗，回执丢了不影响；回执只用于"分片没到齐时报错"和排查。
- 不再有 `device.schema.end`：总长与总片数由 begin 声明，平台收满 `chunks` 片即校验。
- 终端实现上只需要"按 from/count 出片"，不需要自己的发送窗口管理——一次最多排 `count` 片的量。

## 平台侧实现

- `V2SessionBootstrapService`：`requestSchema` 改为第一窗请求，`advanceSchemaWindow` 由两个来源驱动——分片接收器每收一片（`onSchemaChunk`）和窗口回执——都投到设备任务跑道（`DeviceTaskExecutor`）按设备串行执行。认这一窗是否完成只看 `assembler.progress()`：收满 `min(count, 剩余片数)` 就再要一窗，收满总片数就 `finish` 校验、绑定并推进协商。回执失败时先看当前窗口是否已经推进：已推进则忽略，未推进且分片没到齐才判失败（避免上一窗的迟到超时算到下一窗头上）。
- `SchemaStreamAssembler`：保留分片累计与最终校验（序号连续、片数、长度、SHA-256、JSON object），新增 `progress(deviceId, kind)` 暴露"已收/总片数"；`finish(deviceId, kind)` 不再接收 end 报文里的 hash（hash 只来自 begin）。
- `SchemaNegotiationEventSink`：不再处理 `device.schema.end`；`device.schema.begin` 仍负责登记（重复 begin 视为从头重来）。
- `V2Names`：删除 `DEVICE_SCHEMA_END`。
- `V2ProtocolProperties` / `application.yml`：新增 `sdui.v2.schema-window-chunks`（默认 2）与 `sdui.v2.schema-window-timeout-ms`（默认 30 秒，只兜底"终端一直不发片"）。

## 终端侧需要实现

- 处理 `device.schema.get` 的 `from` / `count`：只发送这一段分片，全部写完后再回 `{id, ok}`。
- 首窗（`from=0`）先发 `device.schema.begin`；后续窗口不再发 begin。
- 不再发送 `device.schema.end`。
- 分片大小仍由终端决定（单片 ≤768 字节），但不必再把整份排进发送队列。
- 实测 768 字节分片在这台设备上仍会在加密时分配失败，固件已把分片降到 256 字节并在片间让出 2ms：单次 TLS 写要的内部 DMA 缓冲随写入长度缩小，发送队列也不再被一次填满。平台对分片数量的约束是 ceil(length/768) ≤ chunks ≤ 86，54 片合法。

## 验证

- 单测：`V2SessionBootstrapServiceTest` 新增按窗拉取用例（700 字节/片，逐窗喂给平台，校验窗口大小恒为 2、收齐后下发 `device.schemas.ready`）；`SchemaStreamAssemblerTest`、`SchemaVersionNegotiationTest` 随签名与版本调整。
- 假终端实跑（本机 8081）：11927 字节、17 片的 command Schema 按 2 片一窗拉了 9 窗，平台逐窗推进、校验通过、下发 `device.schemas.ready`，随后 `device.ready` 进入认领码初始化。
- 不回归执实跑：假终端按窗发片但**从不回窗口结果**，平台仍然逐窗推进并完成 9 窗、下发 `device.schemas.ready`——证实窗口完成不依赖回执。
- 256 字节分片实跑：13813 字节按 256 字节切 54 片、每窗 2 片、共 24 窗，同样不回任何窗口结果，平台逐窗推进到底并完成 `device.schemas.ready` → `device.ready`。
- 未验证：新固件真机；终端接入指南 `docs/terminal-interaction/lcd085/README.md` 仍描述旧的整份推送流程，需要终端侧同步更新。

## 现场失败与回执无关的修正

新固件第一次联调时，终端日志显示已经按窗发出 begin 与 2 片分片、并打出 `Request: ... result=ok`，但平台在 10 秒后仍报"Schema 分片窗口未获终端确认: timeout"，随后终止协商。也就是说，窗口完成当时被绑在"终端回执"上，而回执帧在内存紧张、上行不稳的链路上可能丢失或被延后。

因此把窗口完成改成以分片到齐为准：平台不再等回执才要下一窗，回执只在"分片没到齐"时用来尽快报错。这样即使终端的回执发不出去，只要分片能到，握手就能走完。
