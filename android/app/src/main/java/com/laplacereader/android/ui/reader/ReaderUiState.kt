package com.laplacereader.android.ui.reader

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.TTSPlaybackStatus
import com.laplacereader.core.model.TTSVoiceInfo
import java.util.UUID

/**
 * Hardware volume key navigation event streamed from `MainActivity.onKeyDown` into [ReaderScreen].
 */
enum class VolumeKeyDirection {
    PREVIOUS,
    NEXT
}

/**
 * Display modes supported by [NativePdfReaderView].
 */
enum class PdfDisplayMode(val rawValue: String, val displayName: String) {
    SINGLE_PAGE("singlePage", "单页"),
    CONTINUOUS_VERTICAL("continuousVertical", "连续"),
    TWO_PAGE_FACING("twoPageFacing", "双页")
}

/**
 * Spread modes supported by [NativeComicReaderView].
 */
enum class ComicSpreadMode(val rawValue: String, val displayName: String) {
    SINGLE_PAGE("singlePage", "单页"),
    DOUBLE_PAGE("doublePage", "双页")
}

/**
 * Tabs inside [ReaderTocDrawer] (`目录` / `书签` / `笔记`).
 */
enum class ReaderTocTab(val title: String) {
    TOC("目录"),
    BOOKMARKS("书签"),
    NOTES("笔记")
}

/**
 * Active text selection inside the native book canvas (or tapped existing annotation).
 */
@Immutable
data class ReaderSelection(
    val chapterIndex: Int,
    val chapterTitle: String,
    val startOffsetInChapter: Int,
    val endOffsetInChapter: Int,
    val selectedText: String,
    val anchorBoundsInViewport: Rect = Rect.Zero,
    val existingNoteId: Long? = null,
    val existingNote: BookNote? = null
) {
    val isExistingNote: Boolean get() = existingNoteId != null
    val charRange: IntRange get() = startOffsetInChapter until endOffsetInChapter
}

/**
 * Footnote popup item shown when tapping a footnote superscript marker.
 */
@Immutable
data class FootnotePopupItem(
    val id: String = UUID.randomUUID().toString(),
    val footnoteId: String,
    val text: String
)

/**
 * Full-screen zoomable lightbox image payload.
 */
@Immutable
data class LightboxImageItem(
    val id: String = UUID.randomUUID().toString(),
    val imageBytes: ByteArray,
    val caption: String? = null,
    val alt: String = ""
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LightboxImageItem) return false
        return id == other.id &&
            imageBytes.contentEquals(other.imageBytes) &&
            caption == other.caption &&
            alt == other.alt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + imageBytes.contentHashCode()
        result = 31 * result + (caption?.hashCode() ?: 0)
        result = 31 * result + alt.hashCode()
        return result
    }
}

/**
 * Payload sent to [ExcerptShareStudioSheet] from text selection or existing notes.
 */
@Immutable
data class ShareExcerptPayload(
    val excerpt: String,
    val bookTitle: String,
    val author: String,
    val chapter: String,
    val readerNote: String? = null
)

/**
 * UI-friendly snapshot of TTS state consumed by [TTSFloatingBar] and [ReaderScreen].
 */
@Immutable
data class ReaderTTSState(
    val status: TTSPlaybackStatus = TTSPlaybackStatus.STOPPED,
    val chapterIndex: Int = 0,
    val sentenceIndex: Int = 0,
    val currentSentenceText: String = "",
    val rate: Double = 1.0,
    val sleepTimerEndTimeMillis: Long? = null,
    val selectedVoiceId: String = "",
    val availableVoices: List<TTSVoiceInfo> = emptyList(),
    val errorMessage: String? = null
) {
    val isPlaying: Boolean get() = status == TTSPlaybackStatus.PLAYING
    val isActive: Boolean get() = status != TTSPlaybackStatus.STOPPED
}

/**
 * Inline translation state shown when translating a selected excerpt.
 */
@Immutable
data class ExcerptTranslationUiState(
    val isLoading: Boolean = false,
    val translatedText: String? = null,
    val errorMessage: String? = null
)

/**
 * Quick annotation creation/update payload emitted by [SelectionContextBar].
 */
@Immutable
data class NoteMutationPayload(
    val existingNoteId: Long?,
    val content: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val startOffsetInChapter: Int,
    val endOffsetInChapter: Int,
    val type: NoteType,
    val colorHex: String,
    val readerNote: String?
)
