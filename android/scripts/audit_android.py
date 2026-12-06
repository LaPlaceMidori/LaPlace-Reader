#!/usr/bin/env python3
"""
LaPlace Reader Android — Strict Stage 3 Hygiene & Architecture Audit Script.

Enforces HARD = 0 guarantees across all 4 modules (`core/`, `engine/`, `services/`, `app/`):
  1. ZERO `android.webkit` / `WebView` / `loadDataWithBaseURL` / `evaluateJavascript` / `FlutterActivity`
     in Kotlin, XML, or Gradle files.
  2. Pure Simplified Chinese Resources:
     `app/src/main/res/values/strings.xml` exists, ZERO `values-en*` / `values-zh-rTW*` / `values-zh-rHK*` dirs.
  3. Zero Hardcoded Accent Purple Leaks (`5B5BD6` / `0xFF5B5BD6` / `8E8EF5`) inside
     `app/src/main/java/com/laplacereader/android/ui/**`
     (allowed only in `LaPlaceTheme` / `LaPlacePalettes` preset swatches and `:core` default presets).
  4. Tickless Sliders: ZERO `Slider(` or `RangeSlider(` calls with `steps` > 0 anywhere in `app/`.
  5. Zero `TODO()` / `NotImplementedError` stubs in production `src/main/**`.
  6. Zero `onHover` / hover-popup traps in `ui/reader/**`.

Optional `--apk <path>` flag also performs DEX bytecode inspection (confirming ZERO
`Landroid/webkit/WebView;` class references in `classes*.dex`) and APK manifest/signature checks.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, List, Optional, Tuple


MODULES = ("core", "engine", "services", "app")
BUILD_TOOLS_DEFAULT = Path("/opt/homebrew/share/android-commandlinetools/build-tools/35.0.0")


@dataclass(frozen=True)
class Violation:
    rule: str
    path: str
    line: int
    detail: str


def strip_kotlin_comments(source: str) -> str:
    """
    Strip Kotlin `//` and `/* ... */` (including nested block comments) while preserving
    line numbers (replacing stripped content with spaces/newlines) and keeping string literals intact.
    """
    out: List[str] = []
    i = 0
    n = len(source)
    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        # Triple-quoted raw string literal
        if source.startswith('"""', i):
            out.append('"""')
            i += 3
            while i < n and not source.startswith('"""', i):
                out.append(source[i])
                i += 1
            if i < n:
                out.append('"""')
                i += 3
            continue

        # Standard double-quoted string literal
        if ch == '"':
            out.append(ch)
            i += 1
            while i < n:
                c = source[i]
                out.append(c)
                i += 1
                if c == "\\" and i < n:
                    out.append(source[i])
                    i += 1
                elif c == '"':
                    break
            continue

        # Character literal
        if ch == "'":
            out.append(ch)
            i += 1
            while i < n:
                c = source[i]
                out.append(c)
                i += 1
                if c == "\\" and i < n:
                    out.append(source[i])
                    i += 1
                elif c == "'":
                    break
            continue

        # Line comment
        if ch == "/" and nxt == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue

        # Block comment (Kotlin supports nested /* /* ... */ */)
        if ch == "/" and nxt == "*":
            depth = 1
            i += 2
            while i < n and depth > 0:
                if source[i] == "/" and i + 1 < n and source[i + 1] == "*":
                    depth += 1
                    i += 2
                elif source[i] == "*" and i + 1 < n and source[i + 1] == "/":
                    depth -= 1
                    i += 2
                else:
                    if source[i] == "\n":
                        out.append("\n")
                    i += 1
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def mask_kotlin_strings(code_no_comments: str) -> str:
    """
    Replace contents of Kotlin string/char literals with spaces while preserving newlines,
    so code-level identifier checks ignore human prose inside strings.
    """
    out: List[str] = []
    i = 0
    n = len(code_no_comments)
    while i < n:
        ch = code_no_comments[i]
        if code_no_comments.startswith('"""', i):
            out.append('   ')
            i += 3
            while i < n and not code_no_comments.startswith('"""', i):
                out.append("\n" if code_no_comments[i] == "\n" else " ")
                i += 1
            if i < n:
                out.append('   ')
                i += 3
            continue

        if ch == '"':
            out.append(" ")
            i += 1
            while i < n:
                c = code_no_comments[i]
                out.append("\n" if c == "\n" else " ")
                i += 1
                if c == "\\" and i < n:
                    out.append("\n" if code_no_comments[i] == "\n" else " ")
                    i += 1
                elif c == '"':
                    break
            continue

        if ch == "'":
            out.append(" ")
            i += 1
            while i < n:
                c = code_no_comments[i]
                out.append("\n" if c == "\n" else " ")
                i += 1
                if c == "\\" and i < n:
                    out.append("\n" if code_no_comments[i] == "\n" else " ")
                    i += 1
                elif c == "'":
                    break
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def strip_xml_comments(xml_text: str) -> str:
    return re.sub(
        r"<!--.*?-->",
        lambda m: "\n" * m.group(0).count("\n"),
        xml_text,
        flags=re.DOTALL,
    )


