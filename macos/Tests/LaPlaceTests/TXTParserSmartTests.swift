import Foundation
import XCTest
@testable import LaPlaceCore
@testable import LaPlaceEngine

/// Comprehensive regression suite for smart TXT metadata extraction, multi-tier chapter splitting,
/// prose false-positive guards, decorative divider coalescing, and custom `ChapterSplitRule` fidelity.
final class TXTParserSmartTests: XCTestCase {
    private var tempDir: URL!

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LaPlaceTXTSmartTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    private func writeTXT(named fileName: String, content: String) throws -> URL {
        let url = tempDir.appendingPathComponent(fileName)
        try Data(content.utf8).write(to: url)
        return url
    }

    // MARK: - 1. Title - Author Filename Extraction & Misleading 《Title》 Inside Synopsis

    func testTitleAuthorFilenameIgnoresMisleadingTitleInsideSynopsis() throws {
        let content = """
        本书由【灵梦】整理，小说版权归原作者所有，文本仅供个人学习和试读。
        【灵梦免费外群1号】——517880761
        【灵梦中转群1号】———689580405

        鲁鲁修之帝国陨落
        作者: 笑的像朵老菊花
        簡介:
        这是一本普通的鲁鲁修同人小说。
        文笔一塌糊涂，人物惨不忍睹，剧情狗屁不通。
        这本书的全部亮点在于作者本人的英俊。
        起点落跑户
        （《罪恶王冠》就是一坨屎——白岩松）

        暖场 : 1.那个布里塔尼亚人

        \u{3000}\u{3000}在新宿地区那早已废弃，犹如地下坟场般的地铁通道里，两个男人正沿着铁轨疯狂的奔跑着。
        \u{3000}\u{3000}终于，近两个小时的疯狂轰炸结束了，世界再次安静了下来。

        暖场 : 2.演技派

        \u{3000}\u{3000}黑暗中传来了不紧不慢的掌声，在空旷的地下车站里回荡。
        """

        let url = try writeTXT(named: "鲁鲁修之帝国陨落 - 笑的像朵老菊花.txt", content: content)
        // Also test CRLF (`\r\n`) line endings just like Windows-formatted Chinese web novels
        let crlfDir = tempDir.appendingPathComponent("crlf", isDirectory: true)
        try FileManager.default.createDirectory(at: crlfDir, withIntermediateDirectories: true)
        let crlfURL = crlfDir.appendingPathComponent("鲁鲁修之帝国陨落 - 笑的像朵老菊花.txt")
        let crlfContent = content.replacingOccurrences(of: "\n", with: "\r\n")
        try Data(crlfContent.utf8).write(to: crlfURL)
        let crlfMeta = try TXTParser.extractMetadata(at: crlfURL)
        XCTAssertEqual(crlfMeta.title, "鲁鲁修之帝国陨落")
        XCTAssertEqual(crlfMeta.author, "笑的像朵老菊花")
        XCTAssertTrue(crlfMeta.description.contains("这是一本普通的鲁鲁修同人小说"))

        // Fast metadata extraction path (used by BookImportService)
        let meta = try TXTParser.extractMetadata(at: url)
        XCTAssertEqual(meta.title, "鲁鲁修之帝国陨落")
        XCTAssertEqual(meta.author, "笑的像朵老菊花")
        XCTAssertNotEqual(meta.title, "罪恶王冠")
        XCTAssertFalse(meta.title.contains("罪恶王冠"), "Must never pick 《罪恶王冠》 from inside 簡介:")
        XCTAssertTrue(meta.description.contains("这是一本普通的鲁鲁修同人小说"))

        // Full open path with explicit defaultRule (matching ReaderSessionViewModel)
        let book = try TXTParser.open(at: url, chapterSplitRule: ChapterSplitRule.defaultRule)
        XCTAssertEqual(book.metadata.title, "鲁鲁修之帝国陨落")
        XCTAssertEqual(book.metadata.author, "笑的像朵老菊花")
        XCTAssertNotEqual(book.metadata.title, "罪恶王冠")

        // Re-opening a library-imported filename with trailing millisecond timestamp suffix
        let importedURL = try writeTXT(named: "鲁鲁修之帝国陨落 - 笑的像朵老菊花_1733380000123.txt", content: content)
        let importedMeta = try TXTParser.extractMetadata(at: importedURL)
        XCTAssertEqual(importedMeta.title, "鲁鲁修之帝国陨落")
        XCTAssertEqual(importedMeta.author, "笑的像朵老菊花")
        XCTAssertFalse(importedMeta.title.contains("1733380000123"))

        // Filename-only Title - Author when body has NO explicit header lines, only misleading synopsis
        let noHeaderBody = """
        简介：
        本作致敬了《罪恶王冠》与《反叛的鲁鲁修》，讲述一段架空帝国往事。

        第一章 序幕
        \u{3000}\u{3000}夜幕低垂，帝国首都灯火通明。
        """
        let noHeaderURL = try writeTXT(named: "鲁鲁修之帝国陨落 - 笑的像朵老菊花.txt", content: noHeaderBody)
        let noHeaderMeta = try TXTParser.extractMetadata(at: noHeaderURL)
        XCTAssertEqual(noHeaderMeta.title, "鲁鲁修之帝国陨落")
        XCTAssertEqual(noHeaderMeta.author, "笑的像朵老菊花")
    }

