# LaPlace 阅读 — Design Direction 2.0 (binding for every UI worker)

## Why this exists
The current UI looks like a stock SwiftUI demo: flat bordered chips, grey `List`/`Form` rows with separators everywhere, text-only tab bars, no hierarchy, no brand, no depth. The user's verdict: "ugly, crude, feels like Windows XP, nothing like a modern macOS app".
Known concrete defects (see user screenshot of Settings → AI): a sidebar row rendering as the text "格式 阅读" instead of icon+label, an ~80pt dead gap under the title bar, two stacked tab bars (sidebar + segmented tabs with vertical divider lines), plain text provider list, cramped rows.
Goal: a UI that looks like it ships from Apple — think Apple Books × Apple Fitness/Health × Notes — on macOS 26/27 (Liquid Glass era). Host is macOS 27.2, Xcode 27.2.

## Principles
1. **Liquid Glass for floating chrome only.** Use the macOS 26+ APIs (`glassEffect`, `GlassEffectContainer`, `.buttonStyle(.glass)` / `.glassProminent`, `scrollEdgeEffectStyle`, `backgroundExtensionEffect`, toolbar spacers/groups, `containerBackground`) for toolbars, floating pills, popovers, composer, toasts. Never stack glass on glass; content cards use solid layered surfaces. Raise deployment target to macOS 26.0 (owner: `ds`). If an API name differs in the real SDK, check the SDK swiftinterface and adapt — do not guess.
2. **Content first, chrome recedes.** The reader is near-chromeless; the shelf is covers, not controls.
3. **Hierarchy through type, not borders.** SF Pro large titles (tight tracking), `.fontDesign(.serif)` (New York) for book titles/quotes/excerpts, `.fontDesign(.rounded)` + `.monospacedDigit()` + `.contentTransition(.numericText())` for numbers/stats. Body ≥13pt, secondary ≥11pt. Never 9–10pt text.
4. **8-pt grid.** Spacing 4/8/12/16/24/32/48. Continuous corner radii: 8 chips, 12 controls, 16 cards, 24 hero/sheets, covers 6–8 with a 0.5pt inner highlight. Max readable form width ~720pt; never stretch forms edge to edge.
5. **Depth.** Two-layer soft shadows, 0.5pt hairlines (`.separator`), tinted fills (accent @10–14%) instead of 1pt borders. No pure #FFF/#000 flats: light surfaces slightly warm off-white; dark surfaces layered (~#0F1013 → #17181C → #1F2127).
6. **Colour.** One brand accent (deep indigo→violet "LaPlace Ink" gradient) with user-selectable accent still honoured; semantic colours; muted-vivid pastel highlight set. No walls of saturated system-blue fills.
7. **Motion.** Springs (`.smooth`, `.snappy`; `.bouncy` rarely), hover lift on covers (scale ~1.03 + shadow), `symbolEffect`, `matchedGeometryEffect` cover→reader where feasible. Respect Reduce Motion, Reduce Transparency (opaque fallbacks) and the app's E-Ink mode (no animation, monochrome, hairline outlines) and OLED mode.
8. **Icons.** SF Symbols, consistent `.medium` weight, hierarchical/palette rendering, `variableColor`/`symbolEffect` for live states. No emoji, no text posing as an icon.
9. **Copy.** 100% 简体中文, concise, native phrasing. No English UI strings (tech terms like EPUB/PDF/WebDAV/AI/TTS/API/Key are fine). No `WebKit`.
10. **Accessibility.** VoiceOver labels on every icon-only button, contrast ≥4.5:1, hit targets ≥28pt, full keyboard access, `.help()` tooltips in 简体中文.

## Anti-patterns (reject in review)
default blue-bordered capsule chips · grey list rows with dividers everywhere · segmented controls with vertical divider lines · text-only tab bars · forms stretched >720pt · mixed icon weights · black-on-white flatness · y-offset-only shadows · tiny type · saturated primary-blue buttons everywhere · empty blank bands under the title bar · "debug-looking" layouts.

