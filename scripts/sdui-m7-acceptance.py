#!/usr/bin/env python3
"""LCD_085 M7 验收对拍：能力与契约（终端 Schema 投影 + 平台内置登记 + provider 装配）

M7 的验收标准（《交付台账》§6.8）：

    · 目录项与设备能力一致，不存在"能配不能跑"；
    · 不接任何外部服务也能跑通"录音 → 转写 → 显示"（平台内置 STT / TTS 开箱可用）；
    · 同一模型不改即可切换 provider。

本对拍验证三条的可观测面：

    1. 能力目录 = 终端 Schema 投影 ∪ 平台内置登记，每个动作带来源（terminal / platform / external），
       来源不进配置（目录里带 source 字段，但校验与目录本身不因来源分支）；
    2. 平台内置 ai.stt / ai.tts 的值契约（in / out）与业务模型 §5.5 逐字一致；
    3. provider 装配概览可查（当前实现类名可观测，切换 provider 时这里会变）。

链路：

    平台就绪 → 模拟终端协商拿能力 Schema
      → GET /api/v1/sdui/actions/catalog（带 deviceId）：终端动作（来源=terminal）+ 平台动作（来源=platform）
      → 终端动作的值契约 in/out 为空（终端 Schema 只声明动作名，不含参数契约）
      → ai.stt / ai.tts 契约：in/out 与 §5.5 一致，role=converter，idempotent=true
      → GET /api/v1/sdui/actions/catalog（不带 deviceId）：只剩平台内置动作
      → GET /api/v1/sdui/actions/providers：provider 装配概览（ai.tts / ai.stt 的实现类名可观测）

用法：

    python3 scripts/sdui-m7-acceptance.py --base http://127.0.0.1:18080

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

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "sdui-acceptance"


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


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def _data(payload: dict) -> dict:
    return payload.get("data") or {}


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M7 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, _ = http(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 模拟终端协商拿能力 Schema ───────────────────────────────────────
    terminal = subprocess.Popen(
        [sys.executable, "-u", SIMULATOR, ws, "--device-id", device],
        stdout=open("/tmp/sdui-m7-terminal.log", "w"), stderr=subprocess.STDOUT,
    )
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("1. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return

        # ── 2. 目录 = 终端投影 ∪ 平台内置，来源可区分 ──────────────────────
        status, payload = http(base, "GET",
                               f"/api/v1/sdui/actions/catalog?deviceId={device}")
        data = _data(payload)
        actions = {a.get("action"): a for a in data.get("actions", [])}
        check.add("2. 目录可查询（带 deviceId）", status == 200 and data.get("schemaSynced") is True,
                  f"HTTP {status} schemaSynced={data.get('schemaSynced')}")

        check.add("3. 平台内置动作 ai.stt 出现在目录，来源=platform",
                  actions.get("ai.stt", {}).get("source") == "platform",
                  f"ai.stt={actions.get('ai.stt')}")
        check.add("4. 平台内置动作 ai.tts 出现在目录，来源=platform",
                  actions.get("ai.tts", {}).get("source") == "platform",
                  f"ai.tts={actions.get('ai.tts')}")

        # 终端动作：模拟器声明的动作名（feedback.rgb.set 等）应以来源=terminal 投影进来
        terminal_actions = [a for a in actions.values() if a.get("source") == "terminal"]
        check.add("5. 终端 Schema 动作被投影进目录，来源=terminal",
                  len(terminal_actions) > 0,
                  f"terminal 动作数={len(terminal_actions)}")

        # ── 3. 平台内置动作的值契约（M7.1）──
        stt = actions.get("ai.stt", {})
        tts = actions.get("ai.tts", {})
        check.add("6. ai.stt 契约：in.audio=audio, out.text=text, role=converter",
                  stt.get("role") == "converter"
                  and stt.get("in", {}).get("audio") == "audio"
                  and stt.get("out", {}).get("text") == "text",
                  f"ai.stt={stt}")
        check.add("7. ai.tts 契约：in.text=text, out.audio=audio, role=converter",
                  tts.get("role") == "converter"
                  and tts.get("in", {}).get("text") == "text"
                  and tts.get("out", {}).get("audio") == "audio",
                  f"ai.tts={tts}")
        check.add("8. 平台内置动作声明幂等（idempotent=true）",
                  stt.get("idempotent") is True and tts.get("idempotent") is True,
                  f"stt.idempotent={stt.get('idempotent')} tts.idempotent={tts.get('idempotent')}")

        # ── 4. 终端动作的值契约为空（"不知道"而非"没有"）──
        if terminal_actions:
            sample = terminal_actions[0]
            check.add("9. 终端动作的值契约 in/out 为空（终端 Schema 不含参数契约）",
                      sample.get("in") == {} and sample.get("out") == {},
                      f"终端动作 {sample.get('action')} in={sample.get('in')} out={sample.get('out')}")

        # ── 5. 不带 deviceId：只剩平台内置动作 ─────────────────────────────
        status, payload = http(base, "GET", "/api/v1/sdui/actions/catalog")
        no_device = _data(payload)
        no_device_actions = {a.get("action") for a in no_device.get("actions", [])}
        check.add("10. 不带 deviceId 的目录只含平台内置动作（不依赖设备）",
                  no_device_actions == {"ai.stt", "ai.tts"},
                  f"actions={no_device_actions}")

        # ── 6. provider 装配概览（M7.4 切换 provider 的观测面）──
        status, payload = http(base, "GET", "/api/v1/sdui/actions/providers")
        prov = _data(payload).get("providers") or {}
        check.add("11. provider 装配概览可查（ai.tts / ai.stt 各有一个 implementation 字段）",
                  "ai.tts" in prov and "ai.stt" in prov
                  and "implementation" in prov.get("ai.tts", {})
                  and "implementation" in prov.get("ai.stt", {}),
                  f"providers={prov}")

    finally:
        terminal.terminate()
        try:
            terminal.wait(timeout=5)
        except subprocess.TimeoutExpired:
            terminal.kill()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M7 能力与契约验收对拍")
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
