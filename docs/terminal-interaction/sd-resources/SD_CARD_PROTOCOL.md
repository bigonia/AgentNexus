# LCD_085 SD resource protocol

This contract matches the LCD_085 runtime implementation. It extends `lcd085.v3`; command schema version is **2**. Requests are `{id,name,body?}`, results are `{id,ok,error?}`, and events are `{name,body}`. The capability schema publishes SD event names in `sd_events`.

The LCD_085 firmware initiates the WebSocket connection. For a local smoke session, run the peer script and configure the device to connect to the host and port printed by the script.

## Resource file format

Every uploaded object is exactly a 64-byte `SDR1` technical header followed by its payload. SHA-256 is calculated over the complete header and payload. Integers are unsigned little-endian unless noted.

| Offset | Length | Meaning |
|---:|---:|---|
| 0 | 4 | ASCII `SDR1` |
| 4 | 1 | Version, `1` |
| 5 | 1 | Type: `1` indexed image, `2` PCM |
| 6 | 2 | Header size, `64` |
| 8 | 4 | Payload byte length |
| 12 | 2 | Image width; zero for PCM |
| 14 | 2 | Image height; zero for PCM |
| 16 | 1 | Image bits per index; zero for PCM |
| 17 | 1 | Image palette entries; zero for PCM |
| 18 | 2 | Reserved, zero |
| 20 | 4 | Audio sample rate; zero for image |
| 24 | 1 | Audio channels; zero for image |
| 25 | 3 | Reserved, zero |
| 28 | 32 | Sixteen RGB565 palette entries, each little-endian; unused entries zero |
| 60 | 4 | Reserved, zero |

For images, width and height must match and be one of 16, 32, 64, or 128. Bits per index is 1, 2, or 4; palette entries must equal `2^bits_per_index`. Pixel indices are row-major, packed most-significant index first within each byte, matching the existing indexed display decoder. Payload is `width * height * bits_per_index / 8` bytes and at most 8192 bytes.

For audio, payload is nonempty even-length `pcm_s16le`, 22050 Hz, mono. WAV, MP3, AAC, and other formats are rejected. Total resource size, including header, is 64 through 8,388,608 bytes. The content key is the lowercase 64-character SHA-256 hex digest of the full resource.

## Commands and events

| Command | Body | Result/event semantics |
|---|---|---|
| `storage.status.get` | Omitted | Synchronous `storage.status`: request id, `state` (`starting`, `recovering`, `ready`, `unavailable`), SD support, physical capacity, FAT free bytes, inventory generation and limits. |
| `resource.inventory.get` | `generation?`, `start?` (default 0), `limit?` (default 8; 1–8) | `resource.inventory`: request id, generation, start, `next` (`-1` ends), and items `{sha256,type,size}`. Use generation `0` for the first page, then pass the returned generation and next cursor. A generation change returns `generation_changed` and an event with the new generation. |
| `resource.transfer.begin` | `{sha256,type,size,transfer_id}` | Accepted result, then `resource.transfer.state`. Type is `indexed_image` or `pcm_s16le`; size is total bytes; transfer ID is 32 lowercase hex characters (16 opaque bytes). State is `receiving` with durable offset, or `complete` if this content already exists. |
| `resource.transfer.progress` | `{sha256}` | Accepted result, then `resource.transfer.state` with actual safe offset and `receiving`, `complete`, or `error`. Use a new request id to query after a lost event. |
| `resource.transfer.commit` | `{sha256}` | Accepted result, then `resource.transfer.state`. Commit checks length, technical header, and full SHA-256 before publishing. `complete` is the verification evidence. |
| `resource.transfer.abort` | `{sha256}` | Deletes the matching incomplete transfer; repeating abort after it is gone succeeds. A completed resource must use `resource.remove`. |
| `resource.remove` | `{sha256}` | Synchronously removes a completed resource; repeated removal succeeds. Returns `resource_in_use` while an image/audio handle holds it. |
| `display.resource.show` | `{sha256,scene_id?}` | Accepted result, then `display.resource.state` (`displayed` or `failed`). Reuses indexed RGB565 rendering and scene switching. |
| `audio.resource.play` | `{sha256}` | Accepted result, then an `audio.resource.state` terminal event: `complete`, `stopped`, or `failed`. `starting`/`playing` are queryable snapshots, not guaranteed push events. A new local play replaces the old local session; the replaced request is not guaranteed a terminal event. |
| `audio.resource.stop` | Omitted | Cancels local playback and queued local samples; returns a `stopped` state event. |
| `audio.resource.status` | Omitted | Returns the current/last local audio snapshot: `idle`, `starting`, `playing`, `complete`, `stopped`, or `failed`, correlated to this status request. It does not reconstruct the outcome of an older replaced session. |

