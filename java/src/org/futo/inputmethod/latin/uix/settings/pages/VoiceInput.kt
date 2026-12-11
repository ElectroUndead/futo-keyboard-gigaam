package org.futo.inputmethod.latin.uix.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.ANIMATE_BUBBLE
import org.futo.inputmethod.latin.uix.AUDIO_FOCUS
import org.futo.inputmethod.latin.uix.CAN_EXPAND_SPACE
import org.futo.inputmethod.latin.uix.DISALLOW_SYMBOLS
import org.futo.inputmethod.latin.uix.ENABLE_SOUND
import org.futo.inputmethod.latin.uix.GIGAAM_VOICE_COMMANDS
import org.futo.inputmethod.latin.uix.PREFER_BLUETOOTH
import org.futo.inputmethod.latin.uix.USE_GIGAAM_FOR_ENGLISH
import org.futo.inputmethod.latin.uix.USE_GIGAAM_FOR_RUSSIAN
import org.futo.inputmethod.latin.uix.USE_PERSONAL_DICT
import org.futo.inputmethod.latin.uix.USE_SYSTEM_VOICE_INPUT
import org.futo.inputmethod.latin.uix.USE_VAD_AUTOSTOP
import org.futo.inputmethod.latin.uix.settings.NavigationItemStyle
import org.futo.inputmethod.latin.uix.settings.ScreenTitle
import org.futo.inputmethod.latin.uix.settings.UserSettingsMenu
import org.futo.inputmethod.latin.uix.settings.useDataStoreValue
import org.futo.inputmethod.latin.uix.settings.userSettingDecorationOnly
import org.futo.inputmethod.latin.uix.settings.userSettingNavigationItem
import org.futo.inputmethod.latin.uix.settings.userSettingToggleDataStore
import org.futo.inputmethod.latin.uix.theme.Typography
import org.futo.voiceinput.shared.gigaam.GigaAmModelState
import org.futo.voiceinput.shared.gigaam.GigaAmModelStore

private val visibilityCheckNotSystemVoiceInput = @Composable {
    useDataStoreValue(USE_SYSTEM_VOICE_INPUT) == false
}