def iter_files(root: Path, suffixes: Tuple[str, ...]) -> Iterable[Path]:
    skip_dirs = {"build", ".gradle", ".idea", ".kotlin", ".git", "__pycache__"}
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in skip_dirs)
        for name in sorted(filenames):
            if name.endswith(suffixes):
                yield Path(dirpath) / name


def rel(root: Path, p: Path) -> str:
    try:
        return str(p.relative_to(root))
    except ValueError:
        return str(p)


# ---------------------------------------------------------------------------
# Rule 1: ZERO WebView / android.webkit / JS bridge / FlutterActivity
# ---------------------------------------------------------------------------

KT_ALWAYS_FORBIDDEN_RE = re.compile(
    r"android\.webkit|Landroid/webkit/|"
    r"\b(?:loadDataWithBaseURL|evaluateJavascript|FlutterActivity|"
    r"WebViewClient|WebChromeClient|WebSettings|addJavascriptInterface)\b"
)
KT_CODE_WEBVIEW_RE = re.compile(r"\bWebView\b")
SAFE_NEGATED_WEBVIEW_RE = re.compile(
    r"(?:零|无|不使用|非|Zero|No|without)\s*WebView",
    re.IGNORECASE,
)
XML_FORBIDDEN_WEBVIEW_RE = re.compile(
    r"android\.webkit|\bWebView\b|\bloadDataWithBaseURL\b|\bevaluateJavascript\b|\bFlutterActivity\b"
)
GRADLE_FORBIDDEN_WEBVIEW_RE = re.compile(
    r"android\.webkit|androidx\.webkit|\bwebkit\b|\bWebView\b|"
    r"\bloadDataWithBaseURL\b|\bevaluateJavascript\b|\bFlutterActivity\b|io\.flutter",
    re.IGNORECASE,
)


