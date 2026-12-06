package org.futo.inputmethod.latin

import android.content.Context
import org.futo.inputmethod.latin.common.ComposedData
import org.futo.inputmethod.latin.settings.SettingsValuesForSuggestion
import org.futo.inputmethod.latin.uix.DataStoreHelper
import org.futo.inputmethod.latin.uix.SHOW_EMOJI_SUGGESTIONS
import org.futo.inputmethod.latin.uix.actions.PersistentEmojiState
import org.futo.inputmethod.latin.utils.Dictionaries
import java.util.ArrayList
import java.util.Locale

class EmojiDictionary(
    context: Context?,
    locale: Locale
) : Dictionary(TYPE_EMOJI, locale) {
    constructor(locale: Locale) : this(null, locale)

    private val binaryEmojiDict: ReadOnlyBinaryDictionary? = context?.let { ctx ->
        Dictionaries.getDictionaryIfExists(ctx, locale, Dictionaries.DictionaryKind.EmojiDictionary)?.let { afa ->
            val dict = ReadOnlyBinaryDictionary(
                afa.mFilename,
                afa.mOffset,
                afa.mLength,
                false,
                locale,
                TYPE_EMOJI
            )
            if (dict.isValidDictionary) {
                android.util.Log.i("EmojiDictionary", "Loaded emoji dictionary for locale=$locale size=${afa.mLength}")
                dict
            } else {
                dict.close()
                null
            }
        }
    }

    override fun getNextValidCodePoints(composedData: ComposedData?): ArrayList<Int?>? {
        return arrayListOf()
    }

    // Usually for short texts like "it", we really mean the word "it" and not the flag of Italy
    private fun isWordValidForShortcut(word: String) =
        word.length > 2 || word.all { it.isUpperCase() }

    private fun isLikelyEmoji(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        for (ch in candidate) {
            if (ch in 'a'..'z' || ch in 'A'..'Z' || ch == ':') return false
        }
        return true
    }

    fun lookupEmoji(
        typedWord: String,
        ngramContext: NgramContext?,
        isBatchMode: Boolean?
    ): ArrayList<SuggestedWords.SuggestedWordInfo?>? {
        if(DataStoreHelper.getSetting(SHOW_EMOJI_SUGGESTIONS) == false) return arrayListOf()

        val queryWord = when {
            typedWord.isNotEmpty() && isWordValidForShortcut(typedWord) -> typedWord
            typedWord.isEmpty() && (ngramContext?.prevWordCount ?: 0) > 0 && isBatchMode == false -> {
                val prevWord = ngramContext?.getNthPrevWord(1)?.toString() ?: ""
                if (prevWord.isNotEmpty() && isWordValidForShortcut(prevWord)) prevWord else null
            }
            else -> null
        } ?: return arrayListOf()

        val lowered = queryWord.lowercase(mLocale)
        val candidates = LinkedHashSet<String>()

        PersistentEmojiState.getShortcut(mLocale, lowered)?.let { candidates.add(it) }
        binaryEmojiDict?.getShortcutTargets(lowered)?.forEach { target ->
            if (isLikelyEmoji(target)) {
                candidates.add(target)
            }
        }

        if (candidates.isEmpty()) return arrayListOf()

        val results = ArrayList<SuggestedWords.SuggestedWordInfo?>(minOf(candidates.size, 6))
        var rank = 0
        for (rawEmoji in candidates) {
            if (rank >= 6) break
            val emoji = PersistentEmojiState.transformEmojiToLastSkinTone(rawEmoji)
            val score = Suggest.SUPPRESS_SUGGEST_THRESHOLD + 100 - rank
            results.add(
                SuggestedWords.SuggestedWordInfo(
                    emoji,
                    "",
                    score,
                    SuggestedWords.SuggestedWordInfo.KIND_EMOJI_SUGGESTION,
                    null,
                    SuggestedWords.SuggestedWordInfo.NOT_AN_INDEX,
                    SuggestedWords.SuggestedWordInfo.NOT_A_CONFIDENCE
                )
            )
            rank++
        }
        return results
    }

    override fun getSuggestions(
        composedData: ComposedData?,
        ngramContext: NgramContext?,
        proximityInfoHandle: Long,
        settingsValuesForSuggestion: SettingsValuesForSuggestion?,
        sessionId: Int,
        weightForLocale: Float,
        inOutWeightOfLangModelVsSpatialModel: FloatArray?
    ): ArrayList<SuggestedWords.SuggestedWordInfo?>? =
        lookupEmoji(
            composedData?.mTypedWord ?: "",
            ngramContext,
            composedData?.mIsBatchMode
        )

    override fun isInDictionary(word: String?): Boolean {
        return false
    }

    override fun close() {
        binaryEmojiDict?.close()
    }
}