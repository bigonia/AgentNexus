#!/usr/bin/env python3
"""LCD_085 M3 验收对拍：界面资源与屏幕声明

M3 的验收标准（《交付台账》§6.4）里有两条是**性质**而不是动作，所以它们平时不可观测：

    · 同一界面被多处引用只存一份、改一处即生效
    · "沿用当前"在离线 / 重启后可继续下发

第一条：配置里只有一个 `key`，光看配置文件看不出它被谁用了——"只有一个副本"这句话没有反例可指。
本脚本把**引用面**查出来（`referencedBy` / `orphans`），性质才变成可以逐条核对的事实。

第二条：拆成两个**分别可失败**的观测点——"快照在不在"（落库事实，离线时也必须为真）
与"推得出去吗"（下发事实，离线时**必须为假且不排队**，R17）。合成一个 boolean
就永远分不清"没配界面"和"设备不在线"。

链路：

    建定义（两个界面 + 五个环节覆盖 switch / reuse / none）
      → 查界面资源引用面（初始界面 = 第一个 / 默认本机归属 / 孤儿界面）
      → 查每个环节的屏幕声明（沿用当前 / 切到某界面 / 纯平台无界面）
      → 坏定义：模板不存在、ui.show 指向不存在的界面 → 逐条报出问题
      → 模拟终端连上 → 下发一次主视图（制造快照）
      → 断开终端 → **按快照接着推**：快照在、但推不出去（离线不排队）
      → 重新连上 → 无已生效业务时恢复设备默认页，且终端确实收到默认页

用法：

    python3 scripts/sdui-m3-acceptance.py --base http://127.0.0.1:18080
    python3 scripts/sdui-m3-acceptance.py --ws ws://127.0.0.1:18080/ws/sdui/v2

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住，否则本机会随机绑定）。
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
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "sdui-acceptance"
BUSINESS_ID = "biz_m3_acceptance"


class Check:
    """一条断言。失败只记录，不中断——一次跑完能拿到全部结论。"""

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


def _claim_code(log_path: str) -> str | None:
    try:
        with open(log_path, encoding="utf-8") as terminal_log:
            lines = terminal_log.readlines()
    except OSError:
        return None
    for line in lines:
        if not line.startswith("← "):
            continue
        try:
            message = json.loads(line[2:])
        except json.JSONDecodeError:
            continue
        body = message.get("body") or {}
        if body.get("sectionId") != "claim_code_screen":
            continue
        text = ((body.get("fields") or {}).get("text") or "")
        match = re.match(r"([A-Z0-9]{3})\s+([A-Z0-9]{3})", text)
        if match:
            return "".join(match.groups())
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

    def close(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
        self.handle.close()


def definition(business_id: str) -> dict:
    """一份把"屏幕声明"三种形态全覆盖的定义。

    界面：
    · `local_main` —— 被 initial / press / say **三个环节**引用（"多处引用只存一份"的证据）；
    · `spare`      —— 没人引用（孤儿，编辑器资源抽屉要能看见）。

    环节：
    · `initial` —— 首环节，第一步就是 `ui.show local_main`            → switch
    · `press`   —— 设备触发器挂在 `local_main`                        → switch（取 entry.ui）
    · `say`     —— 外部触发器，步骤里 `ui.show local_main`            → switch，且带 bind
    · `quiet`   —— 纯平台环节（只有平台动作，无设备步骤）              → none
    · `reuse`   —— 有设备步骤但没有任何屏幕声明                        → reuse（沿用当前）

    归属**都不写**：单设备形态下省略即默认本机（§7），这正是要验证的一条。
    """
    return {
        "id": business_id,
        "name": "M3 屏幕声明对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "template": "text_section",
             "fields": {"title": "M3", "text": "待机"}},
            {"key": "spare", "template": "status_section",
             "fields": {"title": "没人引用我"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "ui.show", "ui": "local_main"},
            ]},
            {"key": "press",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
            {"key": "say",
             "entry": {"kind": "external", "name": "say", "values": {"value": "text"}},
             "steps": [
                 {"target": "local", "action": "ui.show", "ui": "local_main",
                  "bind": {"text": "@say.value"}},
             ]},
            {"key": "quiet",
             "entry": {"kind": "external", "name": "quiet", "values": {}},
             "steps": [{"action": "ai.tts", "with": {"text": "只说不显示"}}]},
            {"key": "reuse",
             "entry": {"kind": "external", "name": "reuse", "values": {}},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
        ],
        "mirror": False,
    }


def save(base: str, definition_body: dict) -> tuple[int, dict]:
    return http(base, "PUT",
                f"/api/v1/sdui/businesses/{definition_body['id']}", definition_body)


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M3 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, _ = http(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 界面资源目录 ────────────────────────────────────────────────────
    status, body = save(base, definition(BUSINESS_ID))
    if not check.add("1. 定义（两个界面 + 五个环节）保存成功",
                     status == 200 and body.get("code") == 20000, f"HTTP {status} body={body}"):
        return

    status, body = http(base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}/diagnostics/uis")
    uis = (body.get("data") or {})
    uis_by_key = {item["key"]: item for item in (uis.get("uis") or [])}
    check.add("2. 界面资源目录可查询，且两个界面各只有一份",
              status == 200 and len(uis_by_key) == 2, f"HTTP {status} body={body}")
    check.add("3. 初始界面就是配置里的第一个（不是单独标记的字段）",
              uis.get("initialUi") == "local_main", f"initialUi={uis.get('initialUi')}")
    check.add("4. 省略 owner 时默认本机",
              uis_by_key.get("local_main", {}).get("owner") == "local",
              f"owner={uis_by_key.get('local_main', {}).get('owner')}")
    check.add("5. 被三个环节引用的界面**只有一份**，且引用面可查",
              sorted(uis_by_key.get("local_main", {}).get("referencedBy") or [])
              == ["initial", "press", "say"],
              f"referencedBy={uis_by_key.get('local_main', {}).get('referencedBy')}")
    check.add("6. 没人引用的界面被如实列出（孤儿，不是被悄悄丢掉）",
              uis.get("orphans") == ["spare"], f"orphans={uis.get('orphans')}")

    # ── 2. 屏幕声明 ────────────────────────────────────────────────────────
    status, body = http(base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}/diagnostics/screens")
    screens = {item["flowKey"]: item for item in ((body.get("data") or {}).get("screens") or [])}
    check.add("7. 五个环节的屏幕声明都被算出来了",
              status == 200 and set(screens) == {"initial", "press", "say", "quiet", "reuse"},
              f"HTTP {status} screens={list(screens)}")
    check.add("8. 首环节的第一步是 ui.show → switch（外部触发型的入口屏幕取第一个 ui.show）",
              screens.get("initial", {}).get("kind") == "switch"
              and screens.get("initial", {}).get("ui") == "local_main",
              f"initial={screens.get('initial')}")
    check.add("9. 设备触发器的屏幕就是它挂着的那个界面 → switch",
              screens.get("press", {}).get("kind") == "switch"
              and screens.get("press", {}).get("ui") == "local_main",
              f"press={screens.get('press')}")
    check.add("10. 纯平台环节 → none（不动屏幕，而不是“沿用”）",
              screens.get("quiet", {}).get("kind") == "none"
              and screens.get("quiet", {}).get("touchesScreen") is False,
              f"quiet={screens.get('quiet')}")
    check.add("11. 有设备步骤但没声明屏幕 → reuse（沿用当前）",
              screens.get("reuse", {}).get("kind") == "reuse"
              and screens.get("reuse", {}).get("ui") is None,
              f"reuse={screens.get('reuse')}")
    check.add("12. 沿用当前与纯平台环节都能以“碰屏幕”区分开（reuse 要重推、none 不要）",
              screens.get("reuse", {}).get("touchesScreen") is True
              and screens.get("quiet", {}).get("touchesScreen") is False,
              f"reuse={screens.get('reuse')} quiet={screens.get('quiet')}")

    # ── 3. 坏定义逐条报出问题 ──────────────────────────────────────────────
    bad = definition(BUSINESS_ID + "_bad")
    bad["uis"] = [dict(bad["uis"][0], template="nope_section"), bad["uis"][1]]
    bad["flows"] = list(bad["flows"]) + [
        {"key": "ghost", "entry": {"kind": "external", "name": "ghost", "values": {}},
         "steps": [{"target": "local", "action": "ui.show", "ui": "not_there"}]},
    ]
    save(base, bad)
    _, uis_bad = http(base, "GET",
                      f"/api/v1/sdui/businesses/{BUSINESS_ID}_bad/diagnostics/uis")
    _, screens_bad = http(base, "GET",
                          f"/api/v1/sdui/businesses/{BUSINESS_ID}_bad/diagnostics/screens")
    template_problems = (uis_bad.get("data") or {}).get("problems") or []
    ui_problems = (screens_bad.get("data") or {}).get("problems") or []
    check.add("13. 模板不在平台 Section 类型目录里 → 报出（位置 + 可选集合可读）",
              any("nope_section" in p for p in template_problems), f"problems={template_problems}")
    check.add("14. ui.show 指向不存在的界面 → 报出，且**不降级成“沿用当前”**",
              any("not_there" in p for p in ui_problems)
              and next((s for s in (screens_bad.get("data") or {}).get("screens", [])
                        if s["flowKey"] == "ghost"), {}).get("kind") == "switch",
              f"problems={ui_problems} screens={(screens_bad.get('data') or {}).get('screens')}")

    # ── 4. 接着推：离线不下发、不排队，但快照还在 ──────────────────────────
    terminal = Terminal(ws, device, "/tmp/sdui-m3-terminal.log")
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("15. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return

        owned_status, owned_body = http(base, "GET", f"/api/v1/sdui/devices/{device}")
        if owned_status == 200 and (owned_body.get("data") or {}).get("registrationStatus") == "CLAIMED":
            claim_status, claim_body, code = 200, {"code": 20000}, "already-claimed"
        else:
            code = wait_for(lambda: _claim_code(terminal.log_path), 5.0)
            claim_status, claim_body = http(
                base, "POST", f"/api/v1/sdui/devices/{device}/claim",
                {"claimCode": code, "deviceName": "M3 acceptance simulator"}) if code else (0, {})
        check.add("15a. 新设备通过认领码绑定到验收租户",
                  claim_status == 200 and claim_body.get("code") == 20000,
                  f"HTTP {claim_status} claimCodeReceived={bool(code)} body={claim_body}")

        status, body = http(base, "POST", f"/api/v1/sdui/debug/{device}/view",
                            {"mode": "section", "section": {
                                "sectionId": "m3-main",
                                "sectionType": "text_section",
                                "fields": {"title": "M3", "text": "待机"},
                            }})
        check.add("16. 下发一次主视图（制造平台侧快照）",
                  status == 200 and (body.get("data") or {}).get("ok") is True,
                  f"HTTP {status} body={body}")

        terminal.close()
        offline = wait_for(lambda: _online(base, device) is False, 15.0)
        check.add("17. 终端已断开", offline is True, f"online={_online(base, device)}")

        status, body = http(base, "POST", f"/api/v1/sdui/debug/{device}/view/republish")
        data = body.get("data") or {}
        check.add("18. 离线时按快照接着推：**快照在**（落库事实不受离线影响）",
                  status == 200 and data.get("hasSnapshot") is True,
                  f"HTTP {status} body={body}")
        check.add("19. 离线时按快照接着推：**推不出去且不排队**（R17）",
                  data.get("published") is False and data.get("error") == "not_connected",
                  f"HTTP {status} body={body}")
    finally:
        terminal.close()

    # ── 5. 重新连上后恢复设备默认页（无生效业务时优先于调试快照） ───────────
    second = Terminal(ws, device, "/tmp/sdui-m3-terminal-2.log")
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("20. 终端重新连上", ready is True, f"online={_online(base, device)}"):
            return

        status, body = http(base, "POST", f"/api/v1/sdui/debug/{device}/view/republish")
        data = body.get("data") or {}
        check.add("21. 重新连上后按快照接着推成功",
                  status == 200 and data.get("published") is True,
                  f"HTTP {status} body={body}")
        check.add("22. 无生效业务时重连恢复默认页快照",
                  data.get("hasSnapshot") is True, f"body={body}")

        saw = wait_for(lambda: second.said(r'"sectionId":\s*"device_default"'), 10.0)
        check.add("23. 终端收到设备默认页（L3：无业务重连的实际下行）",
                  saw is True, f"终端日志：{_tail('/tmp/sdui-m3-terminal-2.log')}")
    finally:
        second.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def _tail(path: str) -> str:
    try:
        with open(path, "r") as fh:
            return "".join(fh.readlines()[-6:])
    except OSError:
        return "<无日志>"


def main() -> int:
    parser = argparse.ArgumentParser(description="M3 界面资源与屏幕声明验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--ws", default="ws://127.0.0.1:18080/ws/sdui/v2")
    # M3 asserts the no-active-business reconnect path. Keep its simulator
    # device isolated from M2/M8's deployment fixture when acceptance scripts
    # are run against one shared disposable database.
    parser.add_argument("--device", default="LCD085-M3-SIM-001")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    args = parser.parse_args()

    check = Check()
    run(args.base, args.ws, args.device, check, args.handshake_timeout)
    return 1 if check.failed else 0


if __name__ == "__main__":
    sys.exit(main())
