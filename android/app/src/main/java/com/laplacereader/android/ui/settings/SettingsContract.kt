package com.laplacereader.android.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.laplacereader.core.config.AppLogger
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.NetworkSettings
import com.laplacereader.core.config.TTSSettings
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.ai.AIModelDiscoveryService
import com.laplacereader.services.ai.AIProtocolClient
import com.laplacereader.services.importexport.BookImportService
import com.laplacereader.services.importexport.LibraryBackupService
import com.laplacereader.services.network.NetworkClientConfig
import com.laplacereader.services.network.NetworkClientFactory
import com.laplacereader.services.network.ProxyProtocolType
import com.laplacereader.services.search.SearchEngineService
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.translation.TranslationService
import com.laplacereader.services.tts.TTSCoordinator

/**
 * 10 个原生设置分类面板。
 * 全部使用统一单色 `Icons.Rounded.*` 图标与纯简体中文标题；副标题默认 `null`（实时状态由设置首页按需填充）。
 */
enum class SettingsPane(
    val title: String,
    val icon: ImageVector,
    val groupTitle: String,
    val subtitle: String? = null
) {
    APPEARANCE(
        title = "外观",
        icon = Icons.Rounded.Palette,
        groupTitle = "界面与阅读"
    ),
    READING(
        title = "阅读",
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        groupTitle = "界面与阅读"
    ),
    SYNC_BACKUP(
        title = "同步与备份",
        icon = Icons.Rounded.CloudSync,
        groupTitle = "云端与智能"
    ),
    AI_CONFIG(
        title = "AI 配置",
        icon = Icons.Rounded.AutoAwesome,
        groupTitle = "云端与智能"
    ),
    TRANSLATION(
        title = "翻译",
        icon = Icons.Rounded.Translate,
        groupTitle = "云端与智能"
    ),
    TTS(
        title = "听书 TTS",
        icon = Icons.Rounded.GraphicEq,
        groupTitle = "云端与智能"
    ),
    STORAGE(
        title = "存储",
        icon = Icons.Rounded.Storage,
        groupTitle = "存储与扩展"
    ),
    SEARCH_IMPORT(
        title = "搜索与导入",
        icon = Icons.AutoMirrored.Rounded.ManageSearch,
        groupTitle = "存储与扩展"
    ),
    NETWORK_SECURITY(
        title = "网络与安全",
        icon = Icons.Rounded.Security,
        groupTitle = "网络与系统"
    ),
    DIAGNOSTICS_ABOUT(
        title = "诊断与关于",
        icon = Icons.Rounded.MedicalServices,
        groupTitle = "网络与系统"
    )
}

/**
 * 代理模式选项（供“网络与安全”面板与 [SettingsRuntimeSync] 使用）。
 */
enum class SettingsProxyMode(val rawValue: String, val displayName: String) {
    OFF("off", "关闭"),
    HTTP("http", "HTTP"),
    SOCKS5("socks5", "SOCKS5");

    companion object {
        fun fromRaw(raw: String?): SettingsProxyMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: OFF
    }
}

/**
 * 注入给 [SettingsScreen] 的全部核心仓储、偏好与后台服务依赖。
 * 由 `AppContainer` 统一构建并传入，保持 UI 层零单例子依赖、清晰可测。
 */
@Immutable
data class SettingsDependencies(
    val preferences: AppPreferences,
    val storage: AppStoragePaths,
    val secretStore: SecretStore,
    val databaseHelper: LaPlaceDatabaseHelper,
    val logger: AppLogger = AppLogger.shared(),
    val aiModelDiscoveryService: AIModelDiscoveryService,
    val aiProtocolClient: AIProtocolClient,
    val syncCoordinator: SyncCoordinator,
    val ttsCoordinator: TTSCoordinator,
    val translationService: TranslationService,
    val searchEngineService: SearchEngineService,
    val bookImportService: BookImportService,
    val libraryBackupService: LibraryBackupService,
    val networkClientFactory: NetworkClientFactory,
    val onLibraryMutated: (() -> Unit)? = null
)

/**
 * 运行时网络与 TTS 同步辅助器：
 * 将扩展网络设置（代理类型、认证凭据、严格 TLS）加密保存在 [SecretStore] 中，
 * 并与 [AppPreferences] 组合应用到 [NetworkClientFactory] 及 [TTSCoordinator]。
 */
