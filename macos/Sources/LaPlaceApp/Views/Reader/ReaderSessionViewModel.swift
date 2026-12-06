import AppKit
import Foundation
import LaPlaceCore
import LaPlaceEngine
import LaPlaceServices
import Observation

@Observable
@MainActor
public final class ReaderSessionViewModel {
    // MARK: - Core Dependencies

    public let appState: AppState
    public let bookId: Int64
    public let initialLocation: BookLocation?

    // MARK: - Loaded Document State

    public private(set) var book: Book?
    public private(set) var parsedBook: ParsedBook?
    public private(set) var isLoading: Bool = true
    public private(set) var loadError: String?

    // MARK: - Reading Location & Pagination State

    public var currentChapterIndex: Int = 0
    public var currentCharacterOffset: Int = 0
    public var currentChapterProgress: Double = 0.0
    public var overallBookProgress: Double = 0.0
    public var currentPageIndex: Int = 0
    public private(set) var currentPagination: ChapterPaginationResult?
    public private(set) var currentRenderResult: ChapterRenderResult?

    // Scroll & navigation tokens for NSViewRepresentable synchronization
    public private(set) var scrollToCharacterOffset: Int?
    public private(set) var scrollToken: Int = 0
    public private(set) var clearSelectionToken: Int = 0

    // PDF-specific state
    public var pdfDisplayMode: PDFReaderDisplayMode = .singlePageContinuous
    public var pdfCurrentPage: Int = 0
    public var pdfTotalPages: Int = 1
    public var pdfScaleFactor: CGFloat = 1.0
    public private(set) var pdfNavigationToken: Int = 0
    public private(set) var pdfZoomCommand: PDFZoomCommand?
    public private(set) var pdfZoomCommandToken: Int = 0

    // Comic-specific state
    public var comicCurrentPage: Int = 0
    public var comicSpreadMode: ComicSpreadMode = .singlePage
    public var comicMangaRTL: Bool = false

    // MARK: - Reading History Back / Forward Stack

    private var historyStack: [BookLocation] = []
    private var historyIndex: Int = -1

    public var canGoBack: Bool { historyIndex > 0 }
    public var canGoForward: Bool { historyIndex >= 0 && historyIndex + 1 < historyStack.count }

    // MARK: - Notes, Bookmarks & Selection

    public private(set) var notes: [BookNote] = []
    public var activeSelection: ReaderTextSelection?
    public var activeFootnote: FootnotePopoverItem?
    public var activeLightboxImage: (image: NSImage, caption: String?)?
    public var activeSharePayload: (excerpt: String, chapter: String, readerNote: String?)?

    public var bookmarks: [BookNote] {
        notes.filter { $0.type == .bookmark }
    }

    public var annotations: [BookNote] {
        notes.filter { $0.type != .bookmark }
    }

    // MARK: - In-Book Search State

    public var searchQuery: String = ""
    public private(set) var searchResults: [BookSearchHit] = []
    public private(set) var isSearching: Bool = false
    public var activeSearchHighlightRange: NSRange?
    public var activePDFSearchQuery: String?
    @ObservationIgnored private var searchTask: Task<Void, Never>?

    // MARK: - Bilingual Full-Text Translation Cache (per chapter -> block index)

    public var translationMode: TranslationDisplayMode = .off
    public private(set) var chapterTranslations: [Int: [Int: String]] = [:]
    public private(set) var isTranslatingChapter: Bool = false
    public private(set) var translationStatusText: String?
    @ObservationIgnored private var chapterTranslationTask: Task<Void, Never>?

    // MARK: - TTS & AI Assistant Integration

    public var showTTSBar: Bool = false
    public var activeTTSSentenceRange: NSRange?
    public var showAIPanel: Bool = false
    public private(set) var pendingAIPromptId: UUID?
    public private(set) var pendingAIPromptText: String?

    // MARK: - Active Reading Time Tracking

    public private(set) var isWindowActive: Bool = true
    public private(set) var sessionActiveSeconds: Int = 0
    @ObservationIgnored private var unsavedSeconds: Int = 0
    @ObservationIgnored private var timerTask: Task<Void, Never>?
    @ObservationIgnored private var progressSaveTask: Task<Void, Never>?
    @ObservationIgnored private var didClose: Bool = false

    // MARK: - Computed Helpers

    public var currentChapter: BookChapter? {
        parsedBook?.chapter(at: currentChapterIndex)
    }

    public var currentChapterTitle: String {
        if let book, book.format == .pdf {
            return "第 \(pdfCurrentPage + 1) / \(max(1, pdfTotalPages)) 页"
        }
        if let book, book.format == .cbz {
            return "第 \(comicCurrentPage + 1) / \(max(1, parsedBook?.comicImageEntries.count ?? 1)) 页"
        }
        return currentChapter?.title ?? book?.title ?? ""
    }

    public var activeTheme: ReadTheme {
        if appState.appearance.eInkMode {
            return ReadTheme(
                id: appState.activeTheme.id,
                name: appState.activeTheme.name,
                backgroundColorHex: "FFFFFF",
                textColorHex: "111111",
                accentColorHex: "111111",
                backgroundImagePath: "",
                isDark: false
            )
        }
        let base = appState.activeTheme
        if appState.appearance.oledTrueDark {
            if base.isDark {
                var copy = base
                copy.backgroundColorHex = "000000"
                return applyingAppAccentIfNeutral(copy)
            }
            return applyingAppAccentIfNeutral(ReadTheme.oledBlack)
        }
        if appState.appearance.themeMode == .dark,
           !base.isDark,
           base.id == ReadTheme.paperLight.id,
           !UserDefaults.standard.bool(forKey: "laplace.reader.explicitLightThemeInDark")
        {
            return applyingAppAccentIfNeutral(ReadTheme.charcoalDark)
        }
        return applyingAppAccentIfNeutral(base)
    }

