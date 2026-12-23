#!/usr/bin/env python3
"""Generate a Windows x86-64 COFF `.syso` resource object embedding an `.ico` file.

Go's toolchain automatically links any `*_windows_amd64.syso` file placed in a
Windows package directory into the final PE `.rsrc` section, giving Windows
executables (both `DandelionReader.exe` and `DandelionReader-Setup-Windows-x64.exe`)
their native Explorer, taskbar, and shortcut icon without needing external tools.
"""

from __future__ import annotations

import struct
import sys
from pathlib import Path

RT_ICON = 3
RT_GROUP_ICON = 14
LANG_EN_US = 0x0409

IMAGE_FILE_MACHINE_AMD64 = 0x8664
IMAGE_SCN_CNT_INITIALIZED_DATA = 0x00000040
IMAGE_SCN_MEM_READ = 0x40000000
IMAGE_REL_AMD64_ADDR32NB = 0x0003
IMAGE_SYM_CLASS_STATIC = 3


def parse_ico(ico_bytes: bytes) -> list[tuple[bytes, bytes]]:
    """Return list of (16-byte ICONDIRENTRY, raw image payload) from a Windows .ico."""
    if len(ico_bytes) < 6:
        raise ValueError("ICO file too small")
    reserved, img_type, count = struct.unpack_from("<HHH", ico_bytes, 0)
    if reserved != 0 or img_type != 1 or count == 0:
        raise ValueError(f"Invalid ICO header: reserved={reserved}, type={img_type}, count={count}")
    entries: list[tuple[bytes, bytes]] = []
    for i in range(count):
        off = 6 + i * 16
        entry = ico_bytes[off : off + 16]
        if len(entry) < 16:
            raise ValueError("Truncated ICONDIRENTRY")
        bytes_in_res, image_offset = struct.unpack_from("<II", entry, 8)
        payload = ico_bytes[image_offset : image_offset + bytes_in_res]
        if len(payload) != bytes_in_res:
            raise ValueError(f"Truncated ICO image payload for entry {i}")
        entries.append((entry, payload))
    return entries


def build_group_icon(entries: list[tuple[bytes, bytes]]) -> bytes:
    """Build RT_GROUP_ICON (GRPICONDIR + GRPICONDIRENTRY[]) referencing RT_ICON IDs 1..N."""
    out = bytearray(struct.pack("<HHH", 0, 1, len(entries)))
    for idx, (entry, payload) in enumerate(entries, start=1):
        # ICONDIRENTRY first 12 bytes: bWidth, bHeight, bColorCount, bReserved, wPlanes, wBitCount, dwBytesInRes
        # GRPICONDIRENTRY replaces the trailing 4-byte offset with 2-byte nID.
        width, height, colors, reserved, planes, bpp, _ = struct.unpack_from("<BBBBHHI", entry, 0)
        out += struct.pack("<BBBBHHIH", width, height, colors, reserved, planes, bpp, len(payload), idx)
    return bytes(out)


def align4(n: int) -> int:
    return (n + 3) & ~3


def build_rsrc_section(resources: dict[int, dict[int, dict[int, bytes]]]) -> tuple[bytes, list[tuple[int, int]]]:
    """Build a Windows PE `.rsrc` section and list of (rsrc_offset, sym_idx) ADDR32NB relocations.

    resources: {type_id: {name_id: {lang_id: data_bytes}}}
    """
    type_ids = sorted(resources.keys())

    # Calculate directory table sizes
    # Level 1 (root): 16 + 8 * len(type_ids)
    # Level 2 (types): for each type: 16 + 8 * len(name_ids)
    # Level 3 (names): for each (type, name): 16 + 8 * len(lang_ids)
    # Data entries: 16 bytes each
    # Raw payloads: 4-byte aligned each
    offset = 16 + 8 * len(type_ids)

    type_dir_offsets: dict[int, int] = {}
    for tid in type_ids:
        type_dir_offsets[tid] = offset
        offset += 16 + 8 * len(resources[tid])

    name_dir_offsets: dict[tuple[int, int], int] = {}
    for tid in type_ids:
        for nid in sorted(resources[tid].keys()):
            name_dir_offsets[(tid, nid)] = offset
            offset += 16 + 8 * len(resources[tid][nid])

    data_entry_offsets: dict[tuple[int, int, int], int] = {}
    for tid in type_ids:
        for nid in sorted(resources[tid].keys()):
            for lid in sorted(resources[tid][nid].keys()):
                data_entry_offsets[(tid, nid, lid)] = offset
                offset += 16

    payload_offsets: dict[tuple[int, int, int], int] = {}
    for tid in type_ids:
        for nid in sorted(resources[tid].keys()):
            for lid in sorted(resources[tid][nid].keys()):
                offset = align4(offset)
                payload_offsets[(tid, nid, lid)] = offset
                offset += len(resources[tid][nid][lid])
    total_size = align4(offset)

    buf = bytearray(total_size)
    relocs: list[tuple[int, int]] = []

    def write_dir(pos: int, entries_list: list[tuple[int, int]]) -> None:
        # Characteristics, TimeDateStamp, MajorVersion, MinorVersion, NumberOfNamedEntries, NumberOfIdEntries
        struct.pack_into("<IIHHHH", buf, pos, 0, 0, 0, 0, 0, len(entries_list))
        p = pos + 16
        for entry_id, val in entries_list:
            struct.pack_into("<II", buf, p, entry_id, val)
            p += 8

    # Level 1
    write_dir(0, [(tid, 0x80000000 | type_dir_offsets[tid]) for tid in type_ids])

    # Level 2
    for tid in type_ids:
        nids = sorted(resources[tid].keys())
        write_dir(
            type_dir_offsets[tid],
            [(nid, 0x80000000 | name_dir_offsets[(tid, nid)]) for nid in nids],
        )

    # Level 3
    for tid in type_ids:
        for nid in sorted(resources[tid].keys()):
            lids = sorted(resources[tid][nid].keys())
            write_dir(
                name_dir_offsets[(tid, nid)],
                [(lid, data_entry_offsets[(tid, nid, lid)]) for lid in lids],
            )

    # IMAGE_RESOURCE_DATA_ENTRY + raw payload bytes
    for tid in type_ids:
        for nid in sorted(resources[tid].keys()):
            for lid in sorted(resources[tid][nid].keys()):
                de_off = data_entry_offsets[(tid, nid, lid)]
                p_off = payload_offsets[(tid, nid, lid)]
                payload = resources[tid][nid][lid]
                # DataRVA starts as offset within `.rsrc`; ADDR32NB relocation against `.rsrc` symbol (index 0)
                # makes the linker turn it into the section-relative RVA in the final PE image.
                struct.pack_into("<IIII", buf, de_off, p_off, len(payload), 0, 0)
                relocs.append((de_off, 0))
                buf[p_off : p_off + len(payload)] = payload

    return bytes(buf), relocs


