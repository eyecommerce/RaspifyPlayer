package com.raspify.player.ui.radio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.MediaIds
import com.raspify.player.ui.components.SectionHeader
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer

/**
 * The Home "Radio" section, placed as one item of the Home list when the
 * `HomeSectionKind.RADIO` section is enabled: a titled row of station cards (from `AppContainer.radio.stations`, the
 * active server's stations then "Le mie radio"); tapping a card plays the station (its whole list is queued, so
 * next/previous change station), "Mostra tutto" opens [AppNavigator.openRadio]. It shows nothing (and takes no space)
 * when there are no stations.
 *
 * @param nav app navigation.
 * @param modifier extra modifiers (Home passes its item animation and spacing).
 */
@Composable
fun RadioHomeSection(nav: AppNavigator, modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val stations by container.radio.stations.collectAsStateWithLifecycle()
    if (stations.isEmpty()) return
    val playback by container.player.state.collectAsStateWithLifecycle()
    val currentId = playback.nowPlaying?.mediaId

    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(title = stringResource(R.string.radio_title), onAction = nav::openRadio)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(stations, key = { MediaIds.radio(it.sourceId, it.id) }) { station ->
                RadioStationCard(
                    station = station,
                    playing = radioPlayingState(station, currentId, playback.isPlaying),
                    onClick = { container.player.playMediaId(MediaIds.radio(station.sourceId, station.id)) },
                )
            }
        }
    }
}
