#!/usr/bin/env python3
"""아이콘 생성기 (표준 라이브러리만 사용). 결과는 agent/src-tauri/icons/에 커밋되어 있다.

실행: python3 agent/tools/gen_icons.py
"""
import os
import struct
import zlib

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src-tauri", "icons")

GREEN = (46, 160, 90)
DARK = (14, 60, 34)
WHITE = (255, 255, 255)


def render(size):
    """RGBA 바이트(행 우선). 둥근 초록 사각형 안에 흰 'G' 비슷한 고리와 점."""
    px = bytearray()
    r_corner = size * 0.22
    cx = cy = (size - 1) / 2.0
    for y in range(size):
        for x in range(size):
            # 둥근 사각형 안인지
            dx = max(abs(x - cx) - (size / 2.0 - r_corner), 0)
            dy = max(abs(y - cy) - (size / 2.0 - r_corner), 0)
            inside = dx * dx + dy * dy <= r_corner * r_corner
            if not inside:
                px += bytes((0, 0, 0, 0))
                continue
            color = GREEN
            d = ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5
            ring_out = size * 0.34
            ring_in = size * 0.22
            if ring_in <= d <= ring_out:
                # 오른쪽 위를 비워 G 모양 열린 고리로 만든다
                if not (x > cx and y < cy):
                    color = WHITE
            # 가운데 가로 막대
            if abs(y - cy) <= size * 0.045 and cx <= x <= cx + ring_out:
                color = WHITE
            px += bytes(color) + b"\xff"
    return bytes(px)


def png(size):
    raw = render(size)
    rows = b"".join(b"\x00" + raw[y * size * 4:(y + 1) * size * 4] for y in range(size))

    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)  # 8bit RGBA
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


def ico_entry_dib(size):
    """ICO 안에 넣는 32bpp BMP(DIB). 높이는 2배(XOR + AND 마스크), 행은 아래부터."""
    raw = render(size)
    header = struct.pack("<IiiHHIIiiII", 40, size, size * 2, 1, 32, 0, 0, 0, 0, 0, 0)
    xor = bytearray()
    for y in range(size - 1, -1, -1):
        for x in range(size):
            i = (y * size + x) * 4
            r, g, b, a = raw[i:i + 4]
            xor += bytes((b, g, r, a))
    row_bytes = ((size + 31) // 32) * 4
    and_mask = b"\x00" * (row_bytes * size)
    return header + bytes(xor) + and_mask


def ico(sizes):
    entries = [ico_entry_dib(s) for s in sizes]
    head = struct.pack("<HHH", 0, 1, len(sizes))
    offset = 6 + 16 * len(sizes)
    dirs = b""
    for s, data in zip(sizes, entries):
        dirs += struct.pack("<BBBBHHII", s if s < 256 else 0, s if s < 256 else 0, 0, 0, 1, 32, len(data), offset)
        offset += len(data)
    return head + dirs + b"".join(entries)


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, size in (("32x32.png", 32), ("128x128.png", 128), ("128x128@2x.png", 256), ("icon.png", 512)):
        with open(os.path.join(OUT, name), "wb") as f:
            f.write(png(size))
    with open(os.path.join(OUT, "icon.ico"), "wb") as f:
        f.write(ico([16, 32, 48]))


if __name__ == "__main__":
    main()
