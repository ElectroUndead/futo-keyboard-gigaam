package org.futo.inputmethod.latin.uix.theme

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.view.View
import android.view.Window
import androidx.annotation.ColorInt
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import org.futo.inputmethod.latin.uix.KeyboardColorScheme
import org.futo.inputmethod.latin.uix.LocalKeyboardScheme
import org.futo.inputmethod.latin.uix.THEME_KEY
import org.futo.inputmethod.latin.uix.USE_IOS_EMOJI
import org.futo.inputmethod.latin.uix.DataStoreHelper
import org.futo.inputmethod.latin.uix.findActivity
import org.futo.inputmethod.latin.uix.settings.useDataStoreValue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

fun applyWindowColors(window: Window, @ColorInt color: Int, statusBar: Boolean) {
    if(statusBar) {
        window.statusBarColor = color
    }
    window.navigationBarColor = color

    if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val view = window.decorView
        val uiFlags = view.systemUiVisibility

        val luminance = sqrt(
            0.299 * android.graphics.Color.red(color) / 255.0
                    + 0.587 * android.graphics.Color.green(color) / 255.0
                    + 0.114 * android.graphics.Color.blue(color) / 255.0
        )

        if (luminance > 0.5 && color != android.graphics.Color.TRANSPARENT) {
            view.systemUiVisibility = uiFlags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            view.systemUiVisibility = uiFlags and (View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv())
        }
    }
}

@Composable
fun StatusBarColorSetter() {
    val backgroundColor = MaterialTheme.colorScheme.background
    val context = LocalContext.current
    LaunchedEffect(backgroundColor) {
        applyWindowColors(findActivity(context)!!.window, backgroundColor.toArgb(), statusBar = false)
    }
}

val LocalCompatEmojiFamily = compositionLocalOf<FontFamily?> { null }
val LocalCompatEmojiTypeface = compositionLocalOf<Typeface?> { null }
val LocalUseIosEmoji = compositionLocalOf { true }

private const val IOS_EMOJI_ASSET_PATH = "fonts/AppleColorEmoji.ttf"
private const val NOTO_EMOJI_ASSET_PATH = "fonts/NotoColorEmoji_api24.ttf"

object EmojiTypefaceCompat {
    private val loadLock = Any()
    private val probeLock = Any()

    @Volatile private var appleLoadAttempted = false
    @Volatile private var rawAppleTypeface: Typeface? = null
    @Volatile private var drawAppleTypeface: Typeface? = null

    @Volatile private var notoLoadAttempted = false
    @Volatile private var notoTypeface: Typeface? = null

    private val systemPaint = TextPaint().apply {
        typeface = Typeface.DEFAULT
        textSize = 64f
    }
    private val probePaint = TextPaint().apply {
        textSize = 64f
    }

    private val iosCache = ConcurrentHashMap<String, Int>()
    private val notoCache = ConcurrentHashMap<String, Int>()