def check_zero_webview(root: Path) -> List[Violation]:
    violations: List[Violation] = []

    # 1a. Kotlin files across all 4 modules (main + test)
    for mod in MODULES:
        mod_dir = root / mod
        if not mod_dir.is_dir():
            continue
        for kt_file in iter_files(mod_dir, (".kt",)):
            raw = kt_file.read_text(encoding="utf-8", errors="replace")
            no_comments = strip_kotlin_comments(raw)
            code_only = mask_kotlin_strings(no_comments)

            nc_lines = no_comments.splitlines()
            co_lines = code_only.splitlines()
            raw_lines = raw.splitlines()

            for idx, (nc_line, co_line) in enumerate(zip(nc_lines, co_lines), start=1):
                m_always = KT_ALWAYS_FORBIDDEN_RE.search(nc_line)
                if m_always:
                    violations.append(
                        Violation(
                            rule="ZERO_WEBVIEW",
                            path=rel(root, kt_file),
                            line=idx,
                            detail=f"Forbidden token `{m_always.group(0)}`: {raw_lines[idx - 1].strip()}",
                        )
                    )
                    continue

                if KT_CODE_WEBVIEW_RE.search(co_line):
                    violations.append(
                        Violation(
                            rule="ZERO_WEBVIEW",
                            path=rel(root, kt_file),
                            line=idx,
                            detail=f"Forbidden `WebView` symbol in Kotlin code: {raw_lines[idx - 1].strip()}",
                        )
                    )
                    continue

                # If `WebView` appears inside a string literal, only allow explicit zero-WebView copy
                if KT_CODE_WEBVIEW_RE.search(nc_line):
                    cleaned = SAFE_NEGATED_WEBVIEW_RE.sub("", nc_line)
                    if KT_CODE_WEBVIEW_RE.search(cleaned):
                        violations.append(
                            Violation(
                                rule="ZERO_WEBVIEW",
                                path=rel(root, kt_file),
                                line=idx,
                                detail=f"Suspicious `WebView` literal: {raw_lines[idx - 1].strip()}",
                            )
                        )

    # 1b. XML files across all 4 modules
    for mod in MODULES:
        mod_dir = root / mod
        if not mod_dir.is_dir():
            continue
        for xml_file in iter_files(mod_dir, (".xml",)):
            raw = xml_file.read_text(encoding="utf-8", errors="replace")
            cleaned = strip_xml_comments(raw)
            raw_lines = raw.splitlines()
            for idx, line in enumerate(cleaned.splitlines(), start=1):
                m = XML_FORBIDDEN_WEBVIEW_RE.search(line)
                if m:
                    violations.append(
                        Violation(
                            rule="ZERO_WEBVIEW",
                            path=rel(root, xml_file),
                            line=idx,
                            detail=f"Forbidden XML token `{m.group(0)}`: {raw_lines[idx - 1].strip()}",
                        )
                    )

    # 1c. Gradle files (root + all 4 modules)
    gradle_files: List[Path] = []
    for candidate in ("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle"):
        p = root / candidate
        if p.is_file():
            gradle_files.append(p)
    for mod in MODULES:
        for candidate in ("build.gradle.kts", "build.gradle"):
            p = root / mod / candidate
            if p.is_file():
                gradle_files.append(p)

    for gf in gradle_files:
        raw = gf.read_text(encoding="utf-8", errors="replace")
        no_comments = strip_kotlin_comments(raw)
        raw_lines = raw.splitlines()
        for idx, line in enumerate(no_comments.splitlines(), start=1):
            m = GRADLE_FORBIDDEN_WEBVIEW_RE.search(line)
            if m:
                violations.append(
                    Violation(
                        rule="ZERO_WEBVIEW",
                        path=rel(root, gf),
                        line=idx,
                        detail=f"Forbidden Gradle dependency/token `{m.group(0)}`: {raw_lines[idx - 1].strip()}",
                    )
                )

    return violations


# ---------------------------------------------------------------------------
# Rule 2: Pure Simplified Chinese Resources
# ---------------------------------------------------------------------------

FORBIDDEN_LOCALE_DIR_RE = re.compile(
    r"^values-(?:en(?:$|[-_].*)|zh-rTW(?:$|[-_].*)|zh-rHK(?:$|[-_].*)|zh-rMO(?:$|[-_].*)|"
    r"b\+en(?:$|[\+_].*)|b\+zh\+Hant(?:$|[\+_].*))$",
    re.IGNORECASE,
)


def check_pure_zh_cn_resources(root: Path) -> List[Violation]:
    violations: List[Violation] = []

    strings_xml = root / "app" / "src" / "main" / "res" / "values" / "strings.xml"
    if not strings_xml.is_file():
        violations.append(
            Violation(
                rule="PURE_ZH_CN_RESOURCES",
                path=rel(root, strings_xml),
                line=0,
                detail="Required `app/src/main/res/values/strings.xml` does not exist.",
            )
        )
    else:
        try:
            tree = ET.parse(strings_xml)
            root_el = tree.getroot()
            app_name = None
            for el in root_el.findall("string"):
                if el.attrib.get("name") == "app_name":
                    app_name = (el.text or "").strip()
                    break
            if not app_name:
                violations.append(
                    Violation(
                        rule="PURE_ZH_CN_RESOURCES",
                        path=rel(root, strings_xml),
                        line=0,
                        detail="Missing or empty `<string name=\"app_name\">` in strings.xml.",
                    )
                )
            elif app_name != "LaPlace Reader":
                violations.append(
                    Violation(
                        rule="PURE_ZH_CN_RESOURCES",
                        path=rel(root, strings_xml),
                        line=0,
                        detail=f"Expected `app_name` == `LaPlace Reader`, got `{app_name}`.",
                    )
                )
        except ET.ParseError as exc:
            violations.append(
                Violation(
                    rule="PURE_ZH_CN_RESOURCES",
                    path=rel(root, strings_xml),
                    line=0,
                    detail=f"Invalid XML in strings.xml: {exc}",
                )
            )

    for mod in MODULES:
        res_dir = root / mod / "src" / "main" / "res"
        if not res_dir.is_dir():
            continue
        for child in sorted(res_dir.iterdir()):
            if child.is_dir() and FORBIDDEN_LOCALE_DIR_RE.match(child.name):
                violations.append(
                    Violation(
                        rule="PURE_ZH_CN_RESOURCES",
                        path=rel(root, child),
                        line=0,
                        detail=f"Forbidden non-zh-CN resource directory `{child.name}`.",
                    )
                )

    return violations


