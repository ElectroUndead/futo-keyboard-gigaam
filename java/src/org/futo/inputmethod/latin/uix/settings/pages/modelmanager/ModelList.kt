package org.futo.inputmethod.latin.uix.settings.pages.modelmanager

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.runBlocking
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.settings.NavigationItem
import org.futo.inputmethod.latin.uix.settings.NavigationItemStyle
import org.futo.inputmethod.latin.uix.settings.ScreenTitle
import org.futo.inputmethod.latin.uix.settings.ScrollableList
import org.futo.inputmethod.latin.uix.settings.Tip
import org.futo.inputmethod.latin.uix.settings.useDataStoreValue
import org.futo.inputmethod.latin.xlm.MODEL_OPTION_KEY
import org.futo.inputmethod.latin.xlm.ModelInfo
import org.futo.inputmethod.latin.xlm.ModelPaths
import org.futo.inputmethod.latin.xlm.RussianTransformerDownloadState
import org.futo.inputmethod.latin.xlm.RussianTransformerStore
import org.futo.inputmethod.latin.xlm.RussianTransformerVariant
import org.futo.inputmethod.updates.openURI
import java.io.File
import java.net.URLEncoder
import java.util.Locale

@Composable
fun ModelNavigationItem(navController: NavHostController, name: String, isPrimary: Boolean, path: String) {
    val style = if (isPrimary) {
        NavigationItemStyle.HomePrimary
    } else {
        NavigationItemStyle.MiscNoArrow
    }

    NavigationItem(
        title = name,
        style = style,
        navigate = {
            navController.navigate("model/${URLEncoder.encode(path, "utf-8")}")
        },
        icon = painterResource(id = R.drawable.cpu)
    )
}

@Preview(showBackground = true)
@Composable
fun ModelListScreen(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val modelOptions = useDataStoreValue(MODEL_OPTION_KEY)
    val ruLmState by RussianTransformerStore.state.collectAsState()
    val ruLmFilesRevision by RussianTransformerStore.filesRevision.collectAsState()

    val models = if(LocalInspectionMode.current) { PreviewModels } else {
        remember(modelOptions, ruLmFilesRevision, ruLmState) {
            ModelPaths.getModels(context).mapNotNull {
                it.loadDetails()
            }
        }
    }

    val modelChoices = remember(modelOptions, ruLmFilesRevision) {
        runBlocking { ModelPaths.getModelOptions(context) }
    }
    val activeRuVariant = remember(modelOptions, ruLmFilesRevision) {
        RussianTransformerStore.getActiveVariant(context, modelOptions)
    }

    val modelsByLanguage: MutableMap<String, MutableList<ModelInfo>> = mutableMapOf()
    models.forEach { model ->
        modelsByLanguage.getOrPut(model.languages.joinToString(" ")) { mutableListOf() }.add(model)
    }

    ScrollableList {
        ScreenTitle(stringResource(R.string.prediction_settings_transformer_models), showBack = true, navController)

        Tip(stringResource(R.string.prediction_settings_transformer_english_notice))

        val ruSubtitle = when (val dlState = ruLmState) {
            is RussianTransformerDownloadState.Downloading -> stringResource(
                R.string.ru_lm_lang_status_downloading,
                dlState.variant.id,
                dlState.progressPercent
            )
            is RussianTransformerDownloadState.Validating -> stringResource(
                R.string.ru_lm_lang_status_validating
            )
            else -> activeRuVariant?.let { russianVariantTitle(it) }
                ?: stringResource(R.string.ru_lm_model_list_subtitle_none)
        }
        NavigationItem(
            title = stringResource(R.string.ru_lm_screen_title),
            subtitle = ruSubtitle,
            style = NavigationItemStyle.HomeSecondary,
            navigate = { navController.navigate("ruTransformerModel") },
            icon = painterResource(id = R.drawable.cpu)
        )

        modelsByLanguage.forEach { item ->
            Spacer(modifier = Modifier.height(32.dp))
            ScreenTitle(Locale(item.key).displayLanguage)

            item.value.forEach { model ->
                val variantSuffix = RussianTransformerVariant.fromFile(File(model.path))?.let { " (${it.id})" } ?: ""
                val name = if (model.finetune_count > 0) {
                    model.name.trim() + variantSuffix + " (local finetune)"
                } else {
                    model.name.trim() + variantSuffix
                }

                ModelNavigationItem(
                    name = name,
                    isPrimary = model.path == modelChoices[item.key]?.path?.absolutePath,
                    path = model.path,
                    navController = navController
                )
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
        ScreenTitle("Actions")
        NavigationItem(
            title = "Import from file",
            style = NavigationItemStyle.Misc,
            navigate = {
                openModelImporter(context)
            }
        )
    }
}