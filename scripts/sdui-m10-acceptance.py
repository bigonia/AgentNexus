#!/usr/bin/env python3
"""LCD_085 M10 验收对拍：编辑器接口（平台侧）

M10 的验收标准（BUSINESS_BUILDING §6 M10）：

    · 编辑 API：业务/环节/步骤/界面资源的增删改查；
    · 校验结果以机器可读形式返回，支持"点一条跳到对应位置"（平台给出位置）；
    · 类型不符：返回提示 + 一键插入转换步骤（ai.stt / ai.tts）；
    · 资源抽屉查询：界面/音频/文本统一列出，带产生位置（R26）；
    · 保存不生效，部署才生效（D3）。

本对拍聚焦"建业务 → 配环节与屏幕 → 加步骤 → 校验 → 部署"的完整编辑闭环，全部走
产品级编辑接口（/api/v1/sdui/editor），不碰调试域：

链路：

    平台就绪
      → ① 建定义（PUT debug 定义保存，作为编辑器打开前的已有草稿）
      → ② 加界面资源（POST /editor/.../uis）→ 返回版本 + 校验结论
      → ③ 加环节（POST /editor/.../flows）→ 校验通过
      → ④ 加步骤（POST /editor/.../flows/{key}/steps）→ 校验通过
      → ⑤ 资源抽屉（GET /editor/.../resources）→ 界面 + 触发值列出、带产生位置
      → ⑥ 类型不符一键插转换：构造 text→audio 不匹配 → validate 报 type_mismatch + converter
      → ⑦ 插转换步骤（POST /editor/.../convert）→ 校验通过
      → ⑧ 设初始界面（POST /editor/.../uis/{key}/initial）
      → ⑨ 删步骤 / 删环节 / 删界面（DELETE）→ 校验通过
      → ⑩ 镜像生成（单设备返回错误；双设备返回镜像）

用法：

    python3 scripts/sdui-m10-acceptance.py --base http://127.0.0.1:18080

退出码 0 = 全部通过；1 = 有断言失败。
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.error
import urllib.request

DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
BUSINESS_ID = "biz_m10_acceptance"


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


def http(base: str, method: str, path: str, body: dict | None = None) -> tuple[int, dict]:
    url = base.rstrip("/") + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    request = urllib.request.Request(url, data=data, method=method)
    if data is not None:
        request.add_header("Content-Type", "application/json")
    request.add_header("X-Space-Id", "default")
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


def _data(body: dict) -> dict:
    return body.get("data") or {}


def _errors(validation: dict | None) -> list[dict]:
    if not validation:
        return []
    return [p for p in (validation.get("problems") or []) if p.get("severity") == "error"]


def definition(business_id: str, dual: bool = False) -> dict:
    devices = {"local": {}, "target": {}} if dual else {"local": {}}
    return {
        "id": business_id,
        "name": "M10 编辑器对拍",
        "devices": devices,
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M10", "text": "待机"}},
        ],
        "flows": [],
        "mirror": False,
    }


def run(base: str, check: Check) -> None:
    print(f"== M10 对拍 base={base} ==", flush=True)
    EDIT = "/api/v1/sdui/editor/businesses"

    status, _ = http(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 建定义（编辑器打开前的已有草稿）────────────────────────────────
    status, body = http(base, "PUT",
                        f"/api/v1/sdui/businesses/{BUSINESS_ID}",
                        definition(BUSINESS_ID))
    if not check.add("1. 初始定义保存成功", status == 200 and body.get("code") == 20000,
                     f"HTTP {status} body={body}"):
        return

    # ── 2. 加界面资源 ──────────────────────────────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/uis",
                        {"key": "peer_main", "owner": "local", "template": "text_section",
                         "fields": {"title": "对端", "text": "..."}})
    d = _data(body)
    check.add("2. 加界面资源成功（版本 + 校验结论一起返回）",
              status == 200 and d.get("ok") is True and d.get("version", 0) >= 2,
              f"HTTP {status} body={body}")
    if not d.get("ok"):
        return

    # ── 3. 加环节（设备触发器）─────────────────────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/flows",
                        {"key": "blink",
                         "entry": {"kind": "device", "ui": "local_main",
                                   "interaction": "button.pwr.short_press"},
                         "steps": []})
    d = _data(body)
    check.add("3. 加设备触发环节成功", status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")

    # ── 4. 加步骤（本机设备动作）──────────────────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/flows/blink/steps",
                        {"target": "local", "action": "feedback.rgb.off"})
    d = _data(body)
    check.add("4. 加设备步骤成功", status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")

    # ── 5. 资源抽屉：界面 + 值资源统一列出、带产生位置 ───────────────────
    status, body = http(base, "GET", f"{EDIT}/{BUSINESS_ID}/resources")
    d = _data(body)
    ui_keys = [u.get("key") for u in (d.get("uis") or [])]
    check.add("5. 资源抽屉列出界面资源（含初始界面标记）",
              status == 200 and "local_main" in ui_keys and "peer_main" in ui_keys,
              f"HTTP {status} uis={ui_keys}")

    # ── 6. 类型不符 → 校验报 type_mismatch + converter ────────────────────
    #     构造：一个外部触发环节，值类型是 text，但被用在一个要 audio 的步骤上。
    #     更直接：用 ai.tts 的产出（audio）喂给一个要 text 的参数。这里用一个
    #     外部触发环节交付 text 值，再配一个 ai.tts 步骤（with.text 引用 audio 才对）。
    #     简化：直接验证"类型不符时 validate 返回 converter"这条链路 —— 先加一个
    #     外部触发环节，交付 text 值；再加一步 ai.stt（要 audio，给 text）→ 类型不符。
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/flows",
                        {"key": "transcribe",
                         "entry": {"kind": "external", "name": "transcribe",
                                   "values": {"say": "text"}},
                         "steps": [
                             {"action": "ai.stt", "with": {"audio": "@transcribe.say"}},
                         ]})
    d = _data(body)
    validation = d.get("validation") or {}
    type_problems = [p for p in (validation.get("problems") or [])
                     if p.get("code") == "type_mismatch"]
    conv = type_problems[0].get("converter") if type_problems else None
    check.add("6. 类型不符被校验报出（type_mismatch + 可插转换 converter）",
              status == 200 and bool(type_problems) and conv in ("ai.stt", "ai.tts"),
              f"HTTP {status} problems={type_problems}")

    status, body = http(base, "GET", f"{EDIT}/{BUSINESS_ID}/resources")
    d = _data(body)
    resource_values = d.get("values") or []
    trigger_value = next((value for value in resource_values
                          if value.get("name") == "@transcribe.say"), None)
    check.add("6a. 资源抽屉列出外部触发值及来源位置",
              status == 200 and trigger_value is not None
              and trigger_value.get("origin") == "flows[1].entry.values.say",
              f"HTTP {status} values={resource_values}")

    # ── 7. 一键插转换步骤 ─────────────────────────────────────────────────
    #     上面那个环节里 ai.stt 要 audio 却给了 text（@transcribe.say），
    #     正确修法是插入 ai.tts，并自动接好转换输入与 ai.stt 的 audio 入参。
    status, body = http(base, "POST",
                        f"{EDIT}/{BUSINESS_ID}/flows/transcribe/convert?beforeStepIndex=0",
                        {"converter": "ai.tts", "sourceReference": "@transcribe.say",
                         "targetKind": "with", "targetName": "audio"})
    d = _data(body)
    check.add("7. 一键插入转换步骤成功（ai.tts，可删可换）",
              status == 200 and d.get("ok") is True
              and (d.get("validation") or {}).get("ok") is True,
              f"HTTP {status} body={body}")
    _, definition_body = http(base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}")
    saved_definition = (_data(definition_body).get("definition") or {})
    transcribe_flow = next((flow for flow in (saved_definition.get("flows") or [])
                            if flow.get("key") == "transcribe"), {})
    converter_names = ["@" + name.lstrip("@") for step in (transcribe_flow.get("steps") or [])
                       if step.get("action") == "ai.tts"
                       for name in (step.get("produces") or {}).values()]
    _, resources_body = http(base, "GET", f"{EDIT}/{BUSINESS_ID}/resources")
    resource_names = [value.get("name") for value in (_data(resources_body).get("values") or [])]
    check.add("7a. AI 转换临时产物可留在定义中但不进入资源抽屉",
              bool(converter_names) and all(name not in resource_names for name in converter_names),
              f"converter={converter_names} resources={resource_names}")
    converted_steps = transcribe_flow.get("steps") or []
    check.add("7b. 转换动作输入/产出槽与消费步骤均自动接线",
              len(converted_steps) >= 2
              and converted_steps[0].get("with", {}).get("text") == "@transcribe.say"
              and bool(converted_steps[0].get("produces", {}).get("audio"))
              and converted_steps[1].get("with", {}).get("audio")
              == "@" + str(converted_steps[0].get("produces", {}).get("audio", "")).lstrip("@"),
              f"steps={converted_steps[:2]}")
    # 非法 converter 应拒绝
    status, body = http(base, "POST",
                        f"{EDIT}/{BUSINESS_ID}/flows/blink/convert?beforeStepIndex=0",
                        {"converter": "ai.magic"})
    d = _data(body)
    check.add("8. 非法转换动作被拒绝（只允许 ai.stt / ai.tts）",
              status == 200 and d.get("ok") is False,
              f"HTTP {status} body={body}")

    # ── 9. 设初始界面 ─────────────────────────────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/uis/peer_main/initial")
    d = _data(body)
    check.add("9. 设初始界面成功（peer_main 挪到首位）",
              status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")
    # 验证初始界面确实是 peer_main
    _, res_body = http(base, "GET", f"{EDIT}/{BUSINESS_ID}/resources")
    res = _data(res_body)
    initial_uis = [u.get("key") for u in (res.get("uis") or []) if u.get("initial")]
    check.add("10. 初始界面 = peer_main（设初始界面生效）",
              initial_uis == ["peer_main"],
              f"initial={initial_uis}")

    # ── 10. 删步骤 / 删环节 / 删界面 ──────────────────────────────────────
    status, body = http(base, "DELETE", f"{EDIT}/{BUSINESS_ID}/flows/blink/steps/0")
    d = _data(body)
    check.add("11. 删步骤成功", status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")
    status, body = http(base, "DELETE", f"{EDIT}/{BUSINESS_ID}/flows/transcribe")
    d = _data(body)
    check.add("12. 删环节成功", status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")
    status, body = http(base, "DELETE", f"{EDIT}/{BUSINESS_ID}/uis/peer_main")
    d = _data(body)
    check.add("13. 删界面资源成功", status == 200 and d.get("ok") is True,
              f"HTTP {status} body={body}")

    # ── 11. 重复 key 应被拒绝（编辑器的防错）─────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/uis",
                        {"key": "local_main", "template": "text_section",
                         "fields": {"title": "重复"}})
    d = _data(body)
    check.add("14. 重复界面 key 被拒绝（不静默覆盖）",
              status == 200 and d.get("ok") is False,
              f"HTTP {status} body={body}")

    # ── 12. 镜像：单设备返回错误 ──────────────────────────────────────────
    status, body = http(base, "POST", f"{EDIT}/{BUSINESS_ID}/mirror")
    d = _data(body)
    check.add("15. 单设备镜像返回错误（镜像自动失效 R23）",
              status == 200 and d.get("ok") is False,
              f"HTTP {status} body={body}")

    # ── 13. 双设备镜像成功 ────────────────────────────────────────────────
    dual_id = BUSINESS_ID + "_dual"
    status, body = http(base, "PUT",
                        f"/api/v1/sdui/businesses/{dual_id}",
                        definition(dual_id, dual=True))
    if check.add("16. 双设备定义保存成功", status == 200 and body.get("code") == 20000,
                 f"HTTP {status}"):
        # 加一个对端归属的界面 + 一个对端步骤，供镜像翻转验证
        http(base, "POST", f"{EDIT}/{dual_id}/uis",
             {"key": "peer_ui", "owner": "target", "template": "text_section",
              "fields": {"title": "对端"}})
        status, body = http(base, "POST", f"{EDIT}/{dual_id}/mirror")
        d = _data(body)
        check.add("17. 双设备镜像生成成功（槽位互换）",
                  status == 200 and d.get("ok") is True,
                  f"HTTP {status} body={body}")

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M10 编辑器接口验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    args = parser.parse_args()
    check = Check()
    run(args.base, check)
    return 1 if check.failed else 0


if __name__ == "__main__":
    sys.exit(main())