    private static func isStockNeutralThemeAccent(_ theme: ReadTheme) -> Bool {
        let isNeutralPreset = theme.id == ReadTheme.paperLight.id
            || theme.id == ReadTheme.charcoalDark.id
            || theme.id == ReadTheme.oledBlack.id
        guard isNeutralPreset else { return false }
        let clean = theme.accentColorHex
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
            .uppercased()
        let stockDefaults: Set<String> = [
            "",
            ReadTheme.paperLight.accentColorHex.uppercased(),
            ReadTheme.charcoalDark.accentColorHex.uppercased(),
            ReadTheme.oledBlack.accentColorHex.uppercased(),
            "0A84FF",
            "007AFF"
        ]
        return stockDefaults.contains(clean)
    }

    private func applyingAppAccentIfNeutral(_ theme: ReadTheme) -> ReadTheme {
        let resolvedHex = Theme.resolvedAccentHex(appState.appearance.accentColorHex)
        guard resolvedHex != Theme.resolvedAccentHex("") else { return theme }
        guard Self.isStockNeutralThemeAccent(theme) else { return theme }
        var copy = theme
        copy.accentColorHex = resolvedHex
        return copy
    }

    public var bookStyle: BookStyle {
        appState.reading.bookStyle
    }

    public var effectiveTOC: [BookTOCItem] {
        guard let parsedBook else { return [] }
        if !parsedBook.toc.isEmpty {
            return parsedBook.toc
        }
        return parsedBook.chapters.map { ch in
            BookTOCItem(
                id: "ch-\(ch.index)",
                title: ch.title.isEmpty ? "第 \(ch.index + 1) 章" : ch.title,
                href: ch.href,
                chapterIndex: ch.index,
                pageIndex: ch.pageIndex,
                level: 0
            )
        }
    }

    public var isCurrentLocationBookmarked: Bool {
        bookmarks.contains { bm in
            guard let loc = BookLocation.decode(from: bm.location) else { return false }
            if book?.format == .pdf {
                return (loc.pageIndex ?? loc.chapterIndex) == pdfCurrentPage
            }
            if book?.format == .cbz {
                return (loc.pageIndex ?? loc.chapterIndex) == comicCurrentPage
            }
            return loc.chapterIndex == currentChapterIndex
                && abs(loc.characterOffset - currentCharacterOffset) < 600
        }
    }

    public var readingSessionContext: ReaderSessionContext? {
        guard let book, let parsedBook else { return nil }
        return ReaderSessionContext(
            book: book,
            parsedBook: parsedBook,
            currentChapterIndex: currentChapterIndex,
            currentChapterTitle: currentChapterTitle,
            readingPercentage: overallBookProgress,
            pendingPromptId: pendingAIPromptId,
            pendingPromptText: pendingAIPromptText
        )
    }

    public var chapterProgressLabel: String {
        if book?.format == .pdf {
            return "第 \(pdfCurrentPage + 1) / \(max(1, pdfTotalPages)) 页"
        }
        if book?.format == .cbz {
            return "第 \(comicCurrentPage + 1) / \(max(1, parsedBook?.comicImageEntries.count ?? 1)) 页"
        }
        if bookStyle.pageTurnStyle != .scroll,
           bookStyle.writingMode != .verticalRL,
           let pagination = currentPagination,
           pagination.totalPages > 0
        {
            return "第 \(min(currentPageIndex + 1, pagination.totalPages)) / \(pagination.totalPages) 页"
        }
        return "第 \(currentChapterIndex + 1) / \(totalChapterCount) 章"
    }

    public var bookProgressLabel: String {
        String(format: "%.1f%%", overallBookProgress * 100.0)
    }

    // MARK: - Init & Lifecycle

    public init(appState: AppState, bookId: Int64, initialLocation: BookLocation? = nil) {
        self.appState = appState
        self.bookId = bookId
        self.initialLocation = initialLocation
    }

    deinit {
        timerTask?.cancel()
        progressSaveTask?.cancel()
        searchTask?.cancel()
        chapterTranslationTask?.cancel()
    }

    // MARK: - Load Book

    public func loadBook() async {
        isLoading = true
        loadError = nil

        do {
            guard let loadedBook = try await appState.bookRepo.fetch(id: bookId) else {
                loadError = "书库中未找到编号为 #\(bookId) 的书籍。"
                isLoading = false
                return
            }
            self.book = loadedBook
            self.translationMode = appState.translationPrefs.displayMode(forBookId: bookId)

            var fileURL = loadedBook.resolvedFileURL(storage: appState.storage)
            if !FileManager.default.fileExists(atPath: fileURL.path) {
                if appState.syncPrefs.webDAV.enabled {
                    fileURL = try await appState.syncCoordinator.downloadBookOnDemand(
                        loadedBook,
                        config: appState.syncPrefs.webDAV
                    )
                } else {
                    throw BookEngineError.fileNotFound(fileURL.path)
                }
            }

            let parsed = try await appState.engineRouter.openBook(
                at: fileURL,
                chapterSplitRule: appState.reading.activeChapterSplitRule
            )
            self.parsedBook = parsed
            self.notes = (try? await appState.noteRepo.fetchNotes(bookId: bookId, sortBy: .createTime, ascending: false)) ?? []

            // Restore target reading position
            let targetLoc = initialLocation
                ?? BookLocation.decode(from: loadedBook.lastReadPosition)
                ?? BookLocation(chapterIndex: 0, characterOffset: 0)

            applyInitialLocation(targetLoc, parsed: parsed, format: loadedBook.format)
            pushHistory(currentBookLocation())

            if loadedBook.format != .pdf && loadedBook.format != .cbz {
                rebuildCurrentChapterRender()
                if translationMode == .bilingual || translationMode == .translationOnly {
                    triggerChapterTranslationIfNeeded()
                }
            }

            await syncActiveReadingSnapshotToAI()
            startReadingTimer()
            hookTTSCallbacks()
            isLoading = false
        } catch {
            loadError = error.localizedDescription
            isLoading = false
        }
    }

