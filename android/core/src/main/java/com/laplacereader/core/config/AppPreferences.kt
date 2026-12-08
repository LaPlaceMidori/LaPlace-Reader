package com.laplacereader.core.config

import android.content.Context
import android.content.SharedPreferences
import com.laplacereader.core.model.AIChatDisplayMode
import com.laplacereader.core.model.AICustomPrompt
import com.laplacereader.core.model.AIPanelPosition
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.BookSortField
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.BookshelfFolderStyle
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.core.model.CoreJson
import com.laplacereader.core.model.ExcerptShareTemplate
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.NotesSortField
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.SearchDisplayMode
import com.laplacereader.core.model.SearchEngineConfig
import com.laplacereader.core.model.SortOrder
import com.laplacereader.core.model.StatsPeriod
import com.laplacereader.core.model.StatsTileKind
import com.laplacereader.core.model.SyncProtocol
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TranslationConfig
import com.laplacereader.core.model.WebDAVConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

// MARK: - Appearance Enums & Models

@Serializable
enum class AppThemeMode(val rawValue: String, val displayName: String) {
    @SerialName("system")
    SYSTEM("system", "跟随系统"),

    @SerialName("light")
    LIGHT("light", "浅色"),

    @SerialName("dark")
    DARK("dark", "深色");

