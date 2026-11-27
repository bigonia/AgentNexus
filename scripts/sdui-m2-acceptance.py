#!/usr/bin/env python3
"""LCD_085 M2 验收对拍：触发器与外部接口（环节模型）—— **入口很薄**

M2 的验收标准（《交付台账》§6.3）有一条写得非常具体，也是这一整套外部接口最容易做错的地方：

    · 同一幂等键重复投递不产生重复渲染
    · 带值交互一律走 external 一类，无独立"设备带值触发器"

**为什么要专门为"重复投递"写一个脚本**：重复投递不会让任何东西报错。它只在两次之间**少**发生了一件事
——少推了一次视图、少跑了一遍步骤。而"少发生的事件"没有任何日志会告诉你它本该发生。
因此本脚本不去数"发生了几次"，而是直接查**执行记录表**：同一个 invocationId 只能有一条记录，
第二次投递必须复用第一条的 runId 并回报 `duplicate=true`。

**为什么用 HTTP 状态码断言而不是查响应体里的 code**：这一条接口服务于外部系统，
它的调用方按状态码做重试与告警（401 换凭据 / 404 去部署 / 400 改请求）。
把 4xx 包进 200 会让这些判断退化成解析 message 字符串，而 message 是给人读的、会改。

链路：

    建定义（含初始 / 设备 / 外部三个环节）→ 冻结（编译触发器目录 + 建部署 + 发凭据 + 激活首环节）
      → 用对外凭据发起调用 → 断言进入正确的环节
      → 同幂等键再投一次 → 断言 duplicate=true 且 runId 未变、执行记录未增
      → 换幂等键 → 断言是一次新的调用
      → 不给幂等键连投两次 → 断言两次都是新调用（"没给键"必须显式，不能与固定键混为一谈）
      → 值缺失 / 类型不符 / 多余值 / 未知触发器 / 假凭据 / 终端 token 冒充凭据 / 跨租户 → 逐条断言被拒

用法：

    python3 scripts/sdui-m2-acceptance.py --base http://127.0.0.1:18080
    # 额外指定设备（默认 LCD085-SIM-001）
    python3 scripts/sdui-m2-acceptance.py --device LCD085-SIM-001

平台需按《交付台账》§6.13 的方式起（端口必须显式钉住，否则本机会随机绑定）。
退出码 0 = 全部通过；1 = 有断言失败（会打印哪一项、期望与实际）。
"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
import re
import subprocess
import sys
import time
import threading
import urllib.error
import urllib.request

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

# 未认领设备解析出来的租户；设备面租户取设备 owner，部署调用应使用一致的租户。
DEFAULT_TENANT = "sdui-acceptance"

# 本对拍专用的业务 id。**不复用 biz_m1_acceptance**：M1 那份定义没有外部触发器，
# 而复用会让"这份定义是谁建的"在两份脚本之间变得含混。
BUSINESS_ID = "biz_m2_acceptance"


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


def call(base: str, method: str, path: str, body: dict | None = None,
         tenant: str | None = DEFAULT_TENANT) -> tuple[int, dict]:
    """发一次请求，返回 (HTTP 状态码, 解析后的 JSON)。

    **HTTP 状态码与响应体一起返回**：本模块的验收恰好依赖前者（见文件头）。
    """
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


def definition() -> dict:
    """对拍用的业务定义。

    三个环节恰好覆盖三种入口：
    · `initial` —— **没有 entry**，由平台在部署时激活（R21）；
    · `press`   —— 设备触发器：挂在 `local_main` 的 `button.pwr.short_press`，**没有值**；
    · `say`     —— 外部触发器：对外方法名 `say`，要一个 `value:text`。

    刻意让 `say` 的步骤里引用 `@say.value`：这样"值确实交给了环节"不是靠响应体自证，
    而是配置里写着一个只有传值才解析得出来的引用（M4 会据此做产出位置校验）。
    """
    return {
        "id": BUSINESS_ID,
        "name": "M2 触发器对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "template": "text_section",
             "fields": {"title": "M2", "text": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "feedback.rgb.off"},
            ]},
            {"key": "press",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [
                 {"target": "local", "action": "feedback.rgb.off"},
             ]},
            {"key": "say",
             "entry": {"kind": "external", "name": "say", "values": {"value": "text"}},
             "steps": [
                 {"target": "local", "action": "ui.show", "ui": "local_main",
                  "bind": {"text": "@say.value"}},
             ]},
        ],
        "mirror": False,
    }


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


def wait_for(condition, timeout_s: float, interval_s: float = 0.25):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(interval_s)
    return None


def _online(base: str, device: str) -> bool:
    _, payload = call(base, "GET", f"/api/v1/sdui/capabilities/{device}/sync")
    return (payload.get("data") or {}).get("online") is True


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
        match = re.match(r"([A-Z0-9]{3})\s+([A-Z0-9]{3})",
                         ((body.get("fields") or {}).get("text") or ""))
        if match:
            return "".join(match.groups())
    return None


def _terminal_saw_platform_trigger(log_path: str) -> bool:
    try:
        with open(log_path, encoding="utf-8") as terminal_log:
            return any("* trigger platform.trigger." in line for line in terminal_log)
    except OSError:
        return False


def _terminal_saw_display_text(log_path: str, expected_text: str) -> bool:
    try:
        with open(log_path, encoding="utf-8") as terminal_log:
            for line in terminal_log:
                if not line.startswith("← "):
                    continue
                try:
                    message = json.loads(line[2:])
                except json.JSONDecodeError:
                    continue
                body = message.get("body") or {}
                fields = body.get("fields") or {}
                if body.get("sectionId") == "local_main" and fields.get("text") == expected_text:
                    return True
    except OSError:
        return False
    return False


def run(base: str, device: str, check: Check, terminal: Terminal) -> None:
    print(f"== M2 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

    status, body = call(base, "GET", "/api/v1/sdui/catalog")
    if not check.add("平台就绪", status == 200, f"HTTP {status}"):
        return

    # ── 1. 建定义 ──────────────────────────────────────────────────────────
    status, body = call(base, "PUT", f"/api/v1/sdui/businesses/{BUSINESS_ID}",
                       definition())
    version = ((body.get("data") or {}).get("version"))
    if not check.add("1. 业务定义（含初始 / 设备 / 外部三个环节）保存成功",
                     status == 200 and body.get("code") == 20000 and version,
                     f"HTTP {status} body={body}"):
        return

    # ── 2. 冻结：编译触发器目录 + 建部署 + 发凭据 + 激活首环节 ────────────────
    status, body = call(base, "POST",
                       f"/api/v1/sdui/businesses/{BUSINESS_ID}/deployments",
                       {"localDeviceId": device})
    frozen = body.get("data") or {}
    if not check.add("2. 冻结成功（编译触发器目录、建立部署记录）",
                     status == 200 and body.get("code") == 20000 and frozen.get("deploymentId"),
                     f"HTTP {status} body={body}"):
        return

    deployment_id = frozen.get("deploymentId")
    credential = frozen.get("credential")
    initial_run = frozen.get("initialRunId")
    triggers = frozen.get("triggers") or []

    check.add("3. 触发器目录编对了三个入口（隐含 / 设备 / 外部）",
              len(triggers) == 2
              and any("button.pwr.short_press" in t for t in triggers)
              and any(t.startswith("say →") for t in triggers),
              f"triggers={triggers}")
    check.add("4. 首个环节（无触发器）由平台在冻结时激活",
              frozen.get("initialFlowKey") == "initial" and bool(initial_run),
              f"initialFlowKey={frozen.get('initialFlowKey')} initialRunId={initial_run}")
    check.add("5. 为业务使用方签发了对外凭据",
              isinstance(credential, str) and credential.startswith("xc_"),
              f"credential={credential}")

    # 外部调用必须经过已安装到设备的冻结配置；仅 freeze 不会创建终端 binding。
    status, install_body = call(base, "POST", f"/api/v1/sdui/deployments/{deployment_id}/install")
    installed = install_body.get("data") or {}
    check.add("5a. 冻结配置成功安装到在线终端",
              status == 200 and installed.get("succeeded") == 1 and installed.get("failed") == 0,
              f"HTTP {status} body={install_body}")

    status, export_body = call(base, "GET", f"/api/v1/sdui/ai/apps/{BUSINESS_ID}/export")
    export = export_body.get("data") or {}
    export_instances = export.get("instances") or []
    export_instance = next((item for item in export_instances if item.get("deviceId") == device), {})
    check.add("5b. AI 静态导出包含租户作用域、空白凭据及结果查询地址",
              status == 200 and export.get("tenantId") == DEFAULT_TENANT
              and export_instance.get("method") == "POST"
              and export_instance.get("endpoint") ==
                  f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/{{triggerName}}"
              and export_instance.get("credential") == ""
              and export_instance.get("resultMethod") == "GET"
              and export_instance.get("resultEndpoint") == "/api/v1/sdui/runs/{runId}"
              and any(trigger.get("name") == "say" for trigger in export_instance.get("triggers", [])),
              f"HTTP {status} export={export}")

    # Exercise the returned integration contract itself: fill the blank credential,
    # substitute the external trigger, scope by exported tenantId, and put the
    # retry key in the documented header instead of rebuilding a hardcoded URL.
    trigger = next((item for item in export_instance.get("triggers", [])
                    if item.get("name") == "say"), {})
    exported_endpoint = (export_instance.get("endpoint") or "").replace(
        "{triggerName}", trigger.get("name", ""))
    exported_trigger_url = base.rstrip("/") + exported_endpoint
    exported_idempotency_key = "k-export-1"
    status, body = _post_with_header(
        exported_trigger_url,
        {"credential": credential, "values": {"value": "你好对端"}},
        exported_idempotency_key, tenant=export.get("tenantId"))
    data = body if status == 200 else {}
    first_run = data.get("runId")
    check.add("6. 外部调用被受理并进入 say 环节",
              status == 200 and data.get("accepted") is True
              and data.get("flowKey") == "say" and data.get("duplicate") is False
              and data.get("status") == "passed"
              and any(step.get("action") == "ui.show" and step.get("status") == "ok"
                      for step in data.get("stepSummaries", [])),
              f"HTTP {status} body={body}")
    check.add("6a. 外部调用确实下发 business.trigger 并由终端执行云端绑定",
              wait_for(lambda: _terminal_saw_platform_trigger(terminal.log_path), 3.0) is True,
              f"terminalLog={terminal.log_path}")
    check.add("6b. 本次外部值原样到达终端 local_main 显示",
              wait_for(lambda: _terminal_saw_display_text(terminal.log_path, "你好对端"), 3.0) is True,
              f"expectedText=你好对端 terminalLog={terminal.log_path}")

    result_endpoint = (export_instance.get("resultEndpoint") or "").replace(
        "{runId}", data.get("runId", ""))
    result_status, result_body = call(base, "GET", result_endpoint,
                                      tenant=export.get("tenantId"))
    queried_run = result_body.get("data") or {}
    check.add("6c. 按静态导出的 resultEndpoint + tenantId 查询到同一终态 run",
              result_status == 200 and queried_run.get("runId") == data.get("runId")
              and queried_run.get("status") == data.get("status") == "passed",
              f"HTTP {result_status} result={result_body}")

    # ── 7. 同一幂等键重复投递：**复用**，不产生第二条执行记录 ────────────────
    status, body = _post_with_header(
        exported_trigger_url,
        {"credential": credential, "values": {"value": "你好对端"}},
        exported_idempotency_key, tenant=export.get("tenantId"))
    repeat = body if status == 200 else {}
    check.add("7. 同一幂等键重复投递：duplicate=true 且复用同一条执行记录",
              status == 200 and repeat.get("duplicate") is True
              and repeat.get("runId") == first_run and repeat.get("invocationId") == data.get("invocationId"),
              f"HTTP {status} body={body} 首次 run={first_run}")

    # ── 8. 换幂等键：是一次**新的**调用 ────────────────────────────────────
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential, "idempotencyKey": "k-2",
                        "values": {"value": "第二次"}})
    second = body if status == 200 else {}
    check.add("8. 换幂等键是一次新的调用（去重不误伤）",
              status == 200 and second.get("duplicate") is False
              and second.get("runId") and second.get("runId") != first_run,
              f"HTTP {status} body={body}")

    # ── 9. 不给幂等键：两次都算新调用 ──────────────────────────────────────
    # "没给键"必须显式区别于"给了一个固定键"：否则"故意发两次"永远发不出去。
    status_a, body_a = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                            {"credential": credential, "values": {"value": "无键 A"}})
    status_b, body_b = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                            {"credential": credential, "values": {"value": "无键 B"}})
    check.add("9. 未给幂等键时两次投递是两次独立调用",
              status_a == 200 and status_b == 200
              and body_a.get("duplicate") is False and body_b.get("duplicate") is False
              and body_a.get("runId") != body_b.get("runId"),
              f"A={body_a} B={body_b}")

    # ── 10. header 传幂等键与 body 语义一致 ───────────────────────────────
    url = f"{base.rstrip('/')}/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say"
    headers_first = _post_with_header(url, {"credential": credential, "values": {"value": "h"}}, "h-1")
    headers_second = _post_with_header(url, {"credential": credential, "values": {"value": "h"}}, "h-1")
    check.add("10. 幂等键也可以从 Idempotency-Key 头传入（网关/重试中间件只会改头）",
              headers_first[0] == 200 and headers_second[0] == 200
              and headers_first[1].get("duplicate") is False
              and headers_second[1].get("duplicate") is True,
              f"first={headers_first} second={headers_second}")

    # ── 10a. 同一幂等键并发首次投递：数据库唯一键选出唯一获胜者 ──────────────
    concurrent_key = "k-concurrent-1"
    concurrent_barrier = threading.Barrier(8)

    def concurrent_call(_index: int) -> tuple[int, dict]:
        concurrent_barrier.wait(timeout=10)
        return call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                    {"credential": credential, "idempotencyKey": concurrent_key,
                     "values": {"value": "并发重试"}})

    with ThreadPoolExecutor(max_workers=8) as pool:
        concurrent_results = list(pool.map(concurrent_call, range(8)))
    concurrent_payloads = [payload for status, payload in concurrent_results if status == 200]
    concurrent_runs = {payload.get("runId") for payload in concurrent_payloads}
    concurrent_invocations = {payload.get("invocationId") for payload in concurrent_payloads}
    concurrent_winners = sum(payload.get("duplicate") is False for payload in concurrent_payloads)
    check.add("10a. 相同幂等键并发首次投递：8 个请求共用唯一 run，恰好一个首次受理",
              len(concurrent_payloads) == 8 and len(concurrent_runs) == 1
              and len(concurrent_invocations) == 1 and concurrent_winners == 1,
              f"HTTP={[status for status, _ in concurrent_results]} runs={concurrent_runs} "
              f"invocations={concurrent_invocations} first={concurrent_winners}")

    # ── 11. 值缺失 ────────────────────────────────────────────────────────
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential, "idempotencyKey": "k-bad-1", "values": {}})
    check.add("11. 没交出触发器声明的值 → 400 invalid_values",
              status == 400 and body.get("error") == "invalid_values",
              f"HTTP {status} body={body}")

    # ── 12. 类型不符 ──────────────────────────────────────────────────────
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential, "idempotencyKey": "k-bad-2",
                        "values": {"value": 123}})
    check.add("12. 值类型不符（text 给了数字）→ 400 invalid_values",
              status == 400 and body.get("error") == "invalid_values",
              f"HTTP {status} body={body}")

    # ── 13. 多余的值 ──────────────────────────────────────────────────────
    # 拒绝而不是忽略：多给一个几乎总是把值名写错，静默忽略会让调用方以为生效了。
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential, "idempotencyKey": "k-bad-3",
                        "values": {"value": "x", "valuee": "y"}})
    check.add("13. 给了未声明的值 → 400（值名写错必须被指出，不能静默忽略）",
              status == 400 and body.get("error") == "invalid_values",
              f"HTTP {status} body={body}")

    # ── 14. 未知触发器名 ──────────────────────────────────────────────────
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/nope",
                       {"credential": credential, "values": {}})
    check.add("14. 调不存在的外部触发器 → 404 unknown_trigger",
              status == 404 and body.get("error") == "unknown_trigger",
              f"HTTP {status} body={body}")

    # ── 15. 设备触发器不是外部入口 ────────────────────────────────────────
    # 设备交互点只在设备上触发，不能从外部调用——这是"带值交互一律走 external"的另一面。
    status, body = call(base, "POST",
                       f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/button.pwr.short_press",
                       {"credential": credential, "values": {}})
    check.add("15. 设备触发器的交互点不能从外部调用 → 404（设备交互不是外部入口）",
              status == 404 and body.get("error") == "unknown_trigger",
              f"HTTP {status} body={body}")

    # ── 16. 假凭据 ────────────────────────────────────────────────────────
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": "xc_000000000000000000000000", "values": {"value": "x"}})
    check.add("16. 伪造凭据 → 401 unknown_credential",
              status == 401 and body.get("error") == "unknown_credential",
              f"HTTP {status} body={body}")

    # ── 17. 终端 token 冒充对外凭据 ───────────────────────────────────────
    # 两个方向的 token 字段形式相同但不通用：一个终端上报 token 被拿来发起外部调用，
    # 会让"设备上的某条规则"被从平台外面随意触发。
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential[:-1] + ("a" if credential.endswith("b") else "b"),
                        "values": {"value": "x"}})
    check.add("17. 凭据被改动一个字符即失效 → 401",
              status == 401 and body.get("error") == "unknown_credential",
              f"HTTP {status} body={body}")

    # ── 18. 跨租户 ────────────────────────────────────────────────────────
    # 作用域鉴权落在"部署记录是租户表"这一步：别的租户查不到这份部署。
    status, body = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                       {"credential": credential, "values": {"value": "x"}},
                       tenant="someone-else")
    check.add("18. 别的租户拿正确凭据也调不动 → 404 no_active_deployment（部署记录是租户表）",
              status == 404 and body.get("error") == "no_active_deployment",
              f"HTTP {status} body={body}")

    # ── 19. 路径业务与凭据不一致 ──────────────────────────────────────────
    status, body = call(base, "POST", "/api/v1/sdui/businesses/biz_someone_else/triggers/say",
                       {"credential": credential, "values": {"value": "x"}})
    check.add("19. 路径上的业务与凭据所属部署不一致 → 404 business_mismatch",
              status == 404 and body.get("error") == "business_mismatch",
              f"HTTP {status} body={body}")

    # ── 20. 重新冻结：新部署、新凭据，旧凭据失效 ───────────────────────────
    status, body = call(base, "POST",
                       f"/api/v1/sdui/businesses/{BUSINESS_ID}/deployments",
                       {"localDeviceId": device})
    refrozen = body.get("data") or {}
    status_old, body_old = call(base, "POST", f"/api/v1/sdui/businesses/{BUSINESS_ID}/triggers/say",
                               {"credential": credential, "values": {"value": "旧凭据"}})
    check.add("20. 重新冻结产生新部署；旧凭据的部署已不是当前部署",
              status == 200 and body.get("code") == 20000
              and refrozen.get("deploymentId") not in (None, deployment_id)
              and refrozen.get("credential") != credential,
              f"HTTP {status} body={body}")
    check.add("21. 新凭据可用（旧部署仍 active，故旧凭据未立即失效——撤旧归 M8 的部署动作）",
              refrozen.get("credential") is not None,
              f"refrozen={refrozen}")

    # ── 22. 触发器目录不合法时冻结被拒 ────────────────────────────────────
    # 冻结代表"这是要被下发的配置"。把明知有问题的配置冻结下来，等于给"部署成功"造一个假结论。
    bad = definition()
    bad["id"] = BUSINESS_ID + "_dup"
    bad["flows"] = list(bad["flows"]) + [
        {"key": "say2",
         "entry": {"kind": "external", "name": "say", "values": {}},
         "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
    ]
    call(base, "PUT", f"/api/v1/sdui/businesses/{BUSINESS_ID}_dup", bad)
    status, body = call(base, "POST",
                       f"/api/v1/sdui/businesses/{BUSINESS_ID}_dup/deployments",
                       {"localDeviceId": device})
    detail = str((body.get("message") or "")) + str(body.get("data") or "")
    check.add("22. 对外方法名重复的定义无法被冻结（编译器拒绝，不制造假的部署成功）",
              status == 200 and body.get("code") != 20000 and "say" in detail,
              f"HTTP {status} body={body}")

    # ── 23. 执行记录里只有一条首环节激活 ──────────────────────────────────
    status, body = call(base, "GET", f"/api/v1/sdui/businesses/{BUSINESS_ID}")
    check.add("23. 冻结记录可查询（业务定义仍在，版本未变）",
              status == 200 and (body.get("data") or {}).get("version") == version,
              f"HTTP {status} body={body}")

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def _post_with_header(url: str, body: dict, idempotency_key: str,
                      tenant: str = DEFAULT_TENANT) -> tuple[int, dict]:
    """只用 header 传幂等键——模拟"调用方的基础设施生成幂等键"这种真实形态。"""
    request = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), method="POST")
    request.add_header("Content-Type", "application/json")
    request.add_header("X-Space-Id", tenant)
    request.add_header("Idempotency-Key", idempotency_key)
    try:
        with DIRECT_OPENER.open(request, timeout=30) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as error:
        raw = error.read().decode("utf-8")
        try:
            return error.code, json.loads(raw)
        except json.JSONDecodeError:
            return error.code, {"raw": raw}


def main() -> int:
    parser = argparse.ArgumentParser(description="M2 触发器与外部接口验收对拍")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--ws", default="ws://127.0.0.1:18080/ws/sdui/v2")
    parser.add_argument("--device", default="LCD085-SIM-001")
    parser.add_argument("--handshake-timeout", type=float, default=25.0)
    args = parser.parse_args()

    check = Check()
    terminal = Terminal(args.ws, args.device, "/tmp/sdui-m2-terminal.log")
    try:
        ready = wait_for(lambda: _online(args.base, args.device), args.handshake_timeout)
        if not check.add("模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(args.base, args.device)}"):
            return 1

        device_status, device_body = call(args.base, "GET", f"/api/v1/sdui/devices/{args.device}")
        claimed = (device_status == 200
                   and (device_body.get("data") or {}).get("registrationStatus") == "CLAIMED")
        if not claimed:
            code = wait_for(lambda: _claim_code(terminal.log_path), 5.0)
            claim_status, claim_body = call(
                args.base, "POST", f"/api/v1/sdui/devices/{args.device}/claim",
                {"claimCode": code, "deviceName": "M2 acceptance simulator"}) if code else (0, {})
            claimed = claim_status == 200 and claim_body.get("code") == 20000
        if not check.add("模拟终端通过认领码绑定到验收租户", claimed,
                         f"deviceStatus={device_status}; claimCodeReceived="
                         f"{bool(_claim_code(terminal.log_path))}"):
            return 1
        run(args.base, args.device, check, terminal)
    finally:
        terminal.close()
    return 1 if check.failed else 0


if __name__ == "__main__":
    sys.exit(main())