    private func applyInitialLocation(_ location: BookLocation, parsed: ParsedBook, format: BookFormat) {
        switch format {
        case .pdf:
            let total = max(1, parsed.chapters.count)
            pdfTotalPages = total
            let page = max(0, min(location.pageIndex ?? location.chapterIndex, total - 1))
            pdfCurrentPage = page
            currentChapterIndex = page
            overallBookProgress = total > 1 ? Double(page) / Double(total - 1) : 1.0
            pdfNavigationToken &+= 1

        case .cbz:
            let total = max(1, parsed.comicImageEntries.count)
            let page = max(0, min(location.pageIndex ?? location.chapterIndex, total - 1))
            comicCurrentPage = page
            currentChapterIndex = page
            overallBookProgress = total > 1 ? Double(page) / Double(total - 1) : 1.0

        default:
            let totalChapters = max(1, parsed.chapters.count)
            let chIdx = max(0, min(location.chapterIndex, totalChapters - 1))
            currentChapterIndex = chIdx
            let chLen = parsed.chapter(at: chIdx)?.characterCount ?? 0
            currentCharacterOffset = max(0, min(location.characterOffset, chLen))
            currentChapterProgress = chLen > 0 ? Double(currentCharacterOffset) / Double(chLen) : 0.0
            overallBookProgress = BookPaginationEngine.bookProgress(
                chapterIndex: chIdx,
                characterOffset: currentCharacterOffset,
                chapterLengths: parsed.chapterLengths
            )
            scrollToCharacterOffset = currentCharacterOffset
            scrollToken &+= 1
        }
    }

    // MARK: - Window Focus & Accurate Reading Timer

    public func setWindowActive(_ active: Bool) {
        guard isWindowActive != active else { return }
        isWindowActive = active
        if active {
            Task { await syncActiveReadingSnapshotToAI() }
        } else {
            Task { await flushReadingTimeAndProgress() }
        }
    }

