package com.nuvio.app.features.streams

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object PlaybackStreamHistoryStorage {
    private val store = DesktopStorage.store("nuvio_playback_stream_history")

    actual fun loadEntry(profileId: Int, key: String): String? =
        store.getString(ProfileScopedKey.of(key, profileId))

    actual fun saveEntry(profileId: Int, key: String, payload: String) {
        store.putString(ProfileScopedKey.of(key, profileId), payload)
    }

    actual fun removeEntry(profileId: Int, key: String) {
        store.remove(ProfileScopedKey.of(key, profileId))
    }
}
