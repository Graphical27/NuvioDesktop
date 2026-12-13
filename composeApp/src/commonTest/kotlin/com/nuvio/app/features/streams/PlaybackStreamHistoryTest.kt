package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaVideo
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

class PlaybackStreamHistoryTest {
    private val rows = mutableMapOf<Pair<Int, String>, String>()

    @BeforeTest
    fun clearRows() {
        rows.clear()
    }

    private fun store(nowMs: Long = 1_000L) = PlaybackStreamHistoryStore(
        load = { profileId, key -> rows[profileId to key] },
        save = { profileId, key, payload -> rows[profileId to key] = payload },
        remove = { profileId, key -> rows.remove(profileId to key) },
        nowMs = { nowMs },
    )

    @Test
    fun `same episode matches exact source and returns the fresh stream`() {
        val history = store().record(
            profileId = 1,
            metaId = "movie-1",
            videoId = "movie-1",
            metaType = "movie",
            stream = stream("addon:provider-a:https://a/manifest.json", "https://media.test/movie.m3u8"),
        )!!
        val fresh = stream(
            addonId = "addon:provider-a:https://a/manifest.json",
            url = "https://media.test/movie.m3u8",
            name = "Renamed result",
        )

        val match = matchLastUsedStream(history, listOf(fresh))

        assertEquals(PreferredStreamMatch.Kind.ExactSource, match?.kind)
        assertSame(fresh, match?.stream)
    }

    @Test
    fun `previous episode uses the nearest available history entry`() {
        val repository = store()
        repository.record(1, "series-1", "s01e01", "series", stream("addon:provider-a:https://a/manifest.json", "old-1", "shared"))
        repository.record(1, "series-1", "s01e02", "series", stream("addon:provider-a:https://a/manifest.json", "old-2", "shared"))
        val episodes = listOf(episode("s01e01", 1, 1), episode("s01e02", 1, 2), episode("s01e03", 1, 3))

        val history = resolveLastUsedStream("s01e03", episodes) { id -> repository.get(1, "series-1", id) }
        val fresh = stream("addon:provider-a:https://a/manifest.json", "new-episode-3", "shared")

        assertEquals("s01e02", history?.videoId)
        assertEquals(PreferredStreamMatch.Kind.BingeGroup, matchLastUsedStream(history!!, listOf(fresh))?.kind)
    }

    @Test
    fun `different URLs match through an exact non-empty binge group`() {
        val history = store().record(
            1, "series-1", "episode-1", "series",
            stream("addon:provider-a:https://a/manifest.json", "https://old.test/ep1.mkv", "  provider-a-1080p  "),
        )!!
        val fresh = stream("addon:provider-a:https://a/manifest.json", "https://new.test/ep2.mkv", "provider-a-1080p")

        assertEquals(PreferredStreamMatch.Kind.BingeGroup, matchLastUsedStream(history, listOf(fresh))?.kind)
    }

    @Test
    fun `same source from a different addon never matches`() {
        val history = store().record(
            1, "movie-1", "movie-1", "movie",
            stream("addon:provider-a:https://a/manifest.json", "https://media.test/source.m3u8", "same"),
        )!!
        val otherAddon = stream(
            "addon:provider-b:https://b/manifest.json",
            "https://media.test/source.m3u8",
            "same",
        )

        assertNull(matchLastUsedStream(history, listOf(otherAddon)))
    }

    @Test
    fun `missing binge group is never a fallback match`() {
        val history = store().record(
            1, "series-1", "episode-1", "series",
            stream("addon:provider-a:https://a/manifest.json", "https://old.test/ep1.mkv"),
        )!!
        val fresh = stream("addon:provider-a:https://a/manifest.json", "https://new.test/ep2.mkv")

        assertNull(matchLastUsedStream(history, listOf(fresh)))
    }

    @Test
    fun `unrelated source and binge group do not match`() {
        val history = store().record(
            1, "series-1", "episode-1", "series",
            stream("addon:provider-a:https://a/manifest.json", "https://old.test/ep1.mkv", "group-a"),
        )!!
        val fresh = stream("addon:provider-a:https://a/manifest.json", "https://new.test/ep2.mkv", "group-b")

        assertNull(matchLastUsedStream(history, listOf(fresh)))
    }

    @Test
    fun `current episode history takes priority over earlier episodes`() {
        val repository = store()
        repository.record(1, "series-1", "episode-1", "series", stream("provider-old", "old", "old-group"))
        repository.record(1, "series-1", "episode-2", "series", stream("provider-current", "current", "current-group"))
        val episodes = listOf(episode("episode-1", 1, 1), episode("episode-2", 1, 2))

        val resolved = resolveLastUsedStream("episode-2", episodes) { id -> repository.get(1, "series-1", id) }

        assertEquals("episode-2", resolved?.videoId)
        assertEquals("provider-current", resolved?.stream?.addonId)
    }

    @Test
    fun `episode order uses numeric metadata and picks the closest previous saved episode`() {
        val repository = store()
        repository.record(1, "series-1", "episode-2", "series", stream("provider-2", "2"))
        repository.record(1, "series-1", "episode-9", "series", stream("provider-9", "9"))
        val metadataInUnsortedOrder = listOf(
            episode("episode-10", 1, 10),
            episode("episode-2", 1, 2),
            episode("episode-9", 1, 9),
        )

        val resolved = resolveLastUsedStream("episode-10", metadataInUnsortedOrder) { id ->
            repository.get(1, "series-1", id)
        }

        assertEquals("episode-9", resolved?.videoId)
    }

    @Test
    fun `history more than thirty prior episodes is outside the lookup window`() {
        val repository = store()
        val episodes = (1..32).map { number -> episode("episode-$number", 1, number) }
        repository.record(1, "series-1", "episode-1", "series", stream("provider-a", "old"))

        val resolved = resolveLastUsedStream("episode-32", episodes) { id -> repository.get(1, "series-1", id) }

        assertNull(resolved)
    }