    // MARK: - 2. Filename Variants & Generic Filename Header Extraction

    func testFilenameMetadataVariantsAndGenericFilenameHeaderLines() throws {
        let misleadingSynopsisBody = """
        简介：
        本书与《误导书名》毫无关系，请勿混淆。

        第一章 启程
        \u{3000}\u{3000}清晨的微风拂过山谷，少年踏上了旅途。
        """

        // 2a. 《Title》作者：Author.txt
        let guillemetURL = try writeTXT(named: "《星辰变》作者：我吃西红柿.txt", content: misleadingSynopsisBody)
        let guillemetMeta = try TXTParser.extractMetadata(at: guillemetURL)
        XCTAssertEqual(guillemetMeta.title, "星辰变")
        XCTAssertEqual(guillemetMeta.author, "我吃西红柿")

        // 2b. Title（作者：Author）.txt (full-width parentheses)
        let fullParenURL = try writeTXT(named: "诡秘之主（作者：爱潜水的乌贼）.txt", content: misleadingSynopsisBody)
        let fullParenMeta = try TXTParser.extractMetadata(at: fullParenURL)
        XCTAssertEqual(fullParenMeta.title, "诡秘之主")
        XCTAssertEqual(fullParenMeta.author, "爱潜水的乌贼")

        // 2c. Title(作者:Author).txt (ASCII parentheses & colon)
        let asciiParenURL = try writeTXT(named: "凡人修仙传(作者:忘语).txt", content: misleadingSynopsisBody)
        let asciiParenMeta = try TXTParser.extractMetadata(at: asciiParenURL)
        XCTAssertEqual(asciiParenMeta.title, "凡人修仙传")
        XCTAssertEqual(asciiParenMeta.author, "忘语")

        // 2d. Em-dash / En-dash separated Title — Author / Title – Author
        let emDashURL = try writeTXT(named: "三体 — 刘慈欣.txt", content: misleadingSynopsisBody)
        let emDashMeta = try TXTParser.extractMetadata(at: emDashURL)
        XCTAssertEqual(emDashMeta.title, "三体")
        XCTAssertEqual(emDashMeta.author, "刘慈欣")

        let enDashURL = try writeTXT(named: "雪中悍刀行 – 烽火戏诸侯.txt", content: misleadingSynopsisBody)
        let enDashMeta = try TXTParser.extractMetadata(at: enDashURL)
        XCTAssertEqual(enDashMeta.title, "雪中悍刀行")
        XCTAssertEqual(enDashMeta.author, "烽火戏诸侯")

        // 2e. Generic filename `book_001.txt` with standalone `《真实书名》` + `作者：张三` header lines
        let genericContent = """
        《真实书名》
        作者：张三
        简介：一部精彩绝伦的长篇小说，其中曾提及《无关剧目》的桥段。

        第一章 开篇
        \u{3000}\u{3000}故事从此开始。
        """
        let genericURL = try writeTXT(named: "book_001.txt", content: genericContent)
        let genericMeta = try TXTParser.extractMetadata(at: genericURL)
        XCTAssertEqual(genericMeta.title, "真实书名")
        XCTAssertEqual(genericMeta.author, "张三")

        // 2f. Generic filename with plain title line immediately above `作者：...` (skipping site banner)
        let aboveAuthorContent = """
        本书由【示例小说网】整理下载，更多资源请加群123456。

        沧元图
        作者：我吃西红柿

        第一章 大周王朝
        \u{3000}\u{3000}初秋的晨雾笼罩着吴州城。
        """
        let aboveAuthorURL = try writeTXT(named: "temp_002.txt", content: aboveAuthorContent)
        let aboveAuthorMeta = try TXTParser.extractMetadata(at: aboveAuthorURL)
        XCTAssertEqual(aboveAuthorMeta.title, "沧元图")
        XCTAssertEqual(aboveAuthorMeta.author, "我吃西红柿")

        // 2g. Numeric range suffix in filename (`1-44`) must NOT be mistaken for author
        let rangeBody = """
        第一章 泥瓶巷
        \u{3000}\u{3000}作者本人当年写这一段时反复修改了三稿，终于定下基调。
        """
        let rangeURL = try writeTXT(named: "剑来 - 1-44.txt", content: rangeBody)
        let rangeMeta = try TXTParser.extractMetadata(at: rangeURL)
        XCTAssertNotEqual(rangeMeta.author, "1-44", "Numeric volume/chapter range must not be extracted as author")
        XCTAssertFalse(rangeMeta.author.contains("本人"), "Narrative sentence containing '作者本人' without colon must not become author")
    }

