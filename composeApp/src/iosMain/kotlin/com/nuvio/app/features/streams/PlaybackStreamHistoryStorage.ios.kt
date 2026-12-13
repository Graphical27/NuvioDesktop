package com.nuvio.app.features.streams

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object PlaybackStreamHistoryStorage {
    actual fun loadEntry(profileId: Int, key: String): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(key, profileId))

    actual fun saveEntry(profileId: Int, key: String, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(key, profileId))
    }

    actual fun removeEntry(profileId: Int, key: String) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(key, profileId))
    }
}
