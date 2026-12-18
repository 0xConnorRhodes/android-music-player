#!/usr/bin/env python3
"""Generate the synthetic media test fixtures if they are missing.

Media files are a never-tracked class in this repo (estate gate rule),
so the four audio fixtures the TagReader unit tests read are not in
git. This script synthesizes them locally with ffmpeg: clearly
synthetic two-second sine tones carrying the tags the tests assert,
no real music. Generated files land in app/src/test/resources/
fixtures/ and are gitignored by the media patterns in .gitignore.

The ReplayGain values are the ones rsgain would write (track -7.89 dB,
album -9.12 dB, peaks 0.998871 / 0.999969). FLAC and MP3 fixtures are
pure ffmpeg (Vorbis comments; ID3v2.3 TXXX frames). The M4A's
ReplayGain values are freeform atoms (----:com.apple.iTunes:...) that
ffmpeg does not write, so they are injected into the ilst directly
here, the same bytes the mutagen-based original fixtures carried.

Run directly, or let Gradle run it: every unit test task depends on
the generateTestFixtures task this repo's app/build.gradle.kts
registers.
"""

import argparse
import struct
import subprocess
import sys
from pathlib import Path

FIXTURES_REL = Path("app/src/test/resources/fixtures")

TRACK_GAIN = "-7.89 dB"
ALBUM_GAIN = "-9.12 dB"
TRACK_PEAK = "0.998871"
ALBUM_PEAK = "0.999969"


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-y", "-v", "error", *args], check=True)


def sine_input() -> list[str]:
    return ["-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100"]


def gain_tags() -> list[tuple[str, str]]:
    return [
        ("title", "Gain Song"),
        ("artist", "Fixture Artist"),
        ("album", "Fixture Album"),
        ("album_artist", "Fixture Artist"),
        ("REPLAYGAIN_TRACK_GAIN", TRACK_GAIN),
        ("REPLAYGAIN_ALBUM_GAIN", ALBUM_GAIN),
        ("REPLAYGAIN_TRACK_PEAK", TRACK_PEAK),
        ("REPLAYGAIN_ALBUM_PEAK", ALBUM_PEAK),
    ]


def make_flacs(dest: Path) -> None:
    common = [*sine_input(), "-t", "2", "-codec:a", "flac"]
    plain = [("-metadata", "title=Plain Song"),
             ("-metadata", "artist=Fixture Artist"),
             ("-metadata", "album=Plain Album")]
    ffmpeg(*common, *flat(plain), str(dest / "plain.flac"))
    rg = [("-metadata", f"{k}={v}") for k, v in gain_tags()]
    rg.append(("-metadata", "track=3/9"))
    rg.append(("-metadata", "genre=Test"))
    ffmpeg(*common, *flat(rg), str(dest / "rg.flac"))


def flat(pairs: list[tuple[str, str]]) -> list[str]:
    return [item for pair in pairs for item in pair]


def make_mp3(dest: Path) -> None:
    rg = [("-metadata", f"{k}={v}") for k, v in gain_tags()]
    rg.append(("-metadata", "track=3/9"))
    ffmpeg(*sine_input(), "-t", "2", "-codec:a", "libmp3lame", "-b:a", "32k",
           "-id3v2_version", "3", *flat(rg), str(dest / "rg.mp3"))


def box(size: int, kind: bytes, payload: bytes) -> bytes:
    return struct.pack(">I", size) + kind + payload


def freeform(key: str, value: str) -> bytes:
    """One ---- freeform atom, mean com.apple.iTunes, UTF-8 data."""
    mean = box(8 + 4 + len(b"com.apple.iTunes"), b"mean",
               b"\x00\x00\x00\x00" + b"com.apple.iTunes")
    name = box(8 + 4 + len(key.encode()), b"name",
               b"\x00\x00\x00\x00" + key.encode())
    data = box(8 + 8 + len(value.encode()), b"data",
               b"\x00\x00\x00\x01" + b"\x00\x00\x00\x00" + value.encode())
    payload = mean + name + data
    return box(8 + len(payload), b"----", payload)


def inject_m4a_freeform(path: Path, values: list[tuple[str, str]]) -> None:
    """Append ---- freeform atoms to the file's ilst and grow the
    enclosing boxes (ilst, meta, udta, moov). ffmpeg leaves moov last,
    so patching these sizes shifts no chunk offset."""
    data = bytearray(path.read_bytes())

    def children(buf: bytearray, start: int, end: int):
        pos = start
        while pos + 8 <= end:
            size = struct.unpack_from(">I", buf, pos)[0]
            kind = bytes(buf[pos + 4:pos + 8])
            if size < 8 or pos + size > end:
                raise SystemExit(f"generate-test-fixtures: corrupt box at {pos} in {path}")
            yield pos, kind, size
            pos += size

    def find(buf, start, end, kind):
        for pos, k, size in children(buf, start, end):
            if k == kind:
                return pos, size
        raise SystemExit(f"generate-test-fixtures: no {kind.decode()} box in {path}")

    top_end = len(data)
    moov_pos, moov_size = find(data, 0, top_end, b"moov")
    moov_end = moov_pos + moov_size
    udta_pos, udta_size = find(data, moov_pos + 8, moov_end, b"udta")
    udta_end = udta_pos + udta_size
    meta_pos, meta_size = find(data, udta_pos + 8, udta_end, b"meta")
    meta_end = meta_pos + meta_size
    ilst_pos, ilst_size = find(data, meta_pos + 12, meta_end, b"ilst")  # +12: version/flags
    ilst_end = ilst_pos + ilst_size
    # The insertion point must sit inside every box we grow: ilst, meta,
    # udta, moov each end here because ilst is the last child of meta,
    # meta the last of udta, udta the last of moov.
    for inner, outer in ((ilst_end, meta_end), (meta_end, udta_end), (udta_end, moov_end)):
        if inner != outer:
            raise SystemExit(
                "generate-test-fixtures: unexpected m4a box layout in "
                f"{path}; the freeform injection needs ilst/meta/udta last"
            )
    new = b"".join(freeform(k, v) for k, v in values)
    data[ilst_end:ilst_end] = new
    added = len(new)
    for pos in (ilst_pos, meta_pos, udta_pos, moov_pos):
        size = struct.unpack_from(">I", data, pos)[0]
        struct.pack_into(">I", data, pos, size + added)
    path.write_bytes(bytes(data))


def make_m4a(dest: Path) -> None:
    target = dest / "rg.m4a"
    ffmpeg(*sine_input(), "-t", "2", "-codec:a", "aac", "-b:a", "32k",
           "-metadata", "title=Gain Song",
           "-metadata", "artist=Fixture Artist",
           "-metadata", "album=Fixture Album",
           "-metadata", "album_artist=Fixture Artist",
           "-metadata", "track=3",
           str(target))
    inject_m4a_freeform(target, gain_tags())


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=".",
                        help="repo root (default: current directory)")
    parser.add_argument("--force", action="store_true",
                        help="regenerate even if files already exist")
    args = parser.parse_args()
    dest = Path(args.root) / FIXTURES_REL
    wanted = [dest / "plain.flac", dest / "rg.flac", dest / "rg.m4a", dest / "rg.mp3"]
    if not args.force and all(p.is_file() for p in wanted):
        return 0
    dest.mkdir(parents=True, exist_ok=True)
    make_flacs(dest)
    make_mp3(dest)
    make_m4a(dest)
    for path in wanted:
        print(f"generated {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
