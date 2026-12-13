package com.nuvio.app.features.streams

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

actual object PlaybackStreamHistoryStorage {
    private const val preferencesName = "nuvio_playback_stream_history"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadEntry(profileId: Int, key: String): String? =
        preferences?.getString(ProfileScopedKey.of(key, profileId), null)

    actual fun saveEntry(profileId: Int, key: String, payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(key, profileId), payload)
            ?.apply()
    }

    actual fun removeEntry(profileId: Int, key: String) {
        preferences
            ?.edit()
            ?.remove(ProfileScopedKey.of(key, profileId))
            ?.apply()
    }
}
