#!/usr/bin/env python3
"""LCD_085 v2 的 M0 端到端对拍（可重放）。

它把《交付台账》§6.13 记录的一次性手工对拍固化成脚本：起一台模拟终端连上平台，
用 HTTP 把业务配置推下去，再用云端触发走完整条链路，最后逐项断言。

链路（每一步都是断言项）：

  1. 终端 → 平台   device.hello{protocol_version, command_schema_hash, ui_schema_hash}
  2. 平台 → 终端   device.schema.get{kind: command} → begin / 0x31 分片 / end
  3. 平台 → 终端   device.schema.get{kind: ui}      → begin / 0x31 分片 / end
  4. 平台 → 终端   device.schemas.ready{command_hash, ui_hash}
  5. 终端 → 平台   device.ready{protocol_version}
  6. 平台 → 终端   display.section.set{...}             ← 设备上已有界面（见下）
  7. 平台 → 终端   business.scenes.replace{scenes[]}
  8. 平台 → 终端   display.section.set{..., scene_id}   ← 替换取消激活组，必须重推
  9. 平台 → 终端   business.trigger{token}
 10. 终端 → 平台   platform.interaction{token}          ← 回流
 11. 平台          → 设备入库、运行记录可查

> **第 6 步为什么在脚本里手工做**：终端的规则组"不能单独激活，只能随一次视图下发原子生效"，
> 而 `business.scenes.replace` 每次都会取消激活组。因此第 8 步的"重推"是本项对拍真正要验的东西；
> 但重推的前提是设备上**已经有**一块界面。生产环境里这块界面来自平台设备默认页与环节编译产物
> （界面资源域，M4，尚未实现），M0 用调试下发入口占位，只用来制造"当前界面"这个前提。
> 第 8 步的断言落在平台自己发的那条报文上，与第 6 步无关。

## 租户必须与设备归属一致

平台的数据隔离靠 Hibernate `@TenantId`，租户取自 `GlobalContext`：

- HTTP 面（部署、建工作流）取 `X-Space-Id` 头；
- 设备面（终端上报后的续接）取**设备行**的 `owner_user_id`（`DeviceTenantContext`），
  WebSocket 线程没有 HTTP 上下文。

两者必须是同一个租户。模拟终端未经配网、没有认领码，所以设备永远是**未认领**（归属为空）状态，
解析出来是 `default`。用别的 `X-Space-Id` 去部署它，就会写进一个运行时查不到的租户里，
表现为"部署成功、触发后平台说找不到活动部署"。因此本脚本默认用 `default`，并在启动时检查这一点。

用法：

    python3 scripts/sdui-m0-acceptance.py --base http://127.0.0.1:18080

平台需按 §6.13 的方式起（端口必须显式钉住，否则本机会随机绑定）：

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

# 终端在 §5.1 里真实声明的两个动作：一个只能本地绑定，一个只能由平台请求。
# 用它们构造"能下沉"和"必须留给平台"两类节点，从而逼出尾部上报步骤。
LOCAL_ACTION_NODE = "audio.record"
PLATFORM_ONLY_NODE = "audio.play"

# 未认领设备解析出来的租户。见文件头"租户必须与设备归属一致"。
DEFAULT_TENANT = "default"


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


def build_workflow_definition(device_id: str, slot_id: str) -> dict:
    """一个能同时逼出"本地响应"与"平台续接"的最小工作流。

    触发用云端触发（`platform.trigger`）：它的 wire 形态 `platform.trigger.<token>` 由平台
    为每次部署签发，正是"平台主动发起"的入口。

    下游第一个节点用 `rgb.effect(off)` —— 它映射到终端真实声明的 `feedback.rgb.off`，
    属于可下沉的本地响应；第二个节点用 `audio.play` —— 终端本地响应动作里**没有**播放动作，
    必须留给平台。于是响应序列会在尾部拿到一个 `platform.interaction.report`，回流链路才成立。
    """
    return {
        "name": f"M0 acceptance {device_id}",
        "slots": [{"slotId": slot_id, "board": "LCD_085", "displayName": slot_id, "requiredCapabilities": []}],
        "nodes": [
            {"nodeId": "t1", "slotId": slot_id, "nodeType": "button.trigger",
             "params": {"eventId": "platform.trigger"}},
            {"nodeId": "n1", "slotId": slot_id, "nodeType": "rgb.effect",
             "params": {"off": True}},
            {"nodeId": "n2", "slotId": slot_id, "nodeType": "audio.play",
             "params": {"text": "M0 acceptance"}},
        ],
        "edges": [{"from": "t1", "to": "n1"}, {"from": "n1", "to": "n2"}],
        "uiTemplates": [],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="LCD_085 M0 end-to-end acceptance")
    parser.add_argument("--base", default="http://127.0.0.1:18080", help="platform HTTP base URL")
    parser.add_argument("--device-id", default="LCD085-SIM-001")
    parser.add_argument("--tenant", default="default",
                        help="X-Space-Id；必须与设备归属租户一致，未认领设备解析为 default（见文件头）")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    args = parser.parse_args()

    base = args.base.rstrip("/")
    device = args.device_id
    tenant = args.tenant
    ws_url = base.replace("http://", "ws://").replace("https://", "wss://") + "/ws/sdui/v2"
    check = Check()
    simulator: subprocess.Popen | None = None
    log_path = "/tmp/sdui-m0-simulator.log"
    log_handle = open(log_path, "w")

    try:
        print(f"== M0 对拍 device={device} tenant={tenant} base={base} ==", flush=True)

        # ── 0. 平台就绪 ────────────────────────────────────────────────────
        status, _ = http("GET", f"{base}/api/v1/sdui/events/catalog", tenant)
        if not check.add("平台就绪", status == 200, f"HTTP {status}"):
            print("平台未就绪，中止。", flush=True)
            return 1

        # ── 1. 起模拟终端，等它走完能力协商 ───────────────────────────────
        # 判据必须落在"本次日志出现了 device.ready"上，不能只看平台的协商态：
        # 协商态按 deviceId 缓存在内存里，上一次跑过的设备会一直是 READY，
        # 拿它当门禁会让脚本在上一次的结果上直接开跑（实测踩过）。
        simulator = subprocess.Popen(
            [sys.executable, "-u", SIMULATOR, ws_url, "--device-id", device],
            stdout=log_handle, stderr=subprocess.STDOUT,
        )

        def simulator_said(pattern: str) -> bool:
            log_handle.flush()
            with open(log_path, "r") as fh:
                return re.search(pattern, fh.read()) is not None

        def sync_payload():
            _, payload = http("GET", f"{base}/api/v1/sdui/capabilities/{device}/sync", tenant)
            return payload.get("data") or {}

        handshake_done = wait_for(lambda: simulator_said(r'"name":"device\.ready"') or None,
                                 args.handshake_timeout)

        # 终端的 begin 行是"分片上传真的发生了"的证据：它带 kind / hash / length / chunks。
        # 平台侧日志被 Jackson 加了空格，所以这里只匹配终端自己打印的那一行。
        begin = r'"name":"device\.schema\.begin","body":\{"kind":"%s","hash":"[0-9a-f]{64}","length":\d+,"chunks":\d+\}'
        # 两份 hash 已在平台缓存里时（同一平台进程重复跑），协商会直接跳到 schemas.ready，
        # 终端不会收到 device.schema.get，也就不该要求它打印 begin。两种路径都算通过，但要说清走的是哪条。
        cache_hit = (simulator_said(r'"name":\s*"device\.schemas\.ready"')
                     and not simulator_said(r'"name":\s*"device\.schema\.get"'))
        cached_note = "（hash 命中平台缓存，协商直连 schemas.ready，未重新上传）"

        check.add("1. device.hello → 双 hash 被平台接收",
                  simulator_said(r'"name":"device\.hello"'),
                  f"模拟终端日志见 {log_path}")
        check.add("2. 平台请求 command Schema，终端分片上传" + (cached_note if cache_hit else ""),
                  cache_hit or simulator_said(begin % "command"),
                  f"模拟终端日志见 {log_path}")
        check.add("3. 平台请求 ui Schema，终端分片上传" + (cached_note if cache_hit else ""),
                  cache_hit or simulator_said(begin % "ui"),
                  f"模拟终端日志见 {log_path}")
        check.add("4. 平台下发 device.schemas.ready（双 hash）",
                  simulator_said(r'"name":\s*"device\.schemas\.ready"'),
                  f"模拟终端日志见 {log_path}")
        if cache_hit:
            print("  [note] 本次走的是缓存命中路径；要跑全量分片协商请重启平台进程后再跑。", flush=True)

        sync = sync_payload()
        check.add("5. 终端上报 device.ready，平台协商态 READY 且设备在线",
                  handshake_done is not None and sync.get("state") == "READY" and sync.get("online") is True,
                  f"state={sync.get('state')} online={sync.get('online')}")

        # ── 2. 设备入库 ────────────────────────────────────────────────────
        _, unclaimed = http("GET", f"{base}/api/v1/sdui/devices/unclaimed", tenant)
        unclaimed_items = unclaimed.get("data") or []
        if isinstance(unclaimed_items, dict):
            unclaimed_items = unclaimed_items.get("items") or []
        ids = [item.get("deviceId") for item in unclaimed_items if isinstance(item, dict)]
        check.add("6. 设备首次连接即入库（未认领，归属留空）",
                  device in ids, f"未认领列表={ids}")

        # 未认领 ⇒ 设备归属为空 ⇒ 设备面租户 = default。用别的租户部署必然"部署成功、运行查不到"，
        # 与其等到第 17 项才暴露，不如在这里就说清楚。
        if tenant != DEFAULT_TENANT and device in ids:
            print(f"  [FAIL] --tenant={tenant} 与设备归属不一致：设备 {device} 未认领，"
                  f"设备面租户解析为 {DEFAULT_TENANT}；请去掉 --tenant 或传 {DEFAULT_TENANT}。", flush=True)
            check.add("6b. 部署租户与设备归属一致", False,
                      f"tenant={tenant}, device owner 为空 → 运行时租户={DEFAULT_TENANT}")
            check.summary()
            return 1
        check.add("6b. 部署租户与设备归属一致", True, f"tenant={tenant}")

        # 部署会拒绝离线设备，先等到平台侧把本次连接算成在线
        online = wait_for(lambda: sync_payload().get("online") is True, 10.0)
        check.add("7. 平台在线态认同本次连接",
                  online is True, f"sync={sync_payload()}")

        if handshake_done is None or online is not True:
            check.summary()
            return 1

        # ── 3. 制造"设备上已经有界面"这个前提 ──────────────────────────────
        # 见文件头：生产环境里这块界面来自平台默认页 / 环节编译产物（M4），这里用调试下发占位。
        # 它不带 scene_id——设备默认页与业务规则无关。
        status, seeded = http(
            "POST", f"{base}/api/v1/sdui/debug/{device}/view", tenant,
            {"mode": "section", "section": {
                "sectionId": "m0-placeholder",
                "sectionType": "text_section",
                "fields": {"title": "M0", "body": "placeholder screen"},
            }})
        seeded_ok = status == 200 and (seeded.get("data") or {}).get("ok") is True
        check.add("8. 设备当前界面已建立（代替 M4 的界面资源下发）",
                  seeded_ok, f"HTTP {status} {seeded}")

        if not seeded_ok:
            check.summary()
            return 1

        # ── 4. 建工作流并部署（平台据此下发 business.scenes.replace） ──────
        slot_id = "slot-1"
        status, created = http("POST", f"{base}/api/v1/sdui/node-workflows", tenant,
                               build_workflow_definition(device, slot_id))
        workflow_id = ((created.get("data") or {}).get("workflowId")
                       or (created.get("data") or {}).get("id"))
        if not check.add("9. 工作流创建成功", status == 200 and bool(workflow_id),
                         f"HTTP {status} {created}"):
            check.summary()
            return 1

        status, deployed = http(
            "POST", f"{base}/api/v1/sdui/node-workflows/{workflow_id}/deployments", tenant,
            {"slotBindings": {slot_id: device}})
        deployment = deployed.get("data") or {}
        deployment_id = deployment.get("deploymentId") or deployment.get("id")
        check.add("10. 部署成功（组装 + 下发校验干跑均通过）",
                  status == 200 and bool(deployment_id), f"HTTP {status} {deployed}")

        # ── 5. business.scenes.replace 真的到了终端 ────────────────────────
        reached = wait_for(lambda: simulator_said(r'"name":\s*"business\.scenes\.replace"') or None, 10.0)
        check.add("11. 平台下发 business.scenes.replace{scenes[]}",
                  reached is not None, f"模拟终端日志见 {log_path}")

        # ── 6. 替换之后必须重推一次带 scene_id 的主视图 ────────────────────
        # §5.1：replace 每次都会取消当前激活组；§5.2：规则组只能随视图下发原子生效。
        # 少了这一步，设备上就是"界面还在、按键全不响应"——本项对拍的核心新增断言。
        # 匹配终端日志里那条 `←` 收到的请求（平台侧 Jackson 输出带空格，因此正则要容忍空白）。
        scene_activated = wait_for(
            lambda: simulator_said(r'"name":\s*"display\.section\.set".*"scene_id":\s*"wf-[0-9a-f]+"') or None,
            10.0)
        check.add("12. 替换规则后平台重推主视图并携带 scene_id（规则组随之原子激活）",
                  scene_activated is not None,
                  f"模拟终端日志见 {log_path}；期望出现带 scene_id 的 display.section.set")

        # ── 7. 取出平台为本次部署签发的云端触发 token ─────────────────────
        _, config_payload = http(
            "GET", f"{base}/api/v1/sdui/node-workflows/{workflow_id}/deployments/{deployment_id}/config",
            tenant)
        config = config_payload.get("data") or {}
        token = None
        for scene in ((config.get("businessConfigs") or {}).get(device) or {}).get("scenes", []):
            for binding in scene.get("bindings", []):
                wire = binding.get("wireTrigger") or ""
                if wire.startswith("platform.trigger."):
                    token = wire[len("platform.trigger."):]
                    break
        check.add("13. 部署记录里固化了云端触发 token", bool(token),
                  f"businessConfigs={json.dumps(config.get('businessConfigs'), ensure_ascii=False)[:400]}")

        if not token:
            check.summary()
            return 1

        # 终端应当也能从 wire 上看到同一个 token（否则平台签发的 token 没真正下发）
        check.add("14. 终端收到的绑定里含同一个 token",
                  simulator_said(re.escape(token)), f"token={token}")

        # ── 8. 云端触发 → 终端本地序列 → platform.interaction 回流 ────────
        status, fired = http("POST", f"{base}/api/v1/sdui/debug/{device}/request", tenant,
                             {"name": "business.trigger", "params": {"token": token}})
        check.add("15. 平台向终端下达 business.trigger", status == 200, f"HTTP {status} {fired}")

        reported = wait_for(lambda: simulator_said(r'"name":\s*"platform\.interaction"') or None, 10.0)
        check.add("16. 终端执行本地序列并上报 platform.interaction",
                  reported is not None,
                  f"模拟终端日志见 {log_path}；终端对 business.trigger 的回执={fired}")

        # 平台受理判定看运行记录：只有 token 是平台签发且设备匹配，才会被受理并驱动续接。
        def runs():
            _, payload = http(
                "GET", f"{base}/api/v1/sdui/node-workflows/{workflow_id}/deployments/{deployment_id}/runs",
                tenant)
            data = payload.get("data")
            return data if isinstance(data, list) and data else None

        created = wait_for(lambda: runs() or None, 10.0)
        check.add("17. 平台受理交互上报并落一条运行记录",
                  created is not None,
                  f"runs={created}；平台日志里若出现"
                  f"'业务上报找不到活动部署' 或 '当前无活动业务'，先核对租户："
                  f"设备面租户取自设备行，与部署时的 X-Space-Id 必须一致")

        # 判"跑完"而不是"落了一条"：运行记录在续接开始时就落库，只看它存在会在平台刚开工时
        # 就通过，脚本随即杀掉模拟终端，把正在跑的续接截断——看上去像平台超时，其实是自伤。
        def finished():
            entries = runs() or []
            for run in entries:
                if run.get("completedAt"):
                    return run
            return None

        run = wait_for(finished, 20.0)
        check.add("18. 平台续接执行到终态（TTS → audio.start → PCM → audio.stop）",
                  run is not None,
                  f"run={run}")

        if run is not None:
            check.add("19. 平台续接成功（status=passed）",
                      run.get("status") == "passed",
                      f"status={run.get('status')} error={run.get('error')}")

        check.summary()
        return 1 if check.failed() else 0

    finally:
        if simulator is not None and simulator.poll() is None:
            simulator.terminate()
            try:
                simulator.wait(timeout=5)
            except subprocess.TimeoutExpired:
                simulator.kill()
        log_handle.close()


if __name__ == "__main__":
    raise SystemExit(main())
