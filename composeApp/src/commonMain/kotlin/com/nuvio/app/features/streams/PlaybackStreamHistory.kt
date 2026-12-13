package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.profiles.ProfilePinCrypto
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A stream identity is kept without the playable URL so history can never reopen an expired link. */
@Serializable
data class PlaybackStreamIdentity(
    val source: String? = null,
    val name: String? = null,
    val description: String? = null,
    val bingeGroup: String? = null,
    /** Stable provider identity; unlike the installed instance ID, this survives a transport URL change. */
    val addonId: String,
    /** A one-way fingerprint of the installed add-on instance, used only to break duplicate ties. */
    val addonInstanceId: String,
    val addonTransportUrl: String? = null,
)

@Serializable
data class PlaybackStreamState(
    val positionMs: Long = 0L,
)

@Serializable
data class PlaybackStreamHistoryEntry(
    val metaId: String,
    val videoId: String,
    val metaType: String,
    val stream: PlaybackStreamIdentity,
    val playbackState: PlaybackStreamState = PlaybackStreamState(),
    val lastUsedAt: Long,
)

/** The history repository is indexed by metadata ID and video ID; lookups never scan all history. */
internal class PlaybackStreamHistoryStore(
    private val load: (profileId: Int, key: String) -> String?,
    private val save: (profileId: Int, key: String, payload: String) -> Unit,
    private val remove: (profileId: Int, key: String) -> Unit,
    private val nowMs: () -> Long,
) {
    private val lock = SynchronizedObject()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun record(
        profileId: Int,
        metaId: String,
        videoId: String,
        metaType: String,
        stream: StreamItem,
        positionMs: Long = 0L,
    ): PlaybackStreamHistoryEntry? {
        val stableMetaId = metaId.trim().takeIf(String::isNotEmpty) ?: return null
        val stableVideoId = videoId.trim().takeIf(String::isNotEmpty) ?: return null
        val providerId = streamProviderIdentity(stream.addonId) ?: return null
        val identity = PlaybackStreamIdentity(
            source = stream.sourceFingerprint(),
            name = stream.name?.takeIf(String::isNotBlank),
            description = stream.description?.takeIf(String::isNotBlank),
            bingeGroup = normalizeBingeGroup(stream.behaviorHints.bingeGroup),
            addonId = providerId,
            addonInstanceId = ProfilePinCrypto.sha256Hex(stream.addonId.trim()),
            addonTransportUrl = stream.addonTransportUrl?.takeIf(String::isNotBlank),
        )
        if (identity.source == null && identity.bingeGroup == null) return null
        return synchronized(lock) {
            val entry = PlaybackStreamHistoryEntry(
                metaId = stableMetaId,
                videoId = stableVideoId,
                metaType = metaType.trim().ifEmpty { "movie" },
                stream = identity,
                playbackState = PlaybackStreamState(positionMs = positionMs.coerceAtLeast(0L)),
                lastUsedAt = nowMs(),
            )
            val payload = json.encodeToString(PlaybackStreamHistoryEntry.serializer(), entry)
            save(profileId, storageKey(stableMetaId, stableVideoId), payload)
            entry
        }
    }

    fun recordExternalOpen(
        opened: Boolean,
        profileId: Int,
        metaId: String,
        videoId: String,
        metaType: String,
        stream: StreamItem?,
        positionMs: Long = 0L,
    ): PlaybackStreamHistoryEntry? = if (opened) {
        stream?.let { record(profileId, metaId, videoId, metaType, it, positionMs) }
    } else {
        null
    }

    fun get(profileId: Int, metaId: String, videoId: String): PlaybackStreamHistoryEntry? {
        val stableMetaId = metaId.trim().takeIf(String::isNotEmpty) ?: return null
        val stableVideoId = videoId.trim().takeIf(String::isNotEmpty) ?: return null
        val key = storageKey(stableMetaId, stableVideoId)
        return synchronized(lock) {
            val payload = load(profileId, key) ?: return@synchronized null
            val entry = runCatching {
                json.decodeFromString(PlaybackStreamHistoryEntry.serializer(), payload)
            }.getOrNull()
            if (entry == null || entry.metaId != stableMetaId || entry.videoId != stableVideoId) {
                remove(profileId, key)
                null
            } else {
                entry
            }
        }
    }

    fun remove(profileId: Int, metaId: String, videoId: String) {
        val stableMetaId = metaId.trim().takeIf(String::isNotEmpty) ?: return
        val stableVideoId = videoId.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            remove(profileId, storageKey(stableMetaId, stableVideoId))
        }
    }

    private fun storageKey(metaId: String, videoId: String): String =
        "playback_stream_${ProfilePinCrypto.sha256Hex("$metaId\u0000$videoId")}"
}

object PlaybackStreamHistoryRepository {
    private val store = PlaybackStreamHistoryStore(
        load = PlaybackStreamHistoryStorage::loadEntry,
        save = PlaybackStreamHistoryStorage::saveEntry,
        remove = PlaybackStreamHistoryStorage::removeEntry,
        nowMs = ::epochMs,
    )

    fun record(
        profileId: Int,
        metaId: String,
        videoId: String,
        metaType: String,
        stream: StreamItem?,
        positionMs: Long = 0L,
    ): PlaybackStreamHistoryEntry? = stream?.let {
        store.record(profileId, metaId, videoId, metaType, it, positionMs)
    }

    fun get(profileId: Int, metaId: String, videoId: String): PlaybackStreamHistoryEntry? =
        store.get(profileId, metaId, videoId)