def build_coff_syso(ico_bytes: bytes) -> bytes:
    entries = parse_ico(ico_bytes)
    group_icon = build_group_icon(entries)

    resources: dict[int, dict[int, dict[int, bytes]]] = {
        RT_ICON: {idx: {LANG_EN_US: payload} for idx, (_, payload) in enumerate(entries, start=1)},
        RT_GROUP_ICON: {1: {LANG_EN_US: group_icon}},
    }

    rsrc_data, relocs = build_rsrc_section(resources)

    # COFF layout:
    # - 20-byte COFF File Header
    # - 40-byte Section Header (`.rsrc`)
    # - rsrc_data
    # - relocs (10 bytes each)
    # - 1 symbol entry for `.rsrc` (18 bytes)
    # - 4-byte empty string table (size = 4)
    ptr_raw_data = 20 + 40
    ptr_relocs = ptr_raw_data + len(rsrc_data)
    ptr_symtab = ptr_relocs + len(relocs) * 10

    file_header = struct.pack(
        "<HHIIIHH",
        IMAGE_FILE_MACHINE_AMD64,
        1,              # NumberOfSections
        0,              # TimeDateStamp
        ptr_symtab,     # PointerToSymbolTable
        1,              # NumberOfSymbols
        0,              # SizeOfOptionalHeader
        0,              # Characteristics
    )

    sec_header = struct.pack(
        "<8sIIIIIIHHI",
        b".rsrc\x00\x00\x00",
        0,              # VirtualSize (0 in object files)
        0,              # VirtualAddress
        len(rsrc_data), # SizeOfRawData
        ptr_raw_data,   # PointerToRawData
        ptr_relocs,     # PointerToRelocations
        0,              # PointerToLinenumbers
        len(relocs),    # NumberOfRelocations
        0,              # NumberOfLinenumbers
        IMAGE_SCN_CNT_INITIALIZED_DATA | IMAGE_SCN_MEM_READ,
    )

    reloc_bytes = bytearray()
    for vaddr, sym_idx in relocs:
        reloc_bytes += struct.pack("<IIH", vaddr, sym_idx, IMAGE_REL_AMD64_ADDR32NB)

    # Symbol 0: `.rsrc` section symbol (section 1, value 0, static)
    sym_entry = struct.pack(
        "<8sIhHBB",
        b".rsrc\x00\x00\x00",
        0,                      # Value
        1,                      # SectionNumber (1-based)
        0,                      # Type
        IMAGE_SYM_CLASS_STATIC, # StorageClass
        0,                      # NumberOfAuxSymbols
    )

    string_table = struct.pack("<I", 4)

    return file_header + sec_header + rsrc_data + bytes(reloc_bytes) + sym_entry + string_table


def main() -> int:
    if len(sys.argv) != 3:
        print(f"Usage: {sys.argv[0]} <input.ico> <output_windows_amd64.syso>", file=sys.stderr)
        return 2
    ico_path = Path(sys.argv[1])
    out_path = Path(sys.argv[2])
    syso_bytes = build_coff_syso(ico_path.read_bytes())
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(syso_bytes)
    print(f"Generated Windows resource object: {out_path} ({len(syso_bytes)} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