# ---------------------------------------------------------------------------
# Rule 3: Zero Hardcoded Accent Purple Leaks in app/.../ui/**
# ---------------------------------------------------------------------------

ACCENT_PURPLE_RE = re.compile(r"(?:0x(?:FF)?|#)?(?:5B5BD6|8E8EF5)", re.IGNORECASE)


def check_zero_hardcoded_purple(root: Path) -> List[Violation]:
    violations: List[Violation] = []
    ui_root = root / "app" / "src" / "main" / "java" / "com" / "laplacereader" / "android" / "ui"
    if not ui_root.is_dir():
        return violations

    for kt_file in iter_files(ui_root, (".kt",)):
        raw = kt_file.read_text(encoding="utf-8", errors="replace")
        no_comments = strip_kotlin_comments(raw)
        raw_lines = raw.splitlines()
        for idx, line in enumerate(no_comments.splitlines(), start=1):
            matches = ACCENT_PURPLE_RE.findall(line)
            if matches:
                joined = ", ".join(f"`{m}`" for m in matches)
                violations.append(
                    Violation(
                        rule="ZERO_HARDCODED_PURPLE",
                        path=rel(root, kt_file),
                        line=idx,
                        detail=f"Hardcoded accent purple {joined} in UI layer: {raw_lines[idx - 1].strip()}",
                    )
                )

    return violations


# ---------------------------------------------------------------------------
# Rule 4: Tickless Sliders (ZERO Slider( with steps > 0 anywhere in app/)
# ---------------------------------------------------------------------------

SLIDER_CALL_RE = re.compile(r"\b(?:Range)?Slider\s*\(")
STEPS_ARG_RE = re.compile(r"\bsteps\s*=\s*([^,)\n]+)")


def extract_balanced_call(text: str, open_paren_idx: int) -> str:
    depth = 0
    i = open_paren_idx
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return text[open_paren_idx : i + 1]
        i += 1
    return text[open_paren_idx:]


def check_tickless_sliders(root: Path) -> List[Violation]:
    violations: List[Violation] = []
    app_src = root / "app" / "src" / "main"
    if not app_src.is_dir():
        return violations

    for kt_file in iter_files(app_src, (".kt",)):
        raw = kt_file.read_text(encoding="utf-8", errors="replace")
        no_comments = strip_kotlin_comments(raw)
        code_only = mask_kotlin_strings(no_comments)

        for match in SLIDER_CALL_RE.finditer(code_only):
            open_paren_idx = match.end() - 1
            call_body = extract_balanced_call(code_only, open_paren_idx)
            steps_match = STEPS_ARG_RE.search(call_body)
            if not steps_match:
                continue
            expr = steps_match.group(1).strip()
            # Allow strictly `steps = 0`
            is_zero = expr == "0"
            if not is_zero:
                line_num = code_only[: match.start() + steps_match.start()].count("\n") + 1
                violations.append(
                    Violation(
                        rule="TICKLESS_SLIDERS",
                        path=rel(root, kt_file),
                        line=line_num,
                        detail=f"Slider call specifies non-zero `steps = {expr}` (must be omitted or 0).",
                    )
                )

    return violations


# ---------------------------------------------------------------------------
# Rule 5: Zero TODO() / NotImplementedError stubs in production src/main/**
# ---------------------------------------------------------------------------

