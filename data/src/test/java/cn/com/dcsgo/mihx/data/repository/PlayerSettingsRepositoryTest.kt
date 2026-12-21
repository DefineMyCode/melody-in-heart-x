package cn.com.dcsgo.mihx.data.repository

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import cn.com.dcsgo.mihx.core.model.ThemeMode
import cn.com.dcsgo.mihx.core.model.ThemeVariant
import cn.com.dcsgo.mihx.domain.repository.PlayerSettingsValueRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerSettingsRepositoryTest {

    @Test
    fun themeModeFallsBackToLegacyDarkThemeThenWritesDataStoreAndClearsLegacyKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences(
            mapOf(PlayerSettingsKeys.LEGACY_DARK_THEME to true),
        )
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertEquals(ThemeMode.DARK, repository.themeMode.first())

            repository.setThemeMode(ThemeMode.LIGHT)

            assertEquals(ThemeMode.LIGHT, repository.themeMode.first())
            assertEquals("LIGHT", store.data.first()[PlayerSettingsKeys.THEME_MODE])
            assertFalse(legacyPrefs.contains(PlayerSettingsKeys.LEGACY_DARK_THEME))
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun themeModeDefaultsToSystemWhenNoStoredPreferenceExists() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences()
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertEquals(ThemeMode.SYSTEM, repository.themeMode.first())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun themeVariantDefaultsToMonoAndPersistsToDataStore() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences()
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertEquals(ThemeVariant.MONO, repository.themeVariant.first())

            repository.setThemeVariant(ThemeVariant.VERMILION)

            assertEquals(ThemeVariant.VERMILION, repository.themeVariant.first())
            assertEquals("VERMILION", store.data.first()[PlayerSettingsKeys.THEME_VARIANT])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun lyricFontScaleDefaultsToOneAndPersistsToDataStore() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences()
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertEquals(1f, repository.lyricFontScale.first())

            repository.setLyricFontScale(1.4f)

            assertEquals(1.4f, repository.lyricFontScale.first())
            assertEquals(1.4f, store.data.first()[PlayerSettingsKeys.LYRIC_FONT_SCALE])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun globalUniformRandomFallsBackToLegacyThenWritesDataStoreAndClearsLegacyKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences(
            mapOf(PlayerSettingsKeys.LEGACY_GLOBAL_UNIFORM_RANDOM_ENABLED to true),
        )
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertTrue(repository.globalUniformRandomEnabled.first())

            repository.setGlobalUniformRandomEnabled(false)

            assertFalse(repository.globalUniformRandomEnabled.first())
            assertEquals(false, store.data.first()[PlayerSettingsKeys.GLOBAL_UNIFORM_RANDOM_ENABLED])
            assertFalse(legacyPrefs.contains(PlayerSettingsKeys.LEGACY_GLOBAL_UNIFORM_RANDOM_ENABLED))
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun globalUniformRandomDefaultsToEnabledWhenNoStoredPreferenceExists() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences()
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertTrue(repository.globalUniformRandomEnabled.first())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun bluetoothPlaybackMonitoringFallsBackToLegacyThenWritesDataStoreAndClearsLegacyKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences(
            mapOf(PlayerSettingsKeys.LEGACY_BLUETOOTH_PLAYBACK_MONITORING_ENABLED to true),
        )
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertTrue(repository.bluetoothPlaybackMonitoringEnabled.first())

            repository.setBluetoothPlaybackMonitoringEnabled(false)

            assertFalse(repository.bluetoothPlaybackMonitoringEnabled.first())
            assertEquals(false, store.data.first()[PlayerSettingsKeys.BLUETOOTH_PLAYBACK_MONITORING_ENABLED])
            assertFalse(legacyPrefs.contains(PlayerSettingsKeys.LEGACY_BLUETOOTH_PLAYBACK_MONITORING_ENABLED))
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun playbackNotificationFallsBackToLegacyThenWritesDataStoreAndClearsLegacyKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences(
            mapOf(PlayerSettingsKeys.LEGACY_PLAYBACK_NOTIFICATION_ENABLED to true),
        )
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertTrue(repository.playbackNotificationEnabled.first())

            repository.setPlaybackNotificationEnabled(false)

            assertFalse(repository.playbackNotificationEnabled.first())
            assertEquals(false, store.data.first()[PlayerSettingsKeys.PLAYBACK_NOTIFICATION_ENABLED])
            assertFalse(legacyPrefs.contains(PlayerSettingsKeys.LEGACY_PLAYBACK_NOTIFICATION_ENABLED))
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun dailyListeningGoalDefaultsToTwoHoursAndPersistsToDataStore() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val legacyPrefs = FakeSharedPreferences()
        val repository = PlayerSettingsRepository(store, legacyPrefs)

        try {
            assertEquals(120, repository.dailyListeningGoalMinutes.first())

            repository.setDailyListeningGoalMinutes(60)

            assertEquals(60, repository.dailyListeningGoalMinutes.first())
            assertEquals(60, store.data.first()[PlayerSettingsKeys.DAILY_LISTENING_GOAL_MINUTES])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    // ── 随心播放增强运行模式（2026-10-20 探索播放）──

    @Test
    fun randomEnhanceModeFallsBackToLegacyMoodTimeSlotEnabled() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        // 老用户：无新 key，但旧开关 mood_time_slot_enabled=true → 回退为时段模式
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            repository.setMoodTimeSlotEnabled(true)

            assertEquals(
                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.TIME_SLOT,
                repository.randomEnhanceMode.first(),
            )
            assertTrue(repository.moodTimeSlotEnabled.first())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun randomEnhanceModeDefaultsToOffWhenNothingStored() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            assertEquals(
                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.OFF,
                repository.randomEnhanceMode.first(),
            )
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun setRandomEnhanceModeWritesNewKeyAndSyncsLegacySwitch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            repository.setRandomEnhanceMode(cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.EXPLORE)

            assertEquals(
                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.EXPLORE,
                repository.randomEnhanceMode.first(),
            )
            // 探索模式不是时段模式 → 旧开关写回 false，两条读取路径一致
            assertFalse(repository.moodTimeSlotEnabled.first())
            assertEquals(
                "EXPLORE",
                store.data.first()[PlayerSettingsKeys.RANDOM_ENHANCE_MODE],
            )

            repository.setRandomEnhanceMode(cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.TIME_SLOT)

            assertTrue(repository.moodTimeSlotEnabled.first())
            assertEquals("TIME_SLOT", store.data.first()[PlayerSettingsKeys.RANDOM_ENHANCE_MODE])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun sleepTimerWritesEndAtAndPlayLastSongTogether() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            repository.setSleepTimer(endAtMs = 123_456L, playLastSong = true)

            val preferences = store.data.first()
            assertEquals(123_456L, preferences[PlayerSettingsKeys.SLEEP_TIMER_END_AT_MS])
            assertEquals(true, preferences[PlayerSettingsKeys.SLEEP_TIMER_PLAY_LAST_SONG])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    /**
     * R-82：损坏的存储值不得流到 UI，也不得把非法值写回磁盘。
     *
     * 字号：超界钳到产品区间，非有限值回落默认值。
     */
    @Test
    fun lyricFontScaleIsNormalizedOnReadAndWrite() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            // 写侧：超界值被钳住
            repository.setLyricFontScale(9f)
            assertEquals(PlayerSettingsValueRange.MAX_LYRIC_FONT_SCALE, repository.lyricFontScale.first())
            assertEquals(
                PlayerSettingsValueRange.MAX_LYRIC_FONT_SCALE,
                store.data.first()[PlayerSettingsKeys.LYRIC_FONT_SCALE],
            )

            // 写侧：非有限值回落默认值
            repository.setLyricFontScale(Float.NaN)
            assertEquals(
                PlayerSettingsValueRange.DEFAULT_LYRIC_FONT_SCALE,
                repository.lyricFontScale.first(),
            )

            // 读侧：损坏的存储值同样被归一化
            store.edit { preferences ->
                preferences[PlayerSettingsKeys.LYRIC_FONT_SCALE] = -3f
            }
            assertEquals(
                PlayerSettingsValueRange.MIN_LYRIC_FONT_SCALE,
                repository.lyricFontScale.first(),
            )
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    /**
     * R-82：每日目标分钟钳到产品区间，但 **0 必须保留**——
     * 0 的产品语义是「取消每日听歌时长目标」，不是非法值。
     */
    @Test
    fun dailyListeningGoalIsNormalizedAndKeepsZeroAsNoGoal() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = tempDataStoreFile()
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val repository = PlayerSettingsRepository(store, FakeSharedPreferences())

        try {
            // 0 = 取消目标，必须原样保留
            repository.setDailyListeningGoalMinutes(0)
            assertEquals(0, repository.dailyListeningGoalMinutes.first())
            assertEquals(0, store.data.first()[PlayerSettingsKeys.DAILY_LISTENING_GOAL_MINUTES])

            // 超界值被钳住
            repository.setDailyListeningGoalMinutes(100_000)
            assertEquals(
                PlayerSettingsValueRange.MAX_DAILY_LISTENING_GOAL_MINUTES,
                repository.dailyListeningGoalMinutes.first(),
            )

            // 负值按「取消目标」处理
            repository.setDailyListeningGoalMinutes(-5)
            assertEquals(0, repository.dailyListeningGoalMinutes.first())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    private fun tempDataStoreFile(): File {
        return File.createTempFile("player-settings-", ".preferences_pb").apply {
            delete()
        }
    }

    private class FakeSharedPreferences(
        initialValues: Map<String, Any?> = emptyMap(),
    ) : SharedPreferences {
        private val values = initialValues.toMutableMap()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clear = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = applyUpdate(key, value)
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = applyUpdate(key, values)
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = applyUpdate(key, value)
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = applyUpdate(key, value)
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = applyUpdate(key, value)
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = applyUpdate(key, value)
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                key?.let {
                    removals += it
                    updates.remove(it)
                }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clear = true
                updates.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clear) values.clear()
                removals.forEach(values::remove)
                values.putAll(updates)
            }

            private fun applyUpdate(key: String?, value: Any?): SharedPreferences.Editor = apply {
                key?.let {
                    updates[it] = value
                    removals.remove(it)
                }
            }
        }
    }
}