## Screen specs
- **Window / shell.** Unified toolbar, `NavigationSplitView` with a translucent sidebar (sections 阅读库 / 分组 / 标签, counts as subtle badges, SF Symbols hierarchical). Content shows its own large title; hide redundant window title text. Sidebar footer: sync status capsule + storage hint. Default 1180×760, min 900×600. Keep ⌘K search palette.
- **Bookshelf (Apple-Books grade).** Large "书架" title; native `.searchable`; toolbar: view toggle, sort menu, import (prominent glass). Section **继续阅读**: horizontal carousel of large cards (cover, title, chapter, progress ring, 继续 button). Then library grid (adaptive 150–220pt): cover with depth, serif title 13/semibold, author secondary, thin progress capsule or ring, hover reveals ⋯ menu, rich context menu. Missing covers → generated cover (deterministic gradient from title hash + serif title typography + subtle format badge). Folders = translucent glass tiles with a mini cover mosaic. Filter row: native segmented/tab for 全部/在读/已读/未读 + tag chips as soft tinted capsules (no borders) + 多选. Empty library → big illustrated empty state that is also a drop target, prominent 导入书籍 button, supported-format row. Batch-select bar = floating glass bar at bottom. List mode = refined table rows (thumb, progress, tags, last read).
- **Book detail.** Sheet/inspector with blurred cover backdrop hero, large cover with shadow, metadata grid, tag pills, rating, prominent 开始阅读, 更多 menu.
- **Reader.** Full-bleed paper. Floating glass top bar that auto-hides + bottom progress scrubber capsule with chapter ticks. Header/footer text 11pt tertiary. Sidebar as inspector. Text column ~680–760pt centered, optical margins, line-height ~1.7, serif CJK body by default, refined theme palettes (纸白/暖黄/护眼绿/深灰/纯黑), page-edge shadow in 2-up. Selection popover = glass capsule with 5 colour dots + icons, animated in. Style popover = organised cards: live font preview, big "A A" size control, theme swatch circles with check, labelled sliders with values, grouped segmented controls. TTS = glass now-playing pill (animated waveform), expandable. Lightbox = dark glass.
- **AI assistant.** Modern chat: centered column ≤760pt; user message = soft tinted right bubble; assistant = no bubble, refined markdown + code cards; thinking = quiet collapsible with shimmer while streaming; tool steps = compact timeline rows with status icon, expandable; composer = floating glass capsule (auto-grow, model chip, circular gradient send). Empty state = greeting hero (gradient sparkle) + 2×2 suggestion cards. Plan cards use +/~/− diff styling with prominent 应用 button. Mindmap canvas polished.
- **Notes.** Master-detail. Left: books with covers and counts. Right: note cards with coloured quote bar (highlight colour), serif quote text, chapter+time metadata, reader-note callout; filters via tidy menus; batch select; export as a menu.
- **Statistics.** Apple Health/Fitness bento: hero card with huge rounded numeral (gradient text), progress rings, charts with rounded gradient bars + rule-mark selection + annotation, heatmap with rounded cells + legend, streak card, bento tiles (1×1/2×1/2×2), tidy edit mode.
- **Search.** Spotlight-style palette: big field, grouped results with icons, full keyboard navigation, glass.
- **Settings.** Standard macOS Settings window, fixed comfortable size (~820×620), `TabView` with `Label`+SF Symbol toolbar tabs **or** one clean sidebar-detail — pick ONE, never two nested tab bars. `Form` + `.formStyle(.grouped)`, `LabeledContent`, section footers with explanatory text, consistent rows. AI providers = card list with brand-coloured monogram avatars; API-key vault list. Fix every defect listed at the top.
- **Toasts** = glass capsule from top centre with icon. **Sheets/dialogs** = 20–24pt radius, icon header, prominent primary button right, cancel left, default/cancel keyboard actions.
- **App icon.** New premium macOS-26-style icon: deep ink-indigo gradient squircle, stylised open book / page with bookmark ribbon, soft glass highlight; render 16–1024 PNGs via a script (CoreGraphics/ImageRenderer) into `Resources/Assets.xcassets/AppIcon.appiconset`.

## Working rules (all workers)
- **Preserve every feature, public API, data flow, E-Ink/OLED modes and the pure-简体中文 rule.** This is a visual/UX redesign plus layout fixes, not a logic rewrite. Don't change `LaPlaceCore`/`Engine`/`Services` APIs.
- Only edit files you own (see your brief). Need something from another owner → one-line `@name` request on the board. Need a missing shared component → ask `@ds`, or build a private helper in your own file *using DS tokens*. Never invent your own colours/fonts/radii.
- Everyone shares one working copy. Keep your files compiling after every edit. If `swift build` fails in a file you don't own, wait a minute and retry; never "fix" it yourself. Filter output to your files, e.g. `swift build 2>&1 | grep -E "error|<YourFile>"`.
- Use DS tokens/components from `Sources/LaPlaceApp/DesignSystem/**` (posted by `@ds`). Until `@ds` posts, study your current files and sketch the new layout; start restyling the moment the DS lands.
- When your area is done and building, post `@design-review` (what to look at, how to reach it: sidebar section, launch flags `--section …` / `--open-settings`) and `@coordinator [done]`. Only `@mention` peers who must act next.
- Definition of done: light + dark verified, OLED/E-Ink sanity, no truncation or dead gaps at 900×600, hover/pressed/disabled states, empty/loading/error states designed, VoiceOver labels, all strings 简体中文.

## Appendix — Design System API (`Sources/LaPlaceApp/DesignSystem/**`, owner: ds)
Deployment target is macOS 26.0 (Package.swift tools 6.2 + project.yml). Real SDK glass API: `glassEffect(_:in:)`, `GlassEffectContainer(spacing:)`, `.glass`/`.glassProminent` button styles, `glassEffectID/Union`, `scrollEdgeEffectStyle`, `backgroundExtensionEffect`.