`resource.transfer.state` fields are `{request_id,transfer_id,sha256,safe_offset,state,error?}`. Binary-block acknowledgements use an empty `request_id` and correlate by transfer ID. Image/audio state events include `{request_id,sha256,state,error?}`. An asynchronous result `ok:true` means the job was accepted; only its state event or a later query establishes completion. Events may be lost; do not treat the result cache or a previous `device.ready` as durable state.

Events may arrive before the request result. Reusing a cached request ID replays only its result, not its event; query with a fresh ID after event loss. Commands whose body is omitted reject a present body, including `{}` or `null`. Progress/commit on an inactive transfer may return an all-zero transfer ID; correlate these by request ID and hash. A deduplicated begin may report `complete` with `safe_offset:0`; use the state as the completion evidence, not that offset as the resource size.

Local and network audio requests return `busy` while the other source is active; stop the current source explicitly before switching. Downloads return `busy` during local/network playback, capture, or capture upload. There is no autonomous inventory/unavailable push event, pin API, local animation API, or instance-revision API. See [platform integration guidance](SD_CARD_PLATFORM.md) for polling and deployment responsibilities.

Errors are `invalid_request`, `busy`, `queue_full`, `resource_limit`, `storage_unavailable`, `storage_io_failed`, `not_found`, `hash_mismatch`, `invalid_resource`, `generation_changed`, `resource_in_use`, `display_failed`, and `playback_failed` (in addition to existing v3 errors).

## Existing-content verification and failure recovery

The following describes current source behavior, not a future extension:

| Operation on completed content | Checks before reporting success |
|---|---|
| `resource.transfer.begin` | Actual file size, metadata hash/type/size, and a newly computed SHA-256 over the entire SDR1 file. This path does not independently reparse the technical header or check metadata safe offset equals size. |
| `resource.transfer.progress` | Actual size, metadata identity and completed offset, SDR1 technical-header validation, and a newly computed full-file SHA-256. |
| `resource.transfer.commit` | Actual size, completed offset, SDR1 validation, and full-file SHA-256, including repeated commit on completed content. |
| Local image/audio open | Size/metadata identity, SDR1 validation, and full-file SHA-256 before consumption. |
| `resource.inventory.get` | Current management files and completed metadata/length; no full-file digest on every inventory query. |

No additional verify command is needed: use progress with a fresh request ID to revalidate known completed content. `complete` is verification evidence at the time of that operation, not a guarantee that the removable medium will remain readable. The begin fast path must be aligned with progress's format/completion checks in the follow-up fix; see the integration decisions below.

| Failure | Current recovery procedure |
|---|---|
| Partial commit returns `hash_mismatch` or `invalid_resource` | Do not activate. The incomplete file/slot normally remains. Abort that hash, then begin and upload from zero; repeating begin alone normally preserves the bad prefix. Rebuild malformed SDR1 bytes and recompute their hash before retrying. |
| Completed content is corrupt | Progress/open remove content when metadata, format or hash mismatch is detected; begin alone does not remove a corrupt completed file. If it still exists, explicitly remove the hash, query again, then reupload. Respect `resource_in_use`. |
| `storage_io_failed` / `storage_unavailable` | Stop sending and query storage. Paths that set storage unavailable require device restart after fixing/reinserting the card; WebSocket reconnect alone does not remount it. Some errors leave files for startup recovery. |
| `busy` / `queue_full` | Keep the transfer identity and confirmed progress; wait, query with a fresh ID, then retry. Never blindly advance from an error offset. |

Current abort ignores unlink failures, so its `ok:true` is not conclusive cleanup evidence after a filesystem fault. The follow-up fix must report deletion failure and retain the slot until cleanup succeeds. No automatic eviction, expiry, or repair download is implied.

