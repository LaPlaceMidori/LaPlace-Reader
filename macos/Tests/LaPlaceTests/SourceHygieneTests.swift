import XCTest
import Foundation

/// Static source & bundle hygiene audits for the "LaPlace 阅读" UI redesign (see DESIGN.md).
/// These scan `Sources/**`, `Resources/**`, `Package.swift`, and `project.yml` as text/files
/// so they work without importing the executable target.
final class SourceHygieneTests: XCTestCase {
    private var packageRoot: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()  // LaPlaceTests
            .deletingLastPathComponent()  // Tests
            .deletingLastPathComponent()  // package root
    }

    private func swiftFiles(under relative: String) -> [URL] {
        let base = packageRoot.appendingPathComponent(relative)
        guard let en = FileManager.default.enumerator(at: base, includingPropertiesForKeys: nil) else { return [] }
        return en.compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
    }

    private func offenders(in relative: String, pattern: String) throws -> [String] {
        let re = try NSRegularExpression(pattern: pattern)
        var hits: [String] = []
        for file in swiftFiles(under: relative) {
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            for (i, line) in text.components(separatedBy: "\n").enumerated() {
                let trimmed = line.trimmingCharacters(in: .whitespaces)
                if trimmed.hasPrefix("//") { continue }
                let range = NSRange(line.startIndex..., in: line)
                if re.firstMatch(in: line, range: range) != nil {
                    hits.append("\(file.lastPathComponent):\(i + 1): \(trimmed)")
                }
            }
        }
        return hits
    }

    func testAppSourcesExist() {
        XCTAssertFalse(swiftFiles(under: "Sources/LaPlaceApp").isEmpty, "audit would be vacuous")
        XCTAssertFalse(swiftFiles(under: "Sources/LaPlaceApp/DesignSystem").isEmpty, "DesignSystem must exist")
    }

    func testDeploymentTargetIsMacOS26() throws {
        let pkg = try String(contentsOf: packageRoot.appendingPathComponent("Package.swift"), encoding: .utf8)
        XCTAssertTrue(pkg.contains(".macOS(.v26)"), "Package.swift must target .macOS(.v26)")

        let yml = try String(contentsOf: packageRoot.appendingPathComponent("project.yml"), encoding: .utf8)
        XCTAssertTrue(yml.contains("macOS: \"26.0\""), "project.yml deploymentTarget must be macOS 26.0")
        XCTAssertTrue(yml.contains("MACOSX_DEPLOYMENT_TARGET: \"26.0\""), "project.yml MACOSX_DEPLOYMENT_TARGET must be 26.0")
        XCTAssertTrue(yml.contains("IconGen/**"), "project.yml must exclude Resources/IconGen/** from app bundle")
    }

    func testNoWebKitAnywhere() throws {
        let hits = try offenders(in: "Sources", pattern: #"import\s+WebKit|WKWebView|WKNavigationDelegate|WKUserScript"#)
        XCTAssertTrue(hits.isEmpty, "WebKit must not be used:\n" + hits.joined(separator: "\n"))
    }

    func testNoLegacyLocalisationSymbols() throws {
        let hits = try offenders(in: "Sources", pattern: #"\b(AppLanguage|L10n|isChineseUI)\b"#)
        XCTAssertTrue(hits.isEmpty, "UI is Simplified-Chinese only:\n" + hits.joined(separator: "\n"))
    }

    func testNoBorderModifierAntiPattern() throws {
        let hits = try offenders(in: "Sources/LaPlaceApp", pattern: #"\.border\("#)
        XCTAssertTrue(hits.isEmpty, "Use hairlines/tinted fills instead of .border(:\n" + hits.joined(separator: "\n"))
    }

    func testNoTinyFixedFontsInDesignSystem() throws {
        let hits = try offenders(in: "Sources/LaPlaceApp/DesignSystem",
                                 pattern: #"\.system\(\s*size:\s*(\d|10)(\.\d+)?\s*[,)]"#)
        XCTAssertTrue(hits.isEmpty, "Secondary text must be >= 11pt:\n" + hits.joined(separator: "\n"))
    }

    func testNoTinySystemFontStylesInApp() throws {
        // On macOS SwiftUI, .caption / .caption2 / .footnote render at 10pt (< 11pt floor in DESIGN.md).
        let hits = try offenders(in: "Sources/LaPlaceApp",
                                 pattern: #"\.font\(\s*\.(caption|caption2|footnote)\b"#)
        XCTAssertTrue(hits.isEmpty, "Use Theme.Typography.caption (11pt) instead of 10pt .caption/.caption2/.footnote:\n" + hits.joined(separator: "\n"))
    }

    func testNoBareTextformatSymbolInApp() throws {
        // On zh-Hans macOS, SF Symbol "textformat" localizes to literal text "格式" (user complaint defect).
        let hits = try offenders(in: "Sources/LaPlaceApp", pattern: #""textformat""#)
        XCTAssertTrue(hits.isEmpty, "Do not use bare \"textformat\" SF Symbol (renders as \"格式\" on zh-Hans macOS):\n" + hits.joined(separator: "\n"))
    }

    /// Regression Gate 1.1: ZERO `Slider(..., step:` anywhere in `Sources/LaPlaceApp/**`
    /// (macOS draws uneven tick-mark dots underneath stepped `SwiftUI.Slider` controls).
    func testNoSteppedSwiftUISliderInApp() throws {
        let reStepped = try NSRegularExpression(pattern: #"\bSlider\s*\([^)]*\bstep\s*:"#, options: [.dotMatchesLineSeparators])
        let reRawSlider = try NSRegularExpression(pattern: #"(?<!DS)\bSlider\s*\("#)
        var steppedHits: [String] = []
        var rawHits: [String] = []
        for file in swiftFiles(under: "Sources/LaPlaceApp") {
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            let fullRange = NSRange(text.startIndex..., in: text)
            for match in reStepped.matches(in: text, range: fullRange) {
                if let swiftRange = Range(match.range, in: text) {
                    let lineNo = text[..<swiftRange.lowerBound].filter { $0 == "\n" }.count + 1
                    let snippet = text[swiftRange].replacingOccurrences(of: "\n", with: " ")
                    steppedHits.append("\(file.lastPathComponent):\(lineNo): \(snippet)")
                }
            }
            if file.lastPathComponent != "Sliders.swift" {
                for (i, line) in text.components(separatedBy: "\n").enumerated() {
                    let trimmed = line.trimmingCharacters(in: .whitespaces)
                    if trimmed.hasPrefix("//") || trimmed.hasPrefix("/*") || trimmed.hasPrefix("*") { continue }
                    let r = NSRange(line.startIndex..., in: line)
                    if reRawSlider.firstMatch(in: line, range: r) != nil {
                        rawHits.append("\(file.lastPathComponent):\(i + 1): \(trimmed)")
                    }
                }
            }
        }
        XCTAssertTrue(steppedHits.isEmpty, "Never pass step: to SwiftUI.Slider on macOS (use DSSlider / DSSliderRow):\n" + steppedHits.joined(separator: "\n"))
        XCTAssertTrue(rawHits.isEmpty, "Use DSSlider / DSSliderRow instead of raw SwiftUI.Slider outside DesignSystem/Sliders.swift:\n" + rawHits.joined(separator: "\n"))
    }

    /// Regression Gate 1.2: ZERO direct `Theme.brand*` / `Theme.inkGradient` / `#5B5BD6` / static `Color.accentColor`
    /// in feature views or App shell where dynamic `ambient.accent` / `ambient.accentGradient` must be used.
    func testNoStaticBrandOrIndigoLeaksInFeatureViews() throws {
        let pattern = #"Theme\.(brandPrimary|brandSecondary|brand\b|inkGradient|inkWash|inkIndigo|inkViolet)|#?5B5BD6|#?6E56CF|#?8E8EF5|\bColor\.accentColor\b|(?<!\w)\.accentColor\b|\bNSColor\.controlAccentColor\b"#
        let dirs = [
            "Sources/LaPlaceApp/App",
            "Sources/LaPlaceApp/Views/Bookshelf",
            "Sources/LaPlaceApp/Views/Notes",
            "Sources/LaPlaceApp/Views/Statistics",
            "Sources/LaPlaceApp/Views/AI",
            "Sources/LaPlaceApp/Views/Search",
            "Sources/LaPlaceApp/Views/Settings",
            "Sources/LaPlaceApp/Views/Reader"
        ]
        var hits: [String] = []
        for dir in dirs {
            hits.append(contentsOf: try offenders(in: dir, pattern: pattern))
        }
        XCTAssertTrue(hits.isEmpty, "Use ambient.accent / ambient.accentGradient instead of static brand/indigo/accentColor:\n" + hits.joined(separator: "\n"))

        // Also ensure AccentColor.colorset does not hardcode static indigo/purple RGB values.
        let accentJSON = try String(
            contentsOf: packageRoot.appendingPathComponent("Resources/Assets.xcassets/AccentColor.colorset/Contents.json"),
            encoding: .utf8
        )
        XCTAssertFalse(accentJSON.contains("5B5BD6") || accentJSON.contains("\"components\""),
                       "AccentColor.colorset must not hardcode a static RGB accent that overrides dynamic accent colors")
    }

    /// Regression Gate 1.3: ZERO `.buttonStyle(.glassProminent)` inside `.toolbar` or app chrome
    /// (prevents double-oval concentric toolbar buttons with dark border artifacts).
    func testNoGlassProminentToolbarButtons() throws {
        let hits = try offenders(in: "Sources/LaPlaceApp", pattern: #"\.buttonStyle\(\s*\.glassProminent\s*\)"#)
        XCTAssertTrue(hits.isEmpty, "Do not use .buttonStyle(.glassProminent) (causes double-oval toolbar buttons):\n" + hits.joined(separator: "\n"))
    }

    /// Regression Gate 1.4: True single-window architecture — ZERO `openWindow(id: "reader")`,
    /// `WindowGroup(id: "reader")`, or popup `Settings {` scenes; no conditional toolbar `.searchable`
    /// or native `List(selection:)` breaking accent propagation & toolbar stability.
    func testSingleWindowAndStableShellArchitecture() throws {
        let windowHits = try offenders(
            in: "Sources/LaPlaceApp",
            pattern: #"openWindow\s*\(\s*id:\s*"reader"|WindowGroup\s*\(\s*id:\s*"reader"|(?<!\w)Settings\s*\{"#
        )
        XCTAssertTrue(windowHits.isEmpty, "App must use single-window inline Reader & Settings (no popup scenes):\n" + windowHits.joined(separator: "\n"))

        let searchableHits = try offenders(in: "Sources/LaPlaceApp/Views/Bookshelf", pattern: #"\.searchable\s*\("#)
        XCTAssertTrue(searchableHits.isEmpty, "Do not attach conditional .searchable to a single tab (causes jumping trailing toolbar):\n" + searchableHits.joined(separator: "\n"))

        let listSelRe = try NSRegularExpression(pattern: #"\bList\s*\([^)]*\bselection\s*:"#, options: [.dotMatchesLineSeparators])
        var listSelHits: [String] = []
        for dir in ["Sources/LaPlaceApp/App", "Sources/LaPlaceApp/Views/Settings"] {
            for file in swiftFiles(under: dir) {
                guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
                let range = NSRange(text.startIndex..., in: text)
                for match in listSelRe.matches(in: text, range: range) {
                    if let r = Range(match.range, in: text) {
                        let lineNo = text[..<r.lowerBound].filter { $0 == "\n" }.count + 1
                        listSelHits.append("\(file.lastPathComponent):\(lineNo)")
                    }
                }
            }
        }
        XCTAssertTrue(listSelHits.isEmpty, "Avoid macOS List(selection:) in sidebar/Settings (forces static system accent instead of dynamic ambient.accent):\n" + listSelHits.joined(separator: "\n"))
    }

    func testResourcesAreChineseOnlyAndAppIconComplete() throws {
        let res = packageRoot.appendingPathComponent("Resources")
        let items = (try? FileManager.default.contentsOfDirectory(atPath: res.path)) ?? []
        let lprojs = items.filter { $0.hasSuffix(".lproj") }
        XCTAssertEqual(lprojs, ["zh-Hans.lproj"], "Resources must contain only zh-Hans.lproj, got: \(lprojs)")

        let iconDir = res.appendingPathComponent("Assets.xcassets/AppIcon.appiconset")
        let requiredIcons = [
            "icon_16x16.png", "icon_16x16@2x.png",
            "icon_32x32.png", "icon_32x32@2x.png",
            "icon_128x128.png", "icon_128x128@2x.png",
            "icon_256x256.png", "icon_256x256@2x.png",
            "icon_512x512.png", "icon_512x512@2x.png"
        ]
        for icon in requiredIcons {
            let url = iconDir.appendingPathComponent(icon)
            let data = try Data(contentsOf: url)
            XCTAssertGreaterThan(data.count, 100, "AppIcon PNG \(icon) must exist and be non-empty")
        }
    }

    /// Regression Gate 1.5: True immersive reading — `ReaderWindowView.swift` MUST have ZERO `.onContinuousHover`
    /// (hovering anywhere over the reading page must NEVER pop up controls), MUST start with `chromeActive: Bool = false`,
    /// and MUST keep macOS traffic lights calmly visible (`windowButtonsVisible: true`).
    func testReaderWindowImmersiveHoverSilenceAndInitialState() throws {
        let readerWindowURL = packageRoot.appendingPathComponent("Sources/LaPlaceApp/Views/Reader/ReaderWindowView.swift")
        let src = try String(contentsOf: readerWindowURL, encoding: .utf8)
        let activeLines = src.components(separatedBy: "\n").enumerated().filter { _, line in
            let t = line.trimmingCharacters(in: .whitespaces)
            return !t.hasPrefix("//") && !t.hasPrefix("/*") && !t.hasPrefix("*")
        }

        let hoverHits = activeLines.filter { $0.element.contains(".onContinuousHover") }
            .map { "ReaderWindowView.swift:\($0.offset + 1): \($0.element.trimmingCharacters(in: .whitespaces))" }
        XCTAssertTrue(
            hoverHits.isEmpty,
            "ReaderWindowView.swift must have ZERO .onContinuousHover (hover must NEVER pop up controls):\n" + hoverHits.joined(separator: "\n")
        )

        let hoverChromeHits = activeLines.filter {
            $0.element.contains("isHoveringChrome") || $0.element.contains("handlePointer") || $0.element.contains("scheduleChromeHide")
        }.map { "ReaderWindowView.swift:\($0.offset + 1): \($0.element.trimmingCharacters(in: .whitespaces))" }
        XCTAssertTrue(
            hoverChromeHits.isEmpty,
            "ReaderWindowView.swift must not contain hover/auto-hide chrome machinery:\n" + hoverChromeHits.joined(separator: "\n")
        )

        XCTAssertTrue(
            src.contains("@State private var chromeActive: Bool = false"),
            "ReaderWindowView must start 100% immersive with `@State private var chromeActive: Bool = false`"
        )
        XCTAssertFalse(
            src.contains("chromeActive: Bool = true"),
            "ReaderWindowView must NEVER default chromeActive to true"
        )
        XCTAssertTrue(
            src.contains("windowButtonsVisible: true"),
            "ReaderWindowView must keep macOS traffic lights calmly visible (`windowButtonsVisible: true`)"
        )
    }
}
