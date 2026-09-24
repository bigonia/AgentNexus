#!/usr/bin/env python3
"""LCD_085 M8 验收对拍：部署与应用（冻结 → 下发 → 逐台状态 → 离线跳过 → 手动重试 → 凭证导出）

M8 的验收标准（《交付台账》§6.9）：

    · 装上成功 = 显示该业务第一个界面并激活其规则（M8.1）；
    · 设备离线不下发、明确失败并提示"未生效（设备离线）"；上线后用户手动重试（M8.2）；
    · 批量部署逐台记状态、不回滚（M8.2）；
    · 换版本 = 重新部署；对外接口支持一键导出地址与凭证（M8.5）。

"冻结"与"下发"是两件事（DeploymentFreezeService 只落库、不碰终端），本对拍验证"下发"这一步：

链路：

    平台就绪 → 模拟终端协商（在线）
      → 建定义 + 保存 → freeze（拿 deploymentId + credential）
      → deploy：在线设备逐台 status=ok（business.scenes.replace + 推初始界面）
      → 逐台状态查询：deviceStatuses[device]=ok
      → 关终端（离线）→ 重新 freeze + deploy → status=skipped（离线不下发）
      → 开终端（上线）→ 重新 deploy → status=ok（手动重试）
      → 凭证导出端点：返回 endpoint 模板 + 外部触发器名

用法：

    python3 scripts/sdui-m8-acceptance.py --base http://127.0.0.1:18080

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
SIMULATOR = os.path.join(REPO_ROOT, "docs", "sdui", "terminal", "lcd085_platform_simulator.py")

DEFAULT_TENANT = "default"
BUSINESS_ID = "biz_m8_acceptance"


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
    """一份覆盖 M8 部署语义的单设备定义（本机锚点 + 一个设备触发环节 + 一个外部触发环节）。

    首环节（无 entry）由平台部署时激活；`say` 是外部触发器（凭证导出端点要能列出它）。
    """
    return {
        "id": business_id,
        "name": "M8 部署对拍",
        "devices": {"local": {}},
        "uis": [
            {"key": "local_main", "owner": "local", "template": "text_section",
             "fields": {"title": "M8", "body": "待机"}},
        ],
        "flows": [
            {"key": "initial", "steps": [
                {"target": "local", "action": "feedback.rgb.off"},
            ]},
            {"key": "blink",
             "entry": {"kind": "device", "ui": "local_main",
                       "interaction": "button.pwr.short_press"},
             "steps": [{"target": "local", "action": "feedback.rgb.off"}]},
            {"key": "say",
             "entry": {"kind": "external", "name": "say", "values": {"text": "text"}},
             "steps": [
                 {"action": "ai.tts", "with": {"text": "@say.text"},
                  "produces": {"audio": "@say.audio"}},
                 {"target": "local", "action": "audio.play",
                  "with": {"audio": "@say.audio"}},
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


def _device_result(devices, device_id: str) -> dict:
    """devices 是端点返回的 list（每项含 deviceId/role/status/error），按 deviceId 找。"""
    if isinstance(devices, dict):
        return devices.get(device_id) or {}
    for item in devices or []:
        if isinstance(item, dict) and item.get("deviceId") == device_id:
            return item
    return {}


def run(base: str, ws: str, device: str, check: Check, handshake_timeout: float) -> None:
    print(f"== M8 对拍 device={device} tenant={DEFAULT_TENANT} base={base} ==", flush=True)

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

    terminal = Terminal(ws, device, "/tmp/sdui-m8-terminal.log")
    try:
        # ── 2. 模拟终端协商（在线）─────────────────────────────────────────
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if not check.add("2. 模拟终端完成协商并 device.ready", ready is True,
                         f"online={_online(base, device)}"):
            return

        # ── 3. 冻结（拿 deploymentId + credential）─────────────────────────
        status, freeze_body = freeze(base, device)
        frozen = freeze_body.get("data") or {}
        deployment_id = frozen.get("deploymentId") or frozen.get("id")
        credential = frozen.get("credential")
        check.add("3. 定义冻结成功（deploymentId + 对外凭据）",
                  status == 200 and bool(deployment_id) and bool(credential),
                  f"HTTP {status} body={freeze_body}")
        if not deployment_id:
            return

        # ── 4. 部署下发：在线设备逐台 status=ok ────────────────────────────
        status, deploy_body = http(base, "POST",
                                   f"/api/v1/sdui/debug/deployments/{deployment_id}/deploy")
        deploy = deploy_body.get("data") or {}
        device_result = _device_result(deploy.get("devices"), device)
        check.add("4. 部署下发成功（在线设备 status=ok）",
                  status == 200 and device_result.get("status") == "ok",
                  f"HTTP {status} devices={deploy.get('devices')}")
        check.add("5. 部署汇总：online=1, succeeded=1, failed=0",
                  deploy.get("online") == 1 and deploy.get("succeeded") == 1
                  and deploy.get("failed") == 0 and deploy.get("offline") == 0,
                  f"deploy={deploy}")

        # ── 5. 逐台状态查询 ────────────────────────────────────────────────
        status, status_body = http(base, "GET",
                                   f"/api/v1/sdui/debug/deployments/{deployment_id}/status")
        status_data = status_body.get("data") or {}
        device_statuses = status_data.get("deviceStatuses") or {}
        dev_status = device_statuses.get(device) or {}
        check.add("6. 逐台状态查询：该设备状态=ok",
                  status == 200 and dev_status.get("status") == "ok",
                  f"HTTP {status} deviceStatuses={device_statuses}")

        # ── 6. 凭证导出端点 ────────────────────────────────────────────────
        status, cred_body = http(base, "GET",
                                 f"/api/v1/sdui/debug/deployments/{deployment_id}/credential")
        cred_data = cred_body.get("data") or {}
        check.add("7. 凭证导出：返回 endpoint 模板 + 外部触发器名（say）",
                  status == 200
                  and bool(cred_data.get("endpoint"))
                  and "say" in (cred_data.get("triggers") or []),
                  f"HTTP {status} data={cred_data}")

        # ── 7. 离线不下发（M8.2）────────────────────────────────────────────
        terminal.close()
        offline = wait_for(lambda: not _online(base, device), 10.0)
        if check.add("8. 模拟终端已下线", offline is True,
                     f"online={_online(base, device)}"):
            status, freeze_body2 = freeze(base, device)
            frozen2 = freeze_body2.get("data") or {}
            deployment_id2 = frozen2.get("deploymentId") or frozen2.get("id")
            if deployment_id2:
                status, deploy_body2 = http(base, "POST",
                                            f"/api/v1/sdui/debug/deployments/{deployment_id2}/deploy")
                deploy2 = deploy_body2.get("data") or {}
                device_result2 = _device_result(deploy2.get("devices"), device)
                check.add("9. 设备离线时部署跳过（status=skipped，不下发）",
                          device_result2.get("status") == "skipped",
                          f"HTTP {status} devices={deploy2.get('devices')}")
                check.add("10. 离线部署汇总：offline=1, succeeded=0",
                          deploy2.get("offline") == 1 and deploy2.get("succeeded") == 0,
                          f"deploy2={deploy2}")

        # ── 8. 手动重试（上线后重新 deploy）────────────────────────────────
        terminal = Terminal(ws, device, "/tmp/sdui-m8-terminal-retry.log")
        ready = wait_for(lambda: _online(base, device), handshake_timeout)
        if check.add("11. 模拟终端重新上线", ready is True,
                     f"online={_online(base, device)}"):
            # 重新部署：对同一个 deployment（上线后补发）
            if deployment_id2:
                status, retry_body = http(base, "POST",
                                          f"/api/v1/sdui/debug/deployments/{deployment_id2}/deploy")
                retry = retry_body.get("data") or {}
                retry_result = _device_result(retry.get("devices"), device)
                check.add("12. 上线后手动重试部署成功（status=ok）",
                          retry_result.get("status") == "ok",
                          f"HTTP {status} devices={retry.get('devices')}")

    finally:
        terminal.close()

    print(f"\n== {check.total - check.failed}/{check.total} 项通过 ==", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="M8 部署与应用验收对拍")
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