@Composable
fun GigaAmModelSettingsCard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var sharedEnabled by remember { mutableStateOf(GigaAmModelStore.isSharedStorageEnabled(context)) }
    var sharedAccess by remember { mutableStateOf(GigaAmModelStore.hasSharedStorageAccess(context)) }

    val legacyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        sharedAccess = GigaAmModelStore.hasSharedStorageAccess(context)
        if (sharedEnabled && sharedAccess) {
            GigaAmModelStore.syncSharedStorage(context)
        } else {
            GigaAmModelStore.refreshState(context)
        }
    }

    LaunchedEffect(Unit) {
        sharedEnabled = GigaAmModelStore.isSharedStorageEnabled(context)
        sharedAccess = GigaAmModelStore.hasSharedStorageAccess(context)
        if (sharedEnabled && sharedAccess) {
            GigaAmModelStore.syncSharedStorage(context)
        } else {
            GigaAmModelStore.refreshState(context)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                sharedEnabled = GigaAmModelStore.isSharedStorageEnabled(context)
                sharedAccess = GigaAmModelStore.hasSharedStorageAccess(context)
                if (sharedEnabled && sharedAccess) {
                    GigaAmModelStore.syncSharedStorage(context)
                } else {
                    GigaAmModelStore.refreshState(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val modelState by GigaAmModelStore.state.collectAsState()

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.gigaam_model_card_title),
                style = Typography.Heading.RegularMl,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(6.dp))

            when (val state = modelState) {
                is GigaAmModelState.NotDownloaded -> {
                    Text(
                        text = stringResource(R.string.gigaam_model_status_not_downloaded),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = { GigaAmModelStore.startDownload(context) }) {
                        Text(stringResource(R.string.gigaam_btn_download))
                    }
                }

                is GigaAmModelState.Downloading -> {
                    Text(
                        text = stringResource(
                            R.string.gigaam_model_status_downloading,
                            state.progressPercent,
                            GigaAmModelStore.formatMb(state.downloadedBytes),
                            GigaAmModelStore.formatMb(state.totalBytes)
                        ),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = { GigaAmModelStore.cancelDownload(context) }) {
                        Text(stringResource(R.string.gigaam_btn_cancel))
                    }
                }

                is GigaAmModelState.Loading -> {
                    Text(
                        text = stringResource(R.string.gigaam_model_status_loading),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                is GigaAmModelState.Ready -> {
                    Text(
                        text = stringResource(R.string.gigaam_model_status_ready),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row {
                        OutlinedButton(onClick = { GigaAmModelStore.deleteModel(context) }) {
                            Text(stringResource(R.string.gigaam_btn_delete))
                        }
                    }
                }

                is GigaAmModelState.Error -> {
                    Text(
                        text = stringResource(R.string.gigaam_model_status_error, state.reason),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row {
                        Button(onClick = { GigaAmModelStore.startDownload(context) }) {
                            Text(stringResource(R.string.gigaam_btn_retry))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = { GigaAmModelStore.cancelDownload(context) }) {
                            Text(stringResource(R.string.gigaam_btn_cancel))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f))
            Spacer(modifier = Modifier.height(10.dp))

            val sharedActive = sharedEnabled && sharedAccess
            val sharedSummary = when {
                sharedActive -> stringResource(R.string.gigaam_shared_storage_summary_active)
                sharedEnabled -> stringResource(R.string.gigaam_shared_storage_summary_perm)
                else -> stringResource(R.string.gigaam_shared_storage_summary_off)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.gigaam_shared_storage_title),
                        style = Typography.Body.Medium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = sharedSummary,
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                    )
                }
                Switch(
                    checked = sharedActive,
                    onCheckedChange = { checked ->
                        if (!checked) {
                            GigaAmModelStore.setSharedStorageEnabled(context, false)
                            sharedEnabled = false
                            GigaAmModelStore.refreshState(context)
                        } else {
                            GigaAmModelStore.setSharedStorageEnabled(context, true)
                            sharedEnabled = true
                            sharedAccess = GigaAmModelStore.hasSharedStorageAccess(context)
                            if (sharedAccess) {
                                GigaAmModelStore.syncSharedStorage(context)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                try {
                                    context.startActivity(
                                        GigaAmModelStore.buildManageAllFilesIntent(context)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                } catch (_: Throwable) {
                                    try {
                                        context.startActivity(
                                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    } catch (_: Throwable) {
                                    }
                                }
                            } else {
                                legacyPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_EXTERNAL_STORAGE,
                                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                                    )
                                )
                            }
                        }
                    }
                )
            }
        }
    }
}

val VoiceInputMenu = UserSettingsMenu(
    title = R.string.voice_input_settings_title,
    navPath = "voiceInput", registerNavPath = true,
    settings = listOf(
        userSettingToggleDataStore(
            title = R.string.voice_input_settings_disable_builtin_voice_input,
            subtitle = R.string.voice_input_settings_disable_builtin_voice_input_subtitle,
            setting = USE_SYSTEM_VOICE_INPUT
        ),

        userSettingDecorationOnly {
            ScreenTitle(stringResource(R.string.gigaam_section_title), showBack = false)
        }.copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingDecorationOnly {
            GigaAmModelSettingsCard()
        }.copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.gigaam_use_for_russian_title,
            subtitle = R.string.gigaam_use_for_russian_subtitle,
            setting = USE_GIGAAM_FOR_RUSSIAN
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.gigaam_use_for_english_title,
            subtitle = R.string.gigaam_use_for_english_subtitle,
            setting = USE_GIGAAM_FOR_ENGLISH
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.gigaam_voice_commands_title,
            subtitle = R.string.gigaam_voice_commands_subtitle,
            setting = GIGAAM_VOICE_COMMANDS
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        //if(!systemVoiceInput.value) {
        userSettingToggleDataStore(
            title = R.string.voice_input_settings_indication_sounds,
            subtitle = R.string.voice_input_settings_indication_sounds_subtitle,
            setting = ENABLE_SOUND
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        /*
        userSettingToggleDataStore(
            title = R.string.voice_input_settings_verbose_progress,
            subtitle = R.string.voice_input_settings_verbose_progress_subtitle,
            setting = VERBOSE_PROGRESS
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),
         */

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_use_personal_dict,
            subtitle = R.string.voice_input_settings_use_personal_dict_subtitle,
            setting = USE_PERSONAL_DICT
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_use_bluetooth_mic,
            subtitle = R.string.voice_input_settings_use_bluetooth_mic_subtitle,
            setting = PREFER_BLUETOOTH
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_audio_focus,
            subtitle = R.string.voice_input_settings_audio_focus_subtitle,
            setting = AUDIO_FOCUS
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_suppress_symbols,
            setting = DISALLOW_SYMBOLS
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_long_form,
            subtitle = R.string.voice_input_settings_long_form_subtitle,
            setting = CAN_EXPAND_SPACE
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_autostop_vad,
            subtitle = R.string.voice_input_settings_autostop_vad_subtitle,
            setting = USE_VAD_AUTOSTOP
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingToggleDataStore(
            title = R.string.voice_input_settings_animate_bubble,
            subtitle = R.string.voice_input_settings_animate_bubble_subtitle,
            setting = ANIMATE_BUBBLE
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),

        userSettingNavigationItem(
            title = R.string.voice_input_settings_change_models,
            subtitle = R.string.voice_input_settings_change_models_subtitle,
            style = NavigationItemStyle.Misc,
            navigateTo = "languages"
        ).copy(visibilityCheck = visibilityCheckNotSystemVoiceInput),
        //}
    )
)