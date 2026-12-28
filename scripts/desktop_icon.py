#!/usr/bin/env python3
"""Draw the app icon for macOS, Windows and Linux. Needs a Mac for the .icns file."""
from pathlib import Path
import math
import struct
import subprocess
import tempfile
import zlib

ROOT = Path(__file__).resolve().parents[1]
ICONS = ROOT / "scripts/icons"


def png(n: int) -> bytes:
    raw = bytearray()
    for j in range(n):
        raw.append(0)
        for i in range(n):
            x = (i + 0.5) / n - 0.5
            y = (j + 0.5) / n - 0.5
            if abs(x) > 0.34 and abs(y) > 0.34 and math.hypot(abs(x) - 0.34, abs(y) - 0.34) > 0.14:
                color = (0, 0, 0, 0)
            else:
                r = math.hypot(x, y)
                ring1 = abs(r - 0.28) < max(0.012, 1.1 / n)
                ring2 = abs(r - 0.16) < max(0.010, 0.9 / n)
                cross = (abs(x) < max(0.006, 0.7 / n) or abs(y) < max(0.006, 0.7 / n)) and r < 0.30
                blip = math.hypot(x - 0.12, y + 0.10) < 0.042
                blip2 = math.hypot(x + 0.15, y - 0.12) < 0.032
                if blip:
                    color = (239, 68, 68, 255)
                elif blip2:
                    color = (245, 158, 11, 255)
                elif ring1:
                    color = (244, 244, 245, 255)
                elif ring2 or cross:
                    color = (113, 113, 122, 255)
                else:
                    color = (9, 9, 11, 255)
            raw.extend(color)

    def chunk(t: bytes, d: bytes) -> bytes:
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(bytes(raw)))
        + chunk(b"IEND", b"")
    )


def ico(sizes: list[int]) -> bytes:
    """A Windows icon: a table of the pictures, then the pictures themselves as PNG."""
    pictures = [png(n) for n in sizes]
    offset = 6 + 16 * len(sizes)
    table = struct.pack("<HHH", 0, 1, len(sizes))
    for n, picture in zip(sizes, pictures):
        table += struct.pack("<BBBBHHII", n % 256, n % 256, 0, 0, 1, 32, len(picture), offset)
        offset += len(picture)
    return table + b"".join(pictures)


def main() -> None:
    ICONS.mkdir(exist_ok=True)
    (ROOT / "src/main/resources/app.png").write_bytes(png(256))
    (ICONS / "app.ico").write_bytes(ico([16, 32, 48, 256]))
    with tempfile.TemporaryDirectory() as temp:
        folder = Path(temp) / "EditWar.iconset"
        folder.mkdir()
        for n in [16, 32, 128, 256, 512]:
            (folder / f"icon_{n}x{n}.png").write_bytes(png(n))
            (folder / f"icon_{n}x{n}@2x.png").write_bytes(png(n * 2))
        subprocess.run(["/usr/bin/iconutil", "-c", "icns", str(folder), "-o", str(ICONS / "app.icns")], check=True)


if __name__ == "__main__":
    main()
