"""Connectivity example only. Replace this function with user-provided business logic.

Model credentials should be read from the worker environment, never from workflow inputs.
"""


def handle(payload: dict) -> dict:
    return {"reply": payload["text"]}