    private func startReadingTimer() {
        timerTask?.cancel()
        timerTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, let self else { break }
                if self.isWindowActive && self.parsedBook != nil && !self.didClose {
                    self.sessionActiveSeconds += 1
                    self.unsavedSeconds += 1
                    if self.unsavedSeconds >= 15 {
                        await self.flushReadingTimeOnly()
                    }
                }
            }
        }
    }

    public func flushReadingTimeOnly() async {
        let delta = unsavedSeconds
        guard delta > 0 else { return }
        unsavedSeconds = 0
        try? await appState.readingTimeRepo.record(bookId: bookId, seconds: delta)
    }

    public func flushReadingTimeAndProgress() async {
        await flushReadingTimeOnly()
        await persistCurrentReadingPositionNow()
    }

    public func handleWindowClosing() {
        guard !didClose else { return }
        didClose = true
        timerTask?.cancel()
        progressSaveTask?.cancel()
        searchTask?.cancel()
        chapterTranslationTask?.cancel()

        if appState.ttsCoordinator.state.bookId == bookId && !appState.ttsCoordinator.isStopped {
            appState.ttsCoordinator.stop()
        }
        showTTSBar = false
        activeTTSSentenceRange = nil

        let pendingSec = unsavedSeconds
        unsavedSeconds = 0
        let locString = currentBookLocation().encodedString()
        let pct = overallBookProgress
        let targetBookId = bookId
        let appStateRef = appState

        Task { @MainActor in
            if pendingSec > 0 {
                try? await appStateRef.readingTimeRepo.record(bookId: targetBookId, seconds: pendingSec)
            }
            try? await appStateRef.bookRepo.updateReadingProgress(
                bookId: targetBookId,
                position: locString,
                percentage: pct
            )
            if let currentSnap = await appStateRef.aiAgentRunner.toolContext.readingContextStore.current(),
               currentSnap.book.id == targetBookId
            {
                await appStateRef.aiAgentRunner.setActiveReadingSnapshot(nil)
            }
            await appStateRef.refreshBooks()
            await appStateRef.refreshNoteCountsAndReadingTimes()
        }
    }

    // MARK: - Render & Style Updates

    public func rebuildCurrentChapterRender(maxImageWidth: CGFloat = 680) {
        guard let chapter = currentChapter else {
            currentRenderResult = nil
            return
        }
        let chapterNotes = annotations.filter { note in
            guard let loc = BookLocation.decode(from: note.location) else { return true }
            return loc.cfiFallback != nil || loc.chapterIndex == chapter.index
        }
        let translations = chapterTranslations[chapter.index] ?? [:]

        currentRenderResult = AttributedChapterBuilder.build(
            chapter: chapter,
            style: bookStyle,
            theme: activeTheme,
            notes: chapterNotes,
            bilingualTranslations: translations,
            translationMode: translationMode,
            maxImageWidth: maxImageWidth
        )
    }

    public func updatePagination(_ result: ChapterPaginationResult) {
        currentPagination = result
        let mappedPage = BookPaginationEngine.pageIndex(forCharacterOffset: currentCharacterOffset, in: result)
        currentPageIndex = max(0, min(mappedPage, max(0, result.totalPages - 1)))
        updateChapterAndBookProgressFromPage()
    }

    // MARK: - Navigation (Chapters, Pages, History, Links)

    public func currentBookLocation() -> BookLocation {
        if book?.format == .pdf {
            return BookLocation(chapterIndex: pdfCurrentPage, characterOffset: 0, pageIndex: pdfCurrentPage)
        }
        if book?.format == .cbz {
            return BookLocation(chapterIndex: comicCurrentPage, characterOffset: 0, pageIndex: comicCurrentPage)
        }
        return BookLocation(chapterIndex: currentChapterIndex, characterOffset: currentCharacterOffset)
    }

    private func pushHistory(_ location: BookLocation) {
        if historyIndex >= 0, historyIndex < historyStack.count {
            let last = historyStack[historyIndex]
            if last.chapterIndex == location.chapterIndex && abs(last.characterOffset - location.characterOffset) < 120 && last.pageIndex == location.pageIndex {
                return
            }
            if historyIndex + 1 < historyStack.count {
                historyStack.removeSubrange((historyIndex + 1)...)
            }
        }
        historyStack.append(location)
        if historyStack.count > 60 {
            historyStack.removeFirst()
        }
        historyIndex = historyStack.count - 1
    }

    public func goBack() {
        guard canGoBack else { return }
        historyIndex -= 1
        goToLocation(historyStack[historyIndex], recordHistory: false)
    }

    public func goForward() {
        guard canGoForward else { return }
        historyIndex += 1
        goToLocation(historyStack[historyIndex], recordHistory: false)
    }

    public func goToLocation(_ location: BookLocation, recordHistory: Bool = true) {
        guard let parsedBook, let book else { return }
        clearSelection()

        if recordHistory {
            pushHistory(currentBookLocation())
        }

        switch book.format {
        case .pdf:
            let target = max(0, min(location.pageIndex ?? location.chapterIndex, max(0, pdfTotalPages - 1)))
            pdfCurrentPage = target
            currentChapterIndex = target
            pdfNavigationToken &+= 1
            handlePDFPageChanged(page: target, totalPages: pdfTotalPages)

        case .cbz:
            let total = max(1, parsedBook.comicImageEntries.count)
            let target = max(0, min(location.pageIndex ?? location.chapterIndex, total - 1))
            comicCurrentPage = target
            currentChapterIndex = target
            handleComicPageChanged(page: target)

        default:
            let chIdx = max(0, min(location.chapterIndex, max(0, parsedBook.chapters.count - 1)))
            let chapterChanged = (chIdx != currentChapterIndex)
            currentChapterIndex = chIdx
            let chLen = parsedBook.chapter(at: chIdx)?.characterCount ?? 0
            currentCharacterOffset = max(0, min(location.characterOffset, chLen))
            currentChapterProgress = chLen > 0 ? Double(currentCharacterOffset) / Double(chLen) : 0.0

            if chapterChanged || currentRenderResult == nil {
                activeSearchHighlightRange = nil
                rebuildCurrentChapterRender()
                if translationMode == .bilingual || translationMode == .translationOnly {
                    triggerChapterTranslationIfNeeded()
                }
            }

            if let pagination = currentPagination, !chapterChanged {
                currentPageIndex = BookPaginationEngine.pageIndex(forCharacterOffset: currentCharacterOffset, in: pagination)
            } else {
                currentPageIndex = 0
            }

            scrollToCharacterOffset = currentCharacterOffset
            scrollToken &+= 1

            recomputeOverallBookProgress()
            schedulePersistProgress()
            Task { await syncActiveReadingSnapshotToAI() }
        }

        if recordHistory {
            pushHistory(currentBookLocation())
        }
    }

    public func goToChapter(_ index: Int, characterOffset: Int = 0, recordHistory: Bool = true) {
        goToLocation(BookLocation(chapterIndex: index, characterOffset: characterOffset, pageIndex: index), recordHistory: recordHistory)
    }

    public func selectTOCItem(_ item: BookTOCItem) {
        if book?.format == .pdf {
            goToLocation(BookLocation(chapterIndex: item.pageIndex ?? item.chapterIndex, characterOffset: 0, pageIndex: item.pageIndex ?? item.chapterIndex))
        } else {
            goToChapter(item.chapterIndex, characterOffset: 0)
        }
    }

    public func openInternalLink(_ href: String) {
        goToHref(href)
    }

    public func goToHref(_ href: String) {
        let trimmed = href.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let lowered = trimmed.lowercased()
        if lowered.hasPrefix("javascript:") || lowered.hasPrefix("data:") {
            return
        }

        if let url = URL(string: trimmed),
           let scheme = url.scheme?.lowercased(),
           scheme == "http" || scheme == "https" || scheme == "mailto"
        {
            NSWorkspace.shared.open(url)
            return
        }

        guard let parsedBook else { return }

        // Resolve via LaPlaceEngine's relative-path + percent-decoding + anchor resolver
        if let dest = parsedBook.resolvedDestination(forLinkHref: trimmed, relativeTo: currentChapter?.href) {
            if let anchor = dest.anchorId, !anchor.isEmpty {
                let decodedAnchor = anchor.removingPercentEncoding ?? anchor
                if let targetChapter = parsedBook.chapter(at: dest.chapterIndex),
                   let noteText = targetChapter.footnotes[anchor] ?? targetChapter.footnotes[decodedAnchor]
                {
                    if dest.chapterIndex == currentChapterIndex {
                        activeFootnote = FootnotePopoverItem(footnoteId: decodedAnchor, text: noteText)
                        return
                    }
                }
            }

            if dest.chapterIndex != currentChapterIndex {
                goToChapter(dest.chapterIndex)
            }

            if let anchor = dest.anchorId, !anchor.isEmpty {
                _ = scrollToAnchorInCurrentChapter(anchor, recordHistory: dest.chapterIndex == currentChapterIndex)
            }
            return
        }

        // Fallback: match against TOC items' hrefs
        let rawPath = trimmed.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? trimmed
        let targetLast = URL(fileURLWithPath: rawPath.removingPercentEncoding ?? rawPath).lastPathComponent.lowercased()
        if !targetLast.isEmpty,
           let tocHit = effectiveTOC.flatMap({ $0.flattened() }).first(where: { item in
               let clean = item.href.split(separator: "#", maxSplits: 1).first.map(String.init) ?? item.href
               let itemLast = URL(fileURLWithPath: clean.removingPercentEncoding ?? clean).lastPathComponent.lowercased()
               return !itemLast.isEmpty && itemLast == targetLast
           })
        {
            selectTOCItem(tocHit)
        }
    }

    @discardableResult
    private func scrollToAnchorInCurrentChapter(_ fragment: String, recordHistory: Bool = true) -> Bool {
        guard let render = currentRenderResult else { return false }
        let decoded = fragment.removingPercentEncoding ?? fragment
        if let range = render.anchorRanges[fragment] ?? render.anchorRanges[decoded] {
            goToChapter(currentChapterIndex, characterOffset: range.location, recordHistory: recordHistory)
            return true
        }
        var matchedOffset: Int?
        let fullRange = NSRange(location: 0, length: render.attributedString.length)
        render.attributedString.enumerateAttribute(.laplaceAnchorId, in: fullRange, options: []) { value, range, stop in
            if let id = value as? String, id == fragment || id == decoded {
                matchedOffset = range.location
                stop.pointee = true
            }
        }
        if let offset = matchedOffset {
            goToChapter(currentChapterIndex, characterOffset: offset, recordHistory: recordHistory)
            return true
        }
        return false
    }

    public func nextPage() {
        guard let book, let parsedBook else { return }
        clearSelection()

        switch book.format {
        case .pdf:
            let step = (pdfDisplayMode == .twoUp || pdfDisplayMode == .twoUpContinuous) ? 2 : 1
            let target = min(max(0, pdfTotalPages - 1), pdfCurrentPage + step)
            if target != pdfCurrentPage {
                pdfCurrentPage = target
                pdfNavigationToken &+= 1
            }
        case .cbz:
            let step = comicSpreadMode == .doublePage ? 2 : 1
            let total = max(1, parsedBook.comicImageEntries.count)
            comicCurrentPage = min(total - 1, comicCurrentPage + step)
        default:
            if bookStyle.pageTurnStyle == .scroll || bookStyle.writingMode == .verticalRL {
                nextChapter()
            } else if let pagination = currentPagination {
                let step = pagination.columnsPerSpread
                if currentPageIndex + step < pagination.totalPages {
                    currentPageIndex += step
                    updateChapterAndBookProgressFromPage()
                } else {
                    nextChapter()
                }
            } else {
                nextChapter()
            }
        }
    }

    public func previousPage() {
        guard let book else { return }
        clearSelection()

        switch book.format {
        case .pdf:
            let step = (pdfDisplayMode == .twoUp || pdfDisplayMode == .twoUpContinuous) ? 2 : 1
            let target = max(0, pdfCurrentPage - step)
            if target != pdfCurrentPage {
                pdfCurrentPage = target
                pdfNavigationToken &+= 1
            }
        case .cbz:
            let step = comicSpreadMode == .doublePage ? 2 : 1
            comicCurrentPage = max(0, comicCurrentPage - step)
        default:
            if bookStyle.pageTurnStyle == .scroll || bookStyle.writingMode == .verticalRL {
                previousChapter()
            } else if let pagination = currentPagination {
                let step = pagination.columnsPerSpread
                if currentPageIndex - step >= 0 {
                    currentPageIndex -= step
                    updateChapterAndBookProgressFromPage()
                } else if currentPageIndex > 0 {
                    currentPageIndex = 0
                    updateChapterAndBookProgressFromPage()
                } else {
                    previousChapter()
                }
            } else {
                previousChapter()
            }
        }
    }

    public func nextChapter() {
        guard let parsedBook else { return }
        if currentChapterIndex + 1 < parsedBook.chapters.count {
            goToChapter(currentChapterIndex + 1, characterOffset: 0, recordHistory: false)
        }
    }

    public func previousChapter() {
        if currentChapterIndex > 0 {
            goToChapter(currentChapterIndex - 1, characterOffset: 0, recordHistory: false)
        }
    }

    public func handleScrollProgress(characterOffset: Int, chapterProgress: Double) {
        currentCharacterOffset = max(0, characterOffset)
        currentChapterProgress = min(1.0, max(0.0, chapterProgress))
        recomputeOverallBookProgress()
        schedulePersistProgress()
    }

    public func handlePDFPageChanged(page: Int, totalPages: Int) {
        pdfCurrentPage = max(0, page)
        pdfTotalPages = max(1, totalPages)
        currentChapterIndex = pdfCurrentPage
        overallBookProgress = pdfTotalPages > 1 ? Double(pdfCurrentPage) / Double(pdfTotalPages - 1) : 1.0
        schedulePersistProgress()
        Task { await syncActiveReadingSnapshotToAI() }
    }

    public func handleComicPageChanged(page: Int) {
        let total = max(1, parsedBook?.comicImageEntries.count ?? 1)
        comicCurrentPage = max(0, min(page, total - 1))
        currentChapterIndex = comicCurrentPage
        overallBookProgress = total > 1 ? Double(comicCurrentPage) / Double(total - 1) : 1.0
        schedulePersistProgress()
    }

    public func sendPDFZoom(_ command: PDFZoomCommand) {
        pdfZoomCommand = command
        pdfZoomCommandToken &+= 1
    }

    private func updateChapterAndBookProgressFromPage() {
        guard let pagination = currentPagination, !pagination.pages.isEmpty else { return }
        let clamped = max(0, min(currentPageIndex, pagination.pages.count - 1))
        currentCharacterOffset = BookPaginationEngine.characterOffset(forPageIndex: clamped, in: pagination)
        currentChapterProgress = pagination.totalPages > 1
            ? Double(clamped) / Double(pagination.totalPages - 1)
            : 1.0
        recomputeOverallBookProgress()
        schedulePersistProgress()
    }

    private func recomputeOverallBookProgress() {
        guard let parsedBook else { return }
        overallBookProgress = BookPaginationEngine.bookProgress(
            chapterIndex: currentChapterIndex,
            characterOffset: currentCharacterOffset,
            chapterLengths: parsedBook.chapterLengths
        )
    }

    private func schedulePersistProgress() {
        progressSaveTask?.cancel()
        progressSaveTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled, let self else { return }
            await self.persistCurrentReadingPositionNow()
        }
    }

    private func persistCurrentReadingPositionNow() async {
        let locString = currentBookLocation().encodedString()
        try? await appState.bookRepo.updateReadingProgress(
            bookId: bookId,
            position: locString,
            percentage: overallBookProgress
        )
    }

    // MARK: - Selection, Highlights, Notes & Bookmarks CRUD

    public func clearSelection() {
        activeSelection = nil
        activeFootnote = nil
        clearSelectionToken &+= 1
    }

    public func toggleBookmark() {
        if let existing = bookmarks.first(where: { bm in
            guard let loc = BookLocation.decode(from: bm.location) else { return false }
            if book?.format == .pdf { return (loc.pageIndex ?? loc.chapterIndex) == pdfCurrentPage }
            if book?.format == .cbz { return (loc.pageIndex ?? loc.chapterIndex) == comicCurrentPage }
            return loc.chapterIndex == currentChapterIndex && abs(loc.characterOffset - currentCharacterOffset) < 600
        }) {
            deleteNote(existing)
            appState.showToast("已移除书签", kind: .info)
            return
        }

        let snippet: String = {
            if let ch = currentChapter, !ch.plainText.isEmpty {
                let ns = ch.plainText as NSString
                let start = max(0, min(currentCharacterOffset, max(0, ns.length - 1)))
                let len = min(100, ns.length - start)
                return ns.substring(with: NSRange(location: start, length: max(0, len)))
                    .replacingOccurrences(of: "\n", with: " ")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
            }
            return currentChapterTitle
        }()

        let newBookmark = BookNote(
            bookId: bookId,
            content: snippet,
            location: currentBookLocation().encodedString(),
            chapter: currentChapterTitle,
            type: .bookmark,
            colorHex: String(format: "%.4f", overallBookProgress)
        )

        Task { @MainActor in
            if let inserted = try? await appState.noteRepo.insert(newBookmark) {
                notes.insert(inserted, at: 0)
                appState.showToast("已添加书签", kind: .success)
            }
        }
    }

    public func saveNote(
        for selection: ReaderTextSelection,
        type: BookNoteType,
        colorHex: String,
        readerNote: String?
    ) {
        Task { @MainActor in
            if var existing = selection.existingNote {
                existing.type = type
                existing.colorHex = BookNote.normalizeColorHex(colorHex, for: type)
                existing.readerNote = readerNote
                existing.updateTime = Date()
                try? await appState.noteRepo.update(existing)
                if let idx = notes.firstIndex(where: { $0.id == existing.id }) {
                    notes[idx] = existing
                }
            } else {
                let note = BookNote(
                    bookId: bookId,
                    content: selection.text,
                    location: selection.location.encodedString(),
                    chapter: selection.chapterTitle.isEmpty ? currentChapterTitle : selection.chapterTitle,
                    type: type,
                    colorHex: colorHex,
                    readerNote: readerNote
                )
                if let inserted = try? await appState.noteRepo.insert(note) {
                    notes.insert(inserted, at: 0)
                    // Keep selection pointing to the newly saved note so further edits update it
                    activeSelection = ReaderTextSelection(
                        text: selection.text,
                        contextText: selection.contextText,
                        location: selection.location,
                        chapterTitle: selection.chapterTitle,
                        screenRect: selection.screenRect,
                        existingNote: inserted
                    )
                }
            }

            if book?.format != .pdf && book?.format != .cbz {
                rebuildCurrentChapterRender()
            }
            await appState.refreshNoteCountsAndReadingTimes()
        }
    }

    public func deleteNote(_ note: BookNote) {
        Task { @MainActor in
            try? await appState.noteRepo.delete(id: note.id)
            notes.removeAll { $0.id == note.id }
            if activeSelection?.existingNote?.id == note.id {
                activeSelection = nil
            }
            if book?.format != .pdf && book?.format != .cbz {
                rebuildCurrentChapterRender()
            }
            await appState.refreshNoteCountsAndReadingTimes()
        }
    }

    public func openNoteEditor(forNoteId noteId: Int64, screenRect: CGRect) {
        guard let note = notes.first(where: { $0.id == noteId }) else { return }
        openNoteEditor(for: note, screenRect: screenRect)
    }

    public func openNoteEditor(for note: BookNote, screenRect: CGRect) {
        let loc = BookLocation.decode(from: note.location) ?? currentBookLocation()
        activeSelection = ReaderTextSelection(
            text: note.content,
            contextText: note.content,
            location: loc,
            chapterTitle: note.chapter.isEmpty ? currentChapterTitle : note.chapter,
            screenRect: screenRect,
            existingNote: note
        )
    }

    public func jumpToBookmark(_ bookmark: BookNote) {
        if let loc = BookLocation.decode(from: bookmark.location) {
            goToLocation(loc, recordHistory: true)
        }
    }

    // MARK: - In-Book Full-Text Search

    public func performInBookSearch(_ rawQuery: String) {
        searchQuery = rawQuery
        searchTask?.cancel()

        let trimmed = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let parsedBook else {
            searchResults = []
            isSearching = false
            activeSearchHighlightRange = nil
            activePDFSearchQuery = nil
            return
        }

        isSearching = true
        let router = appState.engineRouter
        searchTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(180))
            guard !Task.isCancelled, let self else { return }

            let hits = await Task.detached(priority: .userInitiated) {
                router.searchBook(parsedBook, query: trimmed, maxResults: 150)
            }.value
            guard !Task.isCancelled else { return }
            self.searchResults = hits
            self.isSearching = false
            if self.book?.format == .pdf {
                self.activePDFSearchQuery = trimmed
            }
        }
    }

    public func jumpToSearchHit(_ hit: BookSearchHit) {
        goToLocation(hit.location, recordHistory: true)
        if book?.format == .pdf {
            activePDFSearchQuery = searchQuery
        } else {
            activeSearchHighlightRange = NSRange(location: hit.characterOffset, length: hit.matchLength)
        }
    }

    // MARK: - Full-Text Bilingual Translation Per Chapter

    public func setTranslationMode(_ mode: TranslationDisplayMode) {
        translationMode = mode
        appState.translationPrefs.setDisplayMode(mode, forBookId: bookId)
        chapterTranslationTask?.cancel()
        isTranslatingChapter = false
        translationStatusText = nil

        rebuildCurrentChapterRender()

        if mode == .bilingual || mode == .translationOnly {
            triggerChapterTranslationIfNeeded()
        }
    }

    private func triggerChapterTranslationIfNeeded() {
        guard let chapter = currentChapter else { return }
        guard translationMode == .bilingual || translationMode == .translationOnly else { return }

        chapterTranslationTask?.cancel()
        let chapterIdx = chapter.index
        let blocksToTranslate: [(Int, String)] = chapter.blocks.enumerated().compactMap { idx, block in
            guard block.isTranslatable else { return nil }
            let text = block.plainText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty else { return nil }
            if chapterTranslations[chapterIdx]?[idx] != nil { return nil }
            return (idx, text)
        }

        guard !blocksToTranslate.isEmpty else { return }

        let prefs = appState.translationPrefs
        let provider = prefs.fullTextProvider
        let fromLang = prefs.fullTextFromLanguage
        let toLang = prefs.fullTextToLanguage
        let backendConfig = TranslationBackendConfig(
            provider: provider,
            endpointURL: provider == .deepl ? prefs.deeplEndpointURL : "",
            region: provider == .azure ? prefs.azureRegion : "",
            apiKeyRef: TranslationPreferences.apiKeyRef(for: provider)
        )
        let aiProvider = appState.aiPrefs.selectedProvider
        let customPrompt = appState.aiPrefs.promptText(for: .fullTextTranslate)
        let service = appState.translationService

        isTranslatingChapter = true
        translationStatusText = "正在翻译 0/\(blocksToTranslate.count)…"

        chapterTranslationTask = Task { @MainActor [weak self] in
            defer {
                self?.isTranslatingChapter = false
                self?.translationStatusText = nil
            }

            var completed = 0
            for (blockIdx, sourceText) in blocksToTranslate {
                guard !Task.isCancelled, let self, self.currentChapterIndex == chapterIdx else { return }
                do {
                    let translated = try await service.translate(
                        text: sourceText,
                        from: fromLang,
                        to: toLang,
                        provider: provider,
                        contextText: nil,
                        isFullText: true,
                        backendConfig: backendConfig,
                        aiProvider: aiProvider,
                        customPromptTemplate: customPrompt
                    )
                    guard !Task.isCancelled, self.currentChapterIndex == chapterIdx else { return }
                    var chapterMap = self.chapterTranslations[chapterIdx] ?? [:]
                    chapterMap[blockIdx] = translated
                    self.chapterTranslations[chapterIdx] = chapterMap
                    completed += 1
                    self.translationStatusText = "正在翻译 \(completed)/\(blocksToTranslate.count)…"
                    self.rebuildCurrentChapterRender()
                } catch is CancellationError {
                    return
                } catch {
                    self.appState.showToast("翻译失败：\(error.localizedDescription)", kind: .error)
                    return
                }
            }
        }
    }

    // MARK: - TTS Narration Integration

    public func toggleTTS() {
        let tts = appState.ttsCoordinator
        if showTTSBar && tts.state.bookId == bookId && !tts.isStopped {
            tts.stop()
            showTTSBar = false
            activeTTSSentenceRange = nil
        } else {
            startNarration(fromOffset: currentCharacterOffset)
        }
    }

    public func startNarration(fromOffset offset: Int? = nil) {
        guard let parsedBook else { return }
        let tts = appState.ttsCoordinator
        let prefs = appState.ttsPrefs
        var cfg = prefs.config(for: prefs.selectedEngine)
        if prefs.selectedEngine == .system && !prefs.systemVoiceId.isEmpty {
            cfg.voiceId = prefs.systemVoiceId
        }
        tts.configure(
            engine: prefs.selectedEngine,
            backendConfig: cfg,
            rate: prefs.rate,
            pitch: prefs.pitch,
            volume: prefs.volume
        )
        hookTTSCallbacks()
        showTTSBar = true
        tts.start(
            book: parsedBook,
            bookId: bookId,
            chapterIndex: currentChapterIndex,
            characterOffset: offset ?? currentCharacterOffset
        )
    }

    private func hookTTSCallbacks() {
        appState.ttsCoordinator.onActiveSentenceChanged = { [weak self] sentence in
            guard let self, self.appState.ttsCoordinator.state.bookId == self.bookId else { return }
            if sentence.chapterIndex != self.currentChapterIndex {
                self.goToChapter(sentence.chapterIndex, characterOffset: sentence.characterOffset, recordHistory: false)
            }
            self.activeTTSSentenceRange = sentence.characterRange
            if self.bookStyle.pageTurnStyle != .scroll, let pagination = self.currentPagination {
                let targetPage = BookPaginationEngine.pageIndex(forCharacterOffset: sentence.characterOffset, in: pagination)
                if targetPage != self.currentPageIndex {
                    self.currentPageIndex = targetPage
                }
            }
        }
    }

    // MARK: - AI Assistant Integration

    public func syncActiveReadingSnapshotToAI() async {
        guard let book, let parsedBook else { return }
        await appState.aiAgentRunner.setActiveReadingSnapshot(
            AIActiveReadingSnapshot(
                book: book,
                parsedBook: parsedBook,
                currentChapterIndex: currentChapterIndex,
                readingPercentage: overallBookProgress
            )
        )
    }

    public func askAIAboutSelection(_ excerpt: String) {
        let title = book?.title ?? "本书"
        pendingAIPromptText = "关于《\(title)》（\(currentChapterTitle)）中的这段内容：\n\n> \(excerpt)\n\n请结合上下文解读其含义与重要性。"
        pendingAIPromptId = UUID()
        showAIPanel = true
        Task { await syncActiveReadingSnapshotToAI() }
    }

    // MARK: - Comic Page Loader

    public func loadComicPageImage(at index: Int) async -> NSImage? {
        guard let parsedBook, index >= 0, index < parsedBook.comicImageEntries.count else { return nil }
        let archiveURL = parsedBook.sourceURL
        let entryPath = parsedBook.comicImageEntries[index]
        let router = appState.engineRouter
        return await Task.detached(priority: .userInitiated) {
            guard let data = try? router.extractComicImage(at: archiveURL, entryPath: entryPath) else {
                return nil
            }
            return NSImage(data: data)
        }.value
    }

    // MARK: - Inline Image & Theme Helpers

    public func openLightbox(for item: InlineImageItem) {
        guard let image = NSImage(data: item.data) else { return }
        activeLightboxImage = (image, item.caption ?? (item.alt.isEmpty ? nil : item.alt))
    }

    public func createTheme(_ theme: ReadTheme) {
        Task { @MainActor in
            if let inserted = try? await appState.themeRepo.insert(theme) {
                await appState.refreshThemes()
                appState.reading.activeThemeId = inserted.id
                rebuildCurrentChapterRender()
            }
        }
    }

    public func updateTheme(_ theme: ReadTheme) {
        Task { @MainActor in
            try? await appState.themeRepo.update(theme)
            await appState.refreshThemes()
            rebuildCurrentChapterRender()
        }
    }

    public func deleteTheme(_ theme: ReadTheme) {
        Task { @MainActor in
            try? await appState.themeRepo.delete(id: theme.id)
            await appState.refreshThemes()
            if appState.reading.activeThemeId == theme.id, let first = appState.themes.first {
                appState.reading.activeThemeId = first.id
            }
            rebuildCurrentChapterRender()
        }
    }
}