    companion object {
        fun fromRawValue(raw: String): AppThemeMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

@Serializable
enum class BookshelfViewMode(val rawValue: String, val displayName: String) {
    @SerialName("grid")
    GRID("grid", "网格"),

    @SerialName("list")
    LIST("list", "列表");

    companion object {
        fun fromRawValue(raw: String): BookshelfViewMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: GRID
    }
}

@Serializable
data class AppearanceSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val accentColorHex: String = "5B5BD6",
    val oledTrueDark: Boolean = false,
    val eInkMode: Boolean = false,
    val bookshelfFolderStyle: BookshelfFolderStyle = BookshelfFolderStyle.GRID_2X2,
    val bookshelfViewMode: BookshelfViewMode = BookshelfViewMode.GRID,
    val coverAspectRatio: Double = 0.70,
    val bookCoverWidthDp: Double = 112.0,
    val showBookTitleOnDefaultCover: Boolean = true,
    val showAuthorOnDefaultCover: Boolean = true,
    val hiddenNavTabs: Set<String> = emptySet(),
    val sortField: BookSortField = BookSortField.LAST_READ_TIME,
    val sortOrder: SortOrder = SortOrder.DESCENDING
) {
    val showNotesTab: Boolean get() = !hiddenNavTabs.contains(TAB_NOTES)
    val showStatisticsTab: Boolean get() = !hiddenNavTabs.contains(TAB_STATISTICS)
    val showAITab: Boolean get() = !hiddenNavTabs.contains(TAB_AI)

    companion object {
        const val TAB_BOOKSHELF = "bookshelf"
        const val TAB_NOTES = "notes"
        const val TAB_STATISTICS = "statistics"
        const val TAB_AI = "ai"
        const val TAB_SETTINGS = "settings"
    }
}

@Serializable
data class ReadingSettings(
    val bookStyle: BookStyle = BookStyle(),
    val activeThemeId: Long = 1L,
    val readingInfo: ReadingInfoConfig = ReadingInfoConfig(),
    val volumeKeyTurnPage: Boolean = true,
    val autoMarkSelection: Boolean = false,
    val keepScreenAwakeMinutes: Int = 10,
    val annotationType: NoteType = NoteType.HIGHLIGHT,
    val annotationColorHex: String = "FFD54F",
    val notesExportMergeChapters: Boolean = true,
    val notesSortField: NotesSortField = NotesSortField.CREATE_TIME,
    val notesSortAscending: Boolean = false,
    val excerptShareTemplate: ExcerptShareTemplate = ExcerptShareTemplate.CLASSIC,
    val excerptShareColorIndex: Int = 0,
    val excerptShareFontFamily: String = "System",
    val selectedChapterSplitRuleId: String = ChapterSplitRule.DEFAULT_RULE_ID,
    val customChapterSplitRules: List<ChapterSplitRule> = emptyList()
) {
    val allChapterSplitRules: List<ChapterSplitRule>
        get() = ChapterSplitRule.builtinPresets + customChapterSplitRules

    val activeChapterSplitRule: ChapterSplitRule
        get() = allChapterSplitRules.firstOrNull { it.id == selectedChapterSplitRuleId }
            ?: ChapterSplitRule.defaultRule
}

@Serializable
data class AISettings(
    val providers: List<AIProviderConfig> = AIProviderConfig.builtinPresets,
    val selectedProviderId: String = "openai",
    val rpmLimit: Int = 20,
    val chatDisplayMode: AIChatDisplayMode = AIChatDisplayMode.ADAPTIVE,
    val panelPosition: AIPanelPosition = AIPanelPosition.BOTTOM,
    val chatFontSize: Double = 14.0,
    val autoSummaryPreviousContent: Boolean = false,
    val autoSummaryDelayHours: Int = 24,
    val builtInPromptOverrides: Map<String, String> = emptyMap(),
    val userPrompts: List<AICustomPrompt> = emptyList(),
    val enabledToolIds: Set<String> = ALL_TOOL_IDS.toSet()
) {
    val selectedProvider: AIProviderConfig?
        get() = providers.firstOrNull { it.id == selectedProviderId && it.enabled }
            ?: providers.firstOrNull { it.isDefault && it.enabled }
            ?: providers.firstOrNull { it.enabled }
            ?: providers.firstOrNull()

    fun promptText(kind: BuiltInPromptKind): String {
        val override = builtInPromptOverrides[kind.rawValue]?.trim()
        return if (!override.isNullOrEmpty()) override else kind.defaultPrompt
    }

    fun withPromptOverride(kind: BuiltInPromptKind, text: String?): AISettings {
        val trimmed = text?.trim()
        val updated = if (!trimmed.isNullOrEmpty()) {
            builtInPromptOverrides + (kind.rawValue to trimmed)
        } else {
            builtInPromptOverrides - kind.rawValue
        }
        return copy(builtInPromptOverrides = updated)
    }

    companion object {
        val ALL_TOOL_IDS: List<String> = listOf(
            "calculator",
            "current_time",
            "mindmap_draw",
            "book_content_search",
            "bookshelf_lookup",
            "bookshelf_organize",
            "notes_search",
            "reading_history",
            "current_reading_metadata",
            "current_book_toc",
            "current_chapter_content",
            "chapter_content_by_href",
            "tags_list",
            "books_tags_list",
            "apply_book_tags"
        )
    }
}

@Serializable
data class TranslationSettings(
    val config: TranslationConfig = TranslationConfig(),
    val selectedSearchEngineId: String = "bing",
    val searchDisplayMode: SearchDisplayMode = SearchDisplayMode.IN_APP_BROWSER,
    val customSearchEngines: List<SearchEngineConfig> = emptyList()
) {
    val allSearchEngines: List<SearchEngineConfig>
        get() = SearchEngineConfig.builtins + customSearchEngines

    val activeSearchEngine: SearchEngineConfig
        get() = allSearchEngines.firstOrNull { it.id == selectedSearchEngineId }
            ?: SearchEngineConfig.builtins.first()
}

@Serializable
data class TTSSettings(
    val selectedEngine: TTSBackendType = TTSBackendType.SYSTEM,
    val rate: Double = 1.0,
    val pitch: Double = 1.0,
    val volume: Double = 1.0,
    val systemVoiceId: String = "",
    val backendConfigs: Map<String, TTSConfig> = emptyMap()
) {
    fun configFor(engine: TTSBackendType): TTSConfig =
        backendConfigs[engine.rawValue] ?: TTSConfig.defaultConfig(engine)

    fun withConfig(config: TTSConfig): TTSSettings =
        copy(backendConfigs = backendConfigs + (config.engine.rawValue to config))
}

@Serializable
data class SyncSettings(
    val protocol: SyncProtocol = SyncProtocol.WEBDAV,
    val webDAV: WebDAVConfig = WebDAVConfig(),
    val autoSync: Boolean = false,
    val syncOnLaunch: Boolean = false,
    val syncOnBackground: Boolean = true,
    val showSyncCompletedToast: Boolean = true,
    val lastSyncTime: Long? = null,
    val lastSyncedRemoteETag: String? = null,
    val lastSyncedRemoteModifiedMillis: Long? = null,
    val localDataRevision: Long = 0L,
    val lastSyncedLocalRevision: Long = 0L,
    val lastSyncedServerKey: String? = null
)

@Serializable
data class NetworkSettings(
    val proxyEnabled: Boolean = false,
    val proxyHost: String = "127.0.0.1",
    val proxyPort: Int = 7890,
    val proxyTestURL: String = "https://connectivitycheck.gstatic.com/generate_204",
    val customCAEnabled: Boolean = false,
    val customCACertificateFileNames: List<String> = emptyList(),
    val customCAAllowedHosts: List<String> = emptyList()
)

@Serializable
data class DashboardSettings(
    val enabledTiles: List<StatsTileKind> = StatsTileKind.defaultEnabled,
    val chartPeriodMode: StatsPeriod = StatsPeriod.WEEK
)

@Serializable
data class PreferencesBackupSnapshot(
    val exportedAt: Long = System.currentTimeMillis(),
    val bookStyle: BookStyle,
    val readingInfo: ReadingInfoConfig,
    val customChapterSplitRules: List<ChapterSplitRule>,
    val customSearchEngines: List<SearchEngineConfig>,
    val dashboardTiles: List<StatsTileKind>,
    val userPrompts: List<AICustomPrompt>,
    val builtInPromptOverrides: Map<String, String>
)

// MARK: - KeyValueStorage Abstraction

interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

class SharedPreferencesKeyValueStorage(
    private val prefs: SharedPreferences
) : KeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
    override fun clear() {
        prefs.edit().clear().apply()
    }
}

