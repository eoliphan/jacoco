#!/usr/bin/env python3
# *******************************************************************************
# Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
# This program and the accompanying materials are made available under
# the terms of the Eclipse Public License 2.0 which is available at
# https://www.eclipse.org/legal/epl-2.0
#
# SPDX-License-Identifier: EPL-2.0
#
# Contributors:
#    Erich Oliphant - initial API and implementation
#
# *******************************************************************************
"""Conservative evidence-based starter TIA test selector (PROTOCOL=1).

Implements the ExternalProcessSelectorAdapter UTF-8 stdin/stdout wire protocol
using JaCoCo TIA per-test execution evidence (ADRs 0005-0009).

Selection policy:
1. Non-COMPLETE invocations (incomplete or widened evidence) are always
   selected (ADR-0008).
2. Method targets (className + memberName + memberDescriptor) match
   DIRECT_METHOD, SHARED_METHOD, UNRESOLVED_METHOD, or ENTERED_METHOD evidence.
3. Line targets (className + changedLines, such as Kotlin inline callees) match
   INLINE_FRAGMENT evidence whose SMAP source path corresponds to className
   (including Kotlin *Kt facade classes and inner classes) with overlapping
   lines, plus any invocation that hit className directly.
4. Non-method symbol targets without line numbers (such as compile-time inlined
   constants or source-only annotations) conservatively widen to all
   invocations because dynamic bytecode evidence alone cannot observe inlined
   literals. Downstream static LST selectors (for example, Moderne Prethink)
   narrow this case.
"""

from __future__ import annotations

import posixpath
import sys
from collections import defaultdict

EXPECTED_PROTOCOL = "1"
SELECTOR_VERSION = "0.1.0"
METHOD_RECORD_PREFIXES = (
    "DIRECT_METHOD\t",
    "SHARED_METHOD\t",
    "UNRESOLVED_METHOD\t",
    "ENTERED_METHOD\t",
)


def parse_lines(raw: str, context: str) -> set[int]:
    """Parse a comma-separated list of positive integer line numbers."""
    stripped = raw.strip()
    if not stripped:
        return set()
    parsed: set[int] = set()
    for token in stripped.split(","):
        cleaned = token.strip()
        if not cleaned:
            raise ValueError(f"Empty line number token in {context}: {raw!r}")
        try:
            line_no = int(cleaned)
        except ValueError as exc:
            raise ValueError(
                f"Invalid integer line number {cleaned!r} in {context}: {raw!r}"
            ) from exc
        if line_no <= 0:
            raise ValueError(
                f"Line number must be positive ({line_no}) in {context}: {raw!r}"
            )
        parsed.add(line_no)
    return parsed


def source_matches_class(source_file: str, vm_class_name: str) -> bool:
    """Check whether a Kotlin/JVM SMAP source path matches a VM internal class name."""
    norm_source = source_file.replace("\\", "/")
    norm_class = vm_class_name.replace("\\", "/")

    src_dir, src_base = posixpath.split(norm_source)
    cls_dir, cls_base = posixpath.split(norm_class)
    if src_dir and src_dir != cls_dir:
        return False

    src_stem, _ = posixpath.splitext(src_base)
    if not src_stem:
        return False

    # Outer class name before inner-class '$' suffix.
    outer_cls = cls_base.split("$", 1)[0]
    # Exact match, Kotlin file facade (*Kt), or inner class in the same source file.
    return outer_cls == src_stem or outer_cls == f"{src_stem}Kt"


