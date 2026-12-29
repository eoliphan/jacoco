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
"""Moderne Prethink + LST hybrid TIA external selector (PROTOCOL=1).

Bridges JaCoCo TIA's ExternalProcessSelectorAdapter UTF-8 stdin/stdout protocol
to Moderne CLI's Lossless Semantic Tree (LST) symbol index (`mod search` and
`mod navigate symbols`) and optional Moderne Prethink `TestMapping` CSV exports
(`io.moderne.prethink.testing.coverage.FindTestCoverage`).

Selection policy:
1. Non-COMPLETE invocations are always selected (ADR-0008).
2. Method targets (className + memberName + memberDescriptor) match dynamic TIA
   evidence (DIRECT_METHOD, SHARED_METHOD, UNRESOLVED_METHOD, ENTERED_METHOD)
   and any loaded Prethink TestMapping rows. When a method target has zero
   dynamic hits and resolves to an interface in the Moderne LST (for example,
   Spring Data JPA repository interfaces implemented via runtime proxies),
   static `call:` expansion maps callers back into dynamic TIA evidence and
   JUnit invocation IDs.
3. Line targets (className + changedLines) match INLINE_FRAGMENT SMAP evidence
   and direct class hits.
4. Symbol-only targets (such as compile-time inlined Java/Kotlin constants and
   source-only annotations that leave zero dynamic bytecode probes in the
   declaring class) are narrowed statically using Moderne's LST:
   - Confirms the declaring symbol exists in the built LST (fail-closed widen
     if the LST is missing the type or if any Moderne command fails).
   - Uses `mod search` (`ref.field:` / `annotated:`) with bounded transitive
     constant-field expansion and `mod navigate symbols` to map every reference
     site to its enclosing method, constructor, or class.
   - Joins resolved enclosing methods and classes against dynamic TIA per-test
     evidence, Prethink TestMapping, and direct JUnit invocation IDs.
   - Falls back conservatively to selecting all invocations on any unresolved
     reference site, truncated search result, or CLI error.
"""

from __future__ import annotations

import argparse
import csv
import os
import posixpath
import re
import subprocess
import sys
from collections import defaultdict, deque
from pathlib import Path

EXPECTED_PROTOCOL = "1"
WRAPPER_VERSION = "0.1.0"
MAX_CONSTANT_HOPS = 5
SEARCH_MAX_RESULTS = 10000

METHOD_RECORD_PREFIXES = (
    "DIRECT_METHOD\t",
    "SHARED_METHOD\t",
    "UNRESOLVED_METHOD\t",
    "ENTERED_METHOD\t",
)

ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
PROGRESS_PREFIX_RE = re.compile(r"^(?:\s*\d+%\s+)?\(\d+(?:\.\d+)?[a-z]+\)      ")
SYMBOL_LINE_RE = re.compile(
    r"^\s*(\d+)\s+(class|interface|enum|record|value|annotation|constructor|method|field|enum-member)\s+(.+?)\s*$"
)
MATCH_LINE_RE = re.compile(r"^\s{5,}(\d+):")
FILE_LINE_RE = re.compile(r"^    ([^\s>+!].*)$")
JUNIT_CLASS_RE = re.compile(r"\[class:([^\]]+)\]")
JUNIT_NESTED_CLASS_RE = re.compile(r"\[nested-class:([^\]]+)\]")
JUNIT_METHOD_RE = re.compile(r"\[(?:method|test-template):([^\(\]]+)\(")
OPENREWRITE_METHOD_NAME_RE = re.compile(r"\{name=([^,}]+)")


def strip_mod_line_prefix(line: str) -> str:
    """Strip optional ANSI escapes and Moderne CLI non-TTY progress prefixes."""
    cleaned = ANSI_RE.sub("", line)
    return PROGRESS_PREFIX_RE.sub("", cleaned)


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

    outer_cls = cls_base.split("$", 1)[0]
    return outer_cls == src_stem or outer_cls == f"{src_stem}Kt"