    // MARK: - 3. Volume : Chapter Splitting (Tier B) Even With Explicit defaultRule

    func testVolumeColonChapterSplittingWithExplicitDefaultRule() throws {
        let bodyA = String(repeating: "\u{3000}\u{3000}在新宿地区那早已废弃的地铁通道里，远处的炮声仍在轰鸣，碎石不断滚落。\n", count: 6)
        let bodyB = String(repeating: "\u{3000}\u{3000}黑暗之中响起不紧不慢的掌声，站在阴影里的黑发少年缓缓抬起头，露出从容的微笑。\n", count: 6)
        let bodyWithIndentedColon = bodyA + "\u{3000}\u{3000}鲁鲁修 : 这一行前面有全角缩进，只是人物台词，绝不能被拆分成章节标题。\n" + bodyB

        let expectedHeadings = [
            "暖场 : 1.那个布里塔尼亚人",
            "暖场 : 2.演技派",
            "开幕 : 14.皇兄咱们瓜分世界吧",
            "中场 : 79.超越极限",
            "转场 : 82.十日谈",
            "终场 : 157. 点燃",
            "亲生的！ : 游泳健身了解一下",
            "对不起，再不写点言情我要死了！ : 3.IRON SKY"
        ]

        var parts: [String] = [
            """
            本书由【灵梦】整理，版权归原作者所有。

            鲁鲁修之帝国陨落
            作者: 笑的像朵老菊花
            簡介:
            这是一本普通的鲁鲁修同人小说。
            （《罪恶王冠》就是一坨屎——白岩松）
            """
        ]
        for (idx, heading) in expectedHeadings.enumerated() {
            parts.append("\(heading)\n\n\(idx == 2 ? bodyWithIndentedColon : (idx % 2 == 0 ? bodyA : bodyB))")
        }
        let fullText = parts.joined(separator: "\n\n")
        let url = try writeTXT(named: "鲁鲁修之帝国陨落 - 笑的像朵老菊花.txt", content: fullText)

        // MUST work both when ChapterSplitRule.defaultRule is passed explicitly (ReaderSessionViewModel path) AND when nil!
        for rule in [ChapterSplitRule.defaultRule as ChapterSplitRule?, nil] {
            let book = try TXTParser.open(at: url, chapterSplitRule: rule)
            let titles = book.chapters.map(\.title)

            for heading in expectedHeadings {
                XCTAssertTrue(
                    titles.contains(heading),
                    "Expected Volume : Chapter heading '\(heading)' with rule=\(String(describing: rule?.id)); got: \(titles)"
                )
            }
            XCTAssertFalse(
                titles.contains { $0.contains("只是人物台词") },
                "Indented dialogue with spaced colon must NEVER be split into a chapter"
            )
            XCTAssertFalse(
                titles.contains { $0.contains("(1)") || $0.contains("(2)") },
                "Must NOT fall back to 20k chunk titles when Volume : Chapter headings exist"
            )
            XCTAssertEqual(book.toc.count, book.chapters.count)
            XCTAssertEqual(book.metadata.title, "鲁鲁修之帝国陨落")
            XCTAssertEqual(book.metadata.author, "笑的像朵老菊花")
        }
    }

