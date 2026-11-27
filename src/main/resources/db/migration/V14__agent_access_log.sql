-- Agent 接入的简单审计日志（docs/sdui/2026-10-10/AGENT_ACCESS_DESIGN.md §3.6）。
--
-- 为什么一张表就够：第一阶段只要求"保存简单调用日志"——时间、账号、目标设备、
-- 操作名称、结果及失败原因；参数记摘要（不存凭据与文件二进制）。保留策略
-- 留待后续确定，本期只增不清，因此无需分区或软删除列。
--
-- user_id 走 Hibernate @TenantId 自动填充（与 sdui_business_run 同一机制）：
-- 审计是租户表，外部调用方经 JWT / X-Space-Id 获得账号身份。
CREATE TABLE IF NOT EXISTS sdui_agent_access_log (
    user_id        varchar(64),
    id             varchar(64)  NOT NULL,
    device_id      varchar(64),
    operation      varchar(32)  NOT NULL,
    entry          varchar(16)  NOT NULL,
    ok             boolean      NOT NULL,
    error          varchar(64),
    reason         text,
    params_summary text,
    created_at     timestamp(6) without time zone,
    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_agent_access_log_tenant_time
    ON sdui_agent_access_log (user_id, created_at);