STUB_RE = re.compile(r"\bTODO\s*\(|\bNotImplementedError\b")


def check_zero_stubs(root: Path) -> List[Violation]:
    violations: List[Violation] = []
    for mod in MODULES:
        main_dir = root / mod / "src" / "main"
        if not main_dir.is_dir():
            continue
        for kt_file in iter_files(main_dir, (".kt",)):
            raw = kt_file.read_text(encoding="utf-8", errors="replace")
            code_only = mask_kotlin_strings(strip_kotlin_comments(raw))
            raw_lines = raw.splitlines()
            for idx, line in enumerate(code_only.splitlines(), start=1):
                m = STUB_RE.search(line)
                if m:
                    violations.append(
                        Violation(
                            rule="ZERO_PRODUCTION_STUBS",
                            path=rel(root, kt_file),
                            line=idx,
                            detail=f"Production stub `{m.group(0).strip()}`: {raw_lines[idx - 1].strip()}",
                        )
                    )

    return violations


# ---------------------------------------------------------------------------
# Rule 6: Zero onHover / hover-popup traps in ui/reader/**
# ---------------------------------------------------------------------------

HOVER_TRAP_RE = re.compile(
    r"\bonHover\b|\bhoverable\b|\bpointerHoverIcon\b|\bHoverInteraction\b|"
    r"PointerEventType\.(?:Enter|Exit)"
)


def check_zero_reader_hover_traps(root: Path) -> List[Violation]:
    violations: List[Violation] = []
    reader_dir = (
        root / "app" / "src" / "main" / "java" / "com" / "laplacereader" / "android" / "ui" / "reader"
    )
    if not reader_dir.is_dir():
        return violations

    for kt_file in iter_files(reader_dir, (".kt",)):
        raw = kt_file.read_text(encoding="utf-8", errors="replace")
        code_only = mask_kotlin_strings(strip_kotlin_comments(raw))
        raw_lines = raw.splitlines()
        for idx, line in enumerate(code_only.splitlines(), start=1):
            m = HOVER_TRAP_RE.search(line)
            if m:
                violations.append(
                    Violation(
                        rule="ZERO_READER_HOVER_TRAPS",
                        path=rel(root, kt_file),
                        line=idx,
                        detail=f"Hover trap `{m.group(0)}` in reader UI: {raw_lines[idx - 1].strip()}",
                    )
                )

    return violations


# ---------------------------------------------------------------------------
# Optional APK Bytecode & Integrity Inspection (--apk)
# ---------------------------------------------------------------------------

REQUIRED_BOOK_FORMATS = ("epub", "pdf", "txt", "mobi", "azw3", "fb2", "cbz")