def vm_to_fqcn(vm_class: str) -> str:
    """Convert JVM internal class name (a/b/Foo$Bar) to dotted FQN (a.b.Foo$Bar)."""
    return vm_class.replace("/", ".")


def fqcn_to_vm(fqcn: str) -> str:
    """Convert dotted FQN (a.b.Foo$Bar) to JVM internal class name (a/b/Foo$Bar)."""
    return fqcn.replace(".", "/")


def parse_jvm_param_types(descriptor: str) -> list[str] | None:
    """Parse JVM method descriptor parameter types into readable type names."""
    if not descriptor.startswith("(") or ")" not in descriptor:
        return None
    params_part = descriptor[1 : descriptor.index(")")]
    params: list[str] = []
    i = 0
    n = len(params_part)
    prim = {
        "B": "byte",
        "C": "char",
        "D": "double",
        "F": "float",
        "I": "int",
        "J": "long",
        "S": "short",
        "Z": "boolean",
    }
    while i < n:
        dims = 0
        while i < n and params_part[i] == "[":
            dims += 1
            i += 1
        if i >= n:
            return None
        ch = params_part[i]
        if ch in prim:
            base = prim[ch]
            i += 1
        elif ch == "L":
            end = params_part.find(";", i)
            if end == -1:
                return None
            base = params_part[i + 1 : end].replace("/", ".")
            i = end + 1
        else:
            return None
        params.append(base + "[]" * dims)
    return params


def parse_symbol_method_sig(sig: str) -> tuple[str, str, list[str]] | None:
    """Parse 'a.b.Cls.method(int,java.lang.String)' into (vm_cls, method_name, param_types)."""
    paren = sig.find("(")
    if paren == -1 or not sig.endswith(")"):
        return None
    head = sig[:paren]
    params_raw = sig[paren + 1 : -1].strip()
    dot = head.rfind(".")
    if dot == -1:
        return None
    fqcn = head[:dot]
    method_name = head[dot + 1 :]
    params = (
        [p.strip() for p in params_raw.split(",") if p.strip()]
        if params_raw
        else []
    )
    return fqcn_to_vm(fqcn), method_name, params


def param_lists_compatible(sym_params: list[str], jvm_descriptor: str) -> bool:
    """Conservatively check if a Moderne symbol parameter list matches a JVM descriptor."""
    jvm_params = parse_jvm_param_types(jvm_descriptor)
    if jvm_params is None:
        return True
    if len(sym_params) != len(jvm_params):
        return False
    for sp, jp in zip(sym_params, jvm_params):
        sp_clean = re.sub(r"<.*>", "", sp).strip()
        if sp_clean == jp:
            continue
        sp_tail = sp_clean.rsplit(".", 1)[-1]
        jp_tail = jp.rsplit(".", 1)[-1]
        if sp_tail.lower() == jp_tail.lower():
            continue
        return False
    return True


def parse_invocation_class_method(inv_id: str) -> tuple[str | None, str | None]:
    """Extract (fqcn, methodName) from a JUnit 5 unique ID, including @Nested classes."""
    cls_m = JUNIT_CLASS_RE.search(inv_id)
    meth_m = JUNIT_METHOD_RE.search(inv_id)
    cls_name = cls_m.group(1) if cls_m else None
    if cls_name:
        nested = JUNIT_NESTED_CLASS_RE.findall(inv_id)
        if nested:
            cls_name = "$".join([cls_name, *nested])
    return (
        cls_name,
        meth_m.group(1) if meth_m else None,
    )


def extract_prethink_method_name(raw_method: str) -> str:
    """Extract bare method name from an OpenRewrite JavaType.Method string or plain name."""
    stripped = raw_method.strip()
    if not stripped:
        return ""
    m = OPENREWRITE_METHOD_NAME_RE.search(stripped)
    if m:
        return m.group(1).strip()
    if "(" in stripped:
        stripped = stripped[: stripped.index("(")]
    if "." in stripped:
        stripped = stripped.rsplit(".", 1)[-1]
    return stripped.strip()


