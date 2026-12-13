package com.nuvio.app.features.player

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.PlaybackStreamHistoryStore
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.matchLastUsedStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PlayerNextEpisodeStreamSelectionTest {
    @Test
    fun `selection timeout keeps waiting while matching source is loading`() {
        val unrelated = stream("Fast", "fast", "other")
        val matching = stream("Current", "current", "current")
        val coordinator = NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
            selectPreferred = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
        )
        val partialState = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Fast", "fast", listOf(unrelated)),
                AddonStreamGroup("Current", "current", emptyList(), isLoading = true),
            ),
            isAnyLoading = true,
        )

        assertEquals(NextEpisodeStreamSelectionDecision.Waiting, coordinator.onStreamsChanged(partialState))
        assertEquals(NextEpisodeStreamSelectionDecision.Waiting, coordinator.onSelectionDelayElapsed(partialState))

        val completedState = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Fast", "fast", listOf(unrelated)),
                AddonStreamGroup("Current", "current", listOf(matching)),
            ),
        )

        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(matching),
            coordinator.onStreamsChanged(completedState),
        )
    }

    @Test
    fun `selection timeout uses an available match without waiting for every source`() {
        val matching = stream("Current", "current", "current")
        val coordinator = NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
            selectPreferred = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
        )
        val partialState = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Current", "current", listOf(matching)),
                AddonStreamGroup("Slow", "slow", emptyList(), isLoading = true),
            ),
            isAnyLoading = true,
        )

        assertEquals(
            NextEpisodeStreamSelectionDecision.Selected(matching),
            coordinator.onSelectionDelayElapsed(partialState),
        )
    }

    @Test
    fun `completed source load without a match requires manual selection`() {
        val unrelated = stream("Fast", "fast", "other")
        val coordinator = NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
            selectPreferred = { streams -> streams.firstOrNull { it.behaviorHints.bingeGroup == "current" } },
        )
        val completedState = StreamsUiState(
            groups = listOf(AddonStreamGroup("Fast", "fast", listOf(unrelated))),
        )

        assertEquals(
            NextEpisodeStreamSelectionDecision.ManualSelection,
            coordinator.onStreamsChanged(completedState),
        )
    }

    @Test
    fun `next episode selection prefers the matching last used provider while sources load`() {
        val historyRows = mutableMapOf<String, String>()
        val history = PlaybackStreamHistoryStore(
            load = { _, key -> historyRows[key] },
            save = { _, key, payload -> historyRows[key] = payload },
            remove = { _, key -> historyRows.remove(key) },
            nowMs = { 1_000L },
        ).record(
            profileId = 1,
            metaId = "series-1",
            videoId = "episode-1",
            metaType = "series",
            stream = stream(
                addonName = "Provider A",
                addonId = "addon:provider-a:https://provider-a.test/manifest.json",
                url = "https://media.test/episode-1.m3u8",
                bingeGroup = "provider-a-1080p",
            ),
        )!!
        val unrelated = stream(
            addonName = "Provider B",
            addonId = "addon:provider-b:https://provider-b.test/manifest.json",
            url = "https://media.test/episode-2-other.m3u8",
            bingeGroup = "provider-b-1080p",
        )
        val lastUsedMatch = stream(
            addonName = "Provider A",
            addonId = "addon:provider-a:https://provider-a.test/manifest.json",
            url = "https://media.test/episode-2.m3u8",
            bingeGroup = "provider-a-1080p",
        )
        fun select(streams: List<StreamItem>): StreamItem? =
            StreamAutoPlaySelector.selectAutoPlayStream(
                streams = streams,
                mode = StreamAutoPlayMode.FIRST_STREAM,
                regexPattern = "",
                source = StreamAutoPlaySource.ALL_SOURCES,
                installedAddonNames = setOf("Provider A", "Provider B"),
                selectedAddons = emptySet(),
                selectedPlugins = emptySet(),
                preferredStream = matchLastUsedStream(history, streams)?.stream,
            )

        val coordinator = NextEpisodeStreamSelectionCoordinator(
            selectAfterDelay = ::select,
            selectPreferred = ::select,
        )
        val loadingState = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Provider B", unrelated.addonId, listOf(unrelated)),
                AddonStreamGroup("Provider A", lastUsedMatch.addonId, listOf(lastUsedMatch), isLoading = true),
            ),
            isAnyLoading = true,
        )

        val decision = coordinator.onStreamsChanged(loadingState)
        assertEquals(NextEpisodeStreamSelectionDecision.Selected(lastUsedMatch), decision)
        assertSame(lastUsedMatch, (decision as NextEpisodeStreamSelectionDecision.Selected).stream)
    }

    private fun stream(
        addonName: String,
        addonId: String,
        bingeGroup: String,
        url: String = "https://example.com/$addonId.mp4",
    ): StreamItem = StreamItem(
        name = addonName,
        url = url,
        addonName = addonName,
        addonId = addonId,
        behaviorHints = StreamBehaviorHints(bingeGroup = bingeGroup),
    )
}
