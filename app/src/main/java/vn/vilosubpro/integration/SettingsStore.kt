package vn.vilosubpro.integration

import android.content.Context

data class AppRuntimeSettings(
    val targetLanguage: String = "Tiếng Việt",
    val sourceLanguage: String? = null,
    val cloudEnabled: Boolean = false,
    val speakTranslatedText: Boolean = true,
    val showFloatingSubtitle: Boolean = false
)

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vilosub_settings", Context.MODE_PRIVATE)

    fun read() = AppRuntimeSettings(
        targetLanguage = prefs.getString("target_language", "Tiếng Việt") ?: "Tiếng Việt",
        sourceLanguage = prefs.getString("source_language", null),
        cloudEnabled = prefs.getBoolean("cloud_enabled", false),
        speakTranslatedText = prefs.getBoolean("speak", true),
        showFloatingSubtitle = prefs.getBoolean("overlay", false)
    )

    fun save(settings: AppRuntimeSettings) {
        prefs.edit()
            .putString("target_language", settings.targetLanguage)
            .putString("source_language", settings.sourceLanguage)
            .putBoolean("cloud_enabled", settings.cloudEnabled)
            .putBoolean("speak", settings.speakTranslatedText)
            .putBoolean("overlay", settings.showFloatingSubtitle)
            .apply()
    }
}
