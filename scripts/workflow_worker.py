#!/usr/bin/env python3
"""Run a user-supplied JSON handler using outbound-only AgentNexus task polling."""
import argparse
import importlib.util
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid


class ApiError(Exception):
    def __init__(self, status, code):
        super().__init__(f"HTTP {status}: {code}")
        self.status = status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True, help="Platform origin, e.g. https://your-platform")
    parser.add_argument("--handler", required=True, help="Python file exporting handle(input: dict) -> dict")
    args = parser.parse_args()
    credential = os.environ.get("WORKFLOW_WORKER_CREDENTIAL")
    if not credential:
        parser.error("Set WORKFLOW_WORKER_CREDENTIAL to the scoped worker credential")
    spec = importlib.util.spec_from_file_location("workflow_user_handler", args.handler)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    handler = getattr(module, "handle")
    origin = args.base_url.rstrip("/") + "/api/v1/sdui/processing/worker"

    def call(action, payload):
        body = json.dumps({"credential": credential, **payload}).encode("utf-8")
        request = urllib.request.Request(origin + "/" + action, data=body, headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=15) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            try:
                code = json.load(error).get("error", "request_failed")
            except (ValueError, AttributeError):
                code = "request_failed"
            raise ApiError(error.code, code) from None

    instance_id = str(uuid.uuid4())
    while True:
        try:
            task = call("claim", {"instanceId": instance_id})
        except ApiError as error:
            if error.status in (401, 403):
                raise
            print(str(error), file=sys.stderr)
            time.sleep(2)
            continue
        except (OSError, ValueError):
            print("Platform unavailable; reconnecting", file=sys.stderr)
            time.sleep(2)
            continue
        if not task.get("available"):
            time.sleep(1)
            continue
        lease = {"taskId": task["taskId"], "leaseToken": task["leaseToken"]}
        finished = threading.Event()
        lost_lease = threading.Event()

        def heartbeat():
            while not finished.wait(20):
                try:
                    call("renew", lease)
                except ApiError as error:
                    if error.status in (401, 403, 409):
                        lost_lease.set()
                        return
                except (OSError, ValueError):
                    pass  # A later renewal must still pass the server's lease deadline.

        thread = threading.Thread(target=heartbeat, daemon=True)
        thread.start()
        try:
            try:
                output = handler(task["input"])
                if not isinstance(output, dict):
                    raise TypeError("handler must return an object")
                completion = {**lease, "output": output}
            except Exception as error:
                # Do not expose provider exceptions, which can contain API credentials or input text.
                completion = {**lease, "error": "Handler failed: " + type(error).__name__}
            if lost_lease.is_set():
                print("Lease lost; result not submitted: " + task["taskId"], file=sys.stderr)
                continue
            # Retry only submitting the same result. Never rerun the handler after a lost response.
            acknowledged = False
            for attempt in range(3):
                try:
                    call("complete", completion)
                    acknowledged = True
                    print("Completed task " + task["taskId"])
                    break
                except ApiError as error:
                    if error.status < 500:
                        # A rejected result must not lead to running this task again on the next poll.
                        raise
                except (OSError, ValueError):
                    pass
                time.sleep(attempt + 1)
            if not acknowledged:
                raise RuntimeError("Result submission unknown; stopping without rerunning the handler")
        finally:
            finished.set()
            thread.join(timeout=1)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except Exception as error:
        print(str(error) if isinstance(error, (ApiError, RuntimeError)) else type(error).__name__, file=sys.stderr)
        sys.exit(1)