def main() -> int:
    raw_input = sys.stdin.read()
    protocol: str | None = None
    op: str | None = None
    changed_targets: list[tuple[str, str, str, set[int]]] = []
    invocations: list[tuple[str, str]] = []
    methods_by_inv: dict[str, set[tuple[str, str, str]]] = defaultdict(set)
    classes_by_inv: dict[str, set[str]] = defaultdict(set)
    fragments_by_inv: dict[str, list[tuple[str, set[int]]]] = defaultdict(list)

    try:
        for line_idx, raw_line in enumerate(raw_input.splitlines(), start=1):
            if not raw_line:
                continue
            if raw_line.startswith("PROTOCOL="):
                protocol = raw_line[len("PROTOCOL=") :].strip()
                if protocol != EXPECTED_PROTOCOL:
                    print(
                        f"Unsupported PROTOCOL: {protocol!r} (expected {EXPECTED_PROTOCOL!r})",
                        file=sys.stderr,
                    )
                    return 2
            elif raw_line.startswith("OP="):
                op = raw_line[len("OP=") :].strip()
            elif raw_line.startswith("CHANGED_TARGET\t"):
                parts = raw_line.split("\t")
                if len(parts) < 2 or not parts[1]:
                    raise ValueError(
                        f"Malformed CHANGED_TARGET on line {line_idx}: missing className"
                    )
                while len(parts) < 5:
                    parts.append("")
                _, cls_name, member_name, member_desc, lines_raw = parts[:5]
                changed_targets.append(
                    (
                        cls_name,
                        member_name,
                        member_desc,
                        parse_lines(lines_raw, f"CHANGED_TARGET line {line_idx}"),
                    )
                )
            elif raw_line.startswith("INVOCATION\t"):
                parts = raw_line.split("\t")
                if len(parts) < 3 or not parts[1] or not parts[2]:
                    raise ValueError(
                        f"Malformed INVOCATION on line {line_idx}: expected 3 fields"
                    )
                invocations.append((parts[1], parts[2]))
            elif raw_line.startswith(METHOD_RECORD_PREFIXES):
                parts = raw_line.split("\t")
                if len(parts) < 5:
                    raise ValueError(
                        f"Malformed {parts[0]} on line {line_idx}: expected 5 fields"
                    )
                inv_id, cls_name, method_name, method_desc = (
                    parts[1],
                    parts[2],
                    parts[3],
                    parts[4],
                )
                methods_by_inv[inv_id].add((cls_name, method_name, method_desc))
                classes_by_inv[inv_id].add(cls_name)
            elif raw_line.startswith("INLINE_FRAGMENT\t"):
                parts = raw_line.split("\t")
                if len(parts) < 4:
                    raise ValueError(
                        f"Malformed INLINE_FRAGMENT on line {line_idx}: expected 4 fields"
                    )
                inv_id, source_file, lines_raw = parts[1], parts[2], parts[3]
                fragments_by_inv[inv_id].append(
                    (
                        source_file,
                        parse_lines(lines_raw, f"INLINE_FRAGMENT line {line_idx}"),
                    )
                )
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 2

    if protocol != EXPECTED_PROTOCOL:
        print(
            f"Unsupported PROTOCOL: {protocol!r} (expected {EXPECTED_PROTOCOL!r})",
            file=sys.stderr,
        )
        return 2

    if op not in ("VERSION", "SELECT"):
        print(f"Unsupported OP: {op!r}", file=sys.stderr)
        return 2

    print(f"VERSION={SELECTOR_VERSION}")

    if op == "VERSION":
        return 0

    selected: list[str] = []
    seen: set[str] = set()

    def select(inv_id: str) -> None:
        if inv_id not in seen:
            seen.add(inv_id)
            selected.append(inv_id)

    # Rule 1: Conservative widening for non-COMPLETE invocations (ADR-0008).
    for inv_id, completeness in invocations:
        if completeness != "COMPLETE":
            select(inv_id)

    # Rules 2-4: Evaluate each changed target against dynamic TIA evidence.
    for cls_name, member_name, member_desc, changed_lines in changed_targets:
        is_method_target = bool(member_name and member_desc)
        is_line_target = bool(changed_lines)
        is_symbol_only_target = bool(
            (member_name or member_desc)
            and not is_method_target
            and not is_line_target
        )

        if is_symbol_only_target:
            # Compile-time constants and non-method symbols cannot be tracked
            # purely by dynamic execution of the declaring class; widen
            # conservatively to all invocations.
            for inv_id, _ in invocations:
                select(inv_id)
            continue

        for inv_id, _ in invocations:
            if inv_id in seen:
                continue
            matched = False
            if is_method_target:
                if (cls_name, member_name, member_desc) in methods_by_inv[inv_id]:
                    matched = True
            if not matched and is_line_target:
                for source_file, frag_lines in fragments_by_inv[inv_id]:
                    if source_matches_class(source_file, cls_name) and (
                        frag_lines & changed_lines
                    ):
                        matched = True
                        break
                if not matched and cls_name in classes_by_inv[inv_id]:
                    matched = True
            if not matched and not is_method_target and not is_line_target:
                # Whole-class change without member or line detail.
                if cls_name in classes_by_inv[inv_id]:
                    matched = True
                else:
                    for source_file, _ in fragments_by_inv[inv_id]:
                        if source_matches_class(source_file, cls_name):
                            matched = True
                            break
            if matched:
                select(inv_id)

    for inv_id in selected:
        print(f"SELECTED={inv_id}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