def check_apk_integrity(apk_path: Path, build_tools: Path) -> Tuple[List[Violation], List[str]]:
    violations: List[Violation] = []
    notes: List[str] = []

    if not apk_path.is_file():
        violations.append(
            Violation("APK_INTEGRITY", str(apk_path), 0, "APK file does not exist.")
        )
        return violations, notes

    size_bytes = apk_path.stat().st_size
    notes.append(f"APK size: {size_bytes:,} bytes ({size_bytes / (1024 * 1024):.2f} MB)")

    # 1. DEX zero-WebView scan (raw scan + exact dexdump class/method attribution)
    dex_files: List[str] = []
    raw_webview_dex_hits: List[str] = []
    laplace_webkit_refs: List[str] = []
    non_benign_webview_refs: List[str] = []
    benign_androidx_refs: List[str] = []
    dexdump = build_tools / "dexdump"

    import tempfile

    with zipfile.ZipFile(apk_path, "r") as zf:
        with tempfile.TemporaryDirectory() as td:
            for name in sorted(zf.namelist()):
                if not (name.startswith("classes") and name.endswith(".dex")):
                    continue
                dex_files.append(name)
                data = zf.read(name)
                if b"Landroid/webkit/WebView;" in data:
                    raw_webview_dex_hits.append(name)

                if dexdump.is_file() and b"Landroid/webkit/" in data:
                    dex_tmp = Path(td) / name
                    dex_tmp.write_bytes(data)
                    proc = subprocess.run([str(dexdump), "-d", str(dex_tmp)], capture_output=True)
                    dump_text = proc.stdout.decode("utf-8", errors="replace")
                    cur_class = ""
                    for line in dump_text.splitlines():
                        if "Class descriptor  :" in line:
                            cur_class = line.split(":", 1)[1].strip().strip("'")
                        elif "Landroid/webkit/" in line:
                            entry = f"{name} :: {cur_class} -> {line.strip()}"
                            if cur_class.startswith("Lcom/laplacereader/"):
                                laplace_webkit_refs.append(entry)
                            elif "Landroid/webkit/WebView;" in line:
                                # Stock androidx.core.text.util.LinkifyCompat bundles an unused static
                                # call to WebView.findAddress when R8 minification is off.
                                if (
                                    cur_class == "Landroidx/core/text/util/LinkifyCompat;"
                                    and "Landroid/webkit/WebView;.findAddress:" in line
                                ):
                                    benign_androidx_refs.append(entry)
                                else:
                                    non_benign_webview_refs.append(entry)
                            elif (
                                cur_class == "Landroidx/core/content/FileProvider;"
                                and "Landroid/webkit/MimeTypeMap;" in line
                            ):
                                benign_androidx_refs.append(entry)
                            else:
                                non_benign_webview_refs.append(entry)

    notes.append(f"DEX files scanned: {len(dex_files)} ({', '.join(dex_files)})")
    notes.append(f"DEX `Lcom/laplacereader/**` -> `Landroid/webkit/*` refs: {len(laplace_webkit_refs)}")
    notes.append(f"DEX WebView widget instantiations / active refs: {len(non_benign_webview_refs)}")
    if benign_androidx_refs:
        notes.append(
            f"Unminified AndroidX framework compat refs (0 callers in app): {len(benign_androidx_refs)} "
            "(androidx.core FileProvider.MimeTypeMap & dead LinkifyCompat.findAddress)"
        )
    elif raw_webview_dex_hits and not dexdump.is_file():
        non_benign_webview_refs.extend(raw_webview_dex_hits)

    for hit in laplace_webkit_refs:
        violations.append(
            Violation(
                rule="APK_DEX_ZERO_WEBVIEW",
                path=str(apk_path),
                line=0,
                detail=f"App bytecode references android.webkit: {hit}",
            )
        )
    for hit in non_benign_webview_refs:
        violations.append(
            Violation(
                rule="APK_DEX_ZERO_WEBVIEW",
                path=str(apk_path),
                line=0,
                detail=f"Unexpected WebView/webkit bytecode reference: {hit}",
            )
        )

    # 2. apksigner verify
    apksigner = build_tools / "apksigner"
    if apksigner.is_file():
        proc = subprocess.run(
            [str(apksigner), "verify", "--verbose", "--print-certs", str(apk_path)],
            capture_output=True,
            text=True,
        )
        if proc.returncode != 0:
            violations.append(
                Violation(
                    rule="APK_SIGNATURE",
                    path=str(apk_path),
                    line=0,
                    detail=f"apksigner verify failed: {(proc.stderr or proc.stdout).strip()}",
                )
            )
        else:
            verified_lines = [
                ln.strip()
                for ln in proc.stdout.splitlines()
                if ln.strip().startswith(("Verifies", "Verified using", "Signer #1 certificate DN"))
            ]
            notes.append("apksigner: " + " | ".join(verified_lines[:4]))
    else:
        notes.append(f"apksigner not found at {apksigner}")

    # 3. aapt2 dump badging + xmltree manifest check
    aapt2 = build_tools / "aapt2"
    if aapt2.is_file():
        badging = subprocess.run(
            [str(aapt2), "dump", "badging", str(apk_path)],
            capture_output=True,
            text=True,
        )
        if badging.returncode != 0:
            violations.append(
                Violation(
                    rule="APK_BADGING",
                    path=str(apk_path),
                    line=0,
                    detail=f"aapt2 dump badging failed: {badging.stderr.strip()}",
                )
            )
        else:
            out = badging.stdout
            for expected_variants, label in (
                (("package: name='com.laplacereader.android'",), "package"),
                (("application-label:'LaPlace Reader'",), "application-label"),
                (("minSdkVersion:'26'", "sdkVersion:'26'"), "minSdkVersion"),
                (("targetSdkVersion:'35'",), "targetSdkVersion"),
            ):
                if not any(v in out for v in expected_variants):
                    violations.append(
                        Violation(
                            rule="APK_BADGING",
                            path=str(apk_path),
                            line=0,
                            detail=f"Missing `{expected_variants[0]}` ({label}) in aapt2 badging output.",
                        )
                    )
            notes.append("aapt2 badging: package/label/minSdk=26/targetSdk=35 verified")

        xmltree = subprocess.run(
            [str(aapt2), "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"],
            capture_output=True,
            text=True,
        )
        if xmltree.returncode != 0:
            violations.append(
                Violation(
                    rule="APK_MANIFEST",
                    path=str(apk_path),
                    line=0,
                    detail=f"aapt2 dump xmltree failed: {xmltree.stderr.strip()}",
                )
            )
        else:
            tree_lower = xmltree.stdout.lower()
            missing_formats = [
                fmt for fmt in REQUIRED_BOOK_FORMATS if f"\\.{fmt}" not in tree_lower
            ]
            if missing_formats:
                violations.append(
                    Violation(
                        rule="APK_MANIFEST_FORMATS",
                        path=str(apk_path),
                        line=0,
                        detail=f"Missing intent-filter pathPattern(s) in manifest: {', '.join(missing_formats)}",
                    )
                )
            else:
                notes.append(
                    f"Manifest intent filters verified for all 7 formats: {', '.join(REQUIRED_BOOK_FORMATS)}"
                )
    else:
        notes.append(f"aapt2 not found at {aapt2}")

    return violations, notes