// MARK: - Progress scrubber support (chapter ticks, seek, readout)

extension ReaderSessionViewModel {
    /// PDF / CBZ are navigated page by page; everything else is chapter + character based.
    public var isPageBasedFormat: Bool {
        book?.format == .pdf || book?.format == .cbz
    }

    public var pageBasedTotal: Int {
        if book?.format == .pdf { return max(1, pdfTotalPages) }
        if book?.format == .cbz { return max(1, parsedBook?.comicImageEntries.count ?? 1) }
        return 0
    }

    public var totalChapterCount: Int {
        max(1, parsedBook?.chapters.count ?? 1)
    }

    /// Book-wide fractions (0…1) where a new chapter starts; omitted for long books (> 36 chapters)
    /// so the progress track stays sleek without dense tick clutter.
    public var chapterTickFractions: [Double] {
        guard let parsedBook else { return [] }
        let maxTicks = ReaderProgressScrubber.maxDisplayedTicks
        var fractions: [Double] = []
        if isPageBasedFormat {
            let total = pageBasedTotal
            guard total > 1 else { return [] }
            for item in parsedBook.toc {
                if let page = item.pageIndex, page > 0, page < total {
                    fractions.append(Double(page) / Double(total - 1))
                }
            }
        } else {
            let lengths = parsedBook.chapterLengths
            let total = lengths.reduce(0, +)
            guard lengths.count > 1, total > 0 else { return [] }
            guard lengths.count - 1 <= maxTicks else { return [] }
            var running = 0
            for index in 0..<(lengths.count - 1) {
                running += lengths[index]
                fractions.append(Double(running) / Double(total))
            }
        }
        guard fractions.count <= maxTicks else { return [] }
        var unique: [Double] = []
        for value in fractions.sorted() where value > 0.015 && value < 0.985 {
            if let last = unique.last, value - last < 0.004 { continue }
            unique.append(value)
        }
        return unique
    }

