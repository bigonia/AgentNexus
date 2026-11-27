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
      → ① 部署成功后执行隐式初始环节 → 单条执行记录 status=passed 且含平台步骤摘要
      → ② 设备最近记录查询：GET /devices/{device}/runs → 至少一条、含 initialRunId
      → ③ 幂等查询：GET /devices/{device}/runs/by-invocation → 用 activation 的 invocationId 命中
      → ④ 部署前阻塞提示：GET /deployments/{id}/preflight（在线 → willDeploy=true, blocked=0）
      → ⑤ 关终端（离线）→ preflight（blocked=1，blockingReason=device_offline）
      → ⑥ 重连重投影：开终端 → 部署 → 主视图快照存在（view/state 里 primaryView.sceneId 非空）
      → ⑦ 重连后由模拟终端触发真实 button.pwr.short_press → 记录 status=passed/failed

用法：

    python3 scripts/sdui-m9-acceptance.py --base http://127.0.0.1:18080
    python3 scripts/sdui-m9-acceptance.py --base http://127.0.0.1:18080 --restart-platform

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住）。
退出码 0 = 全部通过；1 = 有断言失败。

`--restart-platform` 会在离线检查之后调用本地重启脚本；脚本只停止命令行可确认属于
`com.zwbd.agentnexus.DbCrawlerV4Application` 的监听进程，遇到其他或无法识别的进程会拒绝操作；
随后启动模拟终端，验证定义版本、部署下发配置/token 与主视图快照跨进程保持。默认不执行平台重启。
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
import urllib.parse
import urllib.request

from sdui_acceptance_common import ensure_device_claimed

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")
PLATFORM_RESTART = os.path.join(REPO_ROOT, "scripts", "sdui-platform-restart.sh")
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))

DEFAULT_TENANT = "sdui-acceptance"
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
        host = urllib.parse.urlsplit(url).hostname
        if host in {"localhost", "127.0.0.1", "::1"}:
            response_context = DIRECT_OPENER.open(request, timeout=30)
        else:
            response_context = urllib.request.urlopen(request, timeout=30)
        with response_context as response:
            raw = response.read().decode("utf-8")
            return response.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as error:
        raw = error.read().decode("utf-8")
        try:
            return error.code, (json.loads(raw) if raw else {})
        except json.JSONDecodeError:
            return error.code, {"raw": raw}
    except (urllib.error.URLError, TimeoutError) as error:
        return 0, {"error": str(error)}


def wait_for(condition, timeout_s: float, interval_s: float = 0.25):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(interval_s)
    return None