**Ambient (single env contract)** — `Ambient.swift`
- `.dsAppearance(eInk:oled:)` apply once per window root (`eInkAware(enabled:)` also sets eInk). In any view: `@DSAmbient private var ambient` → `ambient.eInk/.oled/.still/.flatChrome/.isDark`, `ambient.surface(.canvas|.raised|.inset)`, `.hairline`, `.hairlineWidth`, `.tintFill(c, 0.12)`, `.tint(c)`, `.animation(a)` (nil when Reduce Motion/E-Ink).
- Modifiers: `.dsCanvasBackground()`, `.dsSurface(.raised, radius: 16, hairline: true)` / `.dsSurface(level, in: shape)`, `.dsShadow(Theme.Shadow.card|raised|floating|hairline|cover)`, `.dsAnimation(Theme.Motion.smooth, value:)`.

**Theme** — `Theme.swift`
- `Theme.Space.xs/s/m/l/xl/xxl/huge` (4/8/12/16/24/32/48) · `Theme.Radius.chip(8)/control(12)/card(16)/hero(24)/sheet(24)/cover(7)` · `Theme.Width.form(720)/chat(760)/reader(720)`.
- Brand: `Theme.brand`, `Theme.inkIndigo/inkViolet`, `Theme.inkGradient`, `Theme.inkWash`, `.foregroundStyle(.laPlaceInk)`, `Theme.resolvedAccent(hex:eInk:)` (legacy 007AFF → brand).
- Semantic: `Theme.success/warning/danger/info`; `Theme.Highlight.allCases` (.color/.name); `Theme.chartPalette`.
- Surfaces (static adaptive): `Theme.Surface.canvas/raised/inset/hover/pressed`.
- Type: `Theme.Typography.largeTitle/title/title2/headline/body/callout/calloutEmphasis/caption/captionEmphasis/micro`, `.serif(size, weight:)`, `.numeric(size, weight:)`, `.rounded(size, weight:)`. Modifiers: `.dsLargeTitle() .dsTitle() .dsTitle2() .dsHeadline() .dsBody() .dsCallout() .dsCaption() .dsSerif(15) .dsNumeric(20) .dsOverline()`.
- Motion: `Theme.Motion.smooth/snappy/bouncy/hover/press/numeric`.

**Components**
- Glass (`Glass.swift`): `.dsGlass(in: shape, tint:, interactive:)`, `.dsGlassCapsule()`, `.dsGlassRounded(radius:)` (opaque fallback auto); `GlassCapsule { }`, `GlassPanel(radius:) { }`. Floating chrome only; wrap multiple glass siblings in `GlassEffectContainer`.
- Buttons (`Buttons.swift`): `.buttonStyle(.dsPrimary)` / `.dsPrimary(compact: true)`, `.dsSecondary` / `.dsSecondary(compact:destructive:)`, `.dsQuietIcon` / `.dsQuietIcon(size:prominent:)` (28pt hit target; add `.help()` + `.accessibilityLabel`). Types: `PrimaryButtonStyle`, `SecondaryButtonStyle`, `QuietIconButtonStyle`.
- Chips (`Chips.swift`): `TintedChip("标题", systemImage:, tint:, isSelected:, compact:, action:)`, `StatusBadge("已连接", status: .success|.warning|.error|.info|.neutral, showsIcon:)`, `KeyCap("⌘")`.
- Progress (`Progress.swift`): `ProgressRing(progress:, size: 44, lineWidth:, tint:, showsLabel:, systemImage:)`, `ProgressCapsule(progress:, height: 4, tint:)`.
- Cards (`Cards.swift`): `SoftCard(radius:padding:level:shadow:tint:) { }`, `SectionHeader("标题", subtitle:, systemImage:) { trailing }`, `IconTile("sf.symbol", tint:, size: 28)`, `SettingsCard("分组标题", footer:) { rows }` (auto hairline dividers), `SettingsRow("标题", subtitle:, systemImage:, tint:) { trailing control }`.
- Cover (`GeneratedCoverView.swift`): `GeneratedCoverView(title:author:formatBadge:showTitle:showAuthor:cornerRadius:)`, `GeneratedCoverView.colors(for: title)`. `BookCoverView` uses it automatically.
- Motion (`Motion.swift`): `.hoverLift(scale: 1.03)`, `.shimmer(active:)`, `SkeletonBlock(height:radius:)`.
- Toast (`Toast.swift`): `ToastCapsule("已保存", kind: .success, onDismiss:)`; `ToastOverlayView` (top-centre glass) uses it.
- Common (`Views/Common`): `EmptyStateView`, `TagChipView`, `RatingStarsView`, `BookCoverView`, `FlowLayout`, `.laPlaceCard()` — unchanged signatures, restyled.