    /// Location for a book-wide progress fraction.
    func location(forBookProgress fraction: Double) -> BookLocation? {
        guard let parsedBook else { return nil }
        let clamped = min(max(fraction, 0), 1)
        if isPageBasedFormat {
            let total = pageBasedTotal
            let page = total > 1 ? Int((clamped * Double(total - 1)).rounded()) : 0
            return BookLocation(chapterIndex: page, characterOffset: 0, pageIndex: page)
        }
        return BookPaginationEngine.location(forBookProgress: clamped, chapterLengths: parsedBook.chapterLengths)
    }

    /// Jump to a book-wide progress fraction (scrubber commit).
    public func seek(toBookProgress fraction: Double) {
        guard let location = location(forBookProgress: fraction) else { return }
        goToLocation(location)
    }

    /// Short label shown in the scrubber bubble while dragging.
    public func previewLabel(forBookProgress fraction: Double) -> String {
        guard let location = location(forBookProgress: fraction) else { return "" }
        let percent = ReaderFormat.percent(fraction)
        if isPageBasedFormat {
            return "第 \(location.chapterIndex + 1) / \(pageBasedTotal) 页 · \(percent)"
        }
        let title = parsedBook?.chapter(at: location.chapterIndex)?.title ?? ""
        let chapter = title.isEmpty ? "第 \(location.chapterIndex + 1) 章" : title
        return "\(chapter) · \(percent)"
    }

    /// Chapter / page / percent readout for the scrubber capsule.
    public var scrubberReadout: String {
        let percent = ReaderFormat.percent(overallBookProgress)
        if isPageBasedFormat {
            let current = book?.format == .pdf ? pdfCurrentPage : comicCurrentPage
            return "第 \(current + 1) / \(pageBasedTotal) 页 · \(percent)"
        }
        var parts = ["第 \(currentChapterIndex + 1) / \(totalChapterCount) 章"]
        if bookStyle.pageTurnStyle != .scroll,
           bookStyle.writingMode != .verticalRL,
           let pagination = currentPagination,
           pagination.totalPages > 0
        {
            parts.append("\(min(currentPageIndex + 1, pagination.totalPages)) / \(pagination.totalPages) 页")
        }
        parts.append(percent)
        return parts.joined(separator: " · ")
    }
}
