package com.nuvio.app.features.streams

internal expect object PlaybackStreamHistoryStorage {
    fun loadEntry(profileId: Int, key: String): String?
    fun saveEntry(profileId: Int, key: String, payload: String)
    fun removeEntry(profileId: Int, key: String)
}