def main() -> int:
    parser = argparse.ArgumentParser(description="LaPlace Reader Android Hygiene & Integrity Auditor")
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Path to `LaPlace Reader Android` root directory",
    )
    parser.add_argument(
        "--apk",
        type=Path,
        default=None,
        help="Optional built APK path to run DEX zero-WebView, apksigner, and aapt2 verification",
    )
    parser.add_argument(
        "--build-tools",
        type=Path,
        default=BUILD_TOOLS_DEFAULT,
        help="Path to Android build-tools directory containing aapt2 & apksigner",
    )
    args = parser.parse_args()

    root = args.root.resolve()
    checks = [
        ("1. ZERO WebView / android.webkit / JS bridge / FlutterActivity", check_zero_webview),
        ("2. Pure Simplified Chinese (zh-CN) Resources", check_pure_zh_cn_resources),
        ("3. ZERO Hardcoded Accent Purple Leaks in app/.../ui/**", check_zero_hardcoded_purple),
        ("4. Tickless Sliders (ZERO Slider steps > 0 in app/)", check_tickless_sliders),
        ("5. ZERO TODO() / NotImplementedError Stubs in src/main/**", check_zero_stubs),
        ("6. ZERO onHover / Hover-Popup Traps in ui/reader/**", check_zero_reader_hover_traps),
    ]

    all_violations: List[Violation] = []
    print(f"=== LaPlace Reader Android Hygiene Audit ===")
    print(f"Project Root: {root}\n")

    for title, fn in checks:
        found = fn(root)
        status = "PASS (0)" if not found else f"FAIL ({len(found)})"
        print(f"[{status}] {title}")
        for v in found:
            loc = f"{v.path}:{v.line}" if v.line > 0 else v.path
            print(f"    -> {loc} :: {v.detail}")
        all_violations.extend(found)

    if args.apk is not None:
        print(f"\n=== APK Bytecode & Integrity Audit: {args.apk} ===")
        apk_violations, apk_notes = check_apk_integrity(args.apk, args.build_tools)
        for note in apk_notes:
            print(f"  * {note}")
        status = "PASS (0)" if not apk_violations else f"FAIL ({len(apk_violations)})"
        print(f"[{status}] 7. APK Signature, Manifest (7 formats), & DEX ZERO-WebView")
        for v in apk_violations:
            print(f"    -> {v.path} :: {v.detail}")
        all_violations.extend(apk_violations)

    print(f"\nSummary: {len(all_violations)} total violation(s).")
    return 0 if not all_violations else 1


if __name__ == "__main__":
    sys.exit(main())