    /** External playback is recorded only after the platform confirms that its player opened. */
    fun recordExternalOpen(
        opened: Boolean,
        profileId: Int,
        metaId: String,
        videoId: String,
        metaType: String,
        stream: StreamItem?,
        positionMs: Long = 0L,
    ): PlaybackStreamHistoryEntry? = if (opened) {
        store.recordExternalOpen(opened, profileId, metaId, videoId, metaType, stream, positionMs)
    } else {
        null
    }
}

internal fun resolveLastUsedStream(
    currentVideoId: String,
    episodes: List<MetaVideo>,
    currentSeason: Int? = null,
    currentEpisode: Int? = null,
    historyForVideo: (String) -> PlaybackStreamHistoryEntry?,
): PlaybackStreamHistoryEntry? {
    historyForVideo(currentVideoId)?.let { return it }

    val orderedEpisodes = episodes
        .withIndex()
        .filter { (_, video) -> video.episode != null || video.season != null }
        .sortedWith(
            compareBy<IndexedValue<MetaVideo>>(
                { it.value.season ?: 0 },
                { it.value.episode ?: 0 },
                { it.index },
            ),
        )
    if (orderedEpisodes.isEmpty()) return null

    val currentIndex = orderedEpisodes.indexOfFirst { (_, video) -> video.id == currentVideoId }
        .takeIf { it >= 0 }
        ?: orderedEpisodes.indexOfFirst { (_, video) ->
            currentSeason != null && currentEpisode != null &&
                video.season == currentSeason && video.episode == currentEpisode
        }
    if (currentIndex <= 0) return null

    val firstPreviousIndex = (currentIndex - MAX_PREVIOUS_EPISODES).coerceAtLeast(0)
    for (index in currentIndex - 1 downTo firstPreviousIndex) {
        val previousVideoId = orderedEpisodes[index].value.id.takeIf(String::isNotBlank) ?: continue
        historyForVideo(previousVideoId)?.let { return it }
    }
    return null
}

internal const val MAX_PREVIOUS_EPISODES = 30

/** Add-on instance IDs contain the install URL; compare stable manifest/provider identity instead. */
internal fun streamProviderIdentity(addonId: String): String? {
    val id = addonId.trim().takeIf(String::isNotEmpty) ?: return null
    if (!id.startsWith("addon:")) return id
    val manifestId = id.removePrefix("addon:").substringBefore(':').trim()
    return manifestId.takeIf(String::isNotEmpty)?.let { "addon:$it" }
}

internal fun normalizeBingeGroup(value: String?): String? =
    value?.trim()?.takeIf(String::isNotEmpty)

/** A stable, one-way source identity. Signed and expiring stream URLs are never stored verbatim. */
internal fun StreamItem.sourceFingerprint(): String? {
    val torrentHash = p2pInfoHash?.trim()?.takeIf(String::isNotEmpty)
    val canonicalSource = when {
        torrentHash != null -> "torrent:${torrentHash.lowercase()}:${p2pFileIdx ?: -1}"
        serverTarget != null ->
            "server:${serverTarget.item.connectionId}\u0000${serverTarget.item.itemId}\u0000${serverTarget.mediaSourceId.orEmpty()}"
        !nzbUrl.isNullOrBlank() -> "nzb:${nzbUrl.trim()}"
        !ytId.isNullOrBlank() -> "youtube:${ytId.trim()}"
        !clientResolve?.infoHash.isNullOrBlank() ->
            "resolve:${clientResolve?.service.orEmpty().lowercase()}:${clientResolve?.infoHash?.trim()?.lowercase()}:${clientResolve?.fileIdx ?: -1}"
        !playableDirectUrl.isNullOrBlank() -> "url:${playableDirectUrl!!.trim()}"
        !externalOpenUrl.isNullOrBlank() -> "external:${externalOpenUrl!!.trim()}"
        else -> return null
    }
    return "sha256:${ProfilePinCrypto.sha256Hex(canonicalSource)}"
}

internal data class PreferredStreamMatch(
    val stream: StreamItem,
    val kind: Kind,
) {
    enum class Kind { ExactSource, BingeGroup }
}

internal fun matchLastUsedStream(
    history: PlaybackStreamHistoryEntry,
    currentStreams: List<StreamItem>,
): PreferredStreamMatch? {
    val saved = history.stream
    val providerId = saved.addonId.ifBlank { streamProviderIdentity(saved.addonId).orEmpty() }
    if (providerId.isBlank()) return null
    val sameProvider = currentStreams.filter { stream ->
        streamProviderIdentity(stream.addonId) == providerId
    }
    if (sameProvider.isEmpty()) return null

    val exactSource = saved.source?.takeIf(String::isNotBlank)?.let { source ->
        sameProvider.filter { it.sourceFingerprint() == source }
    }.orEmpty()
    val exactInstance = saved.addonInstanceId.takeIf(String::isNotBlank)
    exactSource.firstOrNull { stream ->
        exactInstance != null && ProfilePinCrypto.sha256Hex(stream.addonId.trim()) == exactInstance
    }?.let { return PreferredStreamMatch(it, PreferredStreamMatch.Kind.ExactSource) }
    exactSource.firstOrNull()?.let { return PreferredStreamMatch(it, PreferredStreamMatch.Kind.ExactSource) }

    val bingeGroup = normalizeBingeGroup(saved.bingeGroup) ?: return null
    val sameBingeGroup = sameProvider.filter { stream ->
        normalizeBingeGroup(stream.behaviorHints.bingeGroup) == bingeGroup
    }
    sameBingeGroup.firstOrNull { stream ->
        exactInstance != null && ProfilePinCrypto.sha256Hex(stream.addonId.trim()) == exactInstance
    }?.let { return PreferredStreamMatch(it, PreferredStreamMatch.Kind.BingeGroup) }
    return sameBingeGroup.firstOrNull()?.let { PreferredStreamMatch(it, PreferredStreamMatch.Kind.BingeGroup) }
}