    private fun ensureAppleLoaded(context: Context) {
        if (appleLoadAttempted) return
        synchronized(loadLock) {
            if (appleLoadAttempted) return
            appleLoadAttempted = true
            try {
                val assets = context.applicationContext.assets
                val raw = Typeface.createFromAsset(assets, IOS_EMOJI_ASSET_PATH)
                rawAppleTypeface = raw
                drawAppleTypeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val font = android.graphics.fonts.Font.Builder(assets, IOS_EMOJI_ASSET_PATH).build()
                        val family = android.graphics.fonts.FontFamily.Builder(font).build()
                        Typeface.CustomFallbackBuilder(family)
                            .setSystemFallback("sans-serif")
                            .build()
                    } catch (_: Throwable) {
                        raw
                    }
                } else {
                    raw
                }
            } catch (_: Throwable) {
                rawAppleTypeface = null
                drawAppleTypeface = null
            }
        }
    }

    private fun ensureNotoLoaded(context: Context) {
        if (notoLoadAttempted) return
        synchronized(loadLock) {
            if (notoLoadAttempted) return
            notoLoadAttempted = true
            notoTypeface = try {
                Typeface.createFromAsset(context.applicationContext.assets, NOTO_EMOJI_ASSET_PATH)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun getDrawTypeface(context: Context, useIosEmoji: Boolean): Typeface? {
        if (useIosEmoji) {
            ensureAppleLoaded(context)
            drawAppleTypeface?.let { return it }
        }
        ensureNotoLoaded(context)
        return notoTypeface
    }

    private fun classifyForIos(emoji: String, compatTypeface: Typeface?): Int {
        val probeTf = rawAppleTypeface ?: compatTypeface
        return synchronized(probeLock) {
            val hasApple = if (probeTf != null) {
                probePaint.typeface = probeTf
                probePaint.hasGlyph(emoji)
            } else {
                false
            }
            when {
                hasApple -> 1
                systemPaint.hasGlyph(emoji) -> 0
                else -> 2
            }
        }
    }

    private fun classifyForNoto(emoji: String, compatTypeface: Typeface?): Int {
        val probeTf = notoTypeface ?: compatTypeface
        return synchronized(probeLock) {
            when {
                systemPaint.hasGlyph(emoji) -> 0
                probeTf != null -> {
                    probePaint.typeface = probeTf
                    if (probePaint.hasGlyph(emoji)) 1 else 2
                }
                else -> 2
            }
        }
    }

    fun needsCompat(emoji: String, compatTypeface: Typeface?, useIosEmoji: Boolean): Boolean {
        val status = if (useIosEmoji) {
            iosCache.getOrPut(emoji) { classifyForIos(emoji, compatTypeface) }
        } else {
            notoCache.getOrPut(emoji) { classifyForNoto(emoji, compatTypeface) }
        }
        return status == 1
    }

    fun shouldShow(emoji: String, compatTypeface: Typeface?, useIosEmoji: Boolean): Boolean {
        val status = if (useIosEmoji) {
            iosCache.getOrPut(emoji) { classifyForIos(emoji, compatTypeface) }
        } else {
            notoCache.getOrPut(emoji) { classifyForNoto(emoji, compatTypeface) }
        }
        return status != 2
    }
}

fun emojiNeedsCompat(
    emoji: String,
    compatTypeface: Typeface?,
    useIosEmoji: Boolean = DataStoreHelper.getSetting(USE_IOS_EMOJI)
): Boolean = EmojiTypefaceCompat.needsCompat(emoji, compatTypeface, useIosEmoji)

fun emojiShouldShow(
    emoji: String,
    compatTypeface: Typeface?,
    useIosEmoji: Boolean = DataStoreHelper.getSetting(USE_IOS_EMOJI)
): Boolean = EmojiTypefaceCompat.shouldShow(emoji, compatTypeface, useIosEmoji)

@Composable
fun UixThemeWrapper(colorScheme: KeyboardColorScheme, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val useIosEmoji = useDataStoreValue(USE_IOS_EMOJI)
    val emojiTypeface = remember(useIosEmoji) { EmojiTypefaceCompat.getDrawTypeface(context, useIosEmoji) }
    val emojiFamily = remember(emojiTypeface) { emojiTypeface?.let { FontFamily(it) } }
    CompositionLocalProvider(
        LocalKeyboardScheme provides colorScheme,
        LocalCompatEmojiFamily provides emojiFamily,
        LocalCompatEmojiTypeface provides emojiTypeface,
        LocalUseIosEmoji provides useIosEmoji
    ) {
        MaterialTheme(
            colorScheme = colorScheme.base,
            content = content,
        )
    }
}

fun ThemeOption?.ensureAvailable(context: Context): ThemeOption? {
    return if(this == null) {
        null
    } else {
        if(!this.available(context)) {
            null
        } else {
            this
        }
    }
}

@Composable
fun UixThemeAuto(content: @Composable () -> Unit) {
    val context = LocalContext.current

    val themeIdx = useDataStoreValue(THEME_KEY)

    val theme: ThemeOption = getThemeOption(context, themeIdx).orDefault(context)

    val colors = remember(theme.key) { theme.obtainColors(context) }

    UixThemeWrapper(colorScheme = colors, content)
}