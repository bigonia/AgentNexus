#!/usr/bin/env python3
"""LCD_085 M4 验收对拍：配置期校验

M4 的验收标准（《业务构建》§6）：**下发前完成全量本地校验**——终端的 `invalid_config` 与
`ui_rule_conflict` 都是没有字段细节的单一错误码，它们只能兜底，不能当反馈通道。
五类错误（引用 / 类型 / 额度 / 菜单冲突 / 对端条件式）必须**可复现，且能定位到具体环节、
步骤或参数格**（M4.5：位置 + 期望 + 实际 + 怎么改）。

链路：

    好定义 → 校验全绿（0 error / 0 warning），facts 把"校验依据"交给编辑器
      → 整机记账：本业务占 3 格 scene，已占 5 → 8 ≤ 8 仍可部署；已占 6 → 9 > 8 报额度
    坏定义（每个环节制造一类错误）→ 五类问题逐条报出，位置精确到参数格
      · 引用：不存在 / 在产生位置之前 / 跨环节 / 重复产出 / 类型名写错
      · 类型：number→text 不许转换；text↔audio 允许一键插入 ai.tts / ai.stt
      · 字段：模板里没有的字段；不可参数化的字段
      · 菜单：menu_section 上绑了原生按键 → 终端 ui_rule_conflict 的提前拦截
      · 提醒：产出了没人用是 WARNING，不拦部署
    槽位定义 → 对端条件式：没声明对端却用到（两处入口）、界面归属不一致、
      mirror 单设备失效（WARNING）、声明对端没用（WARNING）、没声明本机（ERROR）
    门禁 → 坏定义无法冻结（不制造假的部署成功）；好定义（终端在线）冻结成功

用法：

    python3 scripts/sdui-m4-acceptance.py --base http://127.0.0.1:18080
    python3 scripts/sdui-m4-acceptance.py --ws ws://127.0.0.1:18080/ws/sdui/v2

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住）。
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
GOOD_ID = "biz_m4_acceptance"
BAD_ID = "biz_m4_bad"
SLOTS_ID = "biz_m4_slots"
TUNUSED_ID = "biz_m4_tunused"
NOLOCAL_ID = "biz_m4_nolocal"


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


class Terminal:
    """一次模拟终端会话；退出时一定关掉，否则下一次连接会被当成"接管"。"""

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


def _online(base: str, device: str) -> bool:
    _, payload = http(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


def good_definition() -> dict:
    """一份干净的定义：三个环节全部合法，值引用、类型、槽位、额度全部成立。

    · `initial` —— 首环节（无 entry，平台部署时激活）；`ui.show` 落在本机 → 占一格 scene
    · `press`   —— 设备触发器挂在 main 上（text_section 不是菜单，按键不冲突）
    · `say`     —— 外部触发器给一个 `value:text`；`@say.value` 被两处引用：
                   一次作为 ai.tts 的入参（类型正好匹配），一次绑到 text 字段（string）。
                   刻意不写 produces：好定义必须零 warning，"产出了没人用"才好单独观测。
    """
    return {
        "id": GOOD_ID,
        "name": "M4 配置校验对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "main", "template": "text_section",
             "fields": {"title": "M4", "text": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "ui.show", "ui": "main"},
            ]},
            {"key": "press",
             "entry": {"kind": "device", "ui": "main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
            {"key": "say",
             "entry": {"kind": "external", "name": "say", "values": {"value": "text"}},
             "steps": [
                 {"action": "ai.tts", "with": {"text": "@say.value"}},
                 {"target": "local", "action": "ui.show", "ui": "main",
                  "bind": {"text": "@say.value"}},
             ]},
        ],
        "mirror": False,
    }


def bad_definition() -> dict:
    """每个环节制造一类错误；位置全部错开，便于逐条断言。

    环节清单（下标即断言里引用的 flows[i]）：
      0 ghost     —— @nowhere.audio 不存在                          → reference_unresolved
      1 early     —— 第 0 步用了第 1 步才产出的 @late.audio          → reference_before_produced
      2 cross_use —— @shared.text 产出于环节 3                       → reference_cross_flow
      3 cross_own —— 产出 @shared.text（给环节 2 制造跨环节引用的事实）
      4 dup       —— 两步都产出 @dup.audio                            → reference_duplicated
      5 types     —— 类型错误三连 + 字段错误两连：
                   · bind.text ← @types.count（number → text，不许转换）
                     · bind.nope（模板里没有的字段）                    → ui_field_unknown
                     · ai.stt.with.audio ← @types.words（text → audio，可插 ai.tts）
                   · bind.text ← @made.audio（audio → text，可插 ai.stt）
                     · entry.values.garbage 类型名写错                 → reference_type_unknown
      6 hard_bind —— metrics_section.items 接受 series 引用
      7 menu_nav  —— menu_section 上绑了 button.plus.short_press     → menu_native_conflict
                     （终端约定：菜单拿走 plus/pwr 两键，绑了规则整次视图下发被拒）
    """
    return {
        "id": BAD_ID,
        "name": "M4 坏定义",
        "devices": {"local": {}},
        "uis": [
            {"key": "main", "template": "text_section",
             "fields": {"title": "M4", "text": "坏定义"}},
            {"key": "menu", "template": "menu_section", "fields": {}},
            {"key": "metrics", "template": "metrics_section", "fields": {
                "items": [{"label": "A", "value": "1"}, {"label": "B", "value": "2"}]}},
        ],
        "flows": [
            {"key": "ghost",
             "entry": {"kind": "external", "name": "ghost", "values": {}},
             "steps": [{"action": "ai.stt", "with": {"audio": "@nowhere.audio"}}]},
            {"key": "early",
             "entry": {"kind": "external", "name": "early", "values": {}},
             "steps": [
                 {"action": "ai.stt", "with": {"audio": "@late.audio"}},
                 {"action": "ai.tts", "with": {"text": "hi"},
                  "produces": {"audio": "@late.audio"}},
             ]},
            {"key": "cross_use",
             "entry": {"kind": "external", "name": "cross_use", "values": {}},
             "steps": [{"action": "ai.tts", "with": {"text": "@shared.text"}}]},
            {"key": "cross_own",
             "entry": {"kind": "external", "name": "cross_own", "values": {}},
             "steps": [{"action": "ai.tts", "with": {"text": "x"},
                        "produces": {"text": "@shared.text"}}]},
            {"key": "dup",
             "entry": {"kind": "external", "name": "dup", "values": {}},
             "steps": [
                 {"action": "ai.tts", "with": {"text": "a"},
                  "produces": {"audio": "@dup.audio"}},
                 {"action": "ai.tts", "with": {"text": "b"},
                  "produces": {"audio": "@dup.audio"}},
             ]},
            {"key": "types",
             "entry": {"kind": "external", "name": "types",
                       "values": {"words": "text", "count": "number",
                                  "garbage": "voiceprint"}},
             "steps": [
                 {"target": "local", "action": "ui.show", "ui": "main",
                  "bind": {"text": "@types.count", "nope": "@types.words"}},
                 {"action": "ai.stt", "with": {"audio": "@types.words"}},
                 {"action": "ai.tts", "with": {"text": "hi"},
                  "produces": {"audio": "@made.audio"}},
                 {"target": "local", "action": "ui.show", "ui": "main",
                  "bind": {"text": "@made.audio"}},
             ]},
            {"key": "hard_bind",
             "entry": {"kind": "external", "name": "hard_bind", "values": {"m": "series"}},
             "steps": [
                 {"target": "local", "action": "ui.show", "ui": "metrics",
                 "bind": {"items": "@hard_bind.m"}},
             ]},
            {"key": "menu_nav",
             "entry": {"kind": "device", "ui": "menu",
                       "interaction": "button.plus.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
        ],
        "mirror": False,
    }


def slots_definition() -> dict:
    """对端条件式：声明了 local 却处处用 target（两个入口：界面归属 / 步骤目标）。

    · uis[1].owner = target   → target_not_declared（界面的入口）
    · steps[0].target = target → target_not_declared（步骤的入口）
    · steps[1] 在 target 上显示归属 local 的 home → ui_owner_mismatch
    · mirror=true 且单设备     → mirror_ineffective（WARNING，不拦）
    """
    return {
        "id": SLOTS_ID,
        "name": "M4 槽位对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "home", "template": "text_section",
             "fields": {"title": "家", "text": "本机"}},
            {"key": "peer_screen", "owner": "target", "template": "text_section",
             "fields": {"title": "对端"}},
        ],
        "flows": [
            {"key": "go",
             "entry": {"kind": "external", "name": "go", "values": {}},
             "steps": [
                 {"target": "target", "action": "feedback.rgb.off"},
                 {"target": "target", "action": "ui.show", "ui": "home"},
             ]},
        ],
        "mirror": True,
    }


def validate(base: str, business_id: str, query: str = "") -> tuple[int, dict]:
    status, body = http(base, "GET",
                        f"/api/v1/sdui/businesses/{business_id}/diagnostics/validate{query}")
    return status, (body.get("data") or {})


def by_code(problems: list[dict], code: str) -> list[dict]:
    return [p for p in problems if p.get("code") == code]


def at(problems: list[dict], code: str, location: str) -> dict | None:
    """按 code + location 精确取一条问题；多条时取第一条。"""
    for problem in by_code(problems, code):
        if problem.get("location") == location:
            return problem
    return None


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M4 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, _ = http(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 好定义：全绿 + facts ────────────────────────────────────────────
    status, body = http(base, "PUT", f"/api/v1/sdui/businesses/{GOOD_ID}",
                        good_definition())
    if not check.add("1. 好定义（三个环节）保存成功",
                     status == 200 and body.get("code") == 20000, f"HTTP {status} body={body}"):
        return

    status, result = validate(base, GOOD_ID)
    check.add("2. 好定义校验全绿（0 error / 0 warning——好定义必须连提醒都没有）",
              status == 200 and result.get("ok") is True
              and result.get("errorCount") == 0 and result.get("warningCount") == 0,
              f"HTTP {status} result={json.dumps(result, ensure_ascii=False)[:400]}")

    facts = result.get("facts") or {}
    say_values = ((facts.get("values") or {}).get("say")) or []
    say_value = next((v for v in say_values if v.get("name") == "@say.value"), None)
    check.add("3. 值名字空间可查：@say.value 是触发器交来的 text，且已被使用",
              say_value is not None and say_value.get("type") == "text"
              and say_value.get("fromTrigger") is True and say_value.get("used") is True,
              f"say.values={say_values}")

    local_scenes = ((facts.get("scenes") or {}).get("local")) or {}
    check.add("4. scene 记账：三个环节各占本机一格（initial / press / say），上限 8",
              local_scenes.get("count") == 3
              and sorted(local_scenes.get("flows") or []) == ["initial", "press", "say"]
              and local_scenes.get("occupiedByOthers") == 0
              and local_scenes.get("total") == 3 and local_scenes.get("limit") == 8,
              f"scenes.local={local_scenes}")

    _, tight = validate(base, GOOD_ID, "?occupiedLocal=5")
    check.add("5. 整机记账：别的业务已占 5 格 + 本业务 3 格 = 8 ≤ 8，仍可部署",
              tight.get("ok") is True and not by_code(tight.get("problems") or [],
                                                      "scene_quota_exceeded"),
              f"ok={tight.get('ok')} problems={by_code(tight.get('problems') or [], 'scene_quota_exceeded')}")

    _, over = validate(base, GOOD_ID, "?occupiedLocal=6")
    quota = next(iter(by_code(over.get("problems") or [], "scene_quota_exceeded")), None)
    check.add("6. 整机记账：已占 6 + 本业务 3 = 9 > 8 → 报 scene_quota_exceeded，"
              "actual 说清“本业务 3 + 已占 6 = 9”，期望写明上限与余量",
              quota is not None and "9" in str(quota.get("actual"))
              and "6" in str(quota.get("actual"))
              and "8" in str(quota.get("expected")),
              f"quota={quota}")

    # ── 2. 坏定义：五类错误逐条定位 ──────────────────────────────────────────
    status, body = http(base, "PUT", f"/api/v1/sdui/businesses/{BAD_ID}",
                        bad_definition())
    check.add("7. 坏定义保存成功（保存不拦——校验是部署前的门禁，不是编辑器的枷锁）",
              status == 200 and body.get("code") == 20000, f"HTTP {status} body={body}")

    status, result = validate(base, BAD_ID)
    problems = result.get("problems") or []
    if not check.add("8. 坏定义校验：不通过，且问题全部带 ERROR 级（有拦截）",
                     status == 200 and result.get("ok") is False
                     and int(result.get("errorCount") or 0) >= 10,
                     f"HTTP {status} errorCount={result.get('errorCount')} problems={problems}"):
        return

    problem = at(problems, "reference_unresolved", "flows[0].steps[0].with.audio")
    check.add("9. 引用不存在 → 精确到参数格 flows[0].steps[0].with.audio",
              problem is not None and "@nowhere.audio" in str(problem.get("actual")),
              f"problem={problem}")

    problem = at(problems, "reference_before_produced", "flows[1].steps[0].with.audio")
    check.add("10. 在产生位置之前引用 → 说清“第 1 步用、第 2 步才产出”（R26）",
              problem is not None and "第 1 步" in str(problem.get("expected"))
              and "第 2 步" in str(problem.get("actual")),
              f"problem={problem}")

    problem = at(problems, "reference_cross_flow", "flows[2].steps[0].with.text")
    check.add("11. 跨环节引用 → actual 指明产出于哪个环节（cross_own），修法给两条路",
              problem is not None and "cross_own" in str(problem.get("actual")),
              f"problem={problem}")

    problem = at(problems, "reference_duplicated", "flows[4].steps[1].produces.audio")
    check.add("12. 产出名重复 → 定位到后一次产出格，actual 指明先来者",
              problem is not None and "flows[4].steps[0]" in str(problem.get("actual")),
              f"problem={problem}")

    problem = at(problems, "reference_type_unknown", "flows[5].entry.values.garbage")
    check.add("13. 触发器值类型名写错 → 定位到值声明格，期望列出五种契约",
              problem is not None and "voiceprint" not in str(problem.get("expected"))
              and "text" in str(problem.get("expected")),
              f"problem={problem}")

    problem = at(problems, "type_mismatch", "flows[5].steps[0].bind.text")
    check.add("14. number 绑到 text 字段 → type_mismatch 且**没有** converter"
              "（只有 text ↔ audio 允许转换，R13）",
              problem is not None and problem.get("expected") == "text"
              and problem.get("actual") == "number" and problem.get("converter") is None,
              f"problem={problem}")

    problem = at(problems, "type_mismatch", "flows[5].steps[1].with.audio")
    check.add("15. text 用在要 audio 的参数 → converter=ai.tts（一键插入转换）",
              problem is not None and problem.get("expected") == "audio"
              and problem.get("actual") == "text" and problem.get("converter") == "ai.tts",
              f"problem={problem}")

    problem = at(problems, "type_mismatch", "flows[5].steps[3].bind.text")
    check.add("16. audio 绑到 text 字段 → converter=ai.stt（反方向也能一键插）",
              problem is not None and problem.get("expected") == "text"
              and problem.get("actual") == "audio" and problem.get("converter") == "ai.stt",
              f"problem={problem}")

    problem = at(problems, "ui_field_unknown", "flows[5].steps[0].bind.nope")
    check.add("17. 字段不在模板里 → ui_field_unknown，期望列出真实可选字段",
              problem is not None and "text" in str(problem.get("expected"))
              and "nope" in str(problem.get("actual")),
              f"problem={problem}")

    problem = at(problems, "type_mismatch", "flows[6].steps[0].bind.items")
    check.add("18. metrics_section.items 接受 series 引用，符合模板的动态数组契约",
              problem is None,
              f"problem={problem}")

    problem = at(problems, "menu_native_conflict", "flows[7].entry.interaction")
    check.add("19. 菜单模板上绑了原生按键 → menu_native_conflict"
              "（终端会以 ui_rule_conflict 拒绝整次下发，这里提前拦下）",
              problem is not None and "button.plus.short_press" in str(problem.get("actual")),
              f"problem={problem}")

    unused_warnings = by_code(problems, "trigger_value_unused") + by_code(problems, "reference_unused")
    check.add("20. 产出了没人用是 WARNING（severity=warning，不拦部署）",
              len(unused_warnings) >= 1
              and all(p.get("severity") == "warning" for p in unused_warnings),
              f"warnings={[p.get('location') for p in unused_warnings]}")

    structural = all(
        p.get("severity") in ("error", "warning")
        and isinstance(p.get("code"), str) and p["code"]
        and isinstance(p.get("location"), str) and p["location"]
        and isinstance(p.get("fix"), str) and p["fix"]
        for p in problems
    )
    check.add("21. 每条问题都是四段式机器可读（severity/code/location/fix 齐全）——"
              "文案可以改，判据只认 code 与 location",
              structural and len(problems) >= 12,
              f"problems={json.dumps(problems, ensure_ascii=False)[:600]}")

    locations = {p.get("location") or "" for p in problems}
    coverage = (
        any(".entry.values." in loc for loc in locations)      # 环节入口的值声明格
        and any(".steps[" in loc and ".with." in loc for loc in locations)   # 参数格
        and any(".bind." in loc for loc in locations)           # 字段绑定格
        and any(".produces." in loc for loc in locations)       # 产出格
        and any(".entry.interaction" in loc for loc in locations)  # 触发器交互点
        and any(loc in ("devices.local", "devices.target", "mirror", "uis[1].owner")
               or loc.startswith("uis[") for loc in locations)   # 槽位与归属
    )
    check.add("22. 五类错误的 location 覆盖环节 / 步骤 / 参数格 / 产出格 / 归属格",
              coverage, f"locations={sorted(locations)}")

    # ── 3. 槽位与对端条件式 ─────────────────────────────────────────────────
    http(base, "PUT", f"/api/v1/sdui/businesses/{SLOTS_ID}",
         slots_definition())
    _, slots = validate(base, SLOTS_ID)
    slot_problems = slots.get("problems") or []
    target_problems = by_code(slot_problems, "target_not_declared")
    target_locations = {p.get("location") for p in target_problems}
    check.add("23. 用到对端却没声明 → 每个入口都报（uis[1].owner 与每个 target 步骤）",
              {"uis[1].owner", "flows[0].steps[0].target", "flows[0].steps[1].target"}
              <= target_locations,
              f"target_problems={target_problems}")
    owner = next(iter(by_code(slot_problems, "ui_owner_mismatch")), None)
    check.add("24. 在对端上显示本机的界面 → ui_owner_mismatch，修法给两条路",
              owner is not None and "home" in str(owner.get("actual")),
              f"problem={owner}")
    mirror = next(iter(by_code(slot_problems, "mirror_ineffective")), None)
    check.add("25. 单设备下 mirror 自动失效 → WARNING（不拦部署，R23）",
              mirror is not None and mirror.get("severity") == "warning",
              f"problem={mirror}")

    http(base, "PUT", f"/api/v1/sdui/businesses/{TUNUSED_ID}", {
        "id": TUNUSED_ID, "name": "声明了对端没用", "mirror": False,
        "devices": {"local": {}, "target": {}},
        "uis": [], "flows": [
            {"key": "only", "entry": {"kind": "external", "name": "only", "values": {}},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
        ],
    })
    _, tunused = validate(base, TUNUSED_ID)
    warn = next(iter(by_code(tunused.get("problems") or [], "target_unused")), None)
    check.add("26. 声明了对端却没用到 → WARNING（单设备形态下对端不出现，§7）",
              warn is not None and warn.get("severity") == "warning",
              f"problem={warn}")

    http(base, "PUT", f"/api/v1/sdui/businesses/{NOLOCAL_ID}", {
        "id": NOLOCAL_ID, "name": "没声明本机", "mirror": False,
        "devices": {},
        "uis": [], "flows": [
            {"key": "only", "entry": {"kind": "external", "name": "only", "values": {}},
             "steps": [{"action": "ai.tts", "with": {"text": "x"}}]},
        ],
    })
    _, nolocal = validate(base, NOLOCAL_ID)
    missing = next(iter(by_code(nolocal.get("problems") or [], "local_slot_missing")), None)
    check.add("27. 没声明本机槽位 → local_slot_missing（ERROR：本机是必填锚点）",
              missing is not None and missing.get("severity") == "error"
              and missing.get("location") == "devices.local",
              f"problem={missing}")

    # ── 4. 门禁：坏定义冻结被拒，好定义冻结成功 ────────────────────────────
    status, body = http(base, "POST",
                        f"/api/v1/sdui/businesses/{BAD_ID}/deployments",
                        {"localDeviceId": device})
    detail = str(body.get("message") or "") + str(body.get("data") or "")
    check.add("28. 坏定义无法冻结 → config_invalid，问题清单随响应给出"
              "（不制造假的部署成功）",
              status == 200 and body.get("code") != 20000 and "config_invalid" in detail
              and "flows[0].steps[0].with.audio" in detail,
              f"HTTP {status} body={str(body)[:400]}")

    terminal = Terminal(ws, device, "/tmp/sdui-m4-terminal.log")
    try:
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("29. 模拟终端完成协商并在线", ready is True,
                         f"online={_online(base, device)}"):
            return
        owned_status, owned_body = http(base, "GET", f"/api/v1/sdui/devices/{device}")
        if owned_status == 200 and (owned_body.get("data") or {}).get("registrationStatus") == "CLAIMED":
            claim_status, claim_body, code = 200, {"code": 20000}, "already-claimed"
        else:
            code = wait_for(lambda: _claim_code(terminal.log_path), 5.0)
            claim_status, claim_body = http(
                base, "POST", f"/api/v1/sdui/devices/{device}/claim",
                {"claimCode": code, "deviceName": "M4 acceptance simulator"}) if code else (0, {})
        check.add("29a. 新设备通过认领码绑定到验收租户",
                  claim_status == 200 and claim_body.get("code") == 20000,
                  f"HTTP {claim_status} claimCodeReceived={bool(code)} body={claim_body}")
        status, body = http(base, "POST",
                            f"/api/v1/sdui/businesses/{GOOD_ID}/deployments",
                            {"localDeviceId": device})
        frozen = body.get("data") or {}
        check.add("30. 好定义冻结成功（门禁不误伤：deploymentId + 凭据 + 首环节激活）",
                  status == 200 and body.get("code") == 20000
                  and frozen.get("deploymentId") and frozen.get("credential")
                  and frozen.get("initialRunId"),
                  f"HTTP {status} body={str(body)[:400]}")
    finally:
        terminal.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M4 配置期校验验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--ws", default=None)
    parser.add_argument("--device", default="LCD085-SIM-001")
    parser.add_argument("--handshake-timeout", type=float, default=30.0)
    args = parser.parse_args()

    ws = args.ws or re.sub(r"^http", "ws", args.base.rstrip("/")) + "/ws/sdui/v2"

    check = Check()
    try:
        run(args.base, ws, args.device, check, args.handshake_timeout)
    finally:
        pass
    if check.failed:
        print(f"\n失败 {check.failed} 项", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
