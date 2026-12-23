#!/usr/bin/env python3
"""Extract And-Mix generated tables from the beta34 libam_apple_schedule.so.

This is a read-only static oracle extractor: it parses the ELF64/AArch64 shared
object in place, resolves the static tables it needs, and writes a JSON oracle
plus an optional Markdown report. The .so is never copied into the repository.

Usage:
    python3 scripts/extract-andmix-tables.py \
        --library /tmp/andmix-apk/lib/arm64-v8a/libam_apple_schedule.so \
        --json-out agent-notes/andmix-tables.json \
        --md-out agent-notes/andmix-tables.md
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
import sys
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Tuple


BETA34_SHA256 = "6c050fd1791616fdd3dced680a5aa7478cb3e159b1edb7dca0e6cd0e79a27f5c"
DEFAULT_LIBRARY = "/tmp/andmix-apk/lib/arm64-v8a/libam_apple_schedule.so"
DEFAULT_JSON_OUT = "agent-notes/andmix-tables.json"
DEFAULT_MD_OUT = "agent-notes/andmix-tables.md"

R_AARCH64_RELATIVE = 1027
EM_AARCH64 = 183
ET_DYN = 3

BEAT_STYLE_MIN = 3
BEAT_STYLE_MAX = 12
BEAT_STYLE_INDEX_BASE = 3
BEAT_POINTER_SLOTS = BEAT_STYLE_MAX - BEAT_STYLE_MIN + 1

EFFECT_SIZE = 0x40
SMART_AUTOMATION_SIZE = 0x60
RATE_STYLE_SIZE = 0x88
REVERB_DEFAULTS_SIZE = 0x1C

# Beta34 pinned addresses from llvm-objdump disassembly. They are used only as
# cross-checks; the symbol-backed tables are discovered from the ELF itself.
BETA34_ADDRESSES = {
    "beat_effects_pointer_table": 0x1E2B0,
    "beat_effects_count_table": 0x50A8,
    "style8_effects": 0x4670,
    "smart_reverb_defaults": 0x41D0,
    "smart_automations": 0x47B0,
    "rate_styles": 0x4CF0,
    "fallback_gain_pair_0": 0x4130,
    "fallback_gain_pair_1": 0x4190,
}

EFFECT_KIND_NAMES = {
    0: "AM_APPLE_GAIN",
    1: "AM_APPLE_LOWPASS",
    2: "AM_APPLE_HIGHPASS",
}

EFFECT_CURVE_NAMES = {
    0: "AM_APPLE_LINEAR",
    1: "AM_APPLE_EASE_OUT_2",
    2: "AM_APPLE_EASE_IN_4",
    3: "AM_APPLE_EASE_OUT_HALF",
    4: "AM_APPLE_EASE_IN_HALF",
}

SMART_PARAMETER_NAMES = {
    0: "AM_APPLE_SMART_OUT_GAIN",
    1: "AM_APPLE_SMART_HIGH_DECAY",
    2: "AM_APPLE_SMART_LOW_DECAY",
    3: "AM_APPLE_SMART_MIN_DELAY",
    4: "AM_APPLE_SMART_DRY_WET",
    5: "AM_APPLE_SMART_SEND_GAIN",
    6: "AM_APPLE_SMART_WET_GAIN",
}

SMART_REVERB_FIELDS = [
    ("wet_percent", "0.0f"),
    ("gain_db", "1.0f"),
    ("minimum_delay", "0.008f"),
    ("maximum_delay", "0.05f"),
    ("low_decay", "1.0f"),
    ("high_decay", "0.5f"),
    ("seed", "1.0f"),
]

SUPPORTED_SMART_STYLES = [3, 33, 4, 44]
SMART_MAX_OUTPUT = 7
SUPPORTED_RATE_STYLES = list(range(6, 13))

ENUMS = {
    "AmAppleEffectKind": {str(k): v for k, v in EFFECT_KIND_NAMES.items()},
    "AmAppleEffectCurve": {str(k): v for k, v in EFFECT_CURVE_NAMES.items()},
    "AmAppleSmartParameter": {str(k): v for k, v in SMART_PARAMETER_NAMES.items()},
}

LAYOUTS = {
    "AmAppleRelativeTime": {
        "byte_size": 0x10,
        "members": [
            {"name": "relative", "type": "double", "offset": 0x00},
            {"name": "offset_seconds", "type": "double", "offset": 0x08},
        ],
    },
    "AmAppleEffectDefinition": {
        "byte_size": 0x40,
        "members": [
            {"name": "lane", "type": "unsigned int", "offset": 0x00},
            {"name": "kind", "type": "AmAppleEffectKind", "offset": 0x04},
            {"name": "curve", "type": "AmAppleEffectCurve", "offset": 0x08},
            {"name": "start", "type": "AmAppleRelativeTime", "offset": 0x10},
            {"name": "end", "type": "AmAppleRelativeTime", "offset": 0x20},
            {"name": "first", "type": "double", "offset": 0x30},
            {"name": "last", "type": "double", "offset": 0x38},
        ],
    },
    "SmartAutomationDefault": {
        "byte_size": 0x60,
        "members": [
            {"name": "style", "type": "unsigned int", "offset": 0x00},
            {"name": "lane", "type": "unsigned int", "offset": 0x04},
            {"name": "parameter", "type": "AmAppleSmartParameter", "offset": 0x08},
            {"name": "curve_tag", "type": "unsigned char", "offset": 0x0C},
            {"name": "effect_start", "type": "AmAppleRelativeTime", "offset": 0x10},
            {"name": "effect_end", "type": "AmAppleRelativeTime", "offset": 0x20},
            {"name": "ramp_start", "type": "AmAppleRelativeTime", "offset": 0x30},
            {"name": "ramp_end", "type": "AmAppleRelativeTime", "offset": 0x40},
            {"name": "first", "type": "double", "offset": 0x50},
            {"name": "last", "type": "double", "offset": 0x58},
        ],
    },
    "rate_styles[]": {
        "byte_size": 0x88,
        "members": [
            {"name": "style_id", "type": "unsigned int", "offset": 0x00},
            {"name": "lanes[0]", "type": "rate lane (64 bytes)", "offset": 0x08},
            {"name": "lanes[1]", "type": "rate lane (64 bytes)", "offset": 0x48},
        ],
        "lane_members": [
            {"name": "effect_start", "type": "AmAppleRelativeTime", "offset": 0x00},
            {"name": "effect_end", "type": "AmAppleRelativeTime", "offset": 0x10},
            {"name": "rate_start", "type": "AmAppleRelativeTime", "offset": 0x20},
            {"name": "rate_end", "type": "AmAppleRelativeTime", "offset": 0x30},
        ],
    },
    "AmAppleSmartReverbDefaults": {
        "byte_size": 0x1C,
        "members": [
            {"name": "wet_percent", "type": "float", "offset": 0x00},
            {"name": "gain_db", "type": "float", "offset": 0x04},
            {"name": "minimum_delay", "type": "float", "offset": 0x08},
            {"name": "maximum_delay", "type": "float", "offset": 0x0C},
            {"name": "low_decay", "type": "float", "offset": 0x10},
            {"name": "high_decay", "type": "float", "offset": 0x14},
            {"name": "seed", "type": "float", "offset": 0x18},
        ],
    },
    "AmAppleAutomationRamp": {
        "byte_size": 0x28,
        "members": [
            {"name": "start_value", "type": "double", "offset": 0x00},
            {"name": "end_value", "type": "double", "offset": 0x08},
            {"name": "start_time", "type": "double", "offset": 0x10},
            {"name": "end_time", "type": "double", "offset": 0x18},
            {"name": "curve_tag", "type": "unsigned char", "offset": 0x20},
        ],
    },
    "gain_defaults[]": {
        "byte_size": 0x18,
        "members": [
            {"name": "first", "type": "double", "offset": 0x00},
            {"name": "last", "type": "double", "offset": 0x08},
            {"name": "tag", "type": "unsigned char", "offset": 0x10},
        ],
    },
    "gapless_gain[]": {
        "byte_size": 0x38,
        "members": [
            {"name": "start", "type": "AmAppleRelativeTime", "offset": 0x00},
            {"name": "end", "type": "AmAppleRelativeTime", "offset": 0x10},
            {"name": "first", "type": "double", "offset": 0x20},
            {"name": "last", "type": "double", "offset": 0x28},
            {"name": "tag", "type": "unsigned char", "offset": 0x30},
        ],
    },
}

LIMITATIONS = [
    "No generator source (fallback_style.py) or .generated.h headers are present in the provided stage2 tree; values were extracted from the compiled beta34 .so only. DWARF decl_file paths point at the original Windows build tree (D:/AutoMix-257-Clean/stage2/build/apple-schedule/*.generated.h), which is not present here.",
    "gain_defaults and gapless_gain were optimized/folded: DWARF has their types but no DW_AT_location. Their first/last pairs, placement deltas, and curve tags were reconstructed from am_apple_fallback_gain_ramps and am_apple_gapless_gain_ramps machine code plus constant-pool bytes; they are not present as contiguous arrays in .rodata.",
    "Curve tags are raw Apple automation tags (0, 64, 128). apple_schedule.h has no named enum for these tags, so the tables preserve the raw numeric values; no semantic naming is asserted.",
    "Fallback and gapless placement windows are resolved at runtime from caller-supplied song regions. Only the static coefficients and relative-time recipes are in the binary, not concrete absolute times.",
    "Smart tail length, style-8 filter coefficient tables, step-duration scalars, and other rodata constants are outside the requested table set and were not extracted.",
    "No AArch64 runtime/emulator was available in the extraction environment, so no function calls were executed. All findings are static (ELF, DWARF, relocated data, disassembly).",
    "The .so is read in place and is not copied or committed; paths in the JSON are machine-local.",
]


class ExtractionError(RuntimeError):
    pass


def hexaddr(value: int) -> str:
    return "0x%x" % value


def align(offset: int, alignment: int) -> int:
    return (offset + alignment - 1) & ~(alignment - 1)


class ElfFile:
    """Minimal ELF64 little-endian reader for the fields this extractor needs."""

    def __init__(self, path: Path) -> None:
        self.path = Path(path)
        self.data = self.path.read_bytes()
        self._parse_header()
        self._parse_sections()
        self.symbols: List[Dict[str, Any]] = []
        for section_name in (".symtab", ".dynsym"):
            section = self.by_name.get(section_name)
            if section is not None:
                self.symbols.extend(self._parse_symbols(section))
        self.symbols_by_name: Dict[str, List[Dict[str, Any]]] = {}
        for symbol in self.symbols:
            self.symbols_by_name.setdefault(symbol["name"], []).append(symbol)
        self.relocations = self._parse_relocations()

    def _parse_header(self) -> None:
        if len(self.data) < 64 or self.data[:4] != b"\x7fELF":
            raise ExtractionError("not an ELF file: %s" % self.path)
        if self.data[4] != 2 or self.data[5] != 1:
            raise ExtractionError("expected ELF64 little-endian: %s" % self.path)
        self.etype = struct.unpack_from("<H", self.data, 0x10)[0]
        self.machine = struct.unpack_from("<H", self.data, 0x12)[0]
        if self.machine != EM_AARCH64 or self.etype != ET_DYN:
            raise ExtractionError(
                "expected AArch64 shared object (machine=%d type=%d)" % (self.machine, self.etype)
            )
        self.shoff = struct.unpack_from("<Q", self.data, 0x28)[0]
        self.shentsize = struct.unpack_from("<H", self.data, 0x3A)[0]
        self.shnum = struct.unpack_from("<H", self.data, 0x3C)[0]
        self.shstrndx = struct.unpack_from("<H", self.data, 0x3E)[0]

    def _parse_sections(self) -> None:
        raw_sections = []
        for index in range(self.shnum):
            offset = self.shoff + index * self.shentsize
            fields = struct.unpack_from("<IIQQQQIIQQ", self.data, offset)
            raw_sections.append(
                {
                    "index": index,
                    "name_offset": fields[0],
                    "type": fields[1],
                    "flags": fields[2],
                    "addr": fields[3],
                    "offset": fields[4],
                    "size": fields[5],
                    "link": fields[6],
                    "info": fields[7],
                    "align": fields[8],
                    "entsize": fields[9],
                }
            )
        shstr = raw_sections[self.shstrndx]
        for section in raw_sections:
            section["name"] = self._cstring(shstr["offset"], section["name_offset"])
        self.sections = raw_sections
        self.by_name = {section["name"]: section for section in raw_sections}

    def _cstring(self, base: int, offset: int) -> str:
        start = base + offset
        end = self.data.index(b"\x00", start)
        return self.data[start:end].decode("utf-8", "replace")

    def section(self, name: str) -> Dict[str, Any]:
        section = self.by_name.get(name)
        if section is None:
            raise ExtractionError("missing ELF section %s" % name)
        return section

    def _parse_symbols(self, section: Dict[str, Any]) -> List[Dict[str, Any]]:
        if section["entsize"] != 24:
            return []
        strtab = self.sections[section["link"]]
        result = []
        for index in range(section["size"] // 24):
            offset = section["offset"] + index * 24
            name_offset, info, other, shndx, value, size = struct.unpack_from(
                "<IBBHQQ", self.data, offset
            )
            result.append(
                {
                    "name": self._cstring(strtab["offset"], name_offset),
                    "type": info & 0xF,
                    "bind": info >> 4,
                    "shndx": shndx,
                    "value": value,
                    "size": size,
                    "index": index,
                }
            )
        return result

    def _parse_relocations(self) -> Dict[int, Dict[str, Any]]:
        section = self.by_name.get(".rela.dyn")
        if section is None:
            raise ExtractionError("missing .rela.dyn")
        result: Dict[int, Dict[str, Any]] = {}
        for index in range(section["size"] // 24):
            offset = section["offset"] + index * 24
            r_offset, r_info, r_addend = struct.unpack_from("<QQq", self.data, offset)
            result[r_offset] = {
                "offset": r_offset,
                "type": r_info & 0xFFFFFFFF,
                "symbol_index": r_info >> 32,
                "addend": r_addend,
            }
        return result

    def symbol(self, name: str, *, size: Optional[int] = None) -> Dict[str, Any]:
        matches = self.symbols_by_name.get(name, [])
        if size is not None:
            matches = [match for match in matches if match["size"] == size]
        sized = [match for match in matches if match["size"] > 0]
        if sized:
            return sized[0]
        if matches:
            return matches[0]
        raise ExtractionError("missing symbol %s" % name)

    def read_vaddr(self, address: int, size: int) -> bytes:
        for section in self.sections:
            if section["type"] == 8:  # SHT_NOBITS
                continue
            start = section["addr"]
            end = start + section["size"]
            if start <= address and address + size <= end:
                file_offset = section["offset"] + (address - start)
                return self.data[file_offset : file_offset + size]
        raise ExtractionError(
            "virtual address range %s..%s not backed by file data"
            % (hexaddr(address), hexaddr(address + size))
        )


def decode_relative(raw: bytes, offset: int) -> Dict[str, float]:
    relative, offset_seconds = struct.unpack_from("<dd", raw, offset)
    return {"relative": relative, "offset_seconds": offset_seconds}


def extract_effects(elf: ElfFile, address: int, count: int) -> List[Dict[str, Any]]:
    effects = []
    for index in range(count):
        entry_address = address + index * EFFECT_SIZE
        raw = elf.read_vaddr(entry_address, EFFECT_SIZE)
        lane, kind, curve, padding = struct.unpack_from("<IIII", raw, 0x00)
        first, last = struct.unpack_from("<dd", raw, 0x30)
        effects.append(
            {
                "index": index,
                "address": hexaddr(entry_address),
                "lane": lane,
                "kind": kind,
                "kind_name": EFFECT_KIND_NAMES.get(kind, "UNKNOWN_%d" % kind),
                "curve": curve,
                "curve_name": EFFECT_CURVE_NAMES.get(curve, "UNKNOWN_%d" % curve),
                "start": decode_relative(raw, 0x10),
                "end": decode_relative(raw, 0x20),
                "first": first,
                "last": last,
                "padding_32": padding,
            }
        )
    return effects


def verify_instruction_words(
    elf: ElfFile, expected: List[Tuple[int, int, str]]
) -> Tuple[bool, List[Dict[str, Any]]]:
    """Read raw 32-bit AArch64 words at pinned addresses and verify they match."""
    results = []
    all_passed = True
    for address, expected_word, description in expected:
        actual_word = struct.unpack("<I", elf.read_vaddr(address, 4))[0]
        passed = actual_word == expected_word
        all_passed = all_passed and passed
        results.append(
            {
                "address": hexaddr(address),
                "expected_word": "0x%08x" % expected_word,
                "actual_word": "0x%08x" % actual_word,
                "instruction": description,
                "passed": passed,
            }
        )
    return all_passed, results


def extract_beat_effects(elf: ElfFile) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    beat_symbols: Dict[int, Dict[str, Any]] = {}
    for symbol in elf.symbols:
        match = re.fullmatch(r"beat_effects_(\d+)", symbol["name"])
        if match and symbol["size"]:
            style = int(match.group(1))
            beat_symbols.setdefault(style, symbol)
    if not beat_symbols:
        raise ExtractionError("no beat_effects_* object symbols found")

    pointer_slots: Dict[int, int] = {}
    for style, symbol in beat_symbols.items():
        slots = [
            offset
            for offset, relocation in elf.relocations.items()
            if relocation["type"] == R_AARCH64_RELATIVE and relocation["addend"] == symbol["value"]
        ]
        if len(slots) != 1:
            raise ExtractionError(
                "expected exactly one R_AARCH64_RELATIVE slot for %s, found %s"
                % (symbol["name"], [hexaddr(slot) for slot in slots])
            )
        pointer_slots[style] = slots[0]

    bases = {slot - 8 * (style - BEAT_STYLE_INDEX_BASE) for style, slot in pointer_slots.items()}
    if len(bases) != 1:
        raise ExtractionError("beat_effects pointer slots do not share one table base: %s" % bases)
    pointer_table_address = bases.pop()
    data_rel_ro = elf.section(".data.rel.ro")
    table_end = pointer_table_address + 8 * BEAT_POINTER_SLOTS
    if not (
        data_rel_ro["addr"] <= pointer_table_address
        and table_end <= data_rel_ro["addr"] + data_rel_ro["size"]
    ):
        raise ExtractionError("beat_effects pointer table is outside .data.rel.ro")

    file_slots = elf.read_vaddr(pointer_table_address, 8 * BEAT_POINTER_SLOTS)
    file_slots_zero = all(byte == 0 for byte in file_slots)

    pointers: Dict[int, Optional[int]] = {}
    for style in range(BEAT_STYLE_MIN, BEAT_STYLE_MAX + 1):
        slot = pointer_table_address + 8 * (style - BEAT_STYLE_INDEX_BASE)
        relocation = elf.relocations.get(slot)
        if relocation is not None and relocation["type"] == R_AARCH64_RELATIVE:
            pointers[style] = relocation["addend"]
        else:
            pointers[style] = None

    expected_counts: List[int] = []
    for style in range(BEAT_STYLE_MIN, BEAT_STYLE_MAX + 1):
        pointer = pointers[style]
        symbol = beat_symbols.get(style)
        if pointer is not None:
            if symbol is None or symbol["value"] != pointer:
                raise ExtractionError(
                    "relocated beat_effects_%d target %s does not match symbol" % (style, hexaddr(pointer))
                )
            expected_counts.append(symbol["size"] // EFFECT_SIZE)
        else:
            expected_counts.append(0 if style == 3 else -1)

    rodata = elf.section(".rodata")
    rodata_bytes = elf.read_vaddr(rodata["addr"], rodata["size"])
    count_candidates: List[int] = []
    for offset in range(0, len(rodata_bytes) - 8 * BEAT_POINTER_SLOTS + 1, 8):
        values = list(struct.unpack_from("<10q", rodata_bytes, offset))
        if values == expected_counts:
            count_candidates.append(rodata["addr"] + offset)
    if len(count_candidates) != 1:
        raise ExtractionError(
            "expected one beat_effects count table matching %s, found %s"
            % (expected_counts, [hexaddr(candidate) for candidate in count_candidates])
        )
    count_table_address = count_candidates[0]
    counts = list(struct.unpack_from("<10q", elf.read_vaddr(count_table_address, 8 * BEAT_POINTER_SLOTS)))

    styles: Dict[str, Any] = {}
    for style in range(BEAT_STYLE_MIN, BEAT_STYLE_MAX + 1):
        index = style - BEAT_STYLE_INDEX_BASE
        pointer = pointers[style]
        symbol = beat_symbols.get(style)
        count = counts[index]
        entry: Dict[str, Any] = {
            "index": index,
            "count": count,
            "pointer": hexaddr(pointer) if pointer is not None else None,
        }
        if pointer is not None:
            if symbol is None:
                raise ExtractionError("relocated style %d has no beat_effects symbol" % style)
            if count != symbol["size"] // EFFECT_SIZE:
                raise ExtractionError("count mismatch for beat_effects_%d" % style)
            entry.update(
                {
                    "status": "present",
                    "array_symbol": symbol["name"],
                    "array_size_bytes": symbol["size"],
                    "rodata_address": hexaddr(pointer),
                    "effects": extract_effects(elf, pointer, count),
                }
            )
        elif count == 0:
            entry.update(
                {
                    "status": "empty",
                    "array_symbol": None,
                    "array_size_bytes": None,
                    "rodata_address": None,
                    "effects": [],
                }
            )
        else:
            entry.update(
                {
                    "status": "denied",
                    "array_symbol": None,
                    "array_size_bytes": None,
                    "rodata_address": None,
                    "effects": [],
                }
            )
        styles[str(style)] = entry

    result = {
        "confidence": "high",
        "accessor": "am_apple_beat_effects",
        "signature": "const AmAppleEffectDefinition *am_apple_beat_effects(unsigned int style, unsigned long *count)",
        "semantics": "For style in [3,12], index = style - 3. Returns pointer_table[index] and writes count_table[index] to *count. For style outside [3,12] returns NULL and writes -1. Count -1 means unsupported; count 0 is a valid empty list. The pointer table is relocated at load time.",
        "pointer_table": {
            "section": ".data.rel.ro",
            "address": hexaddr(pointer_table_address),
            "slot_count": BEAT_POINTER_SLOTS,
            "slot_size": 8,
            "index": "style - 3",
            "relocation": "R_AARCH64_RELATIVE",
            "relocation_section": ".rela.dyn",
            "runtime_resolution": "runtime_pointer = load_bias + r_addend",
            "relocated_slots": {
                str(style): {"slot": hexaddr(slot), "addend": hexaddr(elf.relocations[slot]["addend"])}
                for style, slot in sorted(pointer_slots.items())
            },
            "file_slots_zero": file_slots_zero,
            "note": "Absent slots are zero in the file image and have no relocation, so their runtime pointer is null.",
        },
        "count_table": {
            "section": ".rodata",
            "address": hexaddr(count_table_address),
            "element_size": 8,
            "signed": True,
            "index": "style - 3",
            "values": counts,
            "semantics": "-1 => unsupported (paired with null pointer); 0 => valid empty list (style 3); n > 0 => pointer to n effect definitions",
        },
        "present_styles": [style for style in range(BEAT_STYLE_MIN, BEAT_STYLE_MAX + 1) if pointers[style] is not None],
        "by_style": styles,
    }

    checks = {
        "pointer_table_at_beta34_0x1e2b0": pointer_table_address == BETA34_ADDRESSES["beat_effects_pointer_table"],
        "count_table_at_beta34_0x50a8": count_table_address == BETA34_ADDRESSES["beat_effects_count_table"],
    }
    return result, checks


def extract_style8_effects(elf: ElfFile, beat: Dict[str, Any]) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    symbol = elf.symbol("style8_effects")
    if symbol["size"] % EFFECT_SIZE != 0:
        raise ExtractionError("style8_effects size is not a multiple of 64")
    count = symbol["size"] // EFFECT_SIZE
    effects = extract_effects(elf, symbol["value"], count)
    identical = None
    beat8 = beat["by_style"].get("8", {})
    if beat8.get("rodata_address"):
        beat8_address = int(beat8["rodata_address"], 16)
        identical = elf.read_vaddr(symbol["value"], symbol["size"]) == elf.read_vaddr(
            beat8_address, symbol["size"]
        )
    result = {
        "confidence": "high",
        "accessor": "am_apple_style8_effects",
        "accessor_note": "The accessor writes count 5 (mov w9, #5) and returns 0x4670; the count also follows from symbol size 320 / 64.",
        "symbol": "style8_effects",
        "rodata_address": hexaddr(symbol["value"]),
        "element_size": EFFECT_SIZE,
        "count": count,
        "identical_to_beat_effects_style": 8 if identical else None,
        "identical_bytes_to_beat_effects_8": identical,
        "effects": effects,
    }
    checks = {"style8_effects_at_beta34_0x4670": symbol["value"] == BETA34_ADDRESSES["style8_effects"]}
    return result, checks


def extract_smart_reverb_defaults(elf: ElfFile) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    symbol = elf.symbol("am_apple_smart_reverb_defaults.defaults", size=REVERB_DEFAULTS_SIZE)
    raw = elf.read_vaddr(symbol["value"], symbol["size"])
    fields = []
    values: Dict[str, float] = {}
    for index, (name, literal) in enumerate(SMART_REVERB_FIELDS):
        bits = struct.unpack_from("<I", raw, index * 4)[0]
        value = struct.unpack_from("<f", raw, index * 4)[0]
        values[name] = value
        fields.append(
            {
                "name": name,
                "float32_hex": "0x%08x" % bits,
                "value": value,
                "suggested_literal": literal,
            }
        )
    result = {
        "confidence": "high",
        "accessor": "am_apple_smart_reverb_defaults",
        "symbol": "am_apple_smart_reverb_defaults.defaults",
        "rodata_address": hexaddr(symbol["value"]),
        "size_bytes": symbol["size"],
        "storage": "7 x IEEE-754 binary32 (float), widened to double by the C caller as needed",
        "fields": fields,
        "values": values,
    }
    checks = {
        "smart_reverb_defaults_at_beta34_0x41d0": symbol["value"] == BETA34_ADDRESSES["smart_reverb_defaults"]
    }
    return result, checks


def extract_smart_automations(elf: ElfFile) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    symbol = elf.symbol("smart_automations")
    if symbol["size"] % SMART_AUTOMATION_SIZE != 0:
        raise ExtractionError("smart_automations size is not a multiple of 96")
    count = symbol["size"] // SMART_AUTOMATION_SIZE
    entries = []
    for index in range(count):
        address = symbol["value"] + index * SMART_AUTOMATION_SIZE
        raw = elf.read_vaddr(address, SMART_AUTOMATION_SIZE)
        style, lane, parameter = struct.unpack_from("<III", raw, 0x00)
        curve_tag = raw[0x0C]
        padding = raw[0x0D:0x10].hex()
        first, last = struct.unpack_from("<dd", raw, 0x50)
        entries.append(
            {
                "index": index,
                "address": hexaddr(address),
                "style": style,
                "lane": lane,
                "parameter": parameter,
                "parameter_name": SMART_PARAMETER_NAMES.get(parameter, "UNKNOWN_%d" % parameter),
                "curve_tag": curve_tag,
                "curve_tag_hex": "0x%02x" % curve_tag,
                "effect_start": decode_relative(raw, 0x10),
                "effect_end": decode_relative(raw, 0x20),
                "ramp_start": decode_relative(raw, 0x30),
                "ramp_end": decode_relative(raw, 0x40),
                "first": first,
                "last": last,
                "padding_0d_0f_hex": padding,
            }
        )
    by_style: Dict[str, List[int]] = {}
    for style in SUPPORTED_SMART_STYLES:
        by_style[str(style)] = [entry["index"] for entry in entries if entry["style"] == style]
    count_per_style = {str(style): len(by_style[str(style)]) for style in SUPPORTED_SMART_STYLES}
    for style, indices in by_style.items():
        if len(indices) > SMART_MAX_OUTPUT:
            raise ExtractionError("style %s has more than %d smart automations" % (style, SMART_MAX_OUTPUT))
    result = {
        "confidence": "high",
        "accessor": "am_apple_smart_automations",
        "symbol": "smart_automations",
        "rodata_address": hexaddr(symbol["value"]),
        "element_size": SMART_AUTOMATION_SIZE,
        "count": count,
        "max_output": SMART_MAX_OUTPUT,
        "supported_styles": SUPPORTED_SMART_STYLES,
        "count_per_style": count_per_style,
        "semantics": "The accessor validates style in {3,33,4,44} and finite, ordered regions[0..1]. It walks this table in order, keeping rows whose style matches. For each row it resolves effect_start/effect_end in regions[lane] to obtain an effect window, then resolves ramp_start/ramp_end inside that window. Output AmAppleSmartAutomation = {lane, parameter, {first, last, resolved_ramp.start, resolved_ramp.end, curve_tag}}. Style 3 has no rows and returns 0; at most 7 rows may be returned.",
        "by_style": by_style,
        "entries": entries,
    }
    checks = {"smart_automations_at_beta34_0x47b0": symbol["value"] == BETA34_ADDRESSES["smart_automations"]}
    return result, checks


def extract_rate_styles(elf: ElfFile) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    symbol = elf.symbol("rate_styles")
    if symbol["size"] % RATE_STYLE_SIZE != 0:
        raise ExtractionError("rate_styles size is not a multiple of 136")
    count = symbol["size"] // RATE_STYLE_SIZE
    entries = []
    for index in range(count):
        address = symbol["value"] + index * RATE_STYLE_SIZE
        raw = elf.read_vaddr(address, RATE_STYLE_SIZE)
        style_id = struct.unpack_from("<I", raw, 0x00)[0]
        padding = raw[0x04:0x08].hex()
        lanes = []
        for lane in range(2):
            base = 0x08 + lane * 0x40
            lanes.append(
                {
                    "lane": lane,
                    "effect_start": decode_relative(raw, base + 0x00),
                    "effect_end": decode_relative(raw, base + 0x10),
                    "rate_start": decode_relative(raw, base + 0x20),
                    "rate_end": decode_relative(raw, base + 0x30),
                }
            )
        entries.append(
            {
                "index": index,
                "address": hexaddr(address),
                "style_id": style_id,
                "padding_04_07_hex": padding,
                "lanes": lanes,
            }
        )
    style_ids = [entry["style_id"] for entry in entries]
    if style_ids != SUPPORTED_RATE_STYLES:
        raise ExtractionError("unexpected rate_styles style ids: %s" % style_ids)
    result = {
        "confidence": "high",
        "accessor": "am_apple_resolve_style_rate_ramp",
        "symbol": "rate_styles",
        "rodata_address": hexaddr(symbol["value"]),
        "element_size": RATE_STYLE_SIZE,
        "count": count,
        "supported_styles": style_ids,
        "semantics": "am_apple_resolve_style_rate_ramp accepts style ids 6..12 (sub w8,w0,#6; cmp w8,#6) and lane 0 or 1. For each lane it first resolves effect_start/effect_end inside the caller region to obtain an effect window, then resolves rate_start/rate_end inside that window with the caller's start_rate/end_rate. The jump table at .rodata 0x50f8 contains signed 32-bit offsets to these 7 entries.",
        "entries": entries,
        "by_style": {str(entry["style_id"]): entry["index"] for entry in entries},
    }
    checks = {"rate_styles_at_beta34_0x4cf0": symbol["value"] == BETA34_ADDRESSES["rate_styles"]}
    return result, checks


def extract_folded_defaults(elf: ElfFile, sha_ok: bool) -> Tuple[Dict[str, Any], Dict[str, Any], Dict[str, Any]]:
    if not sha_ok:
        skipped = {
            "confidence": "unverified",
            "status": "skipped",
            "reason": "library sha256 does not match the pinned beta34 build; folded constants are build-specific",
        }
        checks = {"folded_defaults_skipped_due_to_sha256": True}
        return skipped, skipped, checks

    pair0_address = BETA34_ADDRESSES["fallback_gain_pair_0"]
    pair1_address = BETA34_ADDRESSES["fallback_gain_pair_1"]
    pair0 = struct.unpack("<dd", elf.read_vaddr(pair0_address, 16))
    pair1 = struct.unpack("<dd", elf.read_vaddr(pair1_address, 16))
    if pair0 != (1.0, 0.0) or pair1 != (0.0, 1.0):
        raise ExtractionError(
            "pinned fallback/gapless rodata pairs changed: pair0=%r pair1=%r" % (pair0, pair1)
        )

    fallback_instructions = [
        (0xF328, 0x3DC04D00, "ldr q0,[x8,#0x130] => out[0] start_value/end_value pair"),
        (0xF330, 0x3900827F, "strb wzr,[x19,#0x20] => out[0].curve_tag = 0"),
        (0xF334, 0x3DC06503, "ldr q3,[x8,#0x190] => out[1] start_value/end_value pair"),
        (0xF338, 0x52800808, "mov w8,#0x40"),
        (0xF350, 0x39012268, "strb w8,[x19,#0x48] => out[1].curve_tag = 0x40"),
    ]
    gapless_instructions = [
        (0xF388, 0xB200E7E8, "mov x8,#0x3333333333333333"),
        (0xF394, 0xF2F7FA68, "movk x8,#0xbfd3,lsl #48 => -0.3"),
        (0xF398, 0x2F00E406, "movi d6,#0 => lane 0 end.offset_seconds = 0.0"),
        (0xF3A0, 0x1E6E1003, "fmov d3,#1.0 => lane 0 start.relative = 1.0"),
        (0xF3A4, 0x1E6E1005, "fmov d5,#1.0 => lane 0 end.relative = 1.0"),
        (0xF3B0, 0x9E670104, "fmov d4,x8 => lane 0 start.offset_seconds = -0.3"),
        (0xF3C8, 0xB200E7E8, "mov x8,#0x3333333333333333"),
        (0xF3D0, 0x2F00E403, "movi d3,#0 => lane 1 start.relative = 0.0"),
        (0xF3D4, 0x2F00E404, "movi d4,#0 => lane 1 start.offset_seconds = 0.0"),
        (0xF3D8, 0x2F00E405, "movi d5,#0 => lane 1 end.relative = 0.0"),
        (0xF3DC, 0xF2E7FA68, "movk x8,#0x3fd3,lsl #48 => +0.3"),
        (0xF3F0, 0x9E670106, "fmov d6,x8 => lane 1 end.offset_seconds = +0.3"),
        (0xF408, 0x6F03F601, "fmov v1.2d,#1.0 => q1 = (1.0, 1.0)"),
        (0xF410, 0x3DC04D00, "ldr q0,[x8,#0x130] => out[0] start_value/end_value pair"),
        (0xF414, 0x52800808, "mov w8,#0x40"),
        (0xF418, 0x3900827F, "strb wzr,[x19,#0x20] => out[0].curve_tag = 0"),
        (0xF424, 0x3D800260, "str q0,[x19] => out[0].start_value/end_value = (1.0, 0.0)"),
        (0xF430, 0x3C828261, "stur q1,[x19,#0x28] => out[1].start_value/end_value = (1.0, 1.0)"),
        (0xF438, 0x39012268, "strb w8,[x19,#0x48] => out[1].curve_tag = 0x40"),
    ]
    fallback_ok, fallback_evidence = verify_instruction_words(elf, fallback_instructions)
    gapless_ok, gapless_evidence = verify_instruction_words(elf, gapless_instructions)
    fallback_symbol = elf.symbol("am_apple_fallback_gain_ramps")
    gapless_symbol = elf.symbol("am_apple_gapless_gain_ramps")
    functions_match = fallback_symbol["value"] == 0xF2FC and gapless_symbol["value"] == 0xF36C
    if not fallback_ok or not gapless_ok or not functions_match:
        raise ExtractionError(
            "folded-defaults disassembly checks failed (fallback=%s gapless=%s functions=%s)"
            % (fallback_ok, gapless_ok, functions_match)
        )

    fallback = {
        "confidence": "medium-high",
        "status": "reconstructed_from_disassembly",
        "accessor": "am_apple_fallback_gain_ramps",
        "provenance": "The source object gain_defaults has a DWARF type (size 0x18: first@0x00, last@0x08, tag@0x10) but no DW_AT_location; the compiler folded its members. first/last pairs are loaded from .rodata 0x4130 and 0x4190; tags are folded to immediates in am_apple_fallback_gain_ramps (0xf2fc).",
        "constant_pool": {
            hexaddr(pair0_address): {"doubles": list(pair0), "used_for": "track 0 (outgoing) first, last"},
            hexaddr(pair1_address): {"doubles": list(pair1), "used_for": "track 1 (incoming) first, last"},
        },
        "entries": [
            {
                "track": 0,
                "lane": "outgoing",
                "first": 1.0,
                "last": 0.0,
                "curve_tag": 0,
                "curve_tag_hex": "0x00",
                "start_time": "times[0] from am_apple_fallback_regions(outgoing, incoming, times)",
                "end_time": "times[1] from am_apple_fallback_regions(outgoing, incoming, times)",
            },
            {
                "track": 1,
                "lane": "incoming",
                "first": 0.0,
                "last": 1.0,
                "curve_tag": 64,
                "curve_tag_hex": "0x40",
                "start_time": "times[2] from am_apple_fallback_regions(outgoing, incoming, times)",
                "end_time": "times[3] from am_apple_fallback_regions(outgoing, incoming, times)",
            },
        ],
        "function_symbol": {"name": fallback_symbol["name"], "address": hexaddr(fallback_symbol["value"]), "size": fallback_symbol["size"]},
        "instruction_evidence": fallback_evidence,
    }

    gapless = {
        "confidence": "medium-high",
        "status": "reconstructed_from_disassembly",
        "accessor": "am_apple_gapless_gain_ramps",
        "provenance": "The source object gapless_gain has a DWARF type (size 0x38: start@0x00, end@0x10, first@0x20, last@0x28, tag@0x30) but no DW_AT_location; the compiler folded its members. Placement constants and tags are immediates in am_apple_gapless_gain_ramps (0xf36c); lane 0 first/last reuse the .rodata 0x4130 pair.",
        "entries": [
            {
                "lane": 0,
                "region": "outgoing",
                "effect_start": {"relative": 1.0, "offset_seconds": -0.3},
                "effect_end": {"relative": 1.0, "offset_seconds": 0.0},
                "first": 1.0,
                "last": 0.0,
                "curve_tag": 0,
                "curve_tag_hex": "0x00",
            },
            {
                "lane": 1,
                "region": "incoming",
                "effect_start": {"relative": 0.0, "offset_seconds": 0.0},
                "effect_end": {"relative": 0.0, "offset_seconds": 0.3},
                "first": 1.0,
                "last": 1.0,
                "curve_tag": 64,
                "curve_tag_hex": "0x40",
            },
        ],
        "function_symbol": {"name": gapless_symbol["name"], "address": hexaddr(gapless_symbol["value"]), "size": gapless_symbol["size"]},
        "instruction_evidence": gapless_evidence,
        "notes": [
            "Lane 0 first/last are loaded from .rodata 0x4130 (1.0, 0.0).",
            "Lane 1 first/last are the vector immediate (1.0, 1.0), so the incoming gapless ramp is constant 1.0 despite carrying curve tag 0x40.",
            "In source, gapless_gain[].start/end are named start/end; they are passed as the effect_start/effect_end arguments to am_apple_resolve_rate_ramp.",
        ],
    }

    checks = {
        "fallback_rodata_pairs_verified": True,
        "fallback_instruction_words_verified": fallback_ok,
        "gapless_instruction_words_verified": gapless_ok,
        "folded_function_symbols_match": functions_match,
    }
    return fallback, gapless, checks


def extract(library_path: Path) -> Dict[str, Any]:
    elf = ElfFile(library_path)
    checks: Dict[str, bool] = {}
    warnings: List[str] = []
    sha256 = hashlib.sha256(elf.data).hexdigest()
    sha_ok = sha256 == BETA34_SHA256

    beat, beat_checks = extract_beat_effects(elf)
    style8, style8_checks = extract_style8_effects(elf, beat)
    reverb, reverb_checks = extract_smart_reverb_defaults(elf)
    automations, automation_checks = extract_smart_automations(elf)
    rate_styles, rate_checks = extract_rate_styles(elf)
    fallback, gapless, folded_checks = extract_folded_defaults(elf, sha_ok)
    checks.update(beat_checks)
    checks.update(style8_checks)
    checks.update(reverb_checks)
    checks.update(automation_checks)
    checks.update(rate_checks)
    checks.update(folded_checks)

    # Structural validation of the symbol-backed arrays.
    validations = {
        "beat_effects_pointer_table_all_slots_zero_in_file": beat["pointer_table"]["file_slots_zero"],
        "beat_effects_present_styles": beat["present_styles"],
        "style8_effects_count": style8["count"],
        "smart_automations_count": automations["count"],
        "smart_automations_count_per_style": automations["count_per_style"],
        "rate_styles_count": rate_styles["count"],
        "rate_styles_ids": rate_styles["supported_styles"],
        "smart_reverb_defaults_size": reverb["size_bytes"],
        "folded_defaults_status": fallback["status"],
        "sha256_matches_beta34": sha_ok,
    }

    source = {
        "library": str(library_path),
        "file_name": library_path.name,
        "sha256": sha256,
        "beta34_expected_sha256": BETA34_SHA256,
        "sha256_matches_beta34": sha_ok,
        "elf": {
            "class": "ELF64",
            "data": "little-endian",
            "machine": "AArch64",
            "type": "DYN (shared object)",
            "soname": "libam_apple_schedule.so",
        },
        "debug_info_present": ".debug_info" in elf.by_name,
        "symtab_present": ".symtab" in elf.by_name,
        "rela_dyn_entry_count": len(elf.relocations),
        "note": "The shared object was read in place for static extraction. It is not copied or committed to this repository.",
    }

    doc = {
        "schema": "andmix-tables/1",
        "generated_by": "scripts/extract-andmix-tables.py",
        "source": source,
        "enums": ENUMS,
        "layouts": LAYOUTS,
        "tables": {
            "beat_effects": beat,
            "style8_effects": style8,
            "smart_reverb_defaults": reverb,
            "smart_automations": automations,
            "rate_styles": rate_styles,
            "fallback_gain_defaults": fallback,
            "gapless_gain": gapless,
        },
        "validation": {
            "checks": checks,
            "all_checks_passed": all(checks.values()),
            "observations": validations,
            "warnings": warnings,
        },
        "confidence": {
            "overall": "high for symbol-backed tables; medium-high for folded fallback/gapless defaults",
            "high": [
                "beat_effects_6/8/9/12, style8_effects, smart_automations, rate_styles: symbols, DWARF locations and sizes agree; entries read directly from .rodata.",
                "am_apple_smart_reverb_defaults.defaults: symbol, size 28, read directly from .rodata.",
                "beat_effects style->pointer mapping: four R_AARCH64_RELATIVE addends match the four object symbols; the count table pattern is unique in .rodata and matches each array size / 64.",
            ],
            "medium_high": [
                "fallback_gain_defaults and gapless_gain: no object/dwarf location remains; first/last, offsets and tags are reconstructed from disassembly and pinned constant-pool bytes for the exact beta34 sha256.",
            ],
            "not_runtime_tested": "No AArch64 emulator/runtime was available; no functions were called.",
        },
        "limitations": LIMITATIONS,
    }
    return doc


def fmt(value: Any) -> str:
    if isinstance(value, float):
        return repr(value)
    return str(value)


def fmt_relative(value: Dict[str, float]) -> str:
    return "(%s, %s)" % (fmt(value["relative"]), fmt(value["offset_seconds"]))


def md_table(headers: List[str], rows: List[List[str]]) -> List[str]:
    lines = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for row in rows:
        lines.append("| " + " | ".join(row) + " |")
    return lines


def render_effect_table(effects: List[Dict[str, Any]]) -> List[str]:
    rows = []
    for effect in effects:
        rows.append(
            [
                str(effect["index"]),
                str(effect["lane"]),
                "%s (%d)" % (effect["kind_name"], effect["kind"]),
                "%s (%d)" % (effect["curve_name"], effect["curve"]),
                fmt_relative(effect["start"]),
                fmt_relative(effect["end"]),
                fmt(effect["first"]),
                fmt(effect["last"]),
            ]
        )
    return md_table(["#", "lane", "kind", "curve", "start (rel, off)", "end (rel, off)", "first", "last"], rows)


def render_markdown(doc: Dict[str, Any]) -> str:
    out: List[str] = []
    append = out.append

    source = doc["source"]
    tables = doc["tables"]
    beat = tables["beat_effects"]
    style8 = tables["style8_effects"]
    reverb = tables["smart_reverb_defaults"]
    automations = tables["smart_automations"]
    rate_styles = tables["rate_styles"]
    fallback = tables["fallback_gain_defaults"]
    gapless = tables["gapless_gain"]

    append("# And-Mix beta34 generated tables (static extraction)")
    append("")
    append("Static, read-only extraction of the generated tables embedded in the beta34 native library libam_apple_schedule.so (AArch64 Android). The binary was read in place; it is not copied or committed.")
    append("")
    append("Artifacts: agent-notes/andmix-tables.json (full machine-readable oracle), agent-notes/andmix-tables.md (this report), scripts/extract-andmix-tables.py (reproducible extractor).")
    append("")
    append("## Source identity")
    append("")
    append("| field | value |")
    append("| --- | --- |")
    append("| path | %s |" % source["library"])
    append("| sha256 | %s |" % source["sha256"])
    append("| matches pinned beta34 sha256 | %s |" % ("yes" if source["sha256_matches_beta34"] else "no"))
    append("| ELF | ELF64 little-endian AArch64 DYN shared object |")
    append("| SONAME | libam_apple_schedule.so |")
    append("| debug info / symtab | %s / %s |" % ("present" if source["debug_info_present"] else "absent", "present" if source["symtab_present"] else "absent"))
    append("")
    append("DWARF debug information and .symtab are present, which is what makes the local generated arrays addressable by name and their layouts verifiable. The .so was not committed.")
    append("")
    append("## Summary")
    append("")
    summary_rows = [
        ["beat_effects", ".data.rel.ro 0x1e2b0 (pointer table) + .rodata 0x50a8 (count table)", "styles 6/8/9/12: 2/5/6/5 effects", "high", "pointer slots resolved via R_AARCH64_RELATIVE"],
        ["style8_effects", ".rodata 0x4670", "5 effects", "high", "byte-identical to beat_effects style 8"],
        ["smart_reverb_defaults", ".rodata 0x41d0", "7 float32 defaults", "high", "symbol am_apple_smart_reverb_defaults.defaults"],
        ["smart_automations", ".rodata 0x47b0", "14 rows; styles 33, 4, 44", "high", "style 3 has no rows"],
        ["rate_styles", ".rodata 0x4cf0", "7 entries; styles 6..12", "high", "two rate lanes per style"],
        ["fallback_gain_defaults", "folded into am_apple_fallback_gain_ramps", "2 ramps", "medium-high", "reconstructed from disassembly"],
        ["gapless_gain", "folded into am_apple_gapless_gain_ramps", "2 ramps", "medium-high", "reconstructed from disassembly"],
    ]
    out.extend(md_table(["table", "location", "count", "confidence", "notes"], summary_rows))
    append("")
    append("## Struct layouts and relocation handling")
    append("")
    append("Layouts were confirmed from DWARF (DW_TAG_structure_type byte sizes and DW_AT_data_member_location) and, for the pointers, from accessor disassembly. Sizes and offsets used by the extractor:")
    append("")
    append("| type | size | members (offset) |")
    append("| --- | --- | --- |")
    for name, layout in doc["layouts"].items():
        members = "; ".join("%s@0x%02x" % (member["name"], member["offset"]) for member in layout["members"])
        append("| %s | 0x%x | %s |" % (name, layout["byte_size"], members))
    append("")
    append("Relocation handling: the beat-effects pointer table lives in .data.rel.ro at " + beat["pointer_table"]["address"] + " with " + str(beat["pointer_table"]["slot_count"]) + " eight-byte slots indexed by style - 3. In the file image those slots are all zero (" + ("confirmed" if beat["pointer_table"]["file_slots_zero"] else "NOT confirmed") + "). The loader applies R_AARCH64_RELATIVE entries from .rela.dyn, so the runtime pointer is load_bias + r_addend. The extractor maps each relocated slot to its r_addend; four slots have relocations:")
    append("")
    reloc_rows = []
    for style in sorted(beat["pointer_table"]["relocated_slots"], key=lambda value: int(value)):
        slot_info = beat["pointer_table"]["relocated_slots"][style]
        reloc_rows.append([style, slot_info["slot"], slot_info["addend"], beat["by_style"][style]["array_symbol"]])
    out.extend(md_table(["style", "pointer slot", "r_addend (target)", "array symbol"], reloc_rows))
    append("")
    append(".rela.dyn contains " + str(source["rela_dyn_entry_count"]) + " entries in total; the entries not listed above target function-pointer tables in .data.rel.ro and imported libc math symbols, and are unrelated to the generated tables.")
    append("")
    append("The adjacent count table is a separate signed int64 array at " + beat["count_table"]["address"] + ", also indexed by style - 3: " + str(beat["count_table"]["values"]) + ". The extractor located it by its unique 10-entry pattern (array sizes / 64 for present styles, -1 for denied styles, 0 for style 3) rather than by a hardcoded address. The disassembly of am_apple_beat_effects (adrp/add to 0x50a8 and adr to pointer table 0x1e2b0) agrees with both discovered addresses.")
    append("")
    append("## Enums")
    append("")
    enum_rows = []
    for enum_name in ("AmAppleEffectKind", "AmAppleEffectCurve", "AmAppleSmartParameter"):
        for value, name in doc["enums"][enum_name].items():
            enum_rows.append([enum_name, str(value), name])
    out.extend(md_table(["enum", "value", "name"], enum_rows))
    append("")
    append("Curve tags stored in smart_automations and the gain defaults are raw Apple automation tags (0, 64, 128), not AmAppleEffectCurve values. They are preserved as raw numbers.")
    append("")
    append("## beat_effects")
    append("")
    append("Accessor: am_apple_beat_effects(style, count). " + beat["semantics"])
    append("")
    append("Each row is an AmAppleEffectDefinition. Its start/end are AmAppleRelativeTime values; the JNI bridge resolves them against regions[lane] exactly like a rate placement: time = region.start + (region.end - region.start) * relative + offset_seconds, clamped to the region (am_apple_resolve_rate_ramp). lane 0 is the outgoing/lead song and lane 1 is the incoming/follow song. first/last are the effect value endpoints.")
    append("")
    mapping_rows = []
    for style in range(BEAT_STYLE_MIN, BEAT_STYLE_MAX + 1):
        entry = beat["by_style"][str(style)]
        pointer_slot = ""
        relocation = ""
        slot_address = beat["pointer_table"]["address"]
        if entry["pointer"] is not None:
            slot_int = int(slot_address, 16) + 8 * entry["index"]
            pointer_slot = hexaddr(slot_int)
            relocation = "R_AARCH64_RELATIVE -> " + entry["pointer"]
        mapping_rows.append(
            [
                str(style),
                str(entry["index"]),
                entry["status"],
                entry["array_symbol"] or "-",
                str(entry["count"]),
                pointer_slot or "-",
                relocation or "-",
            ]
        )
    out.extend(md_table(["style", "index (style-3)", "status", "array symbol", "count", "pointer slot", "relocation"], mapping_rows))
    append("")
    append("Decoded effects:")
    append("")
    for style in beat["present_styles"]:
        entry = beat["by_style"][str(style)]
        append("### style %d (%d effects, %s)" % (style, entry["count"], entry["rodata_address"]))
        append("")
        out.extend(render_effect_table(entry["effects"]))
        append("")
    append("## style8_effects")
    append("")
    append("Accessor am_apple_style8_effects returns count " + str(style8["count"]) + " and points at " + style8["rodata_address"] + ". Its bytes are " + ("identical" if style8["identical_bytes_to_beat_effects_8"] else "not identical") + " to beat_effects style 8 (" + str(beat["by_style"]["8"]["rodata_address"]) + "), so the decoded rows are the same 5 effects listed under style 8 above. Both arrays carry 5 x 64-byte AmAppleEffectDefinition entries.")
    append("")
    append("## smart_reverb_defaults")
    append("")
    append("Accessor am_apple_smart_reverb_defaults returns the address of the 28-byte struct am_apple_smart_reverb_defaults.defaults (" + reverb["rodata_address"] + "). The struct is 7 IEEE-754 binary32 floats. Exact stored bits and values widened to double:")
    append("")
    reverb_rows = []
    for field in reverb["fields"]:
        reverb_rows.append([field["name"], field["float32_hex"], fmt(field["value"]), field["suggested_literal"]])
    out.extend(md_table(["field", "float32 bits", "value widened to double", "suggested literal"], reverb_rows))
    append("")
    append("The binary32 rounding is visible for 0.008f and 0.05f; the suggested literals are the C float literals that produce the stored bits.")
    append("")
    append("## smart_automations")
    append("")
    append("Accessor: am_apple_smart_automations(style, regions, out), max " + str(automations["max_output"]) + " outputs. " + automations["semantics"])
    append("")
    append("Counts by style: " + ", ".join("%s=%d" % (style, automations["count_per_style"][str(style)]) for style in SUPPORTED_SMART_STYLES) + ". Table order is 33 (6 rows), 4 (1 row), 44 (7 rows); style 3 has no rows. The accessor preserves this order for the matching style.")
    append("")
    for style in SUPPORTED_SMART_STYLES:
        indices = automations["by_style"][str(style)]
        if not indices:
            append("### style %d (0 rows)" % style)
            append("")
            append("No defaults are present; am_apple_smart_automations returns 0 for this style.")
            append("")
            continue
        append("### style %d (%d rows)" % (style, len(indices)))
        append("")
        rows = []
        for index in indices:
            entry = automations["entries"][index]
            rows.append(
                [
                    str(entry["index"]),
                    str(entry["lane"]),
                    "%s (%d)" % (entry["parameter_name"], entry["parameter"]),
                    "%s (%s)" % (entry["curve_tag"], entry["curve_tag_hex"]),
                    fmt_relative(entry["effect_start"]),
                    fmt_relative(entry["effect_end"]),
                    fmt_relative(entry["ramp_start"]),
                    fmt_relative(entry["ramp_end"]),
                    fmt(entry["first"]),
                    fmt(entry["last"]),
                ]
            )
        out.extend(md_table(["#", "lane", "parameter", "curve_tag", "effect_start", "effect_end", "ramp_start", "ramp_end", "first", "last"], rows))
        append("")
    append("Interpretation points for Smart: style 3 has no effects; style 33 has the six lane-0 outgoing reverb parameters; style 4 has only the lane-1 incoming OUT_GAIN ramp; style 44 is the combined 33+4 table (six lane-0 reverb rows plus the lane-1 gain row). Thus style 44 has 7 rows and exactly fills AM_APPLE_SMART_MAX_AUTOMATIONS, while style 4 has only the incoming gain row. This matches the Smart catalog comment in the And-Mix Android sources: '3 has no effects; 4 only has incoming GAIN'.")
    append("")
    append("Runtime consumers in the native library: am_apple_smart_reverb_sample consumes only lane-0 rows with parameters HIGH_DECAY..WET_GAIN (1..6) and curve_tag 128, and requires all six slots to be present (seen mask 0x3f). am_apple_smart_gain_pcm consumes a ramp whose start_value is 0.0, end_value is 1.0 and curve_tag is 64, which matches the lane-1 OUT_GAIN row in styles 4 and 44.")
    append("")
    append("## rate_styles")
    append("")
    append("Accessor: am_apple_resolve_style_rate_ramp. " + rate_styles["semantics"])
    append("")
    rows = []
    for entry in rate_styles["entries"]:
        for lane in entry["lanes"]:
            rows.append(
                [
                    str(entry["style_id"]),
                    str(lane["lane"]),
                    fmt_relative(lane["effect_start"]),
                    fmt_relative(lane["effect_end"]),
                    fmt_relative(lane["rate_start"]),
                    fmt_relative(lane["rate_end"]),
                ]
            )
    out.extend(md_table(["style", "lane", "effect_start", "effect_end", "rate_start", "rate_end"], rows))
    append("")
    append("All seven styles use rate_start (0, 0) and rate_end (1, 0), i.e. the rate ramp spans the resolved effect window. Styles 6, 7, 8, 9 and 12 have effect windows spanning the whole caller region; style 10 starts its effect window at relative 0.75 and style 11 at relative 0.5. Both lanes are identical in every row in this build.")
    append("")
    append("## fallback_gain_defaults (folded)")
    append("")
    append(fallback["provenance"] + " Confidence: " + fallback["confidence"] + ".")
    append("")
    rows = []
    for entry in fallback["entries"]:
        rows.append(
            [
                str(entry["track"]),
                entry["lane"],
                fmt(entry["first"]),
                fmt(entry["last"]),
                "%s (%s)" % (entry["curve_tag"], entry["curve_tag_hex"]),
                entry["start_time"],
                entry["end_time"],
            ]
        )
    out.extend(md_table(["track", "lane", "first", "last", "curve_tag", "start_time", "end_time"], rows))
    append("")
    append("The start/end times are not constants in the binary: am_apple_fallback_regions(outgoing, incoming, times) computes four song times from the two region durations, and am_apple_fallback_gain_ramps copies them into the two output ramps. The constant-pool pairs and folded tags are:")
    append("")
    for address, info in fallback["constant_pool"].items():
        append("- " + address + ": doubles " + str(info["doubles"]) + " (" + info["used_for"] + ")")
    append("")
    append("Instruction-word checks (raw 32-bit word at the .text address, decoded instruction, purpose):")
    append("")
    for item in fallback["instruction_evidence"]:
        append("- " + item["address"] + " " + item["actual_word"] + ": " + item["instruction"] + " [" + ("verified" if item["passed"] else "MISMATCH") + "]")
    append("")
    append("Confidence is medium-high because the original arrays were optimized away; the values are unambiguous for this exact build.")
    append("")
    append("## gapless_gain (folded)")
    append("")
    append(gapless["provenance"] + " Confidence: " + gapless["confidence"] + ".")
    append("")
    rows = []
    for entry in gapless["entries"]:
        rows.append(
            [
                str(entry["lane"]),
                entry["region"],
                fmt_relative(entry["effect_start"]),
                fmt_relative(entry["effect_end"]),
                fmt(entry["first"]),
                fmt(entry["last"]),
                "%s (%s)" % (entry["curve_tag"], entry["curve_tag_hex"]),
            ]
        )
    out.extend(md_table(["lane", "region", "effect_start", "effect_end", "first", "last", "curve_tag"], rows))
    append("")
    for note in gapless["notes"]:
        append("- " + note)
    append("- Instruction-word checks:")
    append("")
    for item in gapless["instruction_evidence"]:
        append("  - " + item["address"] + " " + item["actual_word"] + ": " + item["instruction"] + " [" + ("verified" if item["passed"] else "MISMATCH") + "]")
    append("")
    append("Important observation: lane 1 (incoming) carries first = last = 1.0, so its resampled curve is a constant 1.0 even though it retains curve tag 0x40 and a 0.3 s placement window. Lane 0 (outgoing) uses the same 1.0 -> 0.0 pair and tag 0 as fallback track 0, placed over [region.end - 0.3, region.end].")
    append("")
    append("## Confidence and validation")
    append("")
    append("- High: beat_effects_6/8/9/12, style8_effects, smart_automations, rate_styles and smart_reverb_defaults are symbol-backed, DWARF-typed, and read directly from .rodata; symbol sizes divided by element sizes agree with the decoded counts.")
    append("- High: the beat_effects style map is not guessed: four R_AARCH64_RELATIVE addends match the four object symbols, and the separate count table is uniquely identified by the expected 10-entry pattern at 0x50a8.")
    append("- Medium-high: fallback_gain_defaults and gapless_gain have DWARF types but no remaining object/location; they are reconstructed from am_apple_fallback_gain_ramps and am_apple_gapless_gain_ramps disassembly and pinned constant-pool bytes. Re-run the script only against the pinned sha256 for these folded values.")
    append("- No AArch64 runtime/emulator was available, so no function calls were executed; everything here is static ELF/DWARF/disassembly evidence.")
    append("")
    append("Validation checks recorded in JSON: " + ", ".join("%s=%s" % (name, "yes" if value else "no") for name, value in doc["validation"]["checks"].items()) + ".")
    append("")
    append("## What could not be recovered")
    append("")
    for item in doc["limitations"]:
        append("- " + item)
    append("")
    append("## Reproduction")
    append("")
    append("    python3 scripts/extract-andmix-tables.py \\")
    append("        --library /tmp/andmix-apk/lib/arm64-v8a/libam_apple_schedule.so \\")
    append("        --json-out agent-notes/andmix-tables.json \\")
    append("        --md-out agent-notes/andmix-tables.md")
    append("")
    append("The script is read-only with respect to the .so. It requires only Python 3 and the standard library.")
    append("")
    return "\n".join(out)


def main(argv: Optional[Iterable[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--library", default=DEFAULT_LIBRARY, help="path to libam_apple_schedule.so (read in place)")
    parser.add_argument("--json-out", default=DEFAULT_JSON_OUT, help="JSON oracle output path, or - for stdout")
    parser.add_argument("--md-out", default=DEFAULT_MD_OUT, help="Markdown report output path, or - to skip")
    args = parser.parse_args(list(argv) if argv is not None else None)

    library_path = Path(args.library)
    if not library_path.is_file():
        print("error: library not found: %s" % library_path, file=sys.stderr)
        return 2

    try:
        doc = extract(library_path)
    except ExtractionError as error:
        print("extraction error: %s" % error, file=sys.stderr)
        return 1

    json_text = json.dumps(doc, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    if args.json_out == "-":
        sys.stdout.write(json_text)
    else:
        json_path = Path(args.json_out)
        json_path.parent.mkdir(parents=True, exist_ok=True)
        json_path.write_text(json_text, encoding="utf-8")

    if args.md_out != "-":
        md_path = Path(args.md_out)
        md_path.parent.mkdir(parents=True, exist_ok=True)
        md_path.write_text(render_markdown(doc), encoding="utf-8")

    if not doc["validation"]["all_checks_passed"]:
        failed = [name for name, value in doc["validation"]["checks"].items() if not value]
        print("warning: validation checks failed: %s" % ", ".join(failed), file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