class Terminal:
    def __init__(self, ws_url: str, device_id: str, log_path: str,
                 trigger: str | None = None):
        self.log_path = log_path
        self.handle = open(log_path, "w")
        command = [sys.executable, "-u", SIMULATOR, ws_url, "--device-id", device_id]
        if trigger:
            command.extend(["--trigger", trigger, "--trigger-after", "3"])
        self.process = subprocess.Popen(
            command,
            stdout=self.handle, stderr=subprocess.STDOUT,
        )

    def said(self, pattern: str) -> bool:
        self.handle.flush()
        try:
            with open(self.log_path, encoding="utf-8") as terminal_log:
                return re.search(pattern, terminal_log.read()) is not None
        except OSError:
            return False

    def received_business_config(self) -> dict | None:
        self.handle.flush()
        try:
            with open(self.log_path, encoding="utf-8") as terminal_log:
                lines = terminal_log.readlines()
        except OSError:
            return None
        for line in reversed(lines):
            if not line.startswith("← "):
                continue
            try:
                message = json.loads(line[2:])
            except json.JSONDecodeError:
                continue
            if message.get("name") == "business.scenes.replace":
                return message.get("body")
        return None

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

    首环节用请求型平台步骤 system.volume.set，验证部署成功后会真实向终端请求并等待 ACK。
    """
    return {
        "id": business_id,
        "name": "M9 可观测对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M9", "text": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "system.volume.set", "with": {"value": 50}},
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
                f"/api/v1/sdui/businesses/{BUSINESS_ID}/deployments",
                {"localDeviceId": device})


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float,
        restart_platform: bool = False) -> None:
    print(f"== M9 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    platform_ready = wait_for(
        lambda: http(base, "GET", "/api/v1/sdui/catalog")[0] == 200,
        timeout_s=30.0)
    if not check.add("平台就绪", platform_ready is True,
                     f"base={base}; 30 秒内 catalog 未返回 HTTP 200"):
        return

    # ── 1. 建定义并保存 ────────────────────────────────────────────────────
    status, body = http(base, "PUT",
                        f"/api/v1/sdui/businesses/{BUSINESS_ID}",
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
        claimed, claim_detail = ensure_device_claimed(
            lambda method, path, body=None: http(base, method, path, body),
            device, terminal.log_path, "M9 acceptance simulator")
        if not check.add("2a. 模拟终端已属于验收租户", claimed, claim_detail):
            return

        # ── 2b. 当前连接的传输诊断 HTTP 投影 ───────────────────────────────
        status, diagnostics_body = http(
            base, "GET", f"/api/v1/sdui/debug/{device}/transport/diagnostics")
        diagnostics = diagnostics_body.get("data") or {}
        counters = ("pendingRequests", "inFlightControl", "rejectedEnvelopes",
                    "droppedBinaryFrames", "droppedCanvasFrames")
        check.add("2b. 传输诊断 HTTP 返回当前设备连接与计数",
                  status == 200
                  and diagnostics.get("deviceId") == device
                  and diagnostics.get("online") is True
                  and diagnostics.get("counterWindow") == "current_connection"
                  and all(isinstance(diagnostics.get(key), int)
                          and diagnostics[key] >= 0 for key in counters),
                  f"HTTP {status} diagnostics={diagnostics}")

        # ── 3. 冻结（拿 deploymentId + initialRunId + credential）───────────
        status, freeze_body = freeze(base, device)
        frozen = freeze_body.get("data") or {}
        deployment_id = frozen.get("deploymentId") or frozen.get("id")
        initial_run_id = frozen.get("initialRunId")
        check.add("3. 定义冻结成功（deploymentId + 首环节激活记录 initialRunId）",
                  status == 200 and bool(deployment_id) and bool(initial_run_id),
                  f"HTTP {status} body={freeze_body}")
        if not deployment_id or not initial_run_id:
            return
        run_status, run_body = http(base, "GET", f"/api/v1/sdui/runs/{initial_run_id}")
        run_data = run_body.get("data") or {}
        check.add("3a. freeze 记录首环节待运行状态",
                  run_status == 200 and run_data.get("status") == "running"
                  and run_data.get("triggerSource") == "implicit@deploy",
                  f"HTTP {run_status} run={run_data}")

        # ── 5. 设备最近记录查询 ─────────────────────────────────────────────
        status, runs_body = http(base, "GET", f"/api/v1/sdui/devices/{device}/runs")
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
                                    f"/api/v1/sdui/devices/{device}/runs/by-invocation"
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
                                f"/api/v1/sdui/deployments/{deployment_id}/preflight")
        pre = pre_body.get("data") or {}
        pre_devices = pre.get("devices") or []
        local_pre = next((d for d in pre_devices if d.get("deviceId") == device), {})
        check.add("7. 部署前预检（在线）：willDeploy=true, blocked=0",
                  status == 200 and local_pre.get("willDeploy") is True
                  and pre.get("blocked") == 0,
                  f"HTTP {status} pre={pre}")

        # 两种模式都先真实安装一次，再验证连接恢复/进程重启时自动重投影。
        install_status, deploy_before_body = http(base, "POST",
                                                  f"/api/v1/sdui/deployments/{deployment_id}/install")
        deploy_before = deploy_before_body.get("data") or {}
        before_result = next((d for d in (deploy_before.get("devices") or [])
                              if d.get("deviceId") == device), {})
        status_status, deploy_status_body = http(
            base, "GET", f"/api/v1/sdui/deployments/{deployment_id}")
        before_status = (deploy_status_body.get("data") or {}).get("deviceStatuses") or {}
        before_device_status = before_status.get(device) or {}
        before_wire_config = wait_for(terminal.received_business_config, 5.0)
        _, before_view_body = http(base, "GET", f"/api/v1/sdui/debug/{device}/view/state")
        before_view = (before_view_body.get("data") or {}).get("primaryView")
        _, before_definition_body = http(
            base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}")
        before_definition = (before_definition_body.get("data") or {})
        before_version = before_definition.get("version")
        _, before_version_body = http(
            base, "GET",
            f"/api/v1/sdui/businesses/{BUSINESS_ID}/versions/{before_version}")
        before_frozen_definition = (before_version_body.get("data") or {}).get("definition")
        check.add("7b. 规则配置确实下发、视图与定义版本恢复基线可查",
                  install_status == 200 and status_status == 200
                  and before_result.get("status") == "ok"
                  and bool(before_wire_config) and "appliedConfig" not in before_device_status
                  and bool(before_view)
                  and isinstance(before_version, int) and bool(before_frozen_definition),
                  f"deploy={deploy_before}; configReceived={bool(before_wire_config)}; "
                  f"statusFields={list(before_device_status)}; definitionVersion={before_version}; view={before_view}")

        # Freeze only creates the implicit run; device-side actions can execute after install ACK.
        def initial_run_finished() -> dict | None:
            run_status, current_body = http(base, "GET", f"/api/v1/sdui/runs/{initial_run_id}")
            current = current_body.get("data") or {}
            return current if run_status == 200 and current.get("status") in ("passed", "failed") else None

        finished = wait_for(lambda: initial_run_finished(), 30)
        status, run_body = http(base, "GET", f"/api/v1/sdui/runs/{initial_run_id}")
        run_data = run_body.get("data") or {}
        summaries = run_data.get("stepSummaries") or run_data.get("steps") or []
        try:
            with open(terminal.log_path, encoding="utf-8") as log_file:
                terminal_log = log_file.read()
        except OSError:
            terminal_log = ""
        check.add("4. 本机安装成功后初始环节执行并收到设备 ACK",
                  install_status == 200
                  and before_result.get("status") == "ok"
                  and status == 200
                  and finished is not None
                  and run_data.get("deviceId") == device
                  and run_data.get("businessId") == BUSINESS_ID
                  and run_data.get("flowKey") == "initial"
                  and run_data.get("triggerSource") == "implicit@deploy"
                  and run_data.get("status") == "passed"
                  and any(item.get("action") == "system.volume.set" for item in summaries
                          if isinstance(item, dict))
                  and "✓ system.volume.set value=50" in terminal_log,
                  f"HTTP {status} run={run_data}; terminal observed volume ACK")

        # ── 8. 部署前阻塞提示（离线）────────────────────────────────────────
        terminal.close()
        offline = wait_for(lambda: not _online(base, device), 10.0)
        if check.add("8. 模拟终端已下线", offline is True,
                     f"online={_online(base, device)}"):
            status, pre_body2 = http(base, "GET",
                                     f"/api/v1/sdui/deployments/{deployment_id}/preflight")
            pre2 = pre_body2.get("data") or {}
            pre_devices2 = pre2.get("devices") or []
            local_pre2 = next((d for d in pre_devices2 if d.get("deviceId") == device), {})
            check.add("9. 部署前预检（离线）：blocked=1, blockingReason=device_offline",
                      status == 200 and pre2.get("blocked") == 1
                      and local_pre2.get("blockingReason") == "device_offline"
                      and local_pre2.get("willDeploy") is False,
                      f"HTTP {status} pre2={pre2}")

        platform_restarted = False
        resumed = False
        if restart_platform and offline is True:
            # 这是显式选择的破坏性本地操作：停止 PORT 上的平台进程并重启，不会默认执行。
            terminal.close()
            base_url = urllib.parse.urlparse(base)
            port = base_url.port or (443 if base_url.scheme == "https" else 8080)
            restart_env = os.environ.copy()
            restart_env["PORT"] = str(port)
            subprocess.run([PLATFORM_RESTART], cwd=REPO_ROOT, env=restart_env, check=True)
            platform_ready = wait_for(
                lambda: http(base, "GET", "/api/v1/sdui/catalog")[0] == 200,
                timeout_s=120.0)
            check.add("9. 平台进程重启后 API 恢复就绪", platform_ready is True,
                      f"base={base}; port={port}")
            if platform_ready:
                terminal = Terminal(ws, device, "/tmp/sdui-m9-terminal-platform-restart.log",
                                    trigger="button.pwr.short_press")
                ready = wait_for(lambda: _online(base, device), handshake_timeout)
                check.add("10. 平台重启后模拟终端重新握手并恢复在线", ready is True,
                          f"online={_online(base, device)}")
                platform_restarted = ready is True
                if ready:
                    resumed = True
                    after_wire_config = terminal.received_business_config()
                    check.add("11. 部署及实际下发配置跨重启保持（含原 token）",
                              after_wire_config == before_wire_config and bool(after_wire_config),
                              f"sameConfig={after_wire_config == before_wire_config}; "
                              f"hasConfig={bool(after_wire_config)}")

                    _, after_view_body = http(base, "GET", f"/api/v1/sdui/debug/{device}/view/state")
                    after_view = (after_view_body.get("data") or {}).get("primaryView")
                    check.add("12. 主视图内容与 sceneId 跨重启恢复一致",
                              after_view == before_view and bool(after_view),
                              f"before={before_view}; after={after_view}")

                    _, after_definition_body = http(
                        base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}")
                    after_definition = after_definition_body.get("data") or {}
                    _, after_version_body = http(
                        base, "GET",
                        f"/api/v1/sdui/businesses/{BUSINESS_ID}/versions/{before_version}")
                    after_frozen_definition = (after_version_body.get("data") or {}).get("definition")
                    check.add("13. 当前定义版本与冻结版本快照跨重启保持",
                              after_definition.get("version") == before_version
                              and after_frozen_definition == before_frozen_definition,
                              f"beforeVersion={before_version}; afterVersion={after_definition.get('version')}")

        # ── 9. 重连重投影：上线 → 部署 → 主视图快照生效 ────────────────────
        if not resumed:
            terminal = Terminal(ws, device, "/tmp/sdui-m9-terminal-reconnect.log",
                                trigger="button.pwr.short_press")
            ready = wait_for(lambda: _online(base, device), handshake_timeout)
        else:
            ready = platform_restarted
        if check.add("模拟终端重新上线或平台重启后保持在线", ready is True,
                     f"online={_online(base, device)}"):
            # 必须由断线/重启自动重投影，不能再调用手工 install 来掩盖恢复缺陷。
            _, view_body = http(base, "GET", f"/api/v1/sdui/debug/{device}/view/state")
            view = (view_body.get("data") or {}).get("primaryView") or {}
            check.add("12. 主视图内容与 sceneId 经自动重投影恢复一致",
                      bool(view.get("sceneId")) and view == before_view,
                      f"primaryView={view}")

            # 模拟器收到恢复后的绑定才会触发；这走真实设备上报/token/续接链，不走调试旁路。
            def completed_trigger_run():
                _, resumed_body = http(base, "GET", f"/api/v1/sdui/devices/{device}/runs")
                runs = (resumed_body.get("data") or {}).get("runs") or []
                return next((entry for entry in runs
                             if entry.get("deploymentId") == deployment_id
                             and entry.get("flowKey") == "blink"
                             and entry.get("triggerSource") == "button.pwr.short_press"
                             and entry.get("completedAt")), None)

            restored_run = wait_for(completed_trigger_run, timeout_s=20.0)
            check.add("自动重投影后终端上报续接冻结环节并完成",
                      restored_run is not None,
                      f"run={restored_run}; terminalLog={terminal.log_path}")

            with open(terminal.log_path, encoding="utf-8") as terminal_log:
                reconnect_log = terminal_log.read()
            check.add("模拟终端收到规则并发出真实交互上报",
                      "* trigger button.pwr.short_press" in reconnect_log
                      and '"name":"platform.interaction"' in reconnect_log,
                      f"terminalLog={terminal.log_path}")

            _, runs_body2 = http(base, "GET", f"/api/v1/sdui/devices/{device}/runs")
            runs2 = (runs_body2.get("data") or {}).get("runs") or []
            terminal_runs = [r for r in runs2 if r.get("flowKey") == "blink"
                             and r.get("completedAt")]
            check.add("设备最近记录含终态执行记录（completedAt 非空）",
                      len(terminal_runs) >= 1,
                      f"runs2={runs2}")

    finally:
        terminal.close()

def main() -> int:
    parser = argparse.ArgumentParser(description="M9 执行记录与可观测验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--ws", default=None,
                        help="WebSocket URL (defaults to the host and port from --base)")
    parser.add_argument("--device", default="LCD085-SIM-001")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    parser.add_argument("--restart-platform", action="store_true",
                        help="停止 PORT 对应的平台进程并重启（本地破坏性操作），验收数据跨进程恢复")
    args = parser.parse_args()

    check = Check()
    ws = args.ws or re.sub(r"^http", "ws", args.base.rstrip("/")) + "/ws/sdui/v2"
    run(args.base, ws, args.device, check, args.handshake_timeout, args.restart_platform)
    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)
    return 1 if check.failed else 0


if __name__ == "__main__":
    sys.exit(main())