    func testVolumeColonChapterBeatsIsolatedTierAFalseMatchInLongBook() throws {
        // Simulate a >30,000-char Volume : Chapter novel where 1 stray line inside body happens to match Tier A
        let longBody = String(repeating: "\u{3000}\u{3000}帝国的战列舰编队缓缓掠过云层，雷达屏幕上闪烁着密密麻麻的红点，指挥室里鸦雀无声。\n", count: 140)
        let text = """
        暖场 : 1.那个布里塔尼亚人

        \(longBody)
        序章
        \(longBody)

        暖场 : 2.演技派

        \(longBody)

        开幕 : 14.皇兄咱们瓜分世界吧

        \(longBody)

        中场 : 79.超越极限

        \(longBody)
        """
        XCTAssertGreaterThan(text.count, 30_000, "Precondition: long text > 30,000 chars")
        let url = try writeTXT(named: "长篇测试 - 作者甲.txt", content: text)

        let book = try TXTParser.open(at: url, chapterSplitRule: ChapterSplitRule.defaultRule)
        let titles = book.chapters.map(\.title)
        XCTAssertTrue(titles.contains("暖场 : 1.那个布里塔尼亚人"), "Tier B must beat <3 isolated Tier A hits on long books; got: \(titles)")
        XCTAssertTrue(titles.contains("暖场 : 2.演技派"))
        XCTAssertTrue(titles.contains("开幕 : 14.皇兄咱们瓜分世界吧"))
        XCTAssertTrue(titles.contains("中场 : 79.超越极限"))
    }

    // MARK: - 4. Standard 第X章 / Chapter N / 序章 / 番外 & Zero Prose False Positives

