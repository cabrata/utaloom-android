package com.metrolist.music.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.music.R
import com.metrolist.music.constants.HomeArtistsKey
import com.metrolist.music.constants.OfflineModeKey
import com.metrolist.music.utils.completeQuickSetup
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.decodeHomeArtists
import com.metrolist.music.utils.encodeHomeArtists
import com.metrolist.music.utils.offerSetupLogin
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.setupName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class SetupStep { NAME, ACCOUNT, ARTISTS }

@Composable
internal fun QuickSetupScreen(firstRun: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var nickname by rememberSaveable { mutableStateOf("") }
    var artistData by rememberSaveable { mutableStateOf<String?>(null) }
    var step by rememberSaveable { mutableStateOf(SetupStep.NAME) }
    var signingIn by rememberSaveable { mutableStateOf(false) }
    var offline by rememberSaveable { mutableStateOf(true) }
    var offerLogin by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val prefs = context.dataStore.data.first()
        offline = prefs[OfflineModeKey] == true
        offerLogin = prefs.offerSetupLogin(firstRun)
        if (artistData == null) {
            nickname = prefs.setupName()
            artistData = prefs[HomeArtistsKey].orEmpty()
        }
    }
    val selected = remember(artistData) { decodeHomeArtists(artistData) }
    fun finish(save: Boolean) {
        if (saving || artistData == null) return
        focus.clearFocus()
        if (!save && !firstRun) return onClose()
        saving = true
        scope.launch {
            val success = context.safeDataStoreEdit { prefs ->
                if (save) prefs.completeQuickSetup(nickname, selected)
                else prefs.completeQuickSetup(null)
            }
            saving = false
            if (success) onClose() else failed = true
        }
    }
    fun goTo(target: SetupStep) {
        if (saving || artistData == null) return
        focus.clearFocus()
        failed = false
        step = target
    }
    fun back() {
        when (step) {
            SetupStep.NAME -> finish(false)
            SetupStep.ACCOUNT -> goTo(SetupStep.NAME)
            SetupStep.ARTISTS -> goTo(if (offerLogin) SetupStep.ACCOUNT else SetupStep.NAME)
        }
    }
    fun next() = goTo(if (offerLogin) SetupStep.ACCOUNT else SetupStep.ARTISTS)

    if (signingIn) {
        LoginScreen(setupNickname = nickname, onClose = { signingIn = false }, onComplete = onClose)
        return
    }
    BackHandler { back() }
    if (artistData == null) {
        Surface(Modifier.fillMaxSize()) {}
        return
    }

    val enabled = !saving
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    MaterialTheme(
        colorScheme = colors.copy(
            primary = if (dark) Color(0xFFFF806D) else Color(0xFFC93441),
            onPrimary = if (dark) Color.Black else Color.White,
            onSurfaceVariant = colors.onSurface.copy(alpha = 0.68f),
        ),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                    SetupNavigation(step, offerLogin, firstRun, enabled) { back() }
                    if (failed) {
                        Text(
                            stringResource(R.string.quick_setup_save_error),
                            Modifier.padding(horizontal = 24.dp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    AnimatedContent(
                        targetState = step,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        transitionSpec = {
                            val direction = if (targetState > initialState) 1 else -1
                            (fadeIn(tween(200)) + slideInHorizontally(tween(240)) { direction * it / 5 }) togetherWith
                                (fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { -direction * it / 5 })
                        },
                        label = "Setup page",
                    ) { page ->
                        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
                            if (page == SetupStep.ARTISTS) {
                                SetupArtistPicker(
                                    selected = selected,
                                    offline = offline,
                                    onChange = { if (enabled) artistData = encodeHomeArtists(it) },
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                SetupIntro(
                                    account = page == SetupStep.ACCOUNT,
                                    nickname = nickname,
                                    onNameChange = { if (it.length <= 40) nickname = it.replace('\n', ' ') },
                                    enabled = enabled,
                                    onNext = { next() },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Button(
                                enabled = enabled,
                                onClick = {
                                    when (page) {
                                        SetupStep.NAME -> next()
                                        SetupStep.ACCOUNT -> signingIn = true
                                        SetupStep.ARTISTS -> finish(true)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp).heightIn(min = 56.dp),
                                shape = RoundedCornerShape(18.dp),
                            ) {
                                val label = when (page) {
                                    SetupStep.NAME -> R.string.continue_action
                                    SetupStep.ACCOUNT -> R.string.quick_setup_sign_in
                                    SetupStep.ARTISTS -> if (firstRun) R.string.quick_setup_open_home else R.string.save
                                }
                                Text(stringResource(label), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            }
                            if (page == SetupStep.ACCOUNT) {
                                TextButton(
                                    enabled = enabled,
                                    onClick = { goTo(SetupStep.ARTISTS) },
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                ) {
                                    Text(stringResource(R.string.quick_setup_skip_sign_in), fontSize = 16.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupNavigation(step: SetupStep, offerLogin: Boolean, firstRun: Boolean, enabled: Boolean, onBack: () -> Unit) {
    val count = if (offerLogin) 3 else 2
    val current = if (step == SetupStep.ARTISTS) count else step.ordinal + 1
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (step != SetupStep.NAME) {
                IconButton(onClick = onBack, enabled = enabled) {
                    Icon(painterResource(R.drawable.arrow_back), stringResource(R.string.back))
                }
            }
        }
        Row(
            Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..count.toFloat(), count - 1) },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (index in 1..count) {
                val width by animateDpAsState(if (index == current) 24.dp else 7.dp, label = "Current step")
                val color = if (index <= current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                Box(Modifier.size(width, 7.dp).background(color, CircleShape))
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (step == SetupStep.NAME) {
                TextButton(onClick = onBack, enabled = enabled) {
                    Text(stringResource(if (firstRun) R.string.quick_setup_skip else R.string.cancel))
                }
            }
        }
    }
}

@Composable
private fun SetupIntro(
    account: Boolean,
    nickname: String,
    onNameChange: (String) -> Unit,
    enabled: Boolean,
    onNext: () -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxHeight < 415.dp
        val shortOnSpace = maxHeight < 215.dp
        val artworkHeight = minOf(208.dp, maxHeight * if (compact) 0.28f else 0.34f)
        val artworkWidth = minOf(316.dp, maxWidth)
        val showArtwork = maxHeight >= 310.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = if (compact) 6.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (showArtwork) {
                SetupArtwork(account, nickname, Modifier.padding(bottom = if (compact) 12.dp else 30.dp).size(artworkWidth, artworkHeight))
            }
            SetupTitle(
                title = if (account) R.string.quick_setup_account_title else R.string.quick_setup_name_title,
                description = when {
                    account -> R.string.quick_setup_account_desc
                    shortOnSpace -> null
                    else -> R.string.quick_setup_name_desc
                },
                centered = true,
                compact = compact,
            )
            if (!account) {
                val nameLabel = stringResource(R.string.quick_setup_nickname)
                TextField(
                    value = nickname,
                    onValueChange = onNameChange,
                    enabled = enabled,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold),
                    placeholder = {
                        Text(nameLabel, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { onNext() }),
                    colors = setupFieldColors(),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.padding(top = if (compact) 16.dp else 28.dp).fillMaxWidth().heightIn(min = 60.dp)
                        .semantics { contentDescription = nameLabel },
                )
            }
        }
    }
}

@Composable
internal fun setupFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
)

@Composable
internal fun SetupTitle(title: Int, description: Int?, centered: Boolean = false, compact: Boolean = false) {
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Text(
        stringResource(title),
        style = MaterialTheme.typography.headlineLarge.copy(lineBreak = LineBreak.Heading),
        fontSize = when {
            description == null -> 18.sp
            compact -> 30.sp
            else -> 34.sp
        },
        lineHeight = when {
            description == null -> 22.sp
            compact -> 34.sp
            else -> 38.sp
        },
        letterSpacing = if (description == null) 0.sp else (-1).sp,
        fontWeight = FontWeight.ExtraBold,
        textAlign = align,
        modifier = Modifier.fillMaxWidth().semantics { heading() },
    )
    if (description != null) {
        Text(
            stringResource(description),
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = align,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        )
    }
}
