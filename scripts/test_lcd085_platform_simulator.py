import asyncio
import importlib.util
from pathlib import Path
import unittest


SIMULATOR_PATH = (Path(__file__).resolve().parent.parent
                  / "docs/terminal-interaction/lcd085/lcd085_platform_simulator.py")
SPEC = importlib.util.spec_from_file_location("lcd085_platform_simulator", SIMULATOR_PATH)
SIMULATOR = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SIMULATOR)


class FakeWebSocket:
    def __init__(self):
        self.messages = []

    async def send_json(self, value):
        self.messages.append(value)


class PlatformSystemRequestTest(unittest.TestCase):
    def setUp(self):
        self.ws = FakeWebSocket()
        self.device = SIMULATOR.TerminalSimulator(
            self.ws,
            type("Args", (), {"trigger": None})(),
        )

    def request(self, name, body):
        asyncio.run(self.device.handle({"id": "request-1", "name": name, "body": body}))
        return self.ws.messages[-1]

    def test_volume_request_applies_value_and_acknowledges(self):
        result = self.request("system.volume.set", {"value": 50})

        self.assertEqual(50, self.device.system_state["volume"])
        self.assertEqual({"id": "request-1", "ok": True}, result)

    def test_invalid_volume_request_is_rejected_without_mutating_state(self):
        for value in (101, -1, True, "50"):
            with self.subTest(value=value):
                result = self.request("system.volume.set", {"value": value})
                self.assertEqual({"id": "request-1", "ok": False, "error": "invalid_value"}, result)
                self.assertIsNone(self.device.system_state["volume"])


if __name__ == "__main__":
    unittest.main()