    func testStandardChineseAndEnglishChaptersAvoidProseFalsePositives() throws {
        let chineseNovel = """
        《山海遗录》
        作者：林清

        楔子
        \u{3000}\u{3000}终于，近两个小时的疯狂轰炸结束了，世界重新陷入寂静。
        终于，远方的钟声响了起来。
        \u{3000}\u{3000}后院里种着一棵百年老槐树，风过时沙沙作响。
        后院的石阶上落满了枯叶。

        序章 风起云涌
        \u{3000}\u{3000}后悔已经来不及了，他们只能迎着暴风雪继续向北跋涉。
        前面就是渡口，大家加快脚步吧。
        \u{3000}\u{3000}序言这种东西从来没人愿意细读，但他还是把泛黄的羊皮卷一字一句看完了，因为里面藏着祖父留下的线索。

        第一章 黎明
        \u{3000}\u{3000}晨曦穿透海雾，远处的灯塔渐渐熄灭了最后一缕火光。

        第2章 暗潮
        \u{3000}\u{3000}港口码头的货箱背后闪过一道黑影。

        番外 归途
        \u{3000}\u{3000}十年后的春天，故人重游旧地。

        尾声
        \u{3000}\u{3000}浪花拍打着礁石，一切归于平静。

        终章 落幕
        \u{3000}\u{3000}故事在这里画下句点。

        后记
        \u{3000}\u{3000}感谢每一位一路陪伴的读者。
        """

        let cnURL = try writeTXT(named: "shanhai.txt", content: chineseNovel)
        let cnBook = try TXTParser.open(at: cnURL, chapterSplitRule: ChapterSplitRule.defaultRule)
        let cnTitles = cnBook.chapters.map(\.title)

        let expectedCN = ["楔子", "序章 风起云涌", "第一章 黎明", "第2章 暗潮", "番外 归途", "尾声", "终章 落幕", "后记"]
        for expected in expectedCN {
            XCTAssertTrue(cnTitles.contains(expected), "Missing standard Chinese chapter '\(expected)'; got: \(cnTitles)")
        }

        // Prose false-positive assertions
        for forbidden in ["终于", "后院", "后悔", "前面", "序言这种东西"] {
            XCTAssertFalse(
                cnTitles.contains { $0.contains(forbidden) },
                "Prose sentence containing '\(forbidden)' must NEVER be false-matched as a chapter heading; got: \(cnTitles)"
            )
        }

        // English standard chapters
        let englishNovel = """
        Prologue
        The night sky over London was unusually clear.

        Chapter 1: The Arrival
        At dawn, the train pulled into the empty station.

        Chapter 2 - Deep Waters
        Rain tapped steadily against the tall glass windows.

        Epilogue
        Years later, no one remembered the storm.
        """
        let enURL = try writeTXT(named: "english_novel.txt", content: englishNovel)
        let enBook = try TXTParser.open(at: enURL, chapterSplitRule: ChapterSplitRule.defaultRule)
        let enTitles = enBook.chapters.map(\.title)
        XCTAssertEqual(enTitles, ["Prologue", "Chapter 1: The Arrival", "Chapter 2 - Deep Waters", "Epilogue"])
    }

    // MARK: - 5. Standalone Numbered Chapters (Tier C) vs In-Text 3-Line Bullet Lists

    func testStandaloneNumberedChaptersSplitWhileInTextBulletListsDoNot() throws {
        // 5a. Genuine standalone numbered chapters separated by real chapter bodies (>= 350 chars each)
        let realChapterBody = String(
            repeating: "\u{3000}\u{3000}潮湿的雨夜里，霓虹灯光在积水中拉出长长的倒影。侦探合上笔记本，望向窗外川流不息的街道，思绪逐渐清晰。\n",
            count: 9
        )
        let numberedBookText = """
        1. 初遇

        \(realChapterBody)

        2. 迷雾

        \(realChapterBody)

        3. 真相

        \(realChapterBody)

        4. 尾声

        \(realChapterBody)
        """
        let numberedURL = try writeTXT(named: "雨夜笔记 - 陈默.txt", content: numberedBookText)
        let numberedBook = try TXTParser.open(at: numberedURL, chapterSplitRule: ChapterSplitRule.defaultRule)
        let numberedTitles = numberedBook.chapters.map(\.title)
        XCTAssertEqual(numberedTitles, ["1. 初遇", "2. 迷雾", "3. 真相", "4. 尾声"])

        // 5b. In-text 3-line bullet list MUST NOT split into chapters!
        let bulletListText = """
        \u{3000}\u{3000}会议室里气氛凝重，他敲了敲桌面，冷静地分析当前局势。
        \u{3000}\u{3000}其实原因很简单，无非只有以下三条：
        1.他很蠢
        2.他没退路
        3.他来了
        \u{3000}\u{3000}说完这三句话，在场所有人面面相觑，一时竟无人反驳。
        \u{3000}\u{3000}窗外的风呼啸而过，桌上的茶已经彻底凉透。
        """
        let bulletURL = try writeTXT(named: "短篇随笔 - 林夕.txt", content: bulletListText)
        let bulletBook = try TXTParser.open(at: bulletURL, chapterSplitRule: ChapterSplitRule.defaultRule)
        let bulletTitles = bulletBook.chapters.map(\.title)

        XCTAssertEqual(bulletBook.chapters.count, 1, "In-text 3-line bullet list must NOT split into chapters; got: \(bulletTitles)")
        XCTAssertFalse(bulletTitles.contains("1.他很蠢"))
        XCTAssertFalse(bulletTitles.contains("2.他没退路"))
        XCTAssertFalse(bulletTitles.contains("3.他来了"))
        let fullPlain = bulletBook.chapters.map(\.plainText).joined(separator: "\n")
        XCTAssertTrue(fullPlain.contains("1.他很蠢"))
        XCTAssertTrue(fullPlain.contains("2.他没退路"))
        XCTAssertTrue(fullPlain.contains("3.他来了"))
    }

