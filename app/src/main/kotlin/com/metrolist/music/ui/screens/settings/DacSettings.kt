package com.metrolist.music.ui.screens.settings

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.R
import com.metrolist.music.constants.DacConvertKey
import com.metrolist.music.constants.DacFixedVolumeKey
import com.metrolist.music.constants.DacModeKey
import com.metrolist.music.constants.UsbDacBitPerfectKey
import com.metrolist.music.playback.audio.bitperfect.BitPerfectOutput
import com.metrolist.music.playback.audio.bitperfect.BitPerfectStatus
import com.metrolist.music.playback.audio.bitperfect.DacMode
import com.metrolist.music.playback.audio.bitperfect.usb.UsbAccess
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.component.SettingsSwitch
import com.metrolist.music.ui.player.formatLabel
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference

private val DacMode.title get() = when (this) {
    DacMode.OFF -> R.string.pipeline_off
    DacMode.USB_DIRECT -> R.string.dac_direct
    DacMode.USB_ANDROID -> R.string.dac_android
    DacMode.DAP_EXCLUSIVE -> R.string.dac_exclusive
}

@Composable
internal fun dacSettingsItems(dac: BitPerfectOutput?): List<Material3SettingsItem> {
    val legacy by rememberPreference(UsbDacBitPerfectKey, false)
    val (mode, setMode) = androidx.compose.runtime.key(legacy) {
        rememberEnumPreference(DacModeKey, if (legacy) DacMode.USB_ANDROID else DacMode.OFF)
    }
    val (convert, setConvert) = rememberPreference(DacConvertKey, false)
    val (fixed, setFixed) = rememberPreference(DacFixedVolumeKey, false)
    val access = dac?.usb?.access?.collectAsStateWithLifecycle()?.value
    val status = dac?.status?.collectAsStateWithLifecycle()?.value ?: BitPerfectStatus()
    val ready = dac?.ready?.collectAsStateWithLifecycle()?.value == true
    val volume = dac?.volume?.collectAsStateWithLifecycle()?.value
    var choosing by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<DacMode?>(null) }
    var confirmFixed by rememberSaveable { mutableStateOf(false) }
    val denied = mode == DacMode.USB_DIRECT && access == UsbAccess.DENIED
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.usb_dac_bit_perfect)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    Text(stringResource(R.string.usb_dac_bit_perfect_desc))
                    DacMode.entries.forEach { option ->
                        val supported = Build.VERSION.SDK_INT >= option.minimumSdk
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(
                                selected = mode == option, enabled = supported, role = Role.RadioButton,
                                onClick = {
                                    choosing = false
                                    when {
                                        option == mode && denied -> dac?.usb?.refresh(retry = true)
                                        option == mode -> Unit
                                        option == DacMode.OFF -> setMode(option)
                                        else -> pending = option
                                    }
                                },
                            ).padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = mode == option, onClick = null, enabled = supported)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(stringResource(option.title), style = MaterialTheme.typography.titleSmall)
                                val description = when (option) {
                                    DacMode.OFF -> R.string.dac_off_desc
                                    DacMode.USB_DIRECT -> R.string.dac_direct_desc
                                    DacMode.USB_ANDROID -> if (supported) R.string.dac_android_desc else R.string.usb_dac_requires_android_14
                                    DacMode.DAP_EXCLUSIVE -> R.string.dac_exclusive_desc
                                }
                                Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.close)) } },
        )
    }
    if (pending != null || confirmFixed) {
        val cancel = { pending = null; confirmFixed = false }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text(stringResource(if (confirmFixed) R.string.dac_fixed_confirm else R.string.dac_confirm_title)) },
            text = { Text(stringResource(if (confirmFixed) R.string.dac_fixed_warning else R.string.dac_confirm_body)) },
            dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    if (confirmFixed) setFixed(true) else pending?.let(setMode)
                    cancel()
                }) { Text(stringResource(R.string.enable)) }
            },
        )
    }
    return buildList {
        add(Material3SettingsItem(
            icon = painterResource(R.drawable.quality_lossless),
            title = { Text(stringResource(R.string.usb_dac_bit_perfect)) },
            targetKey = R.string.usb_dac_bit_perfect,
            description = {
                Text(stringResource(mode.title))
                val detail = when {
                    mode == DacMode.OFF -> null
                    status.active -> "${status.deviceName}\n${status.formatLabel()}"
                    denied -> stringResource(R.string.dac_permission_denied)
                    mode == DacMode.USB_DIRECT && access == UsbAccess.REQUESTING -> stringResource(R.string.dac_requesting)
                    status.fallbackReason != null -> stringResource(
                        R.string.usb_dac_fallback_reason,
                        stringResource(if (status.fallbackReason == "volume_unavailable") R.string.dac_unsafe else R.string.dac_unavailable),
                    )
                    ready -> listOfNotNull(
                        dac?.usb?.device?.productName?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.usb_dac_connected_ready, it) },
                        stringResource(R.string.dac_waiting),
                    ).joinToString("\n")
                    mode == DacMode.DAP_EXCLUSIVE -> stringResource(R.string.dac_no_wired)
                    else -> stringResource(R.string.usb_dac_no_device)
                }
                if (detail != null) Text(detail)
            },
            onClick = { choosing = true },
        ))
        if (denied && dac != null) {
            add(Material3SettingsItem(
                title = { Text(stringResource(R.string.dac_retry)) },
                onClick = { dac.usb.refresh(retry = true) },
            ))
        }
        if (volume != null && dac != null) {
            add(Material3SettingsItem(
                icon = painterResource(R.drawable.volume_up),
                title = { Text(stringResource(R.string.dac_volume)) },
                description = {
                    val label = stringResource(R.string.dac_volume)
                    Text(stringResource(R.string.dac_level, volume.currentDb))
                    Slider(
                        value = volume.currentDb.toFloat(),
                        valueRange = volume.minDb.toFloat()..volume.maxDb.toFloat(),
                        onValueChange = { dac.setVolume(it.toDouble()) },
                        modifier = Modifier.semantics { contentDescription = label },
                    )
                },
            ))
        }
        if (mode == DacMode.USB_DIRECT) {
            val toggle = { if (fixed) setFixed(false) else confirmFixed = true }
            add(Material3SettingsItem(
                icon = painterResource(R.drawable.warning),
                title = { Text(stringResource(R.string.dac_fixed)) },
                description = { Text(stringResource(R.string.dac_fixed_desc)) },
                trailingContent = { SettingsSwitch(checked = fixed, onCheckedChange = { toggle() }) },
                onClick = toggle,
            ))
        }
        if (mode != DacMode.OFF) {
            add(Material3SettingsItem(
                icon = painterResource(R.drawable.tune),
                title = { Text(stringResource(R.string.dac_convert)) },
                description = { Text(stringResource(R.string.dac_convert_desc)) },
                trailingContent = { SettingsSwitch(checked = convert, onCheckedChange = setConvert) },
                onClick = { setConvert(!convert) },
            ))
        }
    }
}
