#!/usr/bin/env python3
"""LaPlace 阅读 — UI redesign audit (QA).  Usage: python3 Tests/audit.py [--strict]

Greps Sources/LaPlaceApp (and Sources for WebKit/L10n) for DESIGN.md anti-patterns.
Prints file:line findings. Exit status 1 if any HARD finding exists (or any with --strict).
HARD: WebKit, legacy localisation symbols, .border(, English-only UI literals, <11pt text fonts.
SOFT: hard-coded colours outside DesignSystem/ (excluding curated artwork/brand constants).
"""
import re, sys, pathlib

ROOT_SOURCES = pathlib.Path(__file__).resolve().parent.parent / "Sources"
ROOT = ROOT_SOURCES / "LaPlaceApp"
STRICT = "--strict" in sys.argv

CJK = re.compile(r"[\u3000-\u303f\u4e00-\u9fff\uff00-\uffef\u2014\u2026\u00b7\u201c\u201d]")
TECH = {
    "EPUB", "PDF", "TXT", "FB2", "MOBI", "AZW3", "CBZ", "AI", "TTS", "WebDAV", "API", "Key", "Keys", "URL", "CSS", "ZIP",
    "PNG", "JPEG", "JPG", "JSON", "CSV", "HTML", "Markdown", "LaPlace", "Reader", "List", "OLED", "E-Ink", "HTTP", "HTTPS", "SOCKS", "SOCKS5",
    "CA", "OpenAI", "Gemini", "Claude", "Anthropic", "DeepSeek", "Ollama", "Qwen", "GPT", "LLM", "ID", "RGB", "HEX", "MD5",
    "DPI", "GB", "MB", "KB", "CPU", "UI", "SSE", "TLS", "SSL", "MCP", "OPML", "RegEx", "Regex", "regex", "Bearer",
    "Base", "Token", "Prompt", "Mac", "macOS", "iCloud", "Google", "Bing", "Baidu", "DuckDuckGo", "Wikipedia",
    "Sogou", "Kimi", "Moonshot", "Mistral", "OpenRouter", "Azure", "Cohere", "Groq", "xAI", "Zhipu", "GLM", "MiniMax",
    "Perplexity", "Together", "Fireworks", "NVIDIA", "SiliconFlow", "Doubao", "ByteDance", "LM", "Studio", "VoiceOver",
    "WiFi", "Wi-Fi", "BCP", "ISO", "UTF", "BOM", "SQL", "SQLite", "DB", "OK", "px", "pt", "em", "rem", "Esc",
    "Enter", "Return", "Tab", "Cmd", "Shift", "Option", "Ctrl", "Delete", "YouTube", "GitHub", "Safari", "Chrome",
    "Edge", "Firefox", "Yahoo", "DeepL", "Youdao", "Papago", "DOCX", "MD", "Mobi", "Kindle", "Calibre", "Apple", "Excel",
    "Requesty", "PingFang", "SC", "Songti", "Kaiti", "Heiti", "STSong", "STKaiti", "STHeiti", "Menlo", "Monaco",
    "SF", "Pro", "Mono", "New", "York", "Georgia", "Times", "Helvetica", "Arial", "System", "RTL", "LTR", "CJK",
    "Anx", "anx", "global", "eastasia", "Free", "Max", "Mini", "Flash", "Plus", "Lite", "alloy", "xiaoyun",
    "zh", "CN", "XiaoxiaoNeural", "gpt", "4o", "mini", "tts", "PEM", "DER", "CRT", "CER", "localhost",
}
UI_CALL = re.compile(
    r'\b(Text|Label|Button|Section|Toggle|TextField|SecureField|Picker|Menu|Stepper|Slider|DisclosureGroup|'
    r'LabeledContent|GroupBox|TextEditor|ContentUnavailableView|Link|Tab|SectionHeader|StatusBadge|TintedChip|'
    r'ToastCapsule|SettingsCard|SettingsRow|EmptyStateView|showToast)\(\s*"((?:[^"\\]|\\.)*)"'
    r'|\.(help|navigationTitle|navigationSubtitle|accessibilityLabel|accessibilityHint|accessibilityValue|'
    r'confirmationDialog|alert|prompt|placeholder|badge)\(\s*"((?:[^"\\]|\\.)*)"'
)
LEGACY = re.compile(r"\b(AppLanguage|L10n|isChineseUI)\b")
FONT_SMALL = re.compile(r"\.system\(\s*size:\s*(\d+(?:\.\d+)?)")
TINY_TEXT_STYLE = re.compile(r"\.font\(\s*\.(caption2|footnote)\b")
STEPPED_SLIDER = re.compile(r"\bSlider\s*\([^)]*\bstep\s*:", re.DOTALL)
GLASS_PROMINENT = re.compile(r"\.buttonStyle\(\s*\.glassProminent\s*\)")
POPUP_WINDOW = re.compile(r'openWindow\s*\(\s*id:\s*"reader"|WindowGroup\s*\(\s*id:\s*"reader"|(?<!\w)Settings\s*\{')
STATIC_BRAND_IN_VIEW = re.compile(
    r"Theme\.(brandPrimary|brandSecondary|brand\b|inkGradient|inkWash|inkIndigo|inkViolet)"
    r"|#?5B5BD6|#?6E56CF|#?8E8EF5|\bColor\.accentColor\b|(?<!\w)\.accentColor\b|\bNSColor\.controlAccentColor\b"
)
BARE_TEXTFORMAT = re.compile(r'"textformat"')
FEATURE_VIEW_DIRS = {"App", "Bookshelf", "Notes", "Statistics", "AI", "Search", "Settings", "Reader"}
HARD_COLOR = re.compile(
    r"Color\(\s*(red|white|hue)\s*:|Color\(\s*\.(sRGB|display|displayP3)|Color\(hex|NSColor\(\s*(red|calibrated|srgb|white|deviceRed)"
    r"|Color\.(black|white)\b|(?<![\w.])\.(black|white)\b(?!\s*\))|#[0-9A-Fa-f]{6}\b|0x[0-9A-Fa-f]{6}\b"
)

