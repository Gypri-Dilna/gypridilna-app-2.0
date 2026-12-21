"""Release audit for the Android APK (run in CI before publishing, or locally).

Checks:
  * every ZIP entry decompresses and matches its CRC (catches corrupted builds)
  * native libraries ship for both ARM ABIs that real phones use
  * 64-bit native libraries are aligned for 16 KB memory pages (required on
    Android 15+ devices with 16 KB pages, otherwise the app fails to load them)
  * uncompressed .so files are 16 KB aligned inside the APK
Prints the SHA-256 so the release notes / updater can verify downloads.

Usage: python scripts/check_apk.py path/to/app.apk
"""
import hashlib
import struct
import sys
import zipfile

PAGE_16K = 16384
REQUIRED_ABIS = {"arm64-v8a", "armeabi-v7a"}


def elf_load_alignments(data: bytes):
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    is64 = data[4] == 2
    little = data[5] == 1
    e = "<" if little else ">"
    if is64:
        phoff, = struct.unpack_from(e + "Q", data, 0x20)
        phentsize, phnum = struct.unpack_from(e + "HH", data, 0x36)
    else:
        phoff, = struct.unpack_from(e + "I", data, 0x1C)
        phentsize, phnum = struct.unpack_from(e + "HH", data, 0x2A)
    aligns = []
    for i in range(phnum):
        off = phoff + i * phentsize
        p_type, = struct.unpack_from(e + "I", data, off)
        if p_type != 1:  # PT_LOAD
            continue
        if is64:
            p_align, = struct.unpack_from(e + "Q", data, off + 0x30)
        else:
            p_align, = struct.unpack_from(e + "I", data, off + 0x1C)
        aligns.append(p_align)
    return aligns


def main(path: str) -> int:
    problems = []
    with open(path, "rb") as f:
        raw = f.read()
    print(f"APK: {path}")
    print(f"Size: {len(raw)} bytes")
    print(f"SHA-256: {hashlib.sha256(raw).hexdigest()}")

    with zipfile.ZipFile(path) as z:
        bad = z.testzip()
        if bad:
            problems.append(f"corrupt ZIP entry: {bad}")

        libs = [i for i in z.infolist() if i.filename.startswith("lib/") and i.filename.endswith(".so")]
        abis = {i.filename.split("/")[1] for i in libs}
        print(f"Native ABIs: {', '.join(sorted(abis)) or 'none'}")
        if libs and not REQUIRED_ABIS <= abis:
            problems.append(f"missing ABIs for real phones: {sorted(REQUIRED_ABIS - abis)}")

        for info in libs:
            abi = info.filename.split("/")[1]
            data = z.read(info)
            if abi in ("arm64-v8a", "x86_64"):
                aligns = elf_load_alignments(data)
                if any(a < PAGE_16K for a in aligns):
                    problems.append(f"{info.filename}: LOAD segments aligned to {min(aligns)} (needs 16 KB)")
            if info.compress_type == zipfile.ZIP_STORED:
                # Data starts after the local header (30 bytes + name + extra).
                name_len, extra_len = struct.unpack_from("<HH", raw, info.header_offset + 26)
                data_off = info.header_offset + 30 + name_len + extra_len
                if data_off % PAGE_16K:
                    problems.append(f"{info.filename}: stored at offset {data_off}, not 16 KB aligned")
        print(f"Native libraries checked: {len(libs)}")

    if problems:
        print("\nFAILED:")
        for p in problems:
            print(f"  - {p}")
        return 1
    print("\nAll checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
