package com.metrolist.music.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.R
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.isSetupArtist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun SetupArtistPicker(
    selected: Map<String, String>,
    offline: Boolean,
    onChange: (Map<String, String>) -> Unit,
    modifier: Modifier,
) {
    val focus = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    val term = query.trim()
    var suggestions by remember { mutableStateOf<List<ArtistItem>?>(null) }
    var results by remember(term) { mutableStateOf<List<ArtistItem>?>(null) }
    var error by remember(term) { mutableStateOf(false) }
    val artists = if (term.isEmpty()) suggestions else results
    LaunchedEffect(term, offline, retry) {
        error = false
        if (offline || (term.isEmpty() && suggestions != null)) return@LaunchedEffect
        if (term.isNotEmpty()) delay(320)
        try {
            val found = withTimeoutOrNull(10_000) { withContext(Dispatchers.IO) { findArtists(term) } }
            when {
                found == null -> error = true
                term.isEmpty() -> suggestions = found
                else -> results = found
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }

    val portraits = remember { mutableStateMapOf<String, String?>() }
    val permits = remember { Semaphore(4) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxHeight < 415.dp
        val showTitle = maxHeight >= 310.dp && WindowInsets.ime.getBottom(LocalDensity.current) == 0
        val showPicks = maxHeight >= 250.dp
        Column(Modifier.fillMaxSize()) {
            if (showTitle) {
                SetupTitle(R.string.quick_setup_artists_title, R.string.quick_setup_artists_desc, compact = compact)
            }
            if (!offline) {
                val searchLabel = stringResource(R.string.quick_setup_search)
                TextField(
                    value = query,
                    onValueChange = { if (it.length <= 120) query = it },
                    placeholder = { Text(searchLabel) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    leadingIcon = { Icon(painterResource(R.drawable.search), null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(painterResource(R.drawable.close), stringResource(R.string.clear_search))
                            }
                        }
                    },
                    colors = setupFieldColors(),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = if (showTitle) 14.dp else 0.dp)
                        .semantics { contentDescription = searchLabel },
                )
            }
            if (offline || artists.isNullOrEmpty()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    val message = when {
                        offline -> R.string.quick_setup_offline
                        error -> R.string.quick_setup_error
                        artists == null -> R.string.quick_setup_loading
                        else -> R.string.quick_setup_empty
                    }
                    if (message == R.string.quick_setup_loading) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Text(stringResource(message), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (error) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
                }
            } else {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Adaptive(92.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 18.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalItemSpacing = 16.dp,
                ) {
                    itemsIndexed(artists, key = { _, artist -> artist.id }) { index, artist ->
                        // Some charts only return song credits. Resolve just the visible portraits.
                        LaunchedEffect(artist.id) {
                            if (artist.thumbnail == null && artist.id !in portraits) {
                                portraits[artist.id] = permits.withPermit {
                                    withTimeoutOrNull(3_000) {
                                        withContext(Dispatchers.IO) { YouTube.artist(artist.id).getOrNull()?.artist?.thumbnail }
                                    }
                                }
                            }
                        }
                        ArtistBubble(
                            artist = artist,
                            portrait = artist.thumbnail ?: portraits[artist.id],
                            index = index,
                            checked = artist.id in selected,
                            onToggle = { add ->
                                focus.clearFocus()
                                haptics.performHapticFeedback(if (add) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                                onChange(if (add) selected + (artist.id to artist.title) else selected - artist.id)
                            },
                        )
                    }
                }
            }
            if (selected.isNotEmpty() && showPicks) {
                val count = pluralStringResource(R.plurals.quick_setup_selected, selected.size, selected.size)
                LazyRow(
                    Modifier.fillMaxWidth().semantics { stateDescription = count },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(selected.keys.toList(), key = { it }) { id ->
                        val name = selected.getValue(id)
                        InputChip(
                            selected = true,
                            onClick = { onChange(selected - id) },
                            label = { Text(name, Modifier.widthIn(max = 164.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { Icon(painterResource(R.drawable.close), stringResource(R.string.quick_setup_remove, name)) },
                            shape = CircleShape,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistBubble(
    artist: ArtistItem,
    portrait: String?,
    index: Int,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scale by animateFloatAsState(
        if (checked) 1f else if (index % 4 == 1) 0.84f else 0.94f,
        spring(dampingRatio = 0.64f, stiffness = 460f),
        label = "Artist selection",
    )
    Column(
        Modifier.fillMaxWidth().padding(top = if (index == 1) 26.dp else 0.dp)
            .clip(RoundedCornerShape(20.dp)).toggleable(checked, role = Role.Checkbox, onValueChange = onToggle),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .then(if (checked) Modifier.border(3.dp, colors.primary, CircleShape) else Modifier),
        ) {
            Box(
                Modifier.fillMaxSize().padding(5.dp).clip(CircleShape).background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.artist), null, Modifier.fillMaxSize(0.46f), tint = colors.onSurfaceVariant)
                if (portrait != null) {
                    AsyncImage(
                        model = portrait.resize(360, 360),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (checked) {
                Icon(
                    painterResource(R.drawable.check), null,
                    tint = colors.onPrimary,
                    modifier = Modifier.align(Alignment.BottomEnd).size(30.dp)
                        .border(2.dp, colors.surface, CircleShape).background(colors.primary, CircleShape).padding(6.dp),
                )
            }
        }
        Text(
            artist.title, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
            color = if (checked) colors.primary else colors.onSurface,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.heightIn(min = 20.dp),
        )
    }
}

private suspend fun findArtists(term: String): List<ArtistItem> {
    val items = if (term.isEmpty()) {
        YouTube.getChartsPage().getOrThrow().sections.flatMap { it.items }
    } else {
        YouTube.search(term, YouTube.SearchFilter.FILTER_ARTIST, recordSearchHistory = false).getOrThrow().items
    }
    val rows = items.filterIsInstance<ArtistItem>().filterNot { it.isProfile }
    val credits = items.filterIsInstance<SongItem>().flatMap { it.artists }.mapNotNull { artist ->
        ArtistItem(artist.id ?: return@mapNotNull null, artist.name, null, shuffleEndpoint = null, radioEndpoint = null)
    }
    return (rows + credits).filter { isSetupArtist(it.id, it.title) }.distinctBy { it.id }.take(32)
}