class ModerneLstClient:
    """Thin wrapper over Moderne CLI (`mod`) operating on a built local LST."""

    def __init__(self, mod_bin: str, repo_path: Path) -> None:
        self.mod_bin = mod_bin
        self.repo_path = repo_path
        self._symbols_cache: dict[str, list[tuple[int, str, str]]] = {}

    def check_cli_version(self) -> str:
        proc = subprocess.run(
            [self.mod_bin, "--version"],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(
                f"mod --version failed (exit {proc.returncode}): {proc.stderr.strip()}"
            )
        text = (proc.stdout + "\n" + proc.stderr).strip()
        m = re.search(r"Moderne CLI\s+([0-9][^\s]*)", text)
        if not m:
            raise RuntimeError(
                f"Unable to parse Moderne CLI version from: {text!r}"
            )
        return m.group(1)

    def check_lst_present(self) -> None:
        build_dir = self.repo_path / ".moderne" / "build"
        if not build_dir.is_dir():
            raise RuntimeError(
                f"Moderne LST build directory not found: {build_dir}"
            )
        entries = [p for p in build_dir.iterdir() if p.is_dir()]
        if not entries:
            raise RuntimeError(f"No built Moderne LST found under: {build_dir}")

    def search_matches(self, query: str) -> tuple[list[tuple[str, int]], bool]:
        """Run `mod search <repo> <query> --output=plain`.

        Returns (list of (relative_file_path, line_no), truncated_or_incomplete).
        """
        proc = subprocess.run(
            [
                self.mod_bin,
                "search",
                str(self.repo_path),
                query,
                "--output=plain",
                f"-m={SEARCH_MAX_RESULTS}",
                "-y",
            ],
            capture_output=True,
            text=True,
            timeout=25,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(
                f"mod search failed (exit {proc.returncode}) for {query!r}: {proc.stderr.strip()}"
            )

        matches: list[tuple[str, int]] = []
        current_file: str | None = None
        truncated = False
        for raw_line in proc.stdout.splitlines():
            line = strip_mod_line_prefix(raw_line)
            if "incomplete" in line.lower() or "cap" in line.lower():
                if (
                    "truncated" in line.lower()
                    or "match cap" in line.lower()
                    or "limit" in line.lower()
                ):
                    truncated = True
            file_m = FILE_LINE_RE.match(line)
            if file_m:
                candidate = file_m.group(1).strip()
                if "/" in candidate or "." in candidate:
                    current_file = candidate
                continue
            line_m = MATCH_LINE_RE.match(line)
            if line_m and current_file:
                matches.append((current_file, int(line_m.group(1))))
        return matches, truncated

    def file_symbols(self, rel_path: str) -> list[tuple[int, str, str]]:
        """Run `mod navigate symbols <repo> <rel_path>` and return [(line, kind, name)]."""
        if rel_path in self._symbols_cache:
            return self._symbols_cache[rel_path]
        proc = subprocess.run(
            [self.mod_bin, "navigate", "symbols", str(self.repo_path), rel_path],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(
                f"mod navigate symbols failed (exit {proc.returncode}) for {rel_path!r}: {proc.stderr.strip()}"
            )
        symbols: list[tuple[int, str, str]] = []
        for raw_line in proc.stdout.splitlines():
            line = strip_mod_line_prefix(raw_line)
            m = SYMBOL_LINE_RE.match(line)
            if m:
                symbols.append((int(m.group(1)), m.group(2), m.group(3)))
        symbols.sort(key=lambda item: item[0])
        self._symbols_cache[rel_path] = symbols
        return symbols

    def declaration_kind(self, fqcn: str) -> tuple[str | None, bool]:
        """Return (declaration kind, truncated) for fqcn in the LST."""
        decl_matches, truncated = self.search_matches(f"sym:{fqcn}")
        if truncated or not decl_matches:
            return None, truncated
        for decl_file, decl_line in decl_matches:
            for s_line, s_kind, s_sig in self.file_symbols(decl_file):
                if s_line == decl_line and s_sig == fqcn:
                    return s_kind, False
        return "unknown", False

    def enclosing_symbol(
        self, rel_path: str, target_line: int
    ) -> tuple[str, str] | None:
        """Determine the innermost enclosing (kind, signature) for (rel_path, target_line)."""
        symbols = self.file_symbols(rel_path)
        if not symbols:
            return None

        exact = [s for s in symbols if s[0] == target_line]
        for kind_pref in (
            "field",
            "method",
            "constructor",
            "annotation",
            "class",
            "interface",
            "enum",
            "record",
        ):
            for _, kind, sig in exact:
                if kind == kind_pref:
                    return (kind, sig)

        source_path = self.repo_path / rel_path
        src_lines: list[str] | None = None
        if source_path.is_file():
            try:
                src_lines = source_path.read_text(
                    encoding="utf-8", errors="replace"
                ).splitlines()
            except OSError:
                src_lines = None

        preceding = [s for s in symbols if s[0] <= target_line]
        if not preceding:
            return None

        last_type: tuple[str, str] | None = None
        for sym_line, kind, sig in reversed(preceding):
            if kind in ("method", "constructor"):
                if src_lines is None or line_inside_brace_block(
                    src_lines, sym_line, target_line
                ):
                    return (kind, sig)
            elif kind == "field":
                if src_lines is None or line_inside_statement(
                    src_lines, sym_line, target_line
                ):
                    return (kind, sig)
            elif kind in ("class", "interface", "enum", "record", "annotation"):
                if last_type is None:
                    last_type = (kind, sig)
        return last_type


def line_inside_brace_block(
    src_lines: list[str], start_line: int, target_line: int
) -> bool:
    """Return True if target_line lies inside the brace block starting at start_line (1-indexed)."""
    if start_line > target_line or start_line < 1 or target_line > len(src_lines):
        return False
    depth = 0
    saw_open = False
    for idx in range(start_line - 1, target_line):
        text = strip_line_strings_and_comments(src_lines[idx])
        for ch in text:
            if ch == "{":
                depth += 1
                saw_open = True
            elif ch == "}":
                depth -= 1
                if saw_open and depth <= 0 and (idx + 1) < target_line:
                    return False
    return True


def line_inside_statement(
    src_lines: list[str], start_line: int, target_line: int
) -> bool:
    """Return True if target_line is part of a statement starting at start_line (before ';')."""
    if start_line > target_line or start_line < 1 or target_line > len(src_lines):
        return False
    for idx in range(start_line - 1, target_line - 1):
        text = strip_line_strings_and_comments(src_lines[idx])
        if ";" in text:
            return False
    return True


def strip_line_strings_and_comments(line: str) -> str:
    """Lightweight single-line stripper for brace/semicolon checks."""
    out: list[str] = []
    i = 0
    n = len(line)
    in_str: str | None = None
    while i < n:
        ch = line[i]
        if in_str:
            if ch == "\\" and i + 1 < n:
                i += 2
                continue
            if ch == in_str:
                in_str = None
            i += 1
            continue
        if ch == "/" and i + 1 < n and line[i + 1] == "/":
            break
        if ch in ('"', "'"):
            in_str = ch
            i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def load_prethink_test_mapping(
    csv_path: Path | None,
) -> dict[tuple[str, str], set[tuple[str, str]]]:
    """Load optional Moderne Prethink TestMapping CSV into (implVmClass, implMethod) -> {(testClass, testMethod)}."""
    mapping: dict[tuple[str, str], set[tuple[str, str]]] = defaultdict(set)
    if csv_path is None or not csv_path.is_file():
        return mapping
    with csv_path.open("r", encoding="utf-8", newline="") as handle:
        data_lines = [line for line in handle if not line.lstrip().startswith("#")]
    reader = csv.DictReader(data_lines)
    for row in reader:
        impl_cls = (row.get("implementationClass") or "").strip()
        impl_meth = extract_prethink_method_name(
            row.get("implementationMethod") or ""
        )
        test_cls = (row.get("testClass") or "").strip()
        test_meth = extract_prethink_method_name(row.get("testMethod") or "")
        if impl_cls and impl_meth and test_cls and test_meth:
            mapping[(fqcn_to_vm(impl_cls), impl_meth)].add((test_cls, test_meth))
    return mapping


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--repo", default=None)
    parser.add_argument("--mod", default=None)
    parser.add_argument("--prethink-test-mapping", default=None)
    ns, _ = parser.parse_known_args(argv)
    return ns


def main() -> int:
    cli_args = parse_args(sys.argv[1:])
    raw_input = sys.stdin.read()

    protocol: str | None = None
    op: str | None = None
    config: dict[str, str] = {}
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
            elif raw_line.startswith("CONFIG\t"):
                parts = raw_line.split("\t", 2)
                if len(parts) == 3:
                    config[parts[1].strip()] = parts[2].strip()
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

    mod_bin = (
        cli_args.mod
        or config.get("moderne.bin")
        or os.environ.get("TIA_MODERNE_BIN")
        or "mod"
    )
    repo_raw = (
        cli_args.repo
        or config.get("moderne.repo")
        or os.environ.get("TIA_MODERNE_REPO")
    )
    if not repo_raw:
        print(
            "Moderne LST repository path is not configured (set --repo, tia.selector.config.moderne.repo, or TIA_MODERNE_REPO)",
            file=sys.stderr,
        )
        return 1

    repo_path = Path(repo_raw).resolve()
    lst_client = ModerneLstClient(mod_bin=mod_bin, repo_path=repo_path)
    try:
        cli_version = lst_client.check_cli_version()
        lst_client.check_lst_present()
    except Exception as exc:
        print(f"Moderne LST unavailable: {exc}", file=sys.stderr)
        return 1

    prethink_csv_raw = (
        cli_args.prethink_test_mapping
        or config.get("prethink.testMapping")
        or os.environ.get("TIA_PRETHINK_TEST_MAPPING")
    )
    prethink_csv_path: Path | None = None
    if prethink_csv_raw:
        prethink_csv_path = Path(prethink_csv_raw).resolve()
        if not prethink_csv_path.is_file():
            print(
                f"Configured Prethink TestMapping CSV not found: {prethink_csv_path}",
                file=sys.stderr,
            )
            return 1

    reported_version = f"{WRAPPER_VERSION}+moderne-{cli_version}"
    print(f"VERSION={reported_version}")

    if op == "VERSION":
        return 0

    prethink_map = load_prethink_test_mapping(prethink_csv_path)

    inv_class_method: dict[str, tuple[str | None, str | None]] = {
        inv_id: parse_invocation_class_method(inv_id) for inv_id, _ in invocations
    }

    selected: list[str] = []
    seen: set[str] = set()

    def select(inv_id: str) -> None:
        if inv_id not in seen:
            seen.add(inv_id)
            selected.append(inv_id)

    def select_all() -> None:
        for inv_id, _ in invocations:
            select(inv_id)

    def select_by_prethink(vm_cls: str, method_name: str) -> None:
        for test_cls, test_meth in prethink_map.get((vm_cls, method_name), ()):
            for inv_id, _ in invocations:
                if inv_id in seen:
                    continue
                inv_cls, inv_meth = inv_class_method[inv_id]
                if inv_cls == test_cls and inv_meth == test_meth:
                    select(inv_id)

    def select_by_resolved_method(
        vm_cls: str, method_name: str, sym_params: list[str]
    ) -> None:
        select_by_prethink(vm_cls, method_name)
        fqcn = vm_to_fqcn(vm_cls)
        for inv_id, _ in invocations:
            if inv_id in seen:
                continue
            inv_cls, inv_meth = inv_class_method[inv_id]
            if inv_cls == fqcn and inv_meth == method_name:
                select(inv_id)
                continue
            for ev_cls, ev_meth, ev_desc in methods_by_inv[inv_id]:
                if (
                    ev_cls == vm_cls
                    and ev_meth == method_name
                    and param_lists_compatible(sym_params, ev_desc)
                ):
                    select(inv_id)
                    break

    def select_by_resolved_class(vm_cls: str) -> None:
        fqcn = vm_to_fqcn(vm_cls)
        for inv_id, _ in invocations:
            if inv_id in seen:
                continue
            if vm_cls in classes_by_inv[inv_id]:
                select(inv_id)
                continue
            inv_cls, _ = inv_class_method[inv_id]
            if inv_cls == fqcn:
                select(inv_id)
                continue
            for source_file, _ in fragments_by_inv[inv_id]:
                if source_matches_class(source_file, vm_cls):
                    select(inv_id)
                    break

    def select_from_lst_hits(
        hits: list[tuple[str, int]],
    ) -> tuple[bool, set[tuple[str, str, tuple[str, ...]]], set[str], set[tuple[str, str]]]:
        """Map LST search hits to enclosing methods, classes, and field symbols."""
        resolved_methods: set[tuple[str, str, tuple[str, ...]]] = set()
        resolved_classes: set[str] = set()
        chained_fields: set[tuple[str, str]] = set()
        for rel_file, hit_line in hits:
            try:
                enclosing = lst_client.enclosing_symbol(rel_file, hit_line)
            except Exception as exc:
                print(
                    f"LST navigate failed for {rel_file}:{hit_line}: {exc}",
                    file=sys.stderr,
                )
                return False, resolved_methods, resolved_classes, chained_fields
            if enclosing is None:
                return False, resolved_methods, resolved_classes, chained_fields

            kind, sig = enclosing
            if kind in ("method", "constructor"):
                parsed = parse_symbol_method_sig(sig)
                if parsed is None:
                    return False, resolved_methods, resolved_classes, chained_fields
                ev_vm_cls, ev_meth, ev_params = parsed
                resolved_methods.add((ev_vm_cls, ev_meth, tuple(ev_params)))
            elif kind == "field":
                dot = sig.rfind(".")
                if dot == -1:
                    return False, resolved_methods, resolved_classes, chained_fields
                next_fqcn, next_field = sig[:dot], sig[dot + 1 :]
                resolved_classes.add(fqcn_to_vm(next_fqcn))
                chained_fields.add((next_fqcn, next_field))
            elif kind in ("class", "interface", "enum", "record", "annotation"):
                resolved_classes.add(fqcn_to_vm(sig))
            else:
                return False, resolved_methods, resolved_classes, chained_fields
        return True, resolved_methods, resolved_classes, chained_fields

    def resolve_symbol_via_moderne_lst(cls_name: str, member_name: str) -> bool:
        """Resolve a symbol-only or annotation target using Moderne LST.

        Returns True if narrowing succeeded cleanly, False if caller must widen
        conservatively to all invocations.
        """
        root_fqcn = vm_to_fqcn(cls_name)
        try:
            decl_kind, decl_trunc = lst_client.declaration_kind(root_fqcn)
        except Exception as exc:
            print(f"LST sym check failed for {root_fqcn}: {exc}", file=sys.stderr)
            return False
        if decl_trunc or decl_kind is None:
            return False

        is_annotation = decl_kind == "annotation"
        worklist: deque[tuple[str, str, int]] = deque([(root_fqcn, member_name, 0)])
        visited_symbols: set[tuple[str, str]] = {(root_fqcn, member_name)}
        resolved_methods: set[tuple[str, str, tuple[str, ...]]] = set()
        resolved_classes: set[str] = set()

        while worklist:
            fqcn, mem, depth = worklist.popleft()
            if depth > MAX_CONSTANT_HOPS:
                return False

            queries: list[str] = []
            if mem:
                queries.append(f"ref.field:{fqcn}.{mem}")
            if is_annotation or not mem:
                queries.append(f"annotated:{fqcn}")

            for query in queries:
                try:
                    hits, truncated = lst_client.search_matches(query)
                except Exception as exc:
                    print(f"LST query failed for {query!r}: {exc}", file=sys.stderr)
                    return False
                if truncated:
                    return False

                ok, methods, classes, fields = select_from_lst_hits(hits)
                if not ok:
                    return False
                resolved_methods.update(methods)
                resolved_classes.update(classes)
                for next_fqcn, next_field in fields:
                    if (next_fqcn, next_field) not in visited_symbols:
                        visited_symbols.add((next_fqcn, next_field))
                        worklist.append((next_fqcn, next_field, depth + 1))

        for ev_vm_cls, ev_meth, ev_params_tuple in resolved_methods:
            select_by_resolved_method(ev_vm_cls, ev_meth, list(ev_params_tuple))
        for ev_vm_cls in resolved_classes:
            select_by_resolved_class(ev_vm_cls)
        return True

    def resolve_interface_method_via_moderne_lst(
        cls_name: str, member_name: str
    ) -> bool:
        """Expand static callers when a method target is declared on an interface with zero dynamic hits."""
        root_fqcn = vm_to_fqcn(cls_name)
        try:
            decl_kind, decl_trunc = lst_client.declaration_kind(root_fqcn)
        except Exception as exc:
            print(f"LST sym check failed for {root_fqcn}: {exc}", file=sys.stderr)
            return False
        if decl_trunc:
            return False
        if decl_kind != "interface":
            return True

        query = f"call:{root_fqcn}.{member_name}"
        try:
            hits, truncated = lst_client.search_matches(query)
        except Exception as exc:
            print(f"LST call query failed for {query!r}: {exc}", file=sys.stderr)
            return False
        if truncated:
            return False

        ok, resolved_methods, resolved_classes, _ = select_from_lst_hits(hits)
        if not ok:
            return False
        for ev_vm_cls, ev_meth, ev_params_tuple in resolved_methods:
            select_by_resolved_method(ev_vm_cls, ev_meth, list(ev_params_tuple))
        for ev_vm_cls in resolved_classes:
            select_by_resolved_class(ev_vm_cls)
        return True

    # Rule 1: Conservative widening for non-COMPLETE invocations (ADR-0008).
    for inv_id, completeness in invocations:
        if completeness != "COMPLETE":
            select(inv_id)

    # Rules 2-4: Evaluate each changed target.
    for cls_name, member_name, member_desc, changed_lines in changed_targets:
        is_method_target = bool(member_name and member_desc)
        is_line_target = bool(changed_lines)
        is_symbol_only_target = bool(
            (member_name or member_desc)
            and not is_method_target
            and not is_line_target
        )

        if is_symbol_only_target:
            if not resolve_symbol_via_moderne_lst(cls_name, member_name):
                select_all()
            continue

        dynamic_method_hit = False
        if is_method_target:
            select_by_prethink(cls_name, member_name)

        for inv_id, _ in invocations:
            matched = False
            if is_method_target:
                if (cls_name, member_name, member_desc) in methods_by_inv[inv_id]:
                    matched = True
                    dynamic_method_hit = True
            if inv_id in seen:
                continue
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
                if cls_name in classes_by_inv[inv_id]:
                    matched = True
                else:
                    for source_file, _ in fragments_by_inv[inv_id]:
                        if source_matches_class(source_file, cls_name):
                            matched = True
                            break
            if matched:
                select(inv_id)

        if is_method_target and not dynamic_method_hit:
            if not resolve_interface_method_via_moderne_lst(cls_name, member_name):
                select_all()

        if not is_method_target and not is_line_target:
            if not resolve_symbol_via_moderne_lst(cls_name, ""):
                select_all()

    for inv_id in selected:
        print(f"SELECTED={inv_id}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
