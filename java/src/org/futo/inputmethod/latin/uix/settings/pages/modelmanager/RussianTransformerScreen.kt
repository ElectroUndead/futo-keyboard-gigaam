package org.futo.inputmethod.latin.uix.settings.pages.modelmanager

import androidx.compose.foundation.border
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.uix.settings.NavigationItem
import org.futo.inputmethod.latin.uix.settings.NavigationItemStyle
import org.futo.inputmethod.latin.uix.settings.ScreenTitle
import org.futo.inputmethod.latin.uix.settings.ScrollableList
import org.futo.inputmethod.latin.uix.settings.Tip
import org.futo.inputmethod.latin.uix.settings.useDataStoreValue
import org.futo.inputmethod.latin.uix.settings.useSharedPrefsBool
import org.futo.inputmethod.latin.uix.theme.Typography
import org.futo.inputmethod.latin.xlm.MODEL_OPTION_KEY
import org.futo.inputmethod.latin.xlm.RussianTransformerDownloadState
import org.futo.inputmethod.latin.xlm.RussianTransformerStore
import org.futo.inputmethod.latin.xlm.RussianTransformerVariant

@Composable
fun russianVariantTitle(variant: RussianTransformerVariant): String {
    return when (variant) {
        RussianTransformerVariant.Q8_0 -> stringResource(R.string.ru_lm_variant_q8_title)
        RussianTransformerVariant.Q6_K -> stringResource(R.string.ru_lm_variant_q6_title)
    }
}

@Composable
private fun russianVariantDesc(variant: RussianTransformerVariant): String {
    return when (variant) {
        RussianTransformerVariant.Q8_0 -> stringResource(R.string.ru_lm_variant_q8_desc)
        RussianTransformerVariant.Q6_K -> stringResource(R.string.ru_lm_variant_q6_desc)
    }
}