    // MARK: - 6. Decorative Divider Lines Coalesced Into .horizontalRule

    func testDecorativeDividerLinesCoalesceIntoHorizontalRule() throws {
        let text = """
        第一章 分割线排版测试

        \u{3000}\u{3000}第一段正文结束，下面是一行下划线分隔。

        __________________________

        \u{3000}\u{3000}第二段正文结束，下面是连续三行下划线分隔（应当合并为一条精致分隔符）。

        __________________________
        __________________________
        __________________________

        \u{3000}\u{3000}第三段正文结束，下面是等号分隔线。

        ==========================

        \u{3000}\u{3000}第四段正文结束，下面是连字符分隔线。

        --------------------------

        \u{3000}\u{3000}第五段正文结束，下面是全角缩进破折号分隔线（真实 TXT 常见格式）。

        \u{3000}\u{3000}——————————————————————————————

        \u{3000}\u{3000}第六段正文结束，下面是星号与波浪线连续分隔。

        **********

        ~~~~~~~~~~

        \u{3000}\u{3000}最后一段正文。
        """

        let url = try writeTXT(named: "排版测试 - 编者.txt", content: text)
        let book = try TXTParser.open(at: url, chapterSplitRule: ChapterSplitRule.defaultRule)
        let chapter = try XCTUnwrap(book.chapters.first { $0.title.contains("第一章") })

        // Verify .horizontalRule blocks exist and consecutive dividers are coalesced
        let hrCount = chapter.blocks.filter { $0 == .horizontalRule }.count
        XCTAssertEqual(hrCount, 6, "6 distinct scene breaks (with consecutive rows coalesced) must yield exactly 6 .horizontalRule blocks; got \(hrCount)")

        // Zero consecutive .horizontalRule blocks anywhere
        for i in 1..<chapter.blocks.count {
            XCTAssertFalse(
                chapter.blocks[i - 1] == .horizontalRule && chapter.blocks[i] == .horizontalRule,
                "Consecutive decorative divider rows must coalesce into a single .horizontalRule"
            )
        }

        // Zero raw underscore / equals / hyphen / em-dash divider paragraphs
        let rawDividerTokens = ["____", "====", "----", "————", "****", "~~~~"]
        for block in chapter.blocks {
            if case .paragraph = block {
                let plain = block.plainText
                for token in rawDividerTokens {
                    XCTAssertFalse(
                        plain.contains(token),
                        "Decorative divider line '\(plain)' must become .horizontalRule, not a raw paragraph"
                    )
                }
            }
        }

        // Verify AttributedChapterBuilder renders refined `•   •   •` section breaks with zero raw underscores
        let render = AttributedChapterBuilder.build(chapter: chapter, style: BookStyle(), theme: .paperLight)
        let rendered = render.attributedString.string
        XCTAssertTrue(rendered.contains("•   •   •"), "Rendered attributed string should display centered •   •   • breaks")
        XCTAssertFalse(rendered.contains("____"), "Rendered text must contain zero raw underscore dividers")
        XCTAssertFalse(rendered.contains("————"), "Rendered text must contain zero raw em-dash divider walls")
    }