class InMemoryKeyValueStorage : KeyValueStorage {
    private val map = linkedMapOf<String, String>()
    override fun getString(key: String): String? = synchronized(map) { map[key] }
    override fun putString(key: String, value: String) = synchronized(map) { map[key] = value }
    override fun remove(key: String) { synchronized(map) { map.remove(key) } }
    override fun clear() = synchronized(map) { map.clear() }
}

// MARK: - Reactive AppPreferences

/**
 * Reactive StateFlow-backed application preferences persisted via SharedPreferences + JSON.
 * Provides full coverage of Appearance, Reading, AI, Translation/Search, TTS, Sync, Network,
 * and Statistics Dashboard settings.
 */
class AppPreferences(private val storage: KeyValueStorage) {

    constructor(context: Context, name: String = DEFAULT_PREFS_NAME) : this(
        SharedPreferencesKeyValueStorage(
            (context.applicationContext ?: context).getSharedPreferences(name, Context.MODE_PRIVATE)
        )
    )

    private val _appearance = MutableStateFlow(loadSection(KEY_APPEARANCE, AppearanceSettings()))
    val appearance: StateFlow<AppearanceSettings> = _appearance.asStateFlow()

    private val _reading = MutableStateFlow(loadSection(KEY_READING, ReadingSettings()))
    val reading: StateFlow<ReadingSettings> = _reading.asStateFlow()

    private val _ai = MutableStateFlow(
        loadSection(KEY_AI, AISettings()).let { loaded ->
            if (loaded.providers.isEmpty()) loaded.copy(providers = AIProviderConfig.builtinPresets) else loaded
        }
    )
    val ai: StateFlow<AISettings> = _ai.asStateFlow()

    private val _translation = MutableStateFlow(loadSection(KEY_TRANSLATION, TranslationSettings()))
    val translation: StateFlow<TranslationSettings> = _translation.asStateFlow()

    private val _tts = MutableStateFlow(loadSection(KEY_TTS, TTSSettings()))
    val tts: StateFlow<TTSSettings> = _tts.asStateFlow()

    private val syncUpdateLock = Any()

    private val _sync = MutableStateFlow(loadSection(KEY_SYNC, SyncSettings()))
    val sync: StateFlow<SyncSettings> = _sync.asStateFlow()

    private val _network = MutableStateFlow(loadSection(KEY_NETWORK, NetworkSettings()))
    val network: StateFlow<NetworkSettings> = _network.asStateFlow()

    private val _dashboard = MutableStateFlow(loadSection(KEY_DASHBOARD, DashboardSettings()))
    val dashboard: StateFlow<DashboardSettings> = _dashboard.asStateFlow()