    @Test
    fun `unavailable addon does not match an otherwise identical source`() {
        val history = store().record(
            1, "series-1", "episode-1", "series",
            stream("addon:provider-a:https://a/manifest.json", "https://media.test/episode.mkv", "group"),
        )!!

        assertNull(
            matchLastUsedStream(
                history,
                listOf(stream("addon:provider-b:https://b/manifest.json", "https://media.test/episode.mkv", "group")),
            ),
        )
    }

    @Test
    fun `provider identity survives a changed transport URL`() {
        val history = store().record(
            1, "movie-1", "movie-1", "movie",
            stream("addon:provider-a:https://old.test/manifest.json", "https://media.test/movie.m3u8"),
        )!!
        val movedAddon = stream("addon:provider-a:https://new.test/manifest.json", "https://media.test/movie.m3u8")

        assertEquals(PreferredStreamMatch.Kind.ExactSource, matchLastUsedStream(history, listOf(movedAddon))?.kind)
        assertEquals("https://old.test/manifest.json", history.stream.addonTransportUrl)
    }

    @Test
    fun `duplicate exact sources prefer the saved addon instance deterministically`() {
        val history = store().record(
            1, "movie-1", "movie-1", "movie",
            stream("addon:provider-a:https://one.test/manifest.json", "https://media.test/movie.m3u8"),
        )!!
        val otherInstance = stream("addon:provider-a:https://two.test/manifest.json", "https://media.test/movie.m3u8")
        val savedInstance = stream("addon:provider-a:https://one.test/manifest.json", "https://media.test/movie.m3u8")

        assertSame(savedInstance, matchLastUsedStream(history, listOf(otherInstance, savedInstance))?.stream)
    }

    @Test
    fun `external launch records only after a successful open`() {
        val repository = store()
        val selected = stream("provider-a", "https://media.test/movie.m3u8")

        assertNull(repository.recordExternalOpen(false, 1, "movie-1", "movie-1", "movie", selected, 400L))
        assertNull(repository.get(1, "movie-1", "movie-1"))
        val entry = repository.recordExternalOpen(true, 1, "movie-1", "movie-1", "movie", selected, 400L)

        assertEquals(400L, entry?.playbackState?.positionMs)
        assertEquals(entry, repository.get(1, "movie-1", "movie-1"))
    }

    @Test
    fun `stream without reliable identity cannot overwrite a valid history entry`() {
        val repository = store()
        val valid = repository.record(
            1, "movie-1", "movie-1", "movie",
            stream("provider-a", "https://media.test/movie.m3u8"),
        )!!

        assertNull(repository.record(1, "movie-1", "movie-1", "movie", stream("provider-a", "")))
        assertEquals(valid, repository.get(1, "movie-1", "movie-1"))
    }

    @Test
    fun `history survives recreating the repository and remains profile scoped`() {
        val firstProcessStore = store(nowMs = 10_000L)
        firstProcessStore.record(
            7, "movie-1", "movie-1", "movie",
            stream("provider-a", "https://media.test/movie.m3u8"),
            positionMs = 1_500L,
        )
        val restartedStore = store(nowMs = 20_000L)

        val restored = restartedStore.get(7, "movie-1", "movie-1")

        assertEquals(10_000L, restored?.lastUsedAt)
        assertEquals(1_500L, restored?.playbackState?.positionMs)
        assertNull(restartedStore.get(8, "movie-1", "movie-1"))
        assertFalse(rows.values.single().contains("https://media.test/movie.m3u8"))
    }

    @Test
    fun `autoplay prioritizes the matched stream but manual mode stays manual`() {
        val first = stream("provider-b", "https://media.test/first.m3u8", name = "First")
        val preferred = stream("provider-a", "https://media.test/preferred.m3u8", name = "Preferred")
        val streams = listOf(first, preferred)
        fun select(mode: StreamAutoPlayMode) = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = streams,
            mode = mode,
            regexPattern = "",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("provider-a", "provider-b"),
            selectedAddons = emptySet(),
            selectedPlugins = emptySet(),
            preferredStream = preferred,
        )

        assertSame(preferred, select(StreamAutoPlayMode.FIRST_STREAM))
        assertNull(select(StreamAutoPlayMode.MANUAL))
    }

    @Test
    fun `regex autoplay does not let last used stream bypass user criteria`() {
        val regexCandidate = stream("provider-b", "https://media.test/first.m3u8", name = "1080p")
        val lastUsed = stream("provider-a", "https://media.test/preferred.m3u8", name = "720p")
        val selected = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = listOf(lastUsed, regexCandidate),
            mode = StreamAutoPlayMode.REGEX_MATCH,
            regexPattern = "1080p",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("provider-a", "provider-b"),
            selectedAddons = emptySet(),
            selectedPlugins = emptySet(),
            preferredStream = lastUsed,
        )

        assertSame(regexCandidate, selected)
    }

    private fun episode(id: String, season: Int, episode: Int) =
        MetaVideo(id = id, title = id, season = season, episode = episode)

    private fun stream(
        addonId: String,
        url: String,
        bingeGroup: String? = null,
        name: String = "1080p",
    ) = StreamItem(
        name = name,
        url = url,
        addonName = addonId.substringBefore(':').ifBlank { addonId },
        addonId = addonId,
        addonTransportUrl = addonId
            .takeIf { it.startsWith("addon:") }
            ?.removePrefix("addon:")
            ?.substringAfter(':')
            ?.takeIf { it.startsWith("https://") },
        behaviorHints = StreamBehaviorHints(bingeGroup = bingeGroup),
    )
}
