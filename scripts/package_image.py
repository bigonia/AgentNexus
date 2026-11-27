"""Wrap a screen-sized opaque PNG/JPEG in SDR1 without transcoding it."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import struct
from PIL import Image


def package(source: bytes, width: int, height: int) -> tuple[bytes, str]:
    if not 0 < len(source) <= 1048576:
        raise ValueError("Image file must contain 1..1048576 bytes")
    if not 0 < width <= 512 or not 0 < height <= 512:
        raise ValueError("Display dimensions must be 1..512")
    with Image.open(io.BytesIO(source)) as image:
        if image.format not in {"PNG", "JPEG"}:
            raise ValueError("Only PNG and JPEG are supported")
        if image.size != (width, height):
            raise ValueError("Platform must crop/scale/compose image to exact display size")
        if getattr(image, "is_animated", False):
            raise ValueError("Animated images are not supported")
        if image.format == "PNG" and source[24] == 16:
            raise ValueError("16-bit PNG is not supported")
        image.load()
        if image.convert("RGBA").getchannel("A").getextrema()[0] != 255:
            raise ValueError("Platform must compose transparency into an opaque background")
        kind = "png" if image.format == "PNG" else "jpeg"
    header = bytearray(64)
    struct.pack_into("<4sBBHIHH", header, 0, b"SDR1", 1,
                     4 if kind == "png" else 5, 64, len(source), width, height)
    return bytes(header) + source, kind


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--width", type=int, required=True)
    parser.add_argument("--height", type=int, required=True)
    args = parser.parse_args()
    try:
        data, kind = package(args.source.read_bytes(), args.width, args.height)
        args.output.write_bytes(data)
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    print(json.dumps({"sha256": hashlib.sha256(data).hexdigest(),
                      "type": kind, "size": len(data)}))


if __name__ == "__main__":
    main()
