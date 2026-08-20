#!/usr/bin/env python3
"""Verify the structure of a JPEG-based Android Motion Photo."""

from pathlib import Path
import re
import sys


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: verify_motion_photo.py <file_MP.jpg>")
        return 2
    path = Path(sys.argv[1])
    data = path.read_bytes()
    if not data.startswith(b"\xff\xd8"):
        raise SystemExit("FAIL: not a JPEG")
    if b"GCamera:MotionPhoto=\"1\"" not in data:
        raise SystemExit("FAIL: MotionPhoto XMP flag missing")
    if b"OpCamera:OLivePhotoVersion=\"2\"" not in data:
        raise SystemExit("FAIL: OPPO O-Live Photo V2 XMP missing")
    if b"oplus_10485792" not in data:
        raise SystemExit("FAIL: OPPO EXIF UserComment marker missing")
    match = re.search(rb"Item:Semantic=\"MotionPhoto\" Item:Length=\"(\d+)\"", data)
    if not match:
        raise SystemExit("FAIL: video length missing")
    video_length = int(match.group(1))
    video = data[-video_length:]
    if len(video) < 12 or video[4:8] != b"ftyp":
        raise SystemExit("FAIL: appended MP4 header missing")
    print(f"OK: {path.name}, JPEG bytes={len(data)-video_length}, MP4 bytes={video_length}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
