package com.raspify.player.ui.radio

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.RadioStation
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.components.SectionHeader
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.screenContentPadding

/**
 * Every radio station (`Routes.RADIO`, "Mostra tutto" of the Home "Radio" section): the active
 * server's stations under the server's name, then "Le mie radio" (each with "Modifica") and "Aggiungi una radio".
 * Tapping a station plays it, queuing the whole list from it so next/previous change station; the station on air
 * shows the live badge. Pull to refresh reloads the server's stations.
 *
 * @param nav app navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val radio = container.radio
    val list by radio.listState.collectAsStateWithLifecycle()
    val refreshing by radio.refreshing.collectAsStateWithLifecycle()
    val playback by container.player.state.collectAsStateWithLifecycle()
    LaunchedEffect(radio) { radio.ensureFresh() }

    val play: (RadioStation) -> Unit = { station ->
        container.player.playMediaId(MediaIds.radio(station.sourceId, station.id))
    }
    val currentId = playback.nowPlaying?.mediaId
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.radio_title)) },
                navigationIcon = {
                    IconButton(onClick = nav::back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.radio_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { nav.openRadioEditor(null) }) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.radio_add))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val topPadding = padding.calculateTopPadding()
        // The bottom inset is part of screenContentPadding(); the sides (landscape with 3-button navigation, cutouts)
        // are applied here, so the "Modifica" buttons never sit under the navigation bar.
        val contentModifier = Modifier
            .padding(top = topPadding)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        val server = list.serverStations
        val custom = list.customStations
        when {
            server.isEmpty() && custom.isEmpty() && !list.loaded ->
                LoadingState(modifier = contentModifier)
            server.isEmpty() && custom.isEmpty() -> EmptyState(
                icon = Icons.Rounded.Radio,
                title = stringResource(R.string.radio_empty_title),
                message = stringResource(R.string.radio_empty_message),
                actionLabel = stringResource(R.string.radio_add),
                onAction = { nav.openRadioEditor(null) },
                modifier = contentModifier,
            )
            else -> PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = radio::refresh,
                modifier = Modifier
                    .fillMaxSize()
                    .then(contentModifier),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = screenContentPadding(top = 4.dp),
                ) {
                    if (server.isNotEmpty()) {
                        item(key = "header-server") {
                            SectionHeader(title = list.sourceName ?: stringResource(R.string.radio_server_stations))
                        }
                        items(server, key = { MediaIds.radio(it.sourceId, it.id) }) { station ->
                            RadioStationRow(
                                station = station,
                                playing = radioPlayingState(station, currentId, playback.isPlaying),
                                onClick = { play(station) },
                            )
                        }
                    }
                    item(key = "header-custom") {
                        SectionHeader(
                            title = stringResource(R.string.radio_my_stations),
                            actionLabel = stringResource(R.string.radio_add_short),
                            onAction = { nav.openRadioEditor(null) },
                        )
                    }
                    if (custom.isEmpty()) {
                        item(key = "custom-empty") {
                            Text(
                                text = stringResource(R.string.radio_my_stations_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    items(custom, key = { MediaIds.radio(it.sourceId, it.id) }) { station ->
                        RadioStationRow(
                            station = station,
                            playing = radioPlayingState(station, currentId, playback.isPlaying),
                            onClick = { play(station) },
                            trailing = {
                                IconButton(onClick = { nav.openRadioEditor(station.id) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = stringResource(R.string.radio_edit_station, station.name),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