@Composable
private fun RussianVariantCard(
    variant: RussianTransformerVariant,
    isDownloaded: Boolean,
    isActive: Boolean,
    downloadState: RussianTransformerDownloadState,
    onDownload: () -> Unit,
    onActivate: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val isDownloadingThis = downloadState is RussianTransformerDownloadState.Downloading && downloadState.variant == variant
    val isValidatingThis = downloadState is RussianTransformerDownloadState.Validating && downloadState.variant == variant
    val isErrorThis = downloadState is RussianTransformerDownloadState.Error && downloadState.variant == variant
    val isBusyElsewhere = (downloadState is RussianTransformerDownloadState.Downloading && downloadState.variant != variant) ||
        (downloadState is RussianTransformerDownloadState.Validating && downloadState.variant != variant)

    val borderColor = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .border(if (isActive) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = russianVariantTitle(variant),
                style = Typography.Heading.RegularMl,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = russianVariantDesc(variant),
                style = Typography.SmallMl,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
            )
            Spacer(modifier = Modifier.height(10.dp))

            when {
                isDownloadingThis -> {
                    val state = downloadState as RussianTransformerDownloadState.Downloading
                    Text(
                        text = stringResource(
                            R.string.ru_lm_status_downloading,
                            state.progressPercent,
                            RussianTransformerStore.formatMb(state.downloadedBytes),
                            RussianTransformerStore.formatMb(state.totalBytes)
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
                    OutlinedButton(onClick = onCancel) {
                        Text(stringResource(R.string.ru_lm_btn_cancel))
                    }
                }

                isValidatingThis -> {
                    Text(
                        text = stringResource(R.string.ru_lm_status_validating),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                isErrorThis -> {
                    val state = downloadState as RussianTransformerDownloadState.Error
                    Text(
                        text = stringResource(R.string.ru_lm_status_error, state.reason),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row {
                        Button(onClick = onDownload, enabled = !isBusyElsewhere) {
                            Text(stringResource(R.string.ru_lm_btn_retry))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = onCancel) {
                            Text(stringResource(R.string.ru_lm_btn_cancel))
                        }
                    }
                }

                isActive -> {
                    Text(
                        text = stringResource(R.string.ru_lm_status_active),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(onClick = onDelete, enabled = !isBusyElsewhere) {
                        Text(stringResource(R.string.ru_lm_btn_delete))
                    }
                }

                isDownloaded -> {
                    Text(
                        text = stringResource(R.string.ru_lm_status_downloaded),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row {
                        Button(onClick = onActivate, enabled = !isBusyElsewhere) {
                            Text(stringResource(R.string.ru_lm_btn_activate))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = onDelete, enabled = !isBusyElsewhere) {
                            Text(stringResource(R.string.ru_lm_btn_delete))
                        }
                    }
                }

                else -> {
                    Text(
                        text = stringResource(R.string.ru_lm_status_not_downloaded),
                        style = Typography.SmallMl,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = onDownload, enabled = !isBusyElsewhere) {
                        Text(stringResource(R.string.ru_lm_btn_download, variant.approxMb))
                    }
                }
            }
        }
    }
}

@Composable
fun RussianTransformerScreen(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val downloadState by RussianTransformerStore.state.collectAsState()
    val filesRevision by RussianTransformerStore.filesRevision.collectAsState()
    val modelOptions = useDataStoreValue(MODEL_OPTION_KEY)
    val transformerEnabled = useSharedPrefsBool(Settings.PREF_KEY_USE_TRANSFORMER_LM, true)

    val activeModelName = remember(modelOptions) {
        RussianTransformerStore.getActiveModelNameFromOptions(modelOptions)
    }
    val activeVariant = remember(modelOptions, filesRevision) {
        RussianTransformerStore.getActiveVariant(context, modelOptions)
    }

    ScrollableList {
        ScreenTitle(stringResource(R.string.ru_lm_screen_title), showBack = true, navController)

        Text(
            text = stringResource(R.string.ru_lm_screen_subtitle),
            style = Typography.SmallMl,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )

        if (!transformerEnabled.value) {
            Tip(stringResource(R.string.ru_lm_disabled_warning))
            Button(
                onClick = { transformerEnabled.setValue(true) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(stringResource(R.string.ru_lm_btn_enable_transformer))
            }
        }

        val summaryText = when {
            activeVariant != null -> stringResource(R.string.ru_lm_active_status, russianVariantTitle(activeVariant))
            activeModelName != null -> stringResource(R.string.ru_lm_active_custom, activeModelName)
            else -> stringResource(R.string.ru_lm_no_active_model)
        }
        Tip(summaryText)

        if (activeVariant == null && activeModelName != null) {
            OutlinedButton(
                onClick = { RussianTransformerStore.clearActiveCustomModel(context) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(stringResource(R.string.ru_lm_btn_disable_custom))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        RussianTransformerVariant.entries.forEach { variant ->
            val isDownloaded = remember(filesRevision, downloadState) {
                RussianTransformerStore.isVariantDownloaded(context, variant)
            }
            val isActive = isDownloaded && activeVariant == variant

            RussianVariantCard(
                variant = variant,
                isDownloaded = isDownloaded,
                isActive = isActive,
                downloadState = downloadState,
                onDownload = { RussianTransformerStore.startDownload(context, variant) },
                onActivate = { RussianTransformerStore.activateVariant(context, variant) },
                onCancel = { RussianTransformerStore.cancelDownload(context) },
                onDelete = { RussianTransformerStore.deleteVariant(context, variant) }
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
        ScreenTitle(stringResource(R.string.ru_lm_other_actions))
        NavigationItem(
            title = stringResource(R.string.ru_lm_import_from_file),
            style = NavigationItemStyle.Misc,
            navigate = { openModelImporter(context) }
        )
        NavigationItem(
            title = stringResource(R.string.ru_lm_all_models),
            style = NavigationItemStyle.Misc,
            navigate = { navController.navigate("models") }
        )
    }
}
