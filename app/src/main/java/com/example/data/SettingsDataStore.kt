package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import android.util.Base64

private val Context.dataStore by preferencesDataStore(name = "waqas_player_prefs")

class SettingsDataStore(private val context: Context) {
    private object Keys {
        val ENGINE = stringPreferencesKey("default_engine")
        val DECODER = stringPreferencesKey("decoder_mode")
        val SPEED = floatPreferencesKey("default_speed")
        val GESTURES = booleanPreferencesKey("gestures_enabled")
        val BACKGROUND_AUDIO = booleanPreferencesKey("background_playback")
        val AUTO_PIP = booleanPreferencesKey("auto_pip")
        val THEME = stringPreferencesKey("theme_mode")
        val LANGUAGE = stringPreferencesKey("language")
        val SUB_SIZE = floatPreferencesKey("sub_size_sp")
        val SUB_COLOR = longPreferencesKey("sub_color_hex")
        val SUB_BOTTOM_DP = floatPreferencesKey("sub_bottom_dp")
        val SUB_DELAY_MS = longPreferencesKey("sub_delay_ms")
        val GRID_LAYOUT = booleanPreferencesKey("grid_layout")
        val SORT_FIELD = stringPreferencesKey("sort_field")
        val SORT_DIR = stringPreferencesKey("sort_direction")
        val PIN_HASH = stringPreferencesKey("private_pin_hash")
        val PIN_SALT = stringPreferencesKey("private_pin_salt")
        val VOLUME_BOOST_PERCENT = androidx.datastore.preferences.core.intPreferencesKey("volume_boost_percent")
        val VOLUME_BOOST_GESTURE = booleanPreferencesKey("volume_boost_gesture_enabled")
        val UPDATE_REPO = stringPreferencesKey("update_github_repo")
        val GESTURE_HORIZONTAL_SEEK = booleanPreferencesKey("gesture_horizontal_seek")
        val GESTURE_BRIGHTNESS = booleanPreferencesKey("gesture_brightness")
        val GESTURE_VOLUME = booleanPreferencesKey("gesture_volume")
        val GESTURE_DOUBLE_TAP_SEEK = booleanPreferencesKey("gesture_double_tap_seek")
        val GESTURE_DOUBLE_TAP_PLAY = booleanPreferencesKey("gesture_double_tap_play")
        val GESTURE_PINCH_ZOOM = booleanPreferencesKey("gesture_pinch_zoom")
        val GESTURE_TWO_FINGER_SPEED = booleanPreferencesKey("gesture_two_finger_speed")
        val DOUBLE_TAP_SKIP_SECONDS = androidx.datastore.preferences.core.intPreferencesKey("double_tap_skip_seconds")
        val SEEK_PREVIEW_THUMBNAIL = booleanPreferencesKey("seek_preview_thumbnail")
        val LAST_MUSIC_URI = stringPreferencesKey("last_music_uri")
        val LAST_MUSIC_POS_MS = longPreferencesKey("last_music_pos_ms")
        val LAST_MUSIC_QUEUE_URIS = stringPreferencesKey("last_music_queue_uris")
        val MUSIC_SHUFFLE = booleanPreferencesKey("music_shuffle_enabled")
        val MUSIC_REPEAT = stringPreferencesKey("music_repeat_mode")
    }

