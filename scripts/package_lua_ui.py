"""Wrap UTF-8 Lua source in an SDR1 resource for the existing transfer protocol."""
import argparse
import hashlib
import json
from pathlib import Path
import struct


def package(source: bytes) -> bytes:
    if not 0 < len(source) <= 65536:
        raise ValueError("Lua source must contain 1..65536 bytes")
    source.decode("utf-8")
    if b"\0" in source:
        raise ValueError("Lua source must not contain NUL bytes")
    header = bytearray(64)
    struct.pack_into("<4sBBHI", header, 0, b"SDR1", 1, 3, 64, len(source))
    return bytes(header) + source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        content = package(args.source.read_bytes())
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    args.output.write_bytes(content)
    print(json.dumps({"sha256": hashlib.sha256(content).hexdigest(),
                      "type": "lua_ui", "size": len(content)}))


if __name__ == "__main__":
    main()
