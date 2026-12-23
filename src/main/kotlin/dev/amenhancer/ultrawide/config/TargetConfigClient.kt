package dev.amenhancer.ultrawide.config

import android.content.SharedPreferences
import dev.amenhancer.ultrawide.model.FeatureHealth
import dev.amenhancer.ultrawide.model.ModuleSettings

class TargetConfigClient private constructor(
    private val valuesProvider: () -> Map<String, *>,
    private val healthReporter: (FeatureHealth) -> Unit = {},
) {
    constructor(preferences: SharedPreferences) : this(
        valuesProvider = preferences::getAll,
    )

    constructor(reader: ConfigurationReader, healthReporter: (FeatureHealth) -> Unit = {}) : this(
        valuesProvider = reader::values,
        healthReporter = healthReporter,
    )

    init {
        active = this
    }

    fun settings(): ModuleSettings = ModuleSettingsSchema.decode(valuesProvider())

    fun reportHealth(health: FeatureHealth) {
        healthReporter(health)
    }

    companion object {
        @Volatile
        private var active: TargetConfigClient? = null

        fun currentSettings(): ModuleSettings = active?.settings() ?: ModuleSettings()
    }
}