    fun updateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) {
        val next = transform(_appearance.value)
        _appearance.value = next
        saveSection(KEY_APPEARANCE, next)
    }

    fun updateReading(transform: (ReadingSettings) -> ReadingSettings) {
        val next = transform(_reading.value)
        _reading.value = next
        saveSection(KEY_READING, next)
    }

    fun updateBookStyle(transform: (BookStyle) -> BookStyle) {
        updateReading { it.copy(bookStyle = transform(it.bookStyle)) }
    }

    fun updateReadingInfo(transform: (ReadingInfoConfig) -> ReadingInfoConfig) {
        updateReading { it.copy(readingInfo = transform(it.readingInfo)) }
    }

    fun updateAI(transform: (AISettings) -> AISettings) {
        val next = transform(_ai.value)
        _ai.value = next
        saveSection(KEY_AI, next)
    }

    fun updateTranslation(transform: (TranslationSettings) -> TranslationSettings) {
        val next = transform(_translation.value)
        _translation.value = next
        saveSection(KEY_TRANSLATION, next)
    }

    fun updateTTS(transform: (TTSSettings) -> TTSSettings) {
        val next = transform(_tts.value)
        _tts.value = next
        saveSection(KEY_TTS, next)
    }

    fun updateSync(transform: (SyncSettings) -> SyncSettings) {
        synchronized(syncUpdateLock) {
            val next = transform(_sync.value)
            _sync.value = next
            saveSection(KEY_SYNC, next)
        }
    }

    fun updateNetwork(transform: (NetworkSettings) -> NetworkSettings) {
        val next = transform(_network.value)
        _network.value = next
        saveSection(KEY_NETWORK, next)
    }

    fun updateDashboard(transform: (DashboardSettings) -> DashboardSettings) {
        val next = transform(_dashboard.value)
        _dashboard.value = next
        saveSection(KEY_DASHBOARD, next)
    }

    fun exportBackupSnapshot(): PreferencesBackupSnapshot {
        val r = _reading.value
        val t = _translation.value
        val d = _dashboard.value
        val a = _ai.value
        return PreferencesBackupSnapshot(
            exportedAt = System.currentTimeMillis(),
            bookStyle = r.bookStyle,
            readingInfo = r.readingInfo,
            customChapterSplitRules = r.customChapterSplitRules,
            customSearchEngines = t.customSearchEngines,
            dashboardTiles = d.enabledTiles,
            userPrompts = a.userPrompts,
            builtInPromptOverrides = a.builtInPromptOverrides
        )
    }

    fun applyBackupSnapshot(snapshot: PreferencesBackupSnapshot) {
        updateReading {
            it.copy(
                bookStyle = snapshot.bookStyle,
                readingInfo = snapshot.readingInfo,
                customChapterSplitRules = snapshot.customChapterSplitRules
            )
        }
        updateTranslation {
            it.copy(customSearchEngines = snapshot.customSearchEngines)
        }
        updateDashboard {
            it.copy(enabledTiles = snapshot.dashboardTiles)
        }
        updateAI {
            it.copy(
                userPrompts = snapshot.userPrompts,
                builtInPromptOverrides = snapshot.builtInPromptOverrides
            )
        }
    }

    fun resetAllToDefaults() {
        synchronized(syncUpdateLock) {
            storage.clear()
            _appearance.value = AppearanceSettings()
            _reading.value = ReadingSettings()
            _ai.value = AISettings()
            _translation.value = TranslationSettings()
            _tts.value = TTSSettings()
            _sync.value = SyncSettings()
            _network.value = NetworkSettings()
            _dashboard.value = DashboardSettings()
        }
    }

    private inline fun <reified T> loadSection(key: String, fallback: T): T {
        val raw = storage.getString(key) ?: return fallback
        return runCatching { CoreJson.decodeFromString<T>(raw) }.getOrDefault(fallback)
    }

    private inline fun <reified T> saveSection(key: String, value: T) {
        runCatching {
            storage.putString(key, CoreJson.encodeToString(value))
        }
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "com.laplacereader.preferences"
        private const val KEY_APPEARANCE = "pref.appearance.v1"
        private const val KEY_READING = "pref.reading.v1"
        private const val KEY_AI = "pref.ai.v1"
        private const val KEY_TRANSLATION = "pref.translation.v1"
        private const val KEY_TTS = "pref.tts.v1"
        private const val KEY_SYNC = "pref.sync.v1"
        private const val KEY_NETWORK = "pref.network.v1"
        private const val KEY_DASHBOARD = "pref.dashboard.v1"
    }
}
