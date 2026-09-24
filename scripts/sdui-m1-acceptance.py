#!/usr/bin/env python3
"""LCD_085 M1 验收对拍：环节模型与存储 —— **平台真重启后的恢复**

M1 的验收标准（《交付台账》§6.2）里有一条是纯外部调用最容易假过、也最容易真挂的：

    平台重启后，配置 / token / 当前视图 / 能力快照可恢复

**为什么必须真重启**：这些东西此前都是内存实现。内存实现在同一个进程里反复跑永远是对的——
把 A 服务写进去、再从 A 服务读出来，任何实现都能通过。只有换一个进程，"状态到底在内存还是在库里"
才成为可观测的事实。因此本脚本不做"新建一个对象读同一个 Map"这种伪重启。

链路（`--phase before` 建立状态，`--phase after` 校验）：

    before: 模拟终端完整协商（必然上传两份 Schema）→ 设备就绪 → 下发占位主视图
            → 建工作流 → 部署 → business.scenes.replace → 重推带 scene_id 的主视图
            → 记下基线（能力 hash / 主视图 section+scene_id / 冻结 token / 定义 id）
    ～～ 平台**换进程**重启 ～～
    after:  同一台设备重新连接 →
            · 能力快照：平台**不再**索要 Schema，直接 device.schemas.ready
            · 主视图快照：primaryView.sceneId 与重启前一致（重推规则组的唯一依据）
            · token：重启前冻结的 token 仍能触发业务
            · 定义与部署记录：仍可读，且固化内容与重启前一致

**能力快照那一条是"未发生的事件"**：断言"终端没有收到 `device.schema.get`"。这类断言比
"收到了什么"弱，所以脚本同时要求 `device.schemas.ready` 确实出现——否则终端根本没连上时，
"没有收到 schema.get"也会成立。

用法：

    # 一次性（脚本自己重启平台）
    python3 scripts/sdui-m1-acceptance.py --phase full \\
        --restart-cmd "kill $(lsof -ti:18080); sleep 1; ./scripts/sdui-platform-start.sh"

    # 或分两段（重启由人 / CI 执行，脚本只负责断言）
    python3 scripts/sdui-m1-acceptance.py --phase before
    # …重启平台…
    python3 scripts/sdui-m1-acceptance.py --phase after

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住，否则本机会随机绑定）：

    ./mvnw spring-boot:run -Dspring-boot.run.profiles=macos \\
      -Dspring-boot.run.arguments="--server.port=18080 --spring.ai.mcp.client.enabled=false" -DskipTests

退出码 0 = 全部通过；1 = 有断言失败（会打印哪一项、期望与实际）。
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

# 未认领设备解析出来的租户。见 sdui-m0-acceptance.py 文件头"租户必须与设备归属一致"。
DEFAULT_TENANT = "default"

# 模拟终端日志里的一行 `device.schema.get` 是"平台索要过 Schema"的唯一证据。
SCHEMA_GET = r'"name":\s*"device\.schema\.get"'
SCHEMAS_READY = r'"name":\s*"device\.schemas\.ready"'
SCENE_PUSH = r'"name":\s*"display\.section\.set".*"scene_id":\s*"wf-[0-9a-f]+"'


class Check:
    """一条断言。失败只记录，不中断——一次跑完能拿到全部结论。"""

    def __init__(self) -> None:
        self.results: list[tuple[str, bool, str]] = []

    def add(self, name: str, ok: bool, detail: str = "") -> bool:
        self.results.append((name, bool(ok), detail))
        mark = "PASS" if ok else "FAIL"
        line = f"  [{mark}] {name}"
        if detail and not ok:
            line += f"\n         {detail}"
        print(line, flush=True)
        return bool(ok)

    def failed(self) -> bool:
        return any(not ok for _, ok, _ in self.results)

    def summary(self) -> None:
        total = len(self.results)
        bad = sum(1 for _, ok, _ in self.results if not ok)
        print(f"\n== {total - bad}/{total} 项通过 ==", flush=True)
        for name, ok, detail in self.results:
            if not ok:
                print(f"  FAIL {name}: {detail}", flush=True)


def http(method: str, url: str, tenant: str, body: dict | None = None):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(url, data=data, method=method)
    request.add_header("X-Space-Id", tenant)
    if data is not None:
        request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            raw = response.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, {"error": e.read().decode(errors="replace")}
    except urllib.error.URLError as e:
        return 0, {"error": str(e)}
    if not raw:
        return response.status, {}
    try:
        return response.status, json.loads(raw)
    except json.JSONDecodeError:
        return response.status, {"raw": raw}


def wait_for(condition, timeout_s: float, interval_s: float = 0.25):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(interval_s)
    return None


class Terminal:
    """一次模拟终端会话；退出时一定关掉，否则下一次连接会被当成"接管"。"""

    def __init__(self, ws_url: str, device_id: str, log_path: str):
        self.log_path = log_path
        self.handle = open(log_path, "w")
        self.process = subprocess.Popen(
            [sys.executable, "-u", SIMULATOR, ws_url, "--device-id", device_id],
            stdout=self.handle, stderr=subprocess.STDOUT,
        )

    def said(self, pattern: str) -> bool:
        self.handle.flush()
        with open(self.log_path, "r") as fh:
            return re.search(pattern, fh.read()) is not None

    def text(self) -> str:
        self.handle.flush()
        with open(self.log_path, "r") as fh:
            return fh.read()

    def close(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
        self.handle.close()


def workflow_definition(device_id: str, slot_id: str) -> dict:
    """与 M0 同形：一个能同时逼出"本地响应"与"平台续接"的最小工作流。

    触发用云端触发（`platform.trigger`），下游第一个节点是可下沉的本地动作，
    第二个是终端不认识的播放动作，必须留给平台 —— 于是尾部一定带一个上报步骤。
    """
    return {
        "name": f"M1 acceptance {device_id}",
        "slots": [{"slotId": slot_id, "board": "LCD_085", "displayName": slot_id,
                   "requiredCapabilities": []}],
        "nodes": [
            {"nodeId": "t1", "slotId": slot_id, "nodeType": "button.trigger",
             "params": {"eventId": "platform.trigger"}},
            {"nodeId": "n1", "slotId": slot_id, "nodeType": "rgb.effect",
             "params": {"off": True}},
            {"nodeId": "n2", "slotId": slot_id, "nodeType": "audio.play",
             "params": {"text": "M1 acceptance"}},
        ],
        "edges": [{"from": "t1", "to": "n1"}, {"from": "n1", "to": "n2"}],
        "uiTemplates": [],
    }


def read_view_state(base: str, device: str, tenant: str) -> dict:
    _, payload = http("GET", f"{base}/api/v1/sdui/debug/{device}/view/state", tenant)
    return payload.get("data") or {}


def sync_payload(base: str, device: str, tenant: str) -> dict:
    _, payload = http("GET", f"{base}/api/v1/sdui/capabilities/{device}/sync", tenant)
    return payload.get("data") or {}


def frozen_token(base: str, tenant: str, workflow_id: str, deployment_id: str) -> str | None:
    """从部署记录里取出平台为本次部署签发的云端触发 token。"""
    _, payload = http(
        "GET", f"{base}/api/v1/sdui/node-workflows/{workflow_id}/deployments/{deployment_id}/config",
        tenant)
    config = payload.get("data") or {}
    for device_config in (config.get("businessConfigs") or {}).values():
        for scene in device_config.get("scenes", []):
            for binding in scene.get("bindings", []):
                wire = binding.get("wireTrigger") or ""
                if wire.startswith("platform.trigger."):
                    return wire[len("platform.trigger."):]
    return None


def business_definition(business_id: str, device: str, text: str) -> dict:
    """一份最小的环节模型配置：首个环节 + 两条步骤。

    与旧模型对照着看：没有 `edges`（线性列表）、没有 `slots`（收敛为 local/target）、
    没有 `$ref`（改成 `@引用名`）。对拍只关心它能否被无损存取。
    """
    return {
        "id": business_id,
        "name": f"M1 acceptance {device}",
        "devices": {"local": {}},
        "uis": [],
        "flows": [{
            "key": "initial",
            "steps": [
                {"target": "local", "action": "feedback.rgb.off"},
                {"target": "local", "action": "audio.play", "with": {"text": text}},
            ],
        }],
        "mirror": False,
    }


def played_text(definition: dict) -> str | None:
    """从配置里取出 audio.play 那一步的 text —— 用来比对"这一版到底存了什么"。"""
    for flow in definition.get("flows") or []:
        for step in flow.get("steps") or []:
            if step.get("action") == "audio.play":
                return ((step.get("with") or {}).get("text"))
    return None


def phase_before(args, base: str, device: str, tenant: str, ws_url: str) -> int:
    check = Check()
    print(f"== M1 对拍 [before] device={device} tenant={tenant} base={base} ==", flush=True)
    terminal = Terminal(ws_url, device, "/tmp/sdui-m1-before-simulator.log")
    try:
        status, _ = http("GET", f"{base}/api/v1/sdui/events/catalog", tenant)
        if not check.add("平台就绪", status == 200, f"HTTP {status}"):
            return 1

        ready = wait_for(lambda: terminal.said(r'"name":"device\.ready"') or None,
                         args.handshake_timeout)
        check.add("1. 模拟终端完成协商并 device.ready", ready is not None,
                  f"日志见 {terminal.log_path}")

        online = wait_for(lambda: sync_payload(base, device, tenant).get("online") is True, 10.0)
        check.add("2. 设备在线", online is True, f"sync={sync_payload(base, device, tenant)}")
        if ready is None or online is not True:
            return 1

        # 制造"设备上已经有界面"这个前提（生产里来自 M4 的界面资源下发）
        status, seeded = http(
            "POST", f"{base}/api/v1/sdui/debug/{device}/view", tenant,
            {"mode": "section", "section": {
                "sectionId": "m1-placeholder",
                "sectionType": "text_section",
                "fields": {"title": "M1", "body": "restart-recovery placeholder"},
            }})
        if not check.add("3. 占位主视图已下发（平台记住当前界面）",
                         status == 200 and (seeded.get("data") or {}).get("ok") is True,
                         f"HTTP {status} {seeded}"):
            return 1

        slot_id = "slot-1"
        status, created = http("POST", f"{base}/api/v1/sdui/node-workflows", tenant,
                               workflow_definition(device, slot_id))
        workflow_id = ((created.get("data") or {}).get("workflowId")
                       or (created.get("data") or {}).get("id"))
        if not check.add("4. 工作流创建成功", status == 200 and bool(workflow_id),
                         f"HTTP {status} {created}"):
            return 1

        status, deployed = http(
            "POST", f"{base}/api/v1/sdui/node-workflows/{workflow_id}/deployments", tenant,
            {"slotBindings": {slot_id: device}})
        deployment = deployed.get("data") or {}
        deployment_id = deployment.get("deploymentId") or deployment.get("id")
        check.add("5. 部署成功并下发 business.scenes.replace",
                  status == 200 and bool(deployment_id), f"HTTP {status} {deployed}")
        if not deployment_id:
            return 1

        activated = wait_for(lambda: terminal.said(SCENE_PUSH) or None, 10.0)
        check.add("6. 替换规则后重推带 scene_id 的主视图（规则组原子激活）",
                  activated is not None,
                  "期望出现带 scene_id 的 display.section.set；缺了它设备就是"
                  "\"界面还在、按键不响应\"")

        token = frozen_token(base, tenant, workflow_id, deployment_id)
        check.add("7. 平台签发并冻结云端触发 token", bool(token), f"token={token}")
        if not token:
            return 1

        # 环节模型的落库（M1.3）：定义表 + 版本快照表必须都被写到，
        # 且**旧版本的冻结副本不能被后来的编辑改写** —— 部署记录引用的就是它（D3）
        business_id = "biz_m1_acceptance"
        status, saved_a = http(
            "PUT", f"{base}/api/v1/sdui/debug/business-definitions/{business_id}", tenant,
            business_definition(business_id, device, "frozen-v"))
        version_a = (saved_a.get("data") or {}).get("version")
        if not check.add("8. 业务定义（环节模型）落库成功",
                         status == 200 and isinstance(version_a, int) and version_a >= 1,
                         f"HTTP {status} {saved_a}"):
            return 1

        status_b, saved_b = http(
            "PUT", f"{base}/api/v1/sdui/debug/business-definitions/{business_id}", tenant,
            business_definition(business_id, device, "edited-after"))
        version_b = (saved_b.get("data") or {}).get("version")
        check.add("9. 再次保存产生新版本（版本号单调递增、不复用）",
                  status_b == 200 and version_b == version_a + 1,
                  f"HTTP {status_b} 前={version_a} 后={version_b}")

        _, snapshot_a = http(
            "GET",
            f"{base}/api/v1/sdui/debug/business-definitions/{business_id}/versions/{version_a}",
            tenant)
        frozen_text = played_text((snapshot_a.get("data") or {}).get("definition") or {})
        check.add("10. 旧版本冻结副本未被新版本改写",
                  frozen_text == "frozen-v",
                  f"v{version_a} 期望 frozen-v，实际 {frozen_text}；"
                  "被改写成 edited-after 说明版本快照只是当前定义的视图，不是冻结副本")

        # 基线必须**此时**读取：scenes.replace 与重推都发生之后，快照才是稳定终态
        state = wait_for(
            lambda: (read_view_state(base, device, tenant).get("primaryView") or {}).get("sceneId")
            and read_view_state(base, device, tenant), 10.0)
        primary = (state or {}).get("primaryView") or {}
        section = primary.get("section") or {}
        baseline = {
            "device": device,
            "tenant": tenant,
            "workflowId": workflow_id,
            "slotId": slot_id,
            "deploymentId": deployment_id,
            "token": token,
            "sceneId": primary.get("sceneId"),
            "sectionId": section.get("sectionId"),
            "section": section,
            "businessId": business_id,
            "definitionVersionA": version_a,
            "definitionFrozenText": frozen_text,
            "capturedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        }
        ok = check.add("11. 基线与状态齐备（含 sceneId、token、定义版本）",
                       bool(baseline["sceneId"]) and bool(baseline["sectionId"]),
                       f"primaryView={json.dumps(primary, ensure_ascii=False)[:300]}")

        # 连接留给下一次：这次必须断开，否则重启后设备侧还攥着旧连接，
        # 平台侧的"新连接"会被判定为无变化，握手路径就走不到。
        terminal.close()

        with open(args.baseline, "w") as fh:
            json.dump(baseline, fh, ensure_ascii=False, indent=2)
        print(f"\n  基线已写入 {args.baseline}", flush=True)
        print(f"  下一步：换一个平台进程重启，再跑 --phase after", flush=True)

        check.summary()
        return 0 if ok and not check.failed() else 1
    finally:
        terminal.close()


def phase_after(args, base: str, device: str, tenant: str, ws_url: str) -> int:
    check = Check()
    print(f"== M1 对拍 [after] device={device} tenant={tenant} base={base} ==", flush=True)
    try:
        with open(args.baseline) as fh:
            baseline = json.load(fh)
    except OSError as e:
        print(f"读不到基线 {args.baseline}：{e}\n请先跑 --phase before。", flush=True)
        return 1

    terminal = Terminal(ws_url, device, "/tmp/sdui-m1-after-simulator.log")
    try:
        status, _ = http("GET", f"{base}/api/v1/sdui/events/catalog", tenant)
        if not check.add("平台就绪（新进程）", status == 200, f"HTTP {status}"):
            return 1

        ready = wait_for(lambda: terminal.said(r'"name":"device\.ready"') or None,
                         args.handshake_timeout)
        check.add("1. 设备重新连接并 device.ready", ready is not None,
                  f"日志见 {terminal.log_path}")
        if ready is None:
            return 1

        # 能力快照跨重启：平台不该再索要 Schema。必须与"确实走完了协商"配对断言——
        # 只断言"没有 schema.get"，终端压根没连上时也会通过。
        ready_sent = terminal.said(SCHEMAS_READY)
        asked_schema = terminal.said(SCHEMA_GET)
        check.add("2. 能力快照跨重启生效：未重传 Schema，直接 schemas.ready",
                  ready_sent and not asked_schema,
                  f"schemas.ready={ready_sent}, 平台索要过 Schema={asked_schema}"
                  "（若 schemas.ready 为假说明终端没走完协商，本条不成立）")

        online = wait_for(lambda: sync_payload(base, device, tenant).get("online") is True, 10.0)
        sync = sync_payload(base, device, tenant)
        check.add("3. 协商态 READY 且设备在线",
                  online is True and sync.get("state") == "READY",
                  f"state={sync.get('state')} online={sync.get('online')}")

        # 主视图快照跨重启：sceneId 是"重推规则组"的唯一依据，丢了就只剩"猜一个"
        state = read_view_state(base, device, tenant)
        primary = state.get("primaryView") or {}
        section = primary.get("section") or {}
        check.add("4. 主视图快照跨重启可读，且 sceneId 与重启前一致",
                  primary.get("sceneId") == baseline["sceneId"],
                  f"重启前={baseline['sceneId']} 重启后={primary.get('sceneId')}")
        check.add("5. 主视图内容与重启前一致",
                  section.get("sectionId") == baseline["sectionId"],
                  f"重启前={baseline['sectionId']} 重启后={section.get('sectionId')}")

        # token 跨重启：设备手里的 token 仍然可解析，否则上报会被一律丢弃
        status, fired = http("POST", f"{base}/api/v1/sdui/debug/{device}/request", tenant,
                             {"name": "business.trigger", "params": {"token": baseline["token"]}})
        result = fired.get("data") or {}
        check.add("6. 重启前冻结的 token 仍能触发业务（配置已从部署记录恢复）",
                  status == 200 and result.get("ok") is True,
                  f"HTTP {status} {fired}；ok=false 时 error 通常是 "
                  "business_not_active（配置没恢复）或 binding_not_found（token 丢了）")

        # 定义与部署记录跨重启可读
        status, workflow = http(
            "GET", f"{base}/api/v1/sdui/node-workflows/{baseline['workflowId']}", tenant)
        check.add("7. 业务定义跨重启可读", status == 200, f"HTTP {status}")
        after_token = frozen_token(base, tenant, baseline["workflowId"], baseline["deploymentId"])
        check.add("8. 部署记录跨重启可读，且冻结的 token 未变",
                  after_token == baseline["token"],
                  f"重启前={baseline['token']} 重启后={after_token}")

        # 环节模型的定义与冻结版本跨重启（M1.3）：这是"部署即冻结"能否成立的前提 ——
        # 部署记录引用 (businessId, version)，重启后必须还能把那一版原样取回来
        status, current = http(
            "GET", f"{base}/api/v1/sdui/debug/business-definitions/{baseline['businessId']}", tenant)
        data = current.get("data") or {}
        check.add("9. 业务定义跨重启可读，当前版本未变",
                  status == 200 and data.get("version") == baseline["definitionVersionA"] + 1,
                  f"HTTP {status} 重启前当前版本={baseline['definitionVersionA'] + 1} "
                  f"重启后={data.get('version')}")

        _, snapshot = http(
            "GET",
            f"{base}/api/v1/sdui/debug/business-definitions/{baseline['businessId']}"
            f"/versions/{baseline['definitionVersionA']}",
            tenant)
        frozen_text = played_text((snapshot.get("data") or {}).get("definition") or {})
        check.add("10. 冻结版本跨重启仍返回当时的内容",
                  frozen_text == baseline["definitionFrozenText"],
                  f"重启前={baseline['definitionFrozenText']} 重启后={frozen_text}")

        check.summary()
        return 1 if check.failed() else 0
    finally:
        terminal.close()


def main() -> int:
    parser = argparse.ArgumentParser(description="LCD_085 M1 restart-recovery acceptance")
    parser.add_argument("--phase", choices=["before", "after", "full"], default="after",
                        help="full = before + 执行 --restart-cmd + after")
    parser.add_argument("--base", default="http://127.0.0.1:18080", help="platform HTTP base URL")
    parser.add_argument("--device-id", default="LCD085-SIM-001")
    parser.add_argument("--tenant", default=DEFAULT_TENANT,
                        help="X-Space-Id；必须与设备归属租户一致（未认领设备解析为 default）")
    parser.add_argument("--baseline", default="/tmp/sdui-m1-baseline.json")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    parser.add_argument("--restart-cmd", default=None,
                        help="执行平台重启的 shell 命令；--phase full 必填。"
                             "它必须等平台真正起来（脚本随后会轮询就绪）")
    parser.add_argument("--restart-timeout", type=float, default=180.0)
    args = parser.parse_args()

    base = args.base.rstrip("/")
    device = args.device_id
    tenant = args.tenant
    ws_url = base.replace("http://", "ws://").replace("https://", "wss://") + "/ws/sdui/v2"

    if args.phase == "before":
        return phase_before(args, base, device, tenant, ws_url)

    if args.phase == "after":
        return phase_after(args, base, device, tenant, ws_url)

    # full：before → 重启 → after
    if not args.restart_cmd:
        print("--phase full 需要 --restart-cmd（执行平台重启的 shell 命令）。", flush=True)
        return 2
    code = phase_before(args, base, device, tenant, ws_url)
    if code != 0:
        print("before 阶段未通过，不继续重启。", flush=True)
        return code

    print(f"\n== 重启平台：{args.restart_cmd} ==", flush=True)
    subprocess.run(args.restart_cmd, shell=True, check=False)

    # 等旧进程彻底退出再等新进程就绪：否则会把"还没死"的旧实例当成重启完成
    wait_for(lambda: http("GET", f"{base}/api/v1/sdui/events/catalog", tenant)[0] == 0, 30.0)
    up = wait_for(lambda: http("GET", f"{base}/api/v1/sdui/events/catalog", tenant)[0] == 200,
                  args.restart_timeout, interval_s=1.0)
    if up is None:
        print(f"平台在 {args.restart_timeout:.0f}s 内未恢复，中止。", flush=True)
        return 1

    return phase_after(args, base, device, tenant, ws_url)


if __name__ == "__main__":
    raise SystemExit(main())