Inventory generation is an opaque uint32 equality token, not an ordered revision or resource count. Current rules: startup chooses a new random nonzero token (not guaranteed globally unique); first publication increments it; successful removal of an existing resource increments it; progress/open corruption removal increments it. Duplicate commit, successful deduplicated begin, partial block writes, abort, missing-resource removal, and WebSocket reconnect do not normally change it. Startup recovery uses the new boot token rather than one increment per scanned file. Card replacement requires restart and a fresh inventory. Failures do not have a universal generation rule: an operation that removes corrupt content can both fail and change the token. Never infer readiness from generation alone, and always requery after reconnect/restart. Equality within a pagination pass is the only intended comparison; zero is the initial-page sentinel.

## Agreed minimal follow-up requirements (not implemented yet)

These are terminal-side implementation requirements, not commands/fields the current schema v2 accepts. The platform may implement existing operations now, but must negotiate the updated schema before using the additions. Detailed decisions and acceptance checks are recorded in [platform guidance, section 11](SD_CARD_PLATFORM.md#11-平台咨询结论与最小补齐要求).

- Fix uint32 generation parsing and verify a high-bit generation across at least two pages.
- Add `storage.status` field `pending_transfer`: null or `{sha256,type,size,safe_offset}` from persistent storage, including after restart or WebSocket loss. It discovers the slot; begin still authorizes writes.
- Add `display.resource.status` (body omitted) returning a `display.resource.state` snapshot that identifies the current display source and originating show request. Keep this separate from the result of a failed replacement attempt.
- Add `origin_request_id` to local-audio state events/snapshots. Use the accepted play request ID as the session identity, including replay of the same hash. Retain only the current/latest snapshot; report supersession/cancellation when possible, without a durable history service.
- Align completed begin checks with progress and return total size as safe offset; make abort cleanup errors observable. Keep all additions in the runtime schema and bump command schema version when delivered.

The SDR1 format and `0x41` block layout do not change. Remount, reliable push notifications, busy-reason taxonomy, pin/unpin, instance revisions, local animations/fonts, and automatic eviction are not prerequisites. Query-based reconciliation remains mandatory. No ACK, 8 MiB hash, or control-latency maximum has been measured; these timings require hardware evidence rather than a fabricated SLA.

## Current-schema JSON examples

These illustrate current schema-v2 message shapes, not captured hardware results. Byte counts, IDs, and generation values are examples. Future fields listed above are deliberately absent. An event and its result can arrive in either order. IDs are nonempty strings up to 63 characters; hashes are exactly 64 lowercase hexadecimal characters. Types, offsets and size limits are defined above. `error` is omitted on success; no-body commands omit the key entirely.

Storage query and ready snapshot (all listed status fields are emitted):

```json
{"id":"storage-1","name":"storage.status.get"}
{"name":"storage.status","body":{"request_id":"storage-1","state":"ready","supported":true,"capacity_bytes":1073741824,"free_bytes":536870912,"generation":123,"resource_limit":128,"max_resource_bytes":8388608,"max_chunk_bytes":4096,"max_open_files":4}}
{"id":"storage-1","ok":true}
```

First inventory page; body is required, but generation/start/limit are optional (defaults 0/0/8). Start is 0–127; next is -1 or a following start cursor:

```json
{"id":"list-1","name":"resource.inventory.get","body":{"generation":0,"start":0,"limit":8}}
{"name":"resource.inventory","body":{"request_id":"list-1","generation":123,"start":0,"next":-1,"items":[{"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","type":"pcm_s16le","size":44164}]}}
{"id":"list-1","ok":true}
```

Generation mismatch (the event contains only the association ID and new generation, not an empty page):

```json
{"id":"list-2","ok":false,"error":"generation_changed"}
{"name":"resource.inventory","body":{"request_id":"list-2","generation":124}}
```

Accepted asynchronous queries can subsequently fail. For example, progress for an unknown hash:

```json
{"id":"progress-1","ok":true}
{"name":"resource.transfer.state","body":{"request_id":"progress-1","transfer_id":"00000000000000000000000000000000","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","safe_offset":0,"state":"error","error":"not_found"}}
```

Representative image completion and audio status snapshots (status request IDs do not identify the original play in current schema v2):

```json
{"name":"display.resource.state","body":{"request_id":"show-1","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","state":"displayed"}}
{"name":"display.resource.state","body":{"request_id":"show-2","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","state":"failed","error":"not_found"}}
{"name":"audio.resource.state","body":{"request_id":"audio-status-1","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","state":"playing"}}
{"name":"audio.resource.state","body":{"request_id":"play-1","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","state":"failed","error":"playback_failed"}}
```

Current runtime may emit `cancelled` as an error for superseded image/audio tasks, although that value is absent from its schema error list; the follow-up schema must include actual error values and distinguish normal cancellation reasons. For the complete actual command/UI schemas, request `device.schema.get` with kind `command`/`ui`, collect the existing `0x31` schema chunks, and validate their hashes against `device.hello`. Do not use a manually copied schema as an independent authority.

## Transfer block

Binary type `0x41` is a complete WebSocket binary message. It is separate from existing `0x11`, `0x12`, `0x21`, `0x22`, and `0x31` types.

| Offset | Length | Field |
|---:|---:|---|
| 0 | 1 | Type `0x41` |
| 1 | 16 | Opaque transfer ID bytes, matching the hex ID from begin |
| 17 | 4 | Resource offset, uint32 little-endian |
| 21 | 2 | Payload length, uint16 little-endian |
| 23 | 1–4096 | Resource bytes |

The message length must equal `23 + payload_length`; offset arithmetic must stay within the declared resource size. The device handles one transfer and one unacknowledged block at a time. Wait for a `receiving` event after each block before sending the next. Each successful acknowledgement follows data `fsync` and durable progress-record update. Duplicate confirmed blocks are accepted only when their bytes match; future offsets and conflicting duplicates fail. Acknowledged offsets may roll back to the previous recorded offset after abrupt power loss. The card itself may also lose recently written sectors; power-loss behavior is not guaranteed.

Do not advance or rewind from an error event's `safe_offset`: some binary validation errors echo the submitted offset instead of durable progress. Query `resource.transfer.progress` with a fresh request ID. A block without an active transfer may be silently dropped; use timeout/query recovery.

On reconnect, the old in-memory transfer ID is invalid. After the v3 schema handshake, issue `resource.transfer.begin` again with a new transfer ID and the same hash/type/size. The response provides the recovered safe offset. Do not resume using an old connection's authorization.

The implementation limits managed resources to 128, total resource size to 8 MiB each, one incomplete transfer, four open resource handles, and 4096 data bytes per block. It does not automatically evict completed content. The queried free space is FAT filesystem availability; insufficient capacity must be handled by the platform with explicit removals/reallocation.

**Known implementation issue (2026-10-14):** inventory generation is initialized as a random uint32, but the request parser compares it to signed `valueint`. Values above `INT32_MAX` cannot be echoed on subsequent pages and return `invalid_request`. Fix the uint32 parser before relying on generation-consistent pagination; passing zero on every page removes the consistency check and is not a reliable workaround. The current smoke script queries only the first page and does not cover this issue.

## Complete upload and consume example

1. Receive `device.hello`, request command and UI schemas, and send `device.schemas.ready` with their negotiated hashes.
2. Query `storage.status.get`; continue only when `state` is `ready`.
3. Generate an `SDR1` resource, hash the complete bytes, and call `resource.transfer.begin` with a fresh transfer ID.
4. Starting at the returned safe offset, send one `0x41` block at a time and wait for its safe-offset event.
5. Call `resource.transfer.commit`; wait for `complete`. If the event is lost, call `resource.transfer.progress` using a new request id.
6. Call `resource.inventory.get` with generation zero, then continue through `next` while keeping the same generation.
7. Call `display.resource.show` for an indexed image or `audio.resource.play` for PCM. Wait for the terminal state event. Use `audio.resource.stop` to cancel playback.

The executable host peer generates deterministic image and PCM fixtures and exercises this sequence:

```powershell
python -m pip install websockets
python scripts/sd_resource_smoke.py --bind 0.0.0.0 --port 8080
```

Configure the device WebSocket endpoint to the host running the script. The fixtures are generated in memory; no service address or credential is embedded in the repository.