object SettingsRuntimeSync {
    const val KEY_PROXY_PROTOCOL = "network.proxy.protocol"
    const val KEY_PROXY_USERNAME = "network.proxy.username"
    const val KEY_PROXY_PASSWORD = "network.proxy.password"
    const val KEY_STRICT_TLS = "network.tls.strict"

    fun readProxyMode(network: NetworkSettings, secretStore: SecretStore): SettingsProxyMode {
        if (!network.proxyEnabled) return SettingsProxyMode.OFF
        val stored = runCatching { secretStore.getString(KEY_PROXY_PROTOCOL) }.getOrNull()
        return when (SettingsProxyMode.fromRaw(stored)) {
            SettingsProxyMode.SOCKS5 -> SettingsProxyMode.SOCKS5
            else -> SettingsProxyMode.HTTP
        }
    }

    fun writeProxyMode(mode: SettingsProxyMode, secretStore: SecretStore) {
        runCatching {
            secretStore.setString(KEY_PROXY_PROTOCOL, mode.rawValue)
        }
    }

    fun readProxyUsername(secretStore: SecretStore): String =
        runCatching { secretStore.getString(KEY_PROXY_USERNAME).orEmpty() }.getOrDefault("")

    fun readProxyPassword(secretStore: SecretStore): String =
        runCatching { secretStore.getString(KEY_PROXY_PASSWORD).orEmpty() }.getOrDefault("")

    fun writeProxyCredentials(username: String, password: String, secretStore: SecretStore) {
        runCatching {
            if (username.isBlank()) secretStore.delete(KEY_PROXY_USERNAME)
            else secretStore.setString(KEY_PROXY_USERNAME, username.trim())

            if (password.isEmpty()) secretStore.delete(KEY_PROXY_PASSWORD)
            else secretStore.setString(KEY_PROXY_PASSWORD, password)
        }
    }

    fun readStrictTls(secretStore: SecretStore): Boolean {
        val raw = runCatching { secretStore.getString(KEY_STRICT_TLS) }.getOrNull()
        return raw?.equals("false", ignoreCase = true) != true
    }

    fun writeStrictTls(strict: Boolean, secretStore: SecretStore) {
        runCatching {
            secretStore.setString(KEY_STRICT_TLS, if (strict) "true" else "false")
        }
    }

    fun buildNetworkClientConfig(
        network: NetworkSettings,
        storage: AppStoragePaths,
        secretStore: SecretStore
    ): NetworkClientConfig {
        val mode = readProxyMode(network, secretStore)
        val protocol = if (mode == SettingsProxyMode.SOCKS5) {
            ProxyProtocolType.SOCKS
        } else {
            ProxyProtocolType.HTTP
        }
        val username = readProxyUsername(secretStore).takeIf { it.isNotBlank() }
        val password = readProxyPassword(secretStore).takeIf { it.isNotEmpty() }
        val strictTls = readStrictTls(secretStore)

        return NetworkClientConfig.fromPreferences(network, storage).copy(
            httpProxyEnabled = mode != SettingsProxyMode.OFF,
            proxyType = protocol,
            httpProxyUsername = username,
            httpProxyPassword = password,
            allowInsecureTLS = !strictTls
        )
    }

    fun applyNetworkConfig(deps: SettingsDependencies, networkOverride: NetworkSettings? = null) {
        val network = networkOverride ?: deps.preferences.network.value
        val config = buildNetworkClientConfig(network, deps.storage, deps.secretStore)
        deps.networkClientFactory.updateConfig(config)
    }

    fun applyTTSPreferences(deps: SettingsDependencies, ttsOverride: TTSSettings? = null) {
        val tts = ttsOverride ?: deps.preferences.tts.value
        val engine = tts.selectedEngine
        val rawCfg = tts.configFor(engine)
        val effectiveCfg = if (engine == TTSBackendType.SYSTEM) {
            rawCfg.copy(voiceId = tts.systemVoiceId)
        } else {
            rawCfg
        }
        deps.ttsCoordinator.configure(
            engine = engine,
            backendConfig = effectiveCfg,
            rate = tts.rate,
            pitch = tts.pitch,
            volume = tts.volume
        )
    }
}
