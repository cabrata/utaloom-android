package com.metrolist.music.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.R
import com.metrolist.music.constants.HomeArtistsKey
import com.metrolist.music.constants.HomeNicknameKey
import com.metrolist.music.constants.OfflineModeKey
import com.metrolist.music.constants.QuickSetupDoneKey
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.decodeHomeArtists
import com.metrolist.music.utils.encodeHomeArtists
import com.metrolist.music.utils.isSetupArtist
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun QuickSetupScreen(firstRun: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var nickname by rememberSaveable { mutableStateOf("") }
    var artistData by rememberSaveable { mutableStateOf<String?>(null) }
    var offline by rememberSaveable { mutableStateOf(true) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val prefs = context.dataStore.data.first()
        offline = prefs[OfflineModeKey] == true
        if (artistData == null) {
            nickname = prefs[HomeNicknameKey].orEmpty()
            artistData = prefs[HomeArtistsKey].orEmpty()
        }
    }
    val selected = remember(artistData) { decodeHomeArtists(artistData) }
    fun finish(save: Boolean) {
        if (saving) return
        focus.clearFocus()
        if (!save && !firstRun) return onClose()
        saving = true
        scope.launch {
            val success = context.safeDataStoreEdit { prefs ->
                if (save) {
                    prefs[HomeNicknameKey] = nickname.trim()
                    prefs[HomeArtistsKey] = encodeHomeArtists(selected)
                }
                prefs[QuickSetupDoneKey] = true
            }
            saving = false
            if (success || !save) onClose() else failed = true
        }
    }
    fun changeStep() {
        if (saving) return
        focus.clearFocus()
        picking = !picking
    }
    BackHandler { if (picking) changeStep() else finish(false) }

    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 24.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.quick_setup),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(enabled = !saving, onClick = { finish(false) }) {
                        Text(stringResource(if (firstRun) R.string.quick_setup_skip else R.string.cancel))
                    }
                }
                if (picking) {
                    ArtistPicker(
                        selected = selected,
                        offline = offline,
                        onChange = { if (!saving) artistData = encodeHomeArtists(it) },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                        item {
                            SetupPrompt(R.string.quick_setup_name_title, R.string.quick_setup_name_desc)
                            OutlinedTextField(
                                value = nickname,
                                onValueChange = { if (it.length <= 40) nickname = it.replace('\n', ' ') },
                                label = { Text(stringResource(R.string.quick_setup_nickname)) },
                                enabled = artistData != null && !saving,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                keyboardActions = KeyboardActions(onNext = { changeStep() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                if (failed) Text(stringResource(R.string.quick_setup_save_error), color = MaterialTheme.colorScheme.error)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (picking) {
                        TextButton(enabled = !saving, onClick = { changeStep() }) { Text(stringResource(R.string.back)) }
                    }
                    Button(
                        enabled = artistData != null && !saving,
                        onClick = { if (picking) finish(true) else changeStep() },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(if (picking) R.string.save else R.string.next))
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupPrompt(title: Int, description: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.headlineLarge,
        modifier = Modifier.padding(top = 20.dp).semantics { heading() },
    )
    Text(
        stringResource(description),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
    )
}

@Composable
private fun ArtistPicker(
    selected: Map<String, String>,
    offline: Boolean,
    onChange: (Map<String, String>) -> Unit,
    modifier: Modifier,
) {
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var retry by remember { mutableStateOf(0) }
    val term = query.trim()
    var artists by remember(term) { mutableStateOf<List<ArtistItem>?>(null) }
    var error by remember(term) { mutableStateOf(false) }
    LaunchedEffect(term, offline, retry) {
        artists = null
        error = false
        if (offline) return@LaunchedEffect
        if (term.isNotEmpty()) delay(350)
        try {
            artists = withTimeoutOrNull(10_000) { withContext(Dispatchers.IO) { findArtists(term) } }
            error = artists == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    LazyColumn(modifier.fillMaxWidth()) {
        item {
            SetupPrompt(R.string.quick_setup_artists_title, R.string.quick_setup_artists_desc)
            OutlinedTextField(
                value = query,
                onValueChange = { if (it.length <= 120) query = it },
                label = { Text(stringResource(R.string.quick_setup_search)) },
                enabled = !offline,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(painterResource(R.drawable.close), stringResource(R.string.clear_search))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (selected.isNotEmpty()) {
            item(key = "selected") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(selected.keys.toList(), key = { it }) { id ->
                        val name = selected.getValue(id)
                        InputChip(
                            selected = true,
                            onClick = { onChange(selected - id) },
                            label = { Text(name, Modifier.widthIn(max = 164.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { Icon(painterResource(R.drawable.close), stringResource(R.string.quick_setup_remove, name)) },
                        )
                    }
                }
            }
        }
        if (artists.isNullOrEmpty()) {
            item {
                val message = when {
                    offline -> R.string.quick_setup_offline
                    error -> R.string.quick_setup_error
                    artists == null -> R.string.quick_setup_loading
                    else -> R.string.quick_setup_empty
                }
                Text(stringResource(message), Modifier.padding(top = 16.dp))
                if (error) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
            }
        }
        items(artists.orEmpty(), key = { it.id }) { artist ->
            val checked = artist.id in selected
            Row(
                Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox) { add ->
                    focus.clearFocus()
                    onChange(if (add) selected + (artist.id to artist.title) else selected - artist.id)
                }.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = artist.thumbnail,
                    contentDescription = null,
                    fallback = painterResource(R.drawable.artist),
                    error = painterResource(R.drawable.artist),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(52.dp).clip(CircleShape),
                )
                Text(artist.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Checkbox(checked = checked, onCheckedChange = null)
            }
        }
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
