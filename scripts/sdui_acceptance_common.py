"""Shared device-bootstrap helpers for isolated SDUI HTTP acceptance scripts."""

from __future__ import annotations

import json
import re
import time
from typing import Callable


def ensure_device_claimed(
    call: Callable[[str, str, dict | None], tuple[int, dict]],
    device_id: str,
    terminal_log: str,
    device_name: str,
) -> tuple[bool, str]:
    """Claim a freshly connected simulator, or accept one already owned by this tenant."""
    status, payload = call("GET", f"/api/v1/sdui/devices/{device_id}", None)
    if status == 200 and (payload.get("data") or {}).get("registrationStatus") == "CLAIMED":
        return True, "device already claimed in the caller's tenant"

    deadline = time.monotonic() + 5.0
    claim_code = None
    while time.monotonic() < deadline and claim_code is None:
        try:
            with open(terminal_log, encoding="utf-8") as log:
                lines = log.readlines()
        except OSError:
            lines = []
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
                claim_code = "".join(match.groups())
                break
        if claim_code is None:
            time.sleep(0.25)

    if claim_code is None:
        return False, "simulator did not display a claim code"
    status, payload = call(
        "POST", f"/api/v1/sdui/devices/{device_id}/claim",
        {"claimCode": claim_code, "deviceName": device_name},
    )
    claimed = status == 200 and payload.get("code") == 20000
    return claimed, f"HTTP {status}; claimCodeReceived=true"
