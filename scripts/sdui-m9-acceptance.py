#!/usr/bin/env python3
"""LCD_085 M9 验收对拍：执行记录与可观测（查询 + 部署前阻塞提示 + 重连重投影）

M9 的验收标准（《交付台账》§6.9 之外，见 BUSINESS_BUILDING §6 M9）：

    · 一张简单的执行记录表，六列：时间/设备/业务/环节/触发来源/结果（含停在哪一步）；
    · 任一失败交互都能查到环节与停止步骤；
    · 部署前能拿到阻塞提示（inspect/conflicts/额度）；
    · 重连重投影当前视图与规则组。

本对拍聚焦"执行记录可被外部检查"这条链路（记录表、幂等、清理逻辑已在 M6 落地，本对拍验证
查询面 + 部署前阻塞提示 + 重连重投影）：

链路：

    平台就绪 → 模拟终端协商（在线）
      → 建定义 + 保存 → freeze（拿 deploymentId + initialRunId + credential）
      → ① 单条执行记录查询：GET /runs/{initialRunId} → 命中、flowKey/triggerSource 正确
      → ② 设备最近记录查询：GET /devices/{device}/runs → 至少一条、含 initialRunId
      → ③ 幂等查询：GET /devices/{device}/runs/by-invocation → 用 activation 的 invocationId 命中
      → ④ 部署前阻塞提示：GET /deployments/{id}/preflight（在线 → willDeploy=true, blocked=0）
      → ⑤ 关终端（离线）→ preflight（blocked=1，blockingReason=device_offline）
      → ⑥ 重连重投影：开终端 → 部署 → 主视图快照存在（view/state 里 primaryView.sceneId 非空）
      → ⑦ 驱动一次续接产生终态执行记录（POST business-interactions/continue）→ 记录 status=passed/failed

用法：

    python3 scripts/sdui-m9-acceptance.py --base http://127.0.0.1:18080

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住）。
退出码 0 = 全部通过；1 = 有断言失败。
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "default"
BUSINESS_ID = "biz_m9_acceptance"


class Check:
    def __init__(self) -> None:
        self.results: list[tuple[str, bool, str]] = []

    def add(self, name: str, ok: bool, detail: str = "") -> bool:
        self.results.append((name, bool(ok), detail))
        mark = "PASS" if ok else "FAIL"
        line = f"  [{mark}] {name}"
        if detail and not ok:
            line += f"\n         → {detail}"
        print(line, flush=True)
        return bool(ok)

    @property
    def failed(self) -> int:
        return sum(1 for _, ok, _ in self.results if not ok)

    @property
    def total(self) -> int:
        return len(self.results)


def http(base: str, method: str, path: str, body: dict | None = None,
         tenant: str | None = DEFAULT_TENANT) -> tuple[int, dict]:
    url = base.rstrip("/") + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    request = urllib.request.Request(url, data=data, method=method)
    if data is not None:
        request.add_header("Content-Type", "application/json")
    if tenant:
        request.add_header("X-Space-Id", tenant)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            raw = response.read().decode("utf-8")
            return response.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as error:
        raw = error.read().decode("utf-8")
        try:
            return error.code, (json.loads(raw) if raw else {})
        except json.JSONDecodeError:
            return error.code, {"raw": raw}


def wait_for(condition, timeout_s: float, interval_s: float = 0.25):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(interval_s)
    return None


class Terminal:
    def __init__(self, ws_url: str, device_id: str, log_path: str):
        self.log_path = log_path
        self.handle = open(log_path, "w")
        self.process = subprocess.Popen(
            [sys.executable, "-u", SIMULATOR, ws_url, "--device-id", device_id],
            stdout=self.handle, stderr=subprocess.STDOUT,
        )

    def close(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
        self.handle.close()


def definition(business_id: str) -> dict:
    """一份单设备定义：首环节（无 entry）由平台部署时激活 + 一个设备触发环节。

    首环节留平台步骤（feedback.rgb.off 是可下沉的，但为了产生平台续接记录，这里用
    platform.callback 占位让它至少有一个平台步骤，供 continue 驱动产生终态记录）。
    """
    return {
        "id": business_id,
        "name": "M9 可观测对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M9", "body": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "feedback.rgb.off"},
            ]},
            {"key": "blink",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [
                 {"target": "local", "action": "feedback.rgb.off"},
                 {"action": "platform.callback"},
             ]},
        ],
        "mirror": False,
    }


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def freeze(base: str, device: str) -> tuple[int, dict]:
    return http(base, "POST",
                f"/api/v1/sdui/debug/business-definitions/{BUSINESS_ID}/freeze",
                {"localDeviceId": device})


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M9 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, _ = http(base, "GET", "/api/v1/sdui/events/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 建定义并保存 ────────────────────────────────────────────────────
    status, body = http(base, "PUT",
                        f"/api/v1/sdui/debug/business-definitions/{BUSINESS_ID}",
                        definition(BUSINESS_ID))
    if not check.add("1. 定义保存成功", status == 200 and body.get("code") == 20000,
                     f"HTTP {status} body={body}"):
        return

    terminal = Terminal(ws, device, "/tmp/sdui-m9-terminal.log")
    try:
        # ── 2. 模拟终端协商（在线）─────────────────────────────────────────
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("2. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return

        # ── 3. 冻结（拿 deploymentId + initialRunId + credential）───────────
        status, freeze_body = freeze(base, device)
        frozen = freeze_body.get("data") or {}
        deployment_id = frozen.get("deploymentId") or frozen.get("id")
        initial_run_id = frozen.get("initialRunId")
        check.add("3. 定义冻结成功（deploymentId + 首环节激活记录 initialRunId）",
                  status == 200 and bool(deployment_id) and bool(initial_run_id),
                  f"HTTP {status} body={freeze_body}")
        if not deployment_id:
            return

        # ── 4. 单条执行记录查询（M9 六列：设备/业务/环节/触发来源/结果）────
        status, run_body = http(base, "GET", f"/api/v1/sdui/debug/runs/{initial_run_id}")
        run_data = run_body.get("data") or {}
        check.add("4. 单条执行记录命中（runId → 六列可读）",
                  status == 200
                  and run_data.get("deviceId") == device
                  and run_data.get("businessId") == BUSINESS_ID
                  and run_data.get("flowKey") == "initial"
                  and run_data.get("triggerSource") == "implicit@deploy",
                  f"HTTP {status} run={run_data}")

        # ── 5. 设备最近记录查询 ─────────────────────────────────────────────
        status, runs_body = http(base, "GET", f"/api/v1/sdui/debug/devices/{device}/runs")
        runs_data = runs_body.get("data") or {}
        recent_ids = [r.get("runId") for r in (runs_data.get("runs") or [])]
        check.add("5. 设备最近记录查询：含首环节激活记录",
                  status == 200 and initial_run_id in recent_ids,
                  f"HTTP {status} count={runs_data.get('count')} ids={recent_ids}")

        # ── 6. 幂等查询（invocationId 由"部署+设备+来源+幂等键"派生）───────
        #    首环节的 invocationId = idFor(deploymentId, device, "implicit@deploy", "deploy")
        #    这里不重新计算（避免与平台实现不一致），改为从单条记录里取 invocationId 再反查。
        invocation_id = run_data.get("invocationId")
        if invocation_id:
            status, inv_body = http(base, "GET",
                                    f"/api/v1/sdui/debug/devices/{device}/runs/by-invocation"
                                    f"?invocationId={urllib.parse.quote(invocation_id)}")
            inv_data = inv_body.get("data") or {}
            check.add("6. 幂等查询：同一 invocationId 命中同一条记录",
                      status == 200 and inv_data.get("runId") == initial_run_id,
                      f"HTTP {status} data={inv_data}")
        else:
            check.add("6. 幂等查询：首环节记录带 invocationId", False,
                      f"run 缺 invocationId: {run_data}")

        # ── 7. 部署前阻塞提示（在线）────────────────────────────────────────
        status, pre_body = http(base, "GET",
                                f"/api/v1/sdui/debug/deployments/{deployment_id}/preflight")
        pre = pre_body.get("data") or {}
        pre_devices = pre.get("devices") or []
        local_pre = next((d for d in pre_devices if d.get("deviceId") == device), {})
        check.add("7. 部署前预检（在线）：willDeploy=true, blocked=0",
                  status == 200 and local_pre.get("willDeploy") is True
                  and pre.get("blocked") == 0,
                  f"HTTP {status} pre={pre}")

        # ── 8. 部署前阻塞提示（离线）────────────────────────────────────────
        terminal.close()
        offline = wait_for(lambda: not _online(base, device), 10.0)
        if check.add("8. 模拟终端已下线", offline is True,
                     f"online={_online(base, device)}"):
            status, pre_body2 = http(base, "GET",
                                     f"/api/v1/sdui/debug/deployments/{deployment_id}/preflight")
            pre2 = pre_body2.get("data") or {}
            pre_devices2 = pre2.get("devices") or []
            local_pre2 = next((d for d in pre_devices2 if d.get("deviceId") == device), {})
            check.add("9. 部署前预检（离线）：blocked=1, blockingReason=device_offline",
                      status == 200 and pre2.get("blocked") == 1
                      and local_pre2.get("blockingReason") == "device_offline"
                      and local_pre2.get("willDeploy") is False,
                      f"HTTP {status} pre2={pre2}")

        # ── 9. 重连重投影：上线 → 部署 → 主视图快照生效 ────────────────────
        terminal = Terminal(ws, device, "/tmp/sdui-m9-terminal-reconnect.log")
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if check.add("10. 模拟终端重新上线", ready is True,
                     f"online={_online(base, device)}"):
            status, deploy_body = http(base, "POST",
                                       f"/api/v1/sdui/debug/deployments/{deployment_id}/deploy")
            deploy = deploy_body.get("data") or {}
            local_result = next((d for d in (deploy.get("devices") or [])
                                 if d.get("deviceId") == device), {})
            check.add("11. 重新部署成功（重连后重投影规则+视图）",
                      local_result.get("status") == "ok",
                      f"HTTP {status} deploy={deploy}")
            # 主视图快照应有 sceneId（视图与规则组一起重投影）
            _, view_body = http(base, "GET", f"/api/v1/sdui/debug/{device}/view/state")
            view = (view_body.get("data") or {}).get("primaryView") or {}
            check.add("12. 主视图快照含 sceneId（规则组随视图生效）",
                      bool(view.get("sceneId")),
                      f"primaryView={view}")

            # ── 10. 驱动一次续接产生终态执行记录 ───────────────────────────
            status, cont_body = http(base, "POST",
                                     "/api/v1/sdui/debug/business-interactions/continue",
                                     {"deploymentId": deployment_id, "deviceId": device,
                                      "flowKey": "blink"})
            cont = cont_body.get("data") or {}
            cont_status = cont.get("status")
            check.add("13. 续接产生终态执行记录（status=passed/failed，停在哪一步可读）",
                      status == 200 and cont_status in ("passed", "failed"),
                      f"HTTP {status} cont={cont}")
            # 续接后设备最近记录里应出现一条终态记录（completedAt 非空）
            _, runs_body2 = http(base, "GET", f"/api/v1/sdui/debug/devices/{device}/runs")
            runs2 = (runs_body2.get("data") or {}).get("runs") or []
            terminal_runs = [r for r in runs2 if r.get("flowKey") == "blink"
                             and r.get("completedAt")]
            check.add("14. 设备最近记录含终态执行记录（completedAt 非空）",
                      len(terminal_runs) >= 1,
                      f"runs2={runs2}")

    finally:
        terminal.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M9 执行记录与可观测验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--ws", default="ws://127.0.0.1:18080/ws/sdui/v2")
    parser.add_argument("--device", default="LCD085-SIM-001")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    args = parser.parse_args()

    check = Check()
    run(args.base, args.ws, args.device, check, args.handshake_timeout)
    return 1 if check.failed else 0


if __name__ == "__main__":
    sys.exit(main())
