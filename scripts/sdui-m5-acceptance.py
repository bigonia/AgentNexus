#!/usr/bin/env python3
"""LCD_085 M5 验收对拍：编译与下发（环节 → scenes + 下沉判定）

M5 的验收标准（《交付台账》§6.6）有三条：

    · 单设备配置可下发并被终端接受
    · 每个未下沉步骤能回答"为什么不下沉"
    · 编译错误机器可读且可定位

前两条靠 `compile` 端点对拍：它把"切分"这件事在部署前暴露出来——
哪些步骤下沉成终端本地响应（scenes）、哪些留平台（platformSteps，每条带 reason）、
哪些被编译期显式拒绝（action_not_sinkable）。第三条靠一条坏定义验证。

链路：

    建定义（覆盖：纯本地闭环 / 平台步骤截断 / ui.show / 参数引用 / 不可下沉动作 / 首环节）
      → 模拟终端连上（拿能力 Schema）
      → compile：scenes 数量 = 带规则的环节数；本地响应序列正确；reason 可读
      → 坏定义：不可下沉动作 → action_not_sinkable，能定位到 flows[..].steps[..]
      → freeze：单设备定义能冻结（编译产物固化进冻结计划）

用法：

    python3 scripts/sdui-m5-acceptance.py --base http://127.0.0.1:18080

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住）。
退出码 0 = 全部通过；1 = 有断言失败。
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

from sdui_acceptance_common import ensure_device_claimed

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "sdui-acceptance"
BUSINESS_ID = "biz_m5_acceptance"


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
    """一份把 M5 的下沉判定全部形态覆盖的定义。

    环节：
    · `initial` —— 首环节（无 entry），由平台部署时激活，**不产生 scene**；
    · `blink`   —— 设备触发器，纯本地闭环（feedback.rgb.off），无平台步骤 → 1 个 scene、无 report；
    · `record`  —— 设备触发器，audio.record.stop + platform.callback + ai.stt → 截断，本地 stop 下沉 + 补 report；
    · `say`     —— 外部触发器，ui.show（平台）+ feedback.rgb.set（对端，跨设备）→ 留平台；
    """
    return {
        "id": business_id,
        "name": "M5 编译对拍",
        "devices": {"local": {}, "target": {}},
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M5", "text": "待机"}},
            {"key": "peer_main", "owner": "target", "template": "metrics_section",
             "fields": {"title": "对端", "items": [
                 {"label": "A", "value": "1"}, {"label": "B", "value": "2"}]}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "feedback.rgb.off"},
            ]},
            {"key": "blink",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
            {"key": "record",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.long_press"},
             "steps": [
                 {"target": "local", "action": "audio.record.stop",
                  "produces": {"audio": "@capture.audio"}},
                 {"action": "platform.callback"},
                 {"action": "ai.stt", "with": {"audio": "@capture.audio"},
                  "produces": {"text": "@capture.text"}},
             ]},
            {"key": "say",
             "entry": {"kind": "external", "name": "say", "values": {"value": "text"}},
             "steps": [
                 {"target": "local", "action": "ui.show", "ui": "local_main",
                  "bind": {"value": "@say.value"}},
                 {"target": "target", "action": "feedback.rgb.set",
                  "with": {"r": 255}},
             ]},
        ],
        "mirror": False,
    }


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M5 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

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
    terminal = Terminal(ws, device, "/tmp/sdui-m5-terminal.log")
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("2. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return
        claimed, claim_detail = ensure_device_claimed(
            lambda method, path, body=None: http(base, method, path, body),
            device, terminal.log_path, "M5 acceptance simulator")
        if not check.add("2a. 模拟终端已属于验收租户", claimed, claim_detail):
            return

        # ── 3. 编译本机 ─────────────────────────────────────────────────────
        status, body = http(base, "GET",
                            f"/api/v1/sdui/businesses/{BUSINESS_ID}/diagnostics/compile",
                            None)
        # 注意：compile 端点带 query deviceId/role，这里用 GET + query
        # （urllib 的 GET 不带 body，改用 query 传参）
        status, body = http(base, "GET",
                            f"/api/v1/sdui/businesses/{BUSINESS_ID}/diagnostics/compile"
                            f"?deviceId={device}&role=local")
        data = body.get("data") or {}
        check.add("3. 编译拿到能力 Schema（schemaSynced=true）",
                  status == 200 and data.get("schemaSynced") is True,
                  f"HTTP {status} body={body}")

        scenes = data.get("scenes") or []
        scene_by_name = {s["name"]: s for s in scenes}
        check.add("4. scenes 数量 = 带规则的环节数（blink/record/say = 3，首环节不占）",
                  len(scenes) == 3 and set(scene_by_name) == {"blink", "record", "say"},
                  f"scenes={list(scene_by_name)}")

        # blink：纯本地闭环，无平台步骤 → 无 report
        blink = scene_by_name.get("blink", {})
        blink_bindings = blink.get("bindings") or []
        check.add("5. blink 环节：交互点绑定、纯本地闭环（无 report）",
                  blink_bindings and blink_bindings[0].get("trigger") == "button.pwr.short_press"
                  and blink_bindings[0].get("responses", [{}])[0].get("action") == "feedback.rgb.off",
                  f"blink={blink}")

        # record：stop 下沉 + platform.callback 截断 → stop + report
        record = scene_by_name.get("record", {})
        record_bindings = record.get("bindings") or []
        record_responses = record_bindings[0].get("responses") if record_bindings else []
        check.add("6. record 环节：audio.record.stop 下沉，截断后补 platform.interaction.report",
                  record_responses
                  and record_responses[0].get("action") == "audio.record.stop"
                  and record_responses[-1].get("action") == "interaction.report",
                  f"record responses={record_responses}")

        # platformSteps：record 的 ai.stt 留平台，reason 可读
        steps = data.get("platformSteps") or []
        stt_step = next((s for s in steps
                         if s.get("flowKey") == "record" and s.get("action") == "ai.stt"), None)
        check.add("7. 平台步骤 ai.stt 留平台，且 reason 说明为什么不下沉",
                  stt_step is not None and stt_step.get("kind") == "platform"
                  and "平台步骤" in (stt_step.get("reason") or ""),
                  f"stt_step={stt_step}")

        # ui.show 留平台
        ui_step = next((s for s in steps
                        if s.get("flowKey") == "say" and s.get("action") == "ui.show"), None)
        check.add("8. ui.show 留平台（屏幕下发运行时执行），reason 说明",
                  ui_step is not None and "主视图" in (ui_step.get("reason") or ""),
                  f"ui_step={ui_step}")

        # ── 4. 参数引用 → 平台步骤 ──────────────────────────────────────────
        ref_def = definition(BUSINESS_ID + "_ref")
        ref_def["flows"] = [
            {"key": "refuse",
             "entry": {"kind": "external", "name": "refuse", "values": {"v": "text"}},
             "steps": [{"target": "local", "action": "feedback.rgb.set",
                        "with": {"r": "@refuse.v"}}]},
        ]
        http(base, "PUT",
             f"/api/v1/sdui/businesses/{BUSINESS_ID}_ref", ref_def)
        _, ref_body = http(base, "GET",
                           f"/api/v1/sdui/businesses/{BUSINESS_ID}_ref/diagnostics/compile"
                           f"?deviceId={device}&role=local")
        ref_steps = (ref_body.get("data") or {}).get("platformSteps") or []
        ref_step = next((s for s in ref_steps if s.get("flowKey") == "refuse"), None)
        check.add("9. 参数含 @引用 → 留平台（依赖本次交互值）",
                  ref_step is not None and "引用" in (ref_step.get("reason") or ""),
                  f"ref_steps={ref_steps}")

        # ── 5. 不可下沉动作 → 编译期拒绝 ────────────────────────────────────
        bad = definition(BUSINESS_ID + "_bad")
        bad["devices"] = {"local": {}}
        bad["flows"] = [
            {"key": "play",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "audio.play"}]},
        ]
        http(base, "PUT",
             f"/api/v1/sdui/businesses/{BUSINESS_ID}_bad", bad)
        _, bad_body = http(base, "GET",
                           f"/api/v1/sdui/businesses/{BUSINESS_ID}_bad/diagnostics/compile"
                           f"?deviceId={device}&role=local")
        bad_problems = (bad_body.get("data") or {}).get("problems") or []
        bad_code = next((p.get("code") for p in bad_problems), None)
        check.add("10. audio.play（usableIn=request）→ 编译期拒绝 action_not_sinkable",
                  bad_code == "action_not_sinkable",
                  f"problems={bad_problems}")
        check.add("11. 拒绝能定位到 flows[play].steps[0]",
                  any(p.get("location") == "flows[play].steps[0]" for p in bad_problems),
                  f"problems={bad_problems}")

        # ── 6. 冻结：单设备定义能冻结（编译产物固化进冻结计划）─────────────
        single = definition(BUSINESS_ID + "_single")
        single["devices"] = {"local": {}}
        # 只保留本机 UI，去掉 target 归属的 peer_main（否则报 target_not_declared）
        single["uis"] = [u for u in single["uis"] if u.get("owner") != "target"]
        single["flows"] = [
            {"key": "blink",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
        ]
        http(base, "PUT",
             f"/api/v1/sdui/businesses/{BUSINESS_ID}_single", single)
        status, freeze_body = http(base, "POST",
                                   f"/api/v1/sdui/businesses/{BUSINESS_ID}_single/deployments",
                                   {"localDeviceId": device})
        frozen = freeze_body.get("data") or {}
        check.add("12. 单设备定义能冻结（含编译产物固化）",
                  status == 200 and bool(frozen.get("deploymentId")),
                  f"HTTP {status} body={freeze_body}")
    finally:
        terminal.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M5 编译与下发验收对拍")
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
