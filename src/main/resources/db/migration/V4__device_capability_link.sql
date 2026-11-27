-- 增量 1（docs/sdui/frontend/20260930-1040）：设备 → 它声明过的能力 Schema 的关联。
--
-- 为什么需要这张表：内容寻址的 sdui_capability_snapshot 只回答"这份字节是什么"，
-- 回答不了"哪台设备用哪份"。没有这层关联，平台重启或设备离线之后就无法把能力装回设备身上，
-- 编辑期的编译、诊断与动作清单只能等设备重新上线（业务模型 §10 登记的缺口）。
--
-- 为什么按 (device_id, kind) 而不是一个列存两份 hash：command 与 ui 是两份独立协商的 Schema
-- （终端接入指南 §3.1），各自有独立的 hash 与生命周期，塞进一个 varchar(64) 表达不了。
CREATE TABLE IF NOT EXISTS sdui_device_capability_link (
    device_id varchar(64) NOT NULL,
    kind      varchar(16) NOT NULL,
    hash      varchar(80) NOT NULL,
    linked_at timestamp(6) without time zone,
    PRIMARY KEY (device_id, kind)
);
