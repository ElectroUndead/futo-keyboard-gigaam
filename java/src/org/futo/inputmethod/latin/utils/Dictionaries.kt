package org.futo.inputmethod.latin.utils

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.content.res.Resources.NotFoundException
import android.util.Log
import org.futo.inputmethod.latin.AssetFileAddress
import org.futo.inputmethod.latin.BundleHelper
import org.futo.inputmethod.latin.R
import java.io.File
import java.io.IOException
import java.util.Locale

object Dictionaries {
    enum class DictionaryKind(val candidateNameGenerator: (Locale) -> List<String>) {
        BinaryDictionary({ listOf(
            "main_" + it.toString().lowercase(Locale.ROOT),
            "main_" + it.language.lowercase(Locale.ROOT)).distinct()
        }),

        EmojiDictionary({ listOf(
            "emoji_" + it.toString().lowercase(Locale.ROOT),
            "emoji_" + it.language.lowercase(Locale.ROOT)).distinct()
        }),

        Mozc({
            if(it.language == "ja") listOf("builtin_mozc_data") else emptyList()
        }),

        Any({ locale ->
            DictionaryKind.entries.filter { it != Any && it != EmojiDictionary }.flatMap { it.candidateNameGenerator(locale) }
        })
    }

    private const val BUILTIN_V4_DICT_ASSET_DIR = "builtin-v4-dicts"
    private const val BUILTIN_V4_DICT_VERSION = "yandex-max-gboard-max-v1"
    private val v4ExtractLock = Any()

    private fun builtInV4DirName(locale: Locale?): String? {
        if (locale == null) return null
        return when (locale.language.lowercase(Locale.ROOT)) {
            "ru" -> "main_ru.dict"
            "en" -> "main_en.dict"
            else -> null
        }
    }

    fun hasBuiltInV4Dictionary(context: Context, locale: Locale?): Boolean {
        val dirName = builtInV4DirName(locale) ?: return false
        return try {
            val entries = context.assets.list("$BUILTIN_V4_DICT_ASSET_DIR/$dirName") ?: return false
            entries.contains("$dirName.header") && entries.contains("$dirName.body")
        } catch (e: IOException) {
            false
        }
    }

    fun getBuiltInV4DictionaryDir(context: Context, locale: Locale?): File? {
        val dirName = builtInV4DirName(locale) ?: return null
        val assetDir = "$BUILTIN_V4_DICT_ASSET_DIR/$dirName"
        val targetDir = File(File(context.filesDir, "builtin_v4_dicts"), dirName)
        val headerFile = File(targetDir, "$dirName.header")
        val bodyFile = File(targetDir, "$dirName.body")
        val markerFile = File(targetDir, ".extracted_version")

        synchronized(v4ExtractLock) {
            if (markerFile.isFile &&
                markerFile.readText().trim() == BUILTIN_V4_DICT_VERSION &&
                headerFile.isFile && headerFile.length() > 0L &&
                bodyFile.isFile && bodyFile.length() > 0L
            ) {
                return targetDir
            }

            try {
                val entries = context.assets.list(assetDir) ?: return null
                if (!entries.contains("$dirName.header") || !entries.contains("$dirName.body")) {
                    return null
                }
                if (!targetDir.exists() && !targetDir.mkdirs()) {
                    Log.e("Dictionaries", "Failed to create v4 dict dir: $targetDir")
                    return null
                }
                for (name in listOf("$dirName.header", "$dirName.body")) {
                    val outFile = File(targetDir, name)
                    val tmpFile = File(targetDir, "$name.tmp")
                    context.assets.open("$assetDir/$name").use { input ->
                        tmpFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (outFile.exists()) outFile.delete()
                    if (!tmpFile.renameTo(outFile)) {
                        Log.e("Dictionaries", "Failed to rename $tmpFile to $outFile")
                        return null
                    }
                }
                markerFile.writeText(BUILTIN_V4_DICT_VERSION)
                Log.i("Dictionaries", "Extracted built-in v4 dict $dirName to $targetDir")
                return targetDir
            } catch (e: IOException) {
                Log.e("Dictionaries", "Failed to extract built-in v4 dict $dirName", e)
                return null
            }
        }
    }

    fun getDictionaryIfExists(context: Context, locale: Locale?, kind: DictionaryKind): AssetFileAddress? {
        if(locale == null) return null

        return kind.candidateNameGenerator(locale).firstNotNullOfOrNull {
            BundleHelper.obtainSplitAssetFileDescriptor(context, it, locale)
        }
    }

    fun getBuiltInDictionarySummary(context: Context, locale: Locale?): String? {
        if (locale == null) return null
        val hasV4 = hasBuiltInV4Dictionary(context, locale)
        if (!hasV4 && getDictionaryIfExists(context, locale, DictionaryKind.Any) == null) return null

        val hasEmojiDict = getDictionaryIfExists(context, locale, DictionaryKind.EmojiDictionary) != null
        if (hasV4 || hasEmojiDict) {
            when (locale.language.lowercase(Locale.ROOT)) {
                "ru" -> return context.getString(R.string.language_settings_builtin_extended_ru)
                "en" -> return context.getString(R.string.language_settings_builtin_extended_en)
                "uk" -> return context.getString(R.string.language_settings_builtin_extended_uk)
            }
        }
        return context.getString(R.string.language_settings_resource_builtin_dictionary_name)
    }

    fun getFallbackDictionary(context: Context): AssetFileAddress? {
        var afd: AssetFileDescriptor? = null
        try {
            val resId: Int = R.raw.main
            if (0 == resId) return null
            afd = context.resources.openRawResourceFd(resId)
            if (afd == null) {
                Log.e("Dictionaries", "Found the resource but it is compressed. resId=" + resId)
                return null
            }
            val sourceDir = context.getApplicationInfo().sourceDir

            val packagePath = File(sourceDir)
            if (!packagePath.isFile()) {
                Log.e("Dictionaries", "sourceDir is not a file: " + sourceDir)
                return null
            }

            return AssetFileAddress(sourceDir, afd.startOffset, afd.length)
        } catch (e: NotFoundException) {
            Log.e("Dictionaries", "Could not find the resource")
            return null
        } finally {
            if (afd != null) {
                try {
                    afd.close()
                } catch (e: IOException) {
                    /* IOException on close ? What am I supposed to do ? */
                }
            }
        }
    }
}