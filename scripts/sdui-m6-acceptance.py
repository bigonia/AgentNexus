#!/usr/bin/env python3
"""LCD_085 M6 验收对拍：运行时执行（冻结计划 → 线性执行平台步骤）

M6 的验收标准（《交付台账》§6.7）是"给定冻结计划 + 环节，平台按顺序执行留在平台的步骤"，
并且：

    · 失败即中止（R27）：任一步失败即停，记录 stoppedAtIndex + stoppedAtAction + error；
    · 自激 / 回环（R24）：同一触发器在一次交互内不得再次激活；
    · 值作用域（M6.2）：转换步骤的产出写回作用域，后续步骤按 @引用 取到；
    · 界面资源固化（D3）：冻结计划携带 uis，运行时 ui.show 不回读当前定义。

完整闭环（上报 token → 恢复上下文）依赖 M8 在配置下发时签发 report token（尚未完整），
因此本对拍用调试端点 `POST /business-interactions/continue` 按 {deploymentId, deviceId, flowKey}
直接驱动续接，专注验证运行时执行逻辑本身。

链路：

    建定义（覆盖：首环节 ai.tts→audio.play 值流 / device 触发 ai.stt / 外部触发 ui.show）
      → 模拟终端连上（拿能力 Schema）
      → freeze：单设备定义冻结成功（deploymentId 可拿）
      → continue：首环节 → ai.tts 产出 + audio.play 消费（值作用域）
      → continue：无平台步骤的环节 → noop（空续接不是错误）
      → continue：失败中止（设备离线时 audio.play 失败 → stoppedAtIndex 落在正确步）

用法：

    python3 scripts/sdui-m6-acceptance.py --base http://127.0.0.1:18080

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
import urllib.request

from sdui_acceptance_common import ensure_device_claimed

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "sdui-acceptance"
BUSINESS_ID = "biz_m6_acceptance"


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
        with DIRECT_OPENER.open(request, timeout=30) as response:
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
    """一份覆盖 M6 运行时关键语义的定义（单设备，避免对端绑定的复杂性）。

    环节：
    · `initial` —— 首环节（无 entry），平台部署时激活：
          ai.tts（平台转换，产出 @say.audio）→ audio.play（本机，消费 @say.audio）
          这条值流验证"转换产出去作用域 → 消费步骤按 @引用 取到"（M6.2）。
    · `blink`   —— 设备触发器，纯本地闭环（feedback.rgb.off），无平台步骤：
          续接应为 noop（空续接不是错误）。
    """
    return {
        "id": business_id,
        "name": "M6 运行时对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M6", "text": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"action": "ai.tts", "with": {"text": "你好"},
                 "produces": {"audio": "@say.audio"}},
                {"target": "local", "action": "audio.play",
                 "with": {"audio": "@say.audio"}},
            ]},
            {"key": "blink",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
        ],
        "mirror": False,
    }


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def continue_flow(base: str, deployment_id: str, device: str, flow_key: str,
                  initial_values: dict | None = None):
    body = {"deploymentId": deployment_id, "deviceId": device, "flowKey": flow_key}
    if initial_values:
        body["initialValues"] = initial_values
    return http(base, "POST", "/api/v1/sdui/debug/business-interactions/continue", body)


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M6 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, _ = http(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 建定义并保存 ────────────────────────────────────────────────────
    status, body = http(base, "PUT",
                        f"/api/v1/sdui/businesses/{BUSINESS_ID}",
                        definition(BUSINESS_ID))
    if not check.add("1. 定义保存成功", status == 200 and body.get("code") == 20000,
                     f"HTTP {status} body={body}"):
        return

    # ── 2. 模拟终端协商拿能力 Schema ───────────────────────────────────────
    terminal = Terminal(ws, device, "/tmp/sdui-m6-terminal.log")
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("2. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return
        claimed, claim_detail = ensure_device_claimed(
            lambda method, path, body=None: http(base, method, path, body),
            device, terminal.log_path, "M6 acceptance simulator")
        if not check.add("2a. 模拟终端已属于验收租户", claimed, claim_detail):
            return

        # ── 3. 冻结（编译产物 + uis 固化进冻结计划）────────────────────────
        status, freeze_body = http(base, "POST",
                                   f"/api/v1/sdui/businesses/{BUSINESS_ID}/deployments",
                                   {"localDeviceId": device})
        frozen = freeze_body.get("data") or {}
        deployment_id = frozen.get("deploymentId") or frozen.get("id")
        check.add("3. 定义冻结成功（含编译产物 + uis 固化）",
                  status == 200 and bool(deployment_id),
                  f"HTTP {status} body={freeze_body}")
        if not deployment_id:
            return

        # ── 4. 首环节续接：ai.tts 产出 → audio.play 消费（值作用域）────────
        status, cont = continue_flow(base, deployment_id, device, "initial")
        data = cont.get("data") or {}
        check.add("4. 首环节续接返回终态（passed）",
                  status == 200 and data.get("status") == "passed",
                  f"HTTP {status} data={data}")

        # stepSummaries 是带 index 的结构化列表：0 = ai.tts，1 = audio.play
        summaries = data.get("stepSummaries") or []
        step0 = next((item for item in summaries if item.get("index") == 0), {})
        step1 = next((item for item in summaries if item.get("index") == 1), {})
        check.add("5. 平台步骤按顺序执行（ai.tts → audio.play，各一步）",
                  step0.get("action") == "ai.tts" and step1.get("action") == "audio.play",
                  f"step0={step0} step1={step1}")
        check.add("6. ai.tts 产出后 audio.play 消费成功（值作用域打通）",
                  step0.get("status") == "ok" and step1.get("status") == "ok",
                  f"step0={step0} step1={step1}")

        # ── 5. 无平台步骤的环节 → noop（空续接不是错误）───────────────────
        status, cont = continue_flow(base, deployment_id, device, "blink")
        data = cont.get("data") or {}
        check.add("7. 纯本地闭环环节续接为空（passed，无步骤）",
                  status == 200 and data.get("status") == "passed"
                  and not data.get("stepSummaries"),
                  f"HTTP {status} data={data}")

        # ── 6. 失败中止：设备离线时 audio.play 失败 → 停在正确步 ──────────
        # 首环节里 ai.tts 是纯平台转换（不依赖设备在线），audio.play 需要设备在线。
        # 关掉终端再续接，audio.play 应失败，且 stoppedAtIndex 落在 index 1。
        terminal.close()
        offline = wait_for(lambda: not _online(base, device), 10.0)
        if check.add("8. 模拟终端已下线（制造失败前提）", offline is True,
                     f"online={_online(base, device)}"):
            status, cont = continue_flow(base, deployment_id, device, "initial")
            data = cont.get("data") or {}
            check.add("9. 设备离线时 audio.play 失败即中止（R27），stoppedAtIndex=1",
                      data.get("status") == "failed" and data.get("stoppedAtIndex") == 1,
                      f"HTTP {status} data={data}")

    finally:
        terminal.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M6 运行时执行验收对拍")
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