    // MARK: - 7. Explicit Custom ChapterSplitRule Still Strictly Respected

    func testExplicitCustomChapterSplitRuleIsStrictlyRespected() throws {
        let text = """
        ### 第一幕 序曲
        \u{3000}\u{3000}幕布缓缓拉开，舞台中央只亮着一盏孤灯。
        暖场 : 1.干扰标题
        \u{3000}\u{3000}这一行虽然符合 Volume : Chapter 格式，但在自定义规则下必须视为普通正文。
        第一章 干扰标题
        \u{3000}\u{3000}这一行虽然符合标准中文章节格式，但在自定义规则下也必须视为普通正文。

        ### 第二幕 终章
        \u{3000}\u{3000}掌声响起，演出圆满结束。
        """

        let customRule = ChapterSplitRule(
            id: "custom_hash_heading_rule",
            name: "自定义井号分章",
            pattern: #"^###\s+.+$"#,
            isBuiltin: false
        )

        let url = try writeTXT(named: "舞台剧 - 剧作家.txt", content: text)
        let book = try TXTParser.open(at: url, chapterSplitRule: customRule)
        XCTAssertEqual(book.chapters.map(\.title), ["### 第一幕 序曲", "### 第二幕 终章"])
        XCTAssertTrue(book.chapters[0].plainText.contains("暖场 : 1.干扰标题"))
        XCTAssertTrue(book.chapters[0].plainText.contains("第一章 干扰标题"))

        // When a custom rule matches 0 lines on a Volume : Chapter book, do NOT secretly override with smart Tier B!
        let volumeText = """
        暖场 : 1.那个布里塔尼亚人
        \u{3000}\u{3000}第一段内容，长度足够模拟正常章节。

        暖场 : 2.演技派
        \u{3000}\u{3000}第二段内容，长度足够模拟正常章节。

        暖场 : 3.实力派
        \u{3000}\u{3000}第三段内容，长度足够模拟正常章节。
        """
        let unmatchedCustomRule = ChapterSplitRule(
            id: "custom_never_matches",
            name: "自定义特殊标记",
            pattern: #"^@@@SECTION\s+\d+$"#,
            isBuiltin: false
        )
        let volURL = try writeTXT(named: "自定义规则测试 - 作者.txt", content: volumeText)
        let customFallbackBook = try TXTParser.open(at: volURL, chapterSplitRule: unmatchedCustomRule)
        XCTAssertEqual(
            customFallbackBook.chapters.count,
            1,
            "Unmatched explicit custom rule must fall back to chunking/single section without running Tier B smart detection"
        )

        // Non-default builtin preset (`en_chapter_number`) is also strictly respected
        let enPreset = try XCTUnwrap(ChapterSplitRule.builtinPresets.first { $0.id == "en_chapter_number" })
        let enPresetBook = try TXTParser.open(at: volURL, chapterSplitRule: enPreset)
        XCTAssertEqual(
            enPresetBook.chapters.count,
            1,
            "Explicit non-default preset (`en_chapter_number`) must strictly apply its own regex"
        )

        // Built-in `volume_colon_chapter` preset compiles cleanly and splits unindented Volume : Chapter headings
        let volPreset = try XCTUnwrap(ChapterSplitRule.builtinPresets.first { $0.id == "volume_colon_chapter" })
        XCTAssertNoThrow(try volPreset.makeRegex())
        let volPresetBook = try TXTParser.open(at: volURL, chapterSplitRule: volPreset)
        XCTAssertEqual(
            volPresetBook.chapters.map(\.title),
            ["暖场 : 1.那个布里塔尼亚人", "暖场 : 2.演技派", "暖场 : 3.实力派"]
        )
    }
}