    data class SavedMusicState(
        val lastUri: String = "",
        val lastPositionMs: Long = 0L,
        val queueUris: List<String> = emptyList(),
        val shuffleEnabled: Boolean = false,
        val repeatMode: RepeatModeOption = RepeatModeOption.OFF
    )

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            defaultEngine = runCatching {
                PlaybackEngine.valueOf(prefs[Keys.ENGINE] ?: PlaybackEngine.AUTO.name)
            }.getOrDefault(PlaybackEngine.AUTO),
            decoderMode = runCatching {
                DecoderMode.valueOf(prefs[Keys.DECODER] ?: DecoderMode.AUTO.name)
            }.getOrDefault(DecoderMode.AUTO),
            defaultSpeed = prefs[Keys.SPEED] ?: 1.0f,
            gesturesEnabled = prefs[Keys.GESTURES] ?: true,
            horizontalSeekGestureEnabled = prefs[Keys.GESTURE_HORIZONTAL_SEEK] ?: true,
            brightnessGestureEnabled = prefs[Keys.GESTURE_BRIGHTNESS] ?: true,
            volumeGestureEnabled = prefs[Keys.GESTURE_VOLUME] ?: true,
            doubleTapSeekGestureEnabled = prefs[Keys.GESTURE_DOUBLE_TAP_SEEK] ?: true,
            doubleTapCenterPlayPauseEnabled = prefs[Keys.GESTURE_DOUBLE_TAP_PLAY] ?: true,
            pinchZoomGestureEnabled = prefs[Keys.GESTURE_PINCH_ZOOM] ?: true,
            twoFingerSpeedGestureEnabled = prefs[Keys.GESTURE_TWO_FINGER_SPEED] ?: false,
            doubleTapSkipSeconds = (prefs[Keys.DOUBLE_TAP_SKIP_SECONDS] ?: 10).let {
                if (it in setOf(5, 10, 15, 30)) it else 10
            },
            seekPreviewThumbnailEnabled = prefs[Keys.SEEK_PREVIEW_THUMBNAIL] ?: true,
            backgroundPlaybackEnabled = prefs[Keys.BACKGROUND_AUDIO] ?: true,
            autoPipEnabled = prefs[Keys.AUTO_PIP] ?: true,
            themeMode = runCatching {
                AppThemeMode.valueOf(prefs[Keys.THEME] ?: AppThemeMode.DARK.name)
            }.getOrDefault(AppThemeMode.DARK),
            language = runCatching {
                AppLanguage.valueOf(prefs[Keys.LANGUAGE] ?: AppLanguage.ENGLISH.name)
            }.getOrDefault(AppLanguage.ENGLISH),
            subtitleStyle = SubtitleStyleConfig(
                sizeSp = prefs[Keys.SUB_SIZE] ?: 18f,
                colorHex = prefs[Keys.SUB_COLOR] ?: 0xFFFFFFFFL,
                bottomPaddingDp = prefs[Keys.SUB_BOTTOM_DP] ?: 48f,
                delayMs = prefs[Keys.SUB_DELAY_MS] ?: 0L
            ),
            isGridLayout = prefs[Keys.GRID_LAYOUT] ?: false,
            sortField = runCatching {
                SortField.valueOf(prefs[Keys.SORT_FIELD] ?: SortField.DATE.name)
            }.getOrDefault(SortField.DATE),
            sortDirection = runCatching {
                SortDirection.valueOf(prefs[Keys.SORT_DIR] ?: SortDirection.DESC.name)
            }.getOrDefault(SortDirection.DESC),
            volumeBoostPercent = (prefs[Keys.VOLUME_BOOST_PERCENT] ?: 100).coerceIn(100, 200),
            volumeBoostGestureEnabled = prefs[Keys.VOLUME_BOOST_GESTURE] ?: true,
            updateRepo = prefs[Keys.UPDATE_REPO].orEmpty()
        )
    }

    val hasPinFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        !prefs[Keys.PIN_HASH].isNullOrBlank() && !prefs[Keys.PIN_SALT].isNullOrBlank()
    }

    suspend fun setEngine(engine: PlaybackEngine) {
        context.dataStore.edit { it[Keys.ENGINE] = engine.name }
    }

    suspend fun setDecoderMode(mode: DecoderMode) {
        context.dataStore.edit { it[Keys.DECODER] = mode.name }
    }

    suspend fun setDefaultSpeed(speed: Float) {
        context.dataStore.edit { it[Keys.SPEED] = speed.coerceIn(0.25f, 4.0f) }
    }

    suspend fun setGesturesEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURES] = enabled }
    }

    suspend fun setHorizontalSeekGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_HORIZONTAL_SEEK] = enabled }
    }

    suspend fun setBrightnessGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_BRIGHTNESS] = enabled }
    }

    suspend fun setVolumeGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_VOLUME] = enabled }
    }

    suspend fun setDoubleTapSeekGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_DOUBLE_TAP_SEEK] = enabled }
    }

    suspend fun setDoubleTapCenterPlayPauseEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_DOUBLE_TAP_PLAY] = enabled }
    }

    suspend fun setPinchZoomGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_PINCH_ZOOM] = enabled }
    }

    suspend fun setTwoFingerSpeedGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GESTURE_TWO_FINGER_SPEED] = enabled }
    }

    suspend fun setDoubleTapSkipSeconds(seconds: Int) {
        val safe = if (seconds in setOf(5, 10, 15, 30)) seconds else 10
        context.dataStore.edit { it[Keys.DOUBLE_TAP_SKIP_SECONDS] = safe }
    }

    suspend fun setSeekPreviewThumbnailEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SEEK_PREVIEW_THUMBNAIL] = enabled }
    }

    suspend fun setBackgroundPlaybackEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.BACKGROUND_AUDIO] = enabled }
    }

    suspend fun setAutoPipEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_PIP] = enabled }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[Keys.THEME] = mode.name }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setSubtitleStyle(style: SubtitleStyleConfig) {
        context.dataStore.edit {
            it[Keys.SUB_SIZE] = style.sizeSp.coerceIn(12f, 34f)
            it[Keys.SUB_COLOR] = style.colorHex
            it[Keys.SUB_BOTTOM_DP] = style.bottomPaddingDp.coerceIn(16f, 200f)
            it[Keys.SUB_DELAY_MS] = style.delayMs.coerceIn(-30_000L, 30_000L)
        }
    }

    suspend fun setGridLayout(isGrid: Boolean) {
        context.dataStore.edit { it[Keys.GRID_LAYOUT] = isGrid }
    }

    suspend fun setSort(field: SortField, direction: SortDirection) {
        context.dataStore.edit {
            it[Keys.SORT_FIELD] = field.name
            it[Keys.SORT_DIR] = direction.name
        }
    }

    suspend fun setVolumeBoostPercent(percent: Int) {
        context.dataStore.edit { it[Keys.VOLUME_BOOST_PERCENT] = percent.coerceIn(100, 200) }
    }

    suspend fun setVolumeBoostGestureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VOLUME_BOOST_GESTURE] = enabled }
    }

    suspend fun setUpdateRepo(repo: String) {
        context.dataStore.edit { it[Keys.UPDATE_REPO] = repo.trim() }
    }

    suspend fun getSavedMusicState(): SavedMusicState {
        val prefs = context.dataStore.data.first()
        val rawQueue = prefs[Keys.LAST_MUSIC_QUEUE_URIS].orEmpty()
        val uris = if (rawQueue.isBlank()) emptyList() else rawQueue.split('\n').filter { it.isNotBlank() }
        val repeat = runCatching {
            RepeatModeOption.valueOf(prefs[Keys.MUSIC_REPEAT] ?: RepeatModeOption.OFF.name)
        }.getOrDefault(RepeatModeOption.OFF)
        return SavedMusicState(
            lastUri = prefs[Keys.LAST_MUSIC_URI].orEmpty(),
            lastPositionMs = (prefs[Keys.LAST_MUSIC_POS_MS] ?: 0L).coerceAtLeast(0L),
            queueUris = uris,
            shuffleEnabled = prefs[Keys.MUSIC_SHUFFLE] ?: false,
            repeatMode = repeat
        )
    }

    suspend fun saveMusicSession(
        lastUri: String,
        positionMs: Long,
        queueUris: List<String>
    ) {
        context.dataStore.edit {
            it[Keys.LAST_MUSIC_URI] = lastUri
            it[Keys.LAST_MUSIC_POS_MS] = positionMs.coerceAtLeast(0L)
            it[Keys.LAST_MUSIC_QUEUE_URIS] = queueUris.take(300).joinToString("\n")
        }
    }

    suspend fun saveMusicPositionOnly(lastUri: String, positionMs: Long) {
        context.dataStore.edit {
            it[Keys.LAST_MUSIC_URI] = lastUri
            it[Keys.LAST_MUSIC_POS_MS] = positionMs.coerceAtLeast(0L)
        }
    }

    suspend fun setMusicShuffle(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MUSIC_SHUFFLE] = enabled }
    }

    suspend fun setMusicRepeat(mode: RepeatModeOption) {
        context.dataStore.edit { it[Keys.MUSIC_REPEAT] = mode.name }
    }

    suspend fun savePin(pin: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        val hash = derivePinHash(pin, salt)
        context.dataStore.edit {
            it[Keys.PIN_SALT] = Base64.encodeToString(salt, Base64.NO_WRAP)
            it[Keys.PIN_HASH] = Base64.encodeToString(hash, Base64.NO_WRAP)
        }
    }

    suspend fun verifyPin(pin: String): Boolean {
        val prefs = context.dataStore.data.first()
        val saltB64 = prefs[Keys.PIN_SALT] ?: return false
        val hashB64 = prefs[Keys.PIN_HASH] ?: return false
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expected = Base64.decode(hashB64, Base64.NO_WRAP)
        val candidate = derivePinHash(pin, salt)
        return MessageDigest.isEqual(expected, candidate)
    }

    suspend fun readLegacyPinHashAndSalt(): Pair<String, String>? {
        val prefs = context.dataStore.data.first()
        val hash = prefs[Keys.PIN_HASH] ?: return null
        val salt = prefs[Keys.PIN_SALT] ?: return null
        if (hash.isBlank() || salt.isBlank()) return null
        return hash to salt
    }

    private fun derivePinHash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 12_000, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }
}