hard, soft = [], []

def strip_interp(s: str) -> str:
    out, i, depth = [], 0, 0
    while i < len(s):
        if s.startswith("\\(", i):
            depth, i = 1, i + 2
            while i < len(s) and depth:
                depth += (s[i] == "(") - (s[i] == ")")
                i += 1
            continue
        out.append(s[i]); i += 1
    return "".join(out)

def english_only(lit: str) -> bool:
    t = strip_interp(lit)
    if not t.strip() or CJK.search(t):
        return False
    if t.startswith(("http://", "https://", "sk-", "file://", "/", ".")):
        return False
    words = re.findall(r"[A-Za-z][A-Za-z0-9']*", t)
    words = [w for w in words if w not in TECH and w.upper() not in TECH and len(w) >= 2]
    return len(words) > 0

# Global Sources checks (WebKit / legacy L10n)
for path in sorted(ROOT_SOURCES.rglob("*.swift")):
    rel = path.relative_to(ROOT_SOURCES.parent)
    for n, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
        if line.lstrip().startswith("//"):
            continue
        if re.search(r"\bimport\s+WebKit\b|WKWebView|WKNavigation|WKUserScript", line):
            hard.append(f"{rel}:{n}: WebKit usage: {line.strip()}")
        if LEGACY.search(line):
            hard.append(f"{rel}:{n}: legacy symbol: {line.strip()}")

# App-only UI checks
for path in sorted(ROOT.rglob("*.swift")):
    rel = path.relative_to(ROOT_SOURCES.parent)
    in_ds = "DesignSystem" in path.parts
    in_feature_or_app = bool(FEATURE_VIEW_DIRS.intersection(path.parts))
    text = path.read_text(encoding="utf-8", errors="replace")
    for m in STEPPED_SLIDER.finditer(text):
        line_no = text.count("\n", 0, m.start()) + 1
        snippet = m.group(0).replace("\n", " ")[:120]
        hard.append(f"{rel}:{line_no}: stepped SwiftUI.Slider causes tick dots: {snippet}")
    lines = text.splitlines()
    for n, line in enumerate(lines, 1):
        stripped = line.lstrip()
        if stripped.startswith("//"):
            continue
        if re.search(r"\.border\(", line):
            hard.append(f"{rel}:{n}: .border( anti-pattern: {stripped}")
        if GLASS_PROMINENT.search(line):
            hard.append(f"{rel}:{n}: .buttonStyle(.glassProminent) double-oval anti-pattern: {stripped}")
        if POPUP_WINDOW.search(line):
            hard.append(f"{rel}:{n}: popup window/Settings scene breaks single-window architecture: {stripped}")
        if BARE_TEXTFORMAT.search(line):
            hard.append(f"{rel}:{n}: bare \"textformat\" SF Symbol localizes to \"格式\": {stripped}")
        if in_feature_or_app and STATIC_BRAND_IN_VIEW.search(line):
            hard.append(f"{rel}:{n}: static brand/indigo/accentColor (use ambient.accent): {stripped}")
        for m in UI_CALL.finditer(line):
            lit = m.group(2) if m.group(2) is not None else m.group(4)
            if english_only(lit):
                hard.append(f"{rel}:{n}: English UI literal \"{lit}\"")
        # Tiny fonts: ignore SF Symbol icon sizing (Image(systemName:) immediately preceding)
        prev_line = lines[n - 2] if n >= 2 else ""
        is_symbol_only = "Image(systemName:" in line or "Image(systemName:" in prev_line
        for m in FONT_SMALL.finditer(line):
            if float(m.group(1)) < 11 and not is_symbol_only:
                hard.append(f"{rel}:{n}: text font size {m.group(1)} < 11pt: {stripped}")
        if TINY_TEXT_STYLE.search(line) and not is_symbol_only:
            hard.append(f"{rel}:{n}: tiny macOS font style (<11pt): {stripped}")
        if not in_ds and HARD_COLOR.search(line):
            soft.append(f"{rel}:{n}: hard-coded colour outside DesignSystem: {stripped}")

for title, items in (("HARD", hard), ("SOFT", soft)):
    print(f"== {title}: {len(items)} ==")
    for i in items:
        print(i)
sys.exit(1 if hard or (STRICT and soft) else 0)
