/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.exteragram.messenger.utils.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PatternMatcher
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.color.utilities.Blend
import com.google.android.material.color.utilities.Hct
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max

object MonetUtils {

    private val ACCENT_PREFIXES = arrayOf("a1_", "a2_", "a3_")

    private val PARAM_PATTERN = Pattern.compile("^([^(]+)\\(([^)]+)\\)?$")
    private val PALETTE_TOKEN = Pattern.compile("^(a[123]|n[12])_(\\d+)$")
    private val VALID_SHADES = setOf(0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)
    private val PALETTE_NAMES = mapOf(
        "a1" to "accent1", "a2" to "accent2", "a3" to "accent3",
        "n1" to "neutral1", "n2" to "neutral2"
    )

    private const val ACTION_OVERLAY_CHANGED = "android.intent.action.OVERLAY_CHANGED"
    private val overlayChangeReceiver = OverlayChangeReceiver()

    private const val DARK_NAME_SOFTEN_RATIO = 0.22f
    private const val NEUTRAL_ACCENT_CHROMA_THRESHOLD = 8.0
    private const val FALLBACK_LINK_HUE = 250.0
    private const val FALLBACK_LINK_CHROMA = 70.0
    private const val ROLE_PROBE_TOLERANCE = 24

    @Volatile
    private var harmonizeContextColor = 0

    @Volatile
    private var lastMonetColor = 0

    @Volatile
    private var frameworkRolesTrusted: Boolean? = null

    private val tokenCache = HashMap<String, Int>()

    private val resourceColors = mapOf(
        "monetRedLight" to R.color.monetRedLight,
        "monetRedDark" to R.color.monetRedDark,
        "monetRedCall" to R.color.monetRedCall,
        "monetGreenCall" to R.color.monetGreenCall
    )

    private val avatarBaseColors = mapOf(
        "monetAvatarRed" to 0xFFFF845E.toInt(),
        "monetAvatarOrange" to 0xFFFEBB5B.toInt(),
        "monetAvatarViolet" to 0xFFB694F9.toInt(),
        "monetAvatarGreen" to 0xFF9AD164.toInt(),
        "monetAvatarCyan" to 0xFF5BCBE3.toInt(),
        "monetAvatarBlue" to 0xFF5CAFFA.toInt(),
        "monetAvatarPink" to 0xFFFF8AAC.toInt(),
        "monetAvatarNameRed" to 0xFFCC5049.toInt(),
        "monetAvatarNameOrange" to 0xFFD67722.toInt(),
        "monetAvatarNameViolet" to 0xFF955CDB.toInt(),
        "monetAvatarNameGreen" to 0xFF40A920.toInt(),
        "monetAvatarNameCyan" to 0xFF309EBA.toInt(),
        "monetAvatarNameBlue" to 0xFF368AD1.toInt(),
        "monetAvatarNamePink" to 0xFFC7508B.toInt(),
        "monetAvatarNameDarkRed" to 0xFFCC5049.toInt(),
        "monetAvatarNameDarkOrange" to 0xFFD67722.toInt(),
        "monetAvatarNameDarkViolet" to 0xFF955CDB.toInt(),
        "monetAvatarNameDarkGreen" to 0xFF40A920.toInt(),
        "monetAvatarNameDarkCyan" to 0xFF309EBA.toInt(),
        "monetAvatarNameDarkBlue" to 0xFF368AD1.toInt(),
        "monetAvatarNameDarkPink" to 0xFFC7508B.toInt()
    )

    private val harmonizedColors = mapOf(
        "monetYellow" to 0xFFFFB74D.toInt(),
        "monetGreen" to 0xFF4CAF50.toInt(),
        "monetCodeKeyword" to 0xFFE05356.toInt(),
        "monetCodeOperator" to 0xFF4DBBFF.toInt(),
        "monetCodeConstant" to 0xFF7F79F3.toInt(),
        "monetCodeString" to 0xFF37C123.toInt(),
        "monetCodeNumber" to 0xFF327FE5.toInt(),
        "monetCodeFunction" to 0xFFF28C39.toInt()
    )

    private val LINK_TEXT_KEYS = setOf(
        "chat_messageLinkIn",
        "chat_messageLinkOut",
        "windowBackgroundWhiteLinkText",
        "dialogTextLink"
    )

    private val materialColors = mapOf(
        "mBlack" to 0xFF000000.toInt(),
        "mWhite" to 0xFFFFFFFF.toInt(),
        "mRed200" to 0xFFEF9A9A.toInt(),
        "mRed500" to 0xFFF44336.toInt(),
        "mRed800" to 0xFFC62828.toInt(),
        "mGreen200" to 0xFFA5D6A7.toInt(),
        "mGreen500" to 0xFF4CAF50.toInt(),
        "mGreen800" to 0xFF2E7D32.toInt()
    )

    private val constantColors = mapOf(
        "white" to 0xFFFFFFFF.toInt(),
        "black" to 0xFF000000.toInt(),
        "transparent" to 0x00000000,
        "error_light" to 0xFFB3261E.toInt(),
        "on_error_light" to 0xFFFFFFFF.toInt(),
        "error_container_light" to 0xFFF9DEDC.toInt(),
        "on_error_container_light" to 0xFF410E0B.toInt(),
        "error_dark" to 0xFFF2B8B5.toInt(),
        "on_error_dark" to 0xFF601410.toInt(),
        "error_container_dark" to 0xFF8C1D18.toInt(),
        "on_error_container_dark" to 0xFFF9DEDC.toInt()
    )

    private val paletteSeeds = mapOf(
        "blue" to 0xFF0000FF.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "green" to 0xFF00FF00.toInt(),
        "orange" to 0xFFFFAA00.toInt(),
        "violet" to 0xFFEB00FF.toInt(),
        "pink" to 0xFFFF32AC.toInt(),
        "cyan" to 0xFF14AAAC.toInt()
    )

    private val tonalPalettes = mapOf(
        "primary" to "a1",
        "secondary" to "a2",
        "tertiary" to "a3",
        "neutral" to "n1",
        "neutral_variant" to "n2"
    )

    private val toneToShade = mapOf(
        100 to 0, 99 to 10, 95 to 50, 90 to 100, 80 to 200, 70 to 300, 60 to 400,
        50 to 500, 40 to 600, 30 to 700, 20 to 800, 10 to 900, 0 to 1000
    )

    private val lightRoles = mapOf(
        "primary" to "a1:40", "on_primary" to "a1:100", "primary_container" to "a1:90",
        "on_primary_container" to "a1:10", "inverse_primary" to "a1:80", "surface_tint" to "a1:40",
        "secondary" to "a2:40", "on_secondary" to "a2:100", "secondary_container" to "a2:90",
        "on_secondary_container" to "a2:10", "tertiary" to "a3:40", "on_tertiary" to "a3:100",
        "tertiary_container" to "a3:90", "on_tertiary_container" to "a3:10",
        "background" to "n2:98", "on_background" to "n2:10", "surface" to "n2:98",
        "on_surface" to "n2:10", "surface_variant" to "n2:90", "on_surface_variant" to "n2:30",
        "inverse_surface" to "n2:20", "inverse_on_surface" to "n2:95", "outline" to "n2:50",
        "outline_variant" to "n2:80", "scrim" to "n2:0", "shadow" to "n2:0",
        "surface_bright" to "n2:98", "surface_dim" to "n2:87", "surface_container" to "n2:94",
        "surface_container_high" to "n2:92", "surface_container_highest" to "n2:90",
        "surface_container_low" to "n2:96", "surface_container_lowest" to "n2:100"
    )

    private val darkRoles = mapOf(
        "primary" to "a1:80", "on_primary" to "a1:20", "primary_container" to "a1:30",
        "on_primary_container" to "a1:90", "inverse_primary" to "a1:40", "surface_tint" to "a1:80",
        "secondary" to "a2:80", "on_secondary" to "a2:20", "secondary_container" to "a2:30",
        "on_secondary_container" to "a2:90", "tertiary" to "a3:80", "on_tertiary" to "a3:20",
        "tertiary_container" to "a3:30", "on_tertiary_container" to "a3:90",
        "background" to "n2:6", "on_background" to "n2:90", "surface" to "n2:6",
        "on_surface" to "n2:90", "surface_variant" to "n2:30", "on_surface_variant" to "n2:80",
        "inverse_surface" to "n2:90", "inverse_on_surface" to "n2:20", "outline" to "n2:60",
        "outline_variant" to "n2:30", "scrim" to "n2:0", "shadow" to "n2:0",
        "surface_bright" to "n2:24", "surface_dim" to "n2:6", "surface_container" to "n2:12",
        "surface_container_high" to "n2:17", "surface_container_highest" to "n2:22",
        "surface_container_low" to "n2:10", "surface_container_lowest" to "n2:4"
    )

    private val fixedRoles = mapOf(
        "primary_fixed" to "a1:90", "primary_fixed_dim" to "a1:80", "on_primary_fixed_dim" to "a1:80",
        "on_primary_fixed" to "a1:10", "on_primary_fixed_variant" to "a1:30",
        "secondary_fixed" to "a2:90", "secondary_fixed_dim" to "a2:80", "on_secondary_fixed_dim" to "a2:80",
        "on_secondary_fixed" to "a2:10", "on_secondary_fixed_variant" to "a2:30",
        "tertiary_fixed" to "a3:90", "tertiary_fixed_dim" to "a3:80", "on_tertiary_fixed_dim" to "a3:80",
        "on_tertiary_fixed" to "a3:10", "on_tertiary_fixed_variant" to "a3:30"
    )

    private val ROLE_PROBES = arrayOf(
        arrayOf("primary", "dark"),
        arrayOf("surface", "dark"),
        arrayOf("primary", "light"),
        arrayOf("surface", "light")
    )

    @JvmStatic
    @ColorInt
    fun getColor(colorString: String): Int = getColorOrNull(colorString, null) ?: 0

    @JvmStatic
    @JvmOverloads
    fun getColorOrNull(colorString: String?, key: String? = null): Int? {
        try {
            var raw = colorString?.trim() ?: return null
            if (raw.isEmpty()) return null

            var alpha = 100
            var saturation = 100
            var lightness = 100
            var tone = -1
            var chroma = 100

            val matcher = PARAM_PATTERN.matcher(raw)
            if (matcher.find()) {
                val base = matcher.group(1)
                val params = matcher.group(2) ?: return null
                raw = base?.trim() ?: return null
                for (pair in params.split(",")) {
                    val kv = pair.split("=")
                    if (kv.size != 2) continue
                    val value = kv[1].trim().toIntOrNull() ?: continue
                    when (kv[0].trim()) {
                        "a" -> alpha = value
                        "s" -> saturation = value
                        "l" -> lightness = value
                        "t" -> tone = value.coerceIn(0, 100)
                        "c" -> chroma = value.coerceIn(0, 400)
                    }
                }
            }

            var value = resolveToken(raw) ?: return null

            if (tone >= 0 || chroma != 100) {
                val hct = Hct.fromInt(value)
                value = Hct.from(
                    hct.hue,
                    hct.chroma * chroma / 100.0,
                    if (tone >= 0) tone.toDouble() else hct.tone
                ).toInt()
            }
            if (saturation != 100) {
                value = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), value, saturation / 100f)
            }
            if (lightness != 100) {
                value = ColorUtils.blendARGB(0xFF000000.toInt(), value, lightness / 100f)
            }
            if (alpha != 100) {
                value = ColorUtils.setAlphaComponent(value, (alpha * 2.55f).toInt())
            }
            if (key != null && key in LINK_TEXT_KEYS && isAccentToken(raw) && isAccentPaletteNeutral()) {
                return makeChromaticLink(value)
            }
            return value
        } catch (e: Exception) {
            FileLog.e("Error loading color $colorString", e)
            return null
        }
    }

    @JvmStatic
    fun invalidateCache() {
        synchronized(tokenCache) { tokenCache.clear() }
        frameworkRolesTrusted = null
    }

    private fun resolveToken(token: String): Int? {
        synchronized(tokenCache) { tokenCache[token]?.let { return it } }
        val resolved = computeToken(token)
        if (resolved != null) {
            synchronized(tokenCache) { tokenCache[token] = resolved }
        }
        return resolved
    }

    private fun appContext(): Context? = ApplicationLoader.applicationContext

    private fun systemColor(name: String): Int? {
        if (!isSupported()) return null
        val context = appContext() ?: return null
        val id = context.resources.getIdentifier(name, "color", "android")
        return if (id == 0) null else context.getColor(id)
    }

    private fun paletteColor(palette: String, shade: Int): Int? {
        if (shade !in VALID_SHADES) return null
        val name = PALETTE_NAMES[palette] ?: return null
        return systemColor("system_${name}_$shade")
    }

    private fun computeToken(token: String): Int? {
        if (token.startsWith("monet_")) return resolveToken(token.substring(6))
        harmonizedColors[token]?.let { return harmonizeColor(it) }
        constantColors[token]?.let { return it }

        val paletteMatcher = PALETTE_TOKEN.matcher(token)
        if (paletteMatcher.matches()) {
            return paletteColor(paletteMatcher.group(1)!!, paletteMatcher.group(2)!!.toInt())
        }
        resourceColors[token]?.let { res -> return appContext()?.getColor(res) }

        avatarBaseColors[token]?.let { base ->
            val harmonized = harmonizeColor(base)
            return if (token.startsWith("monetAvatarNameDark")) softenColorForDarkText(harmonized) else harmonized
        }

        materialColors[token]?.let { color ->
            return if (token.startsWith("mRed") || token.startsWith("mGreen")) harmonizeColor(color) else color
        }

        resolveRole(token)?.let { return it }

        val lastUnderscore = token.lastIndexOf('_')
        if (lastUnderscore <= 0 || lastUnderscore >= token.length - 1) return null
        val prefix = token.substring(0, lastUnderscore)
        val suffix = token.substring(lastUnderscore + 1)
        if (!isDigitsOnly(suffix)) return null
        val number = suffix.toIntOrNull() ?: return null

        tonalPalettes[prefix]?.let { palette ->
            val shade = toneToShade[number] ?: return null
            return paletteColor(palette, shade)
        }

        paletteSeeds[prefix]?.let { seed ->
            if (number in 0..100) return getCustomPaletteColor(seed, number)
        }

        val base = resolveToken(prefix) ?: return null
        return darkenByPercent(base, number)
    }

    private fun resolveRole(token: String): Int? {
        val mode = when {
            token.endsWith("_light") -> "light"
            token.endsWith("_dark") -> "dark"
            else -> return fixedRoles[token]?.let { resolveRoleTone(it) }
        }
        val role = token.substring(0, token.length - mode.length - 1)
        val tone = (if (mode == "light") lightRoles[role] else darkRoles[role]) ?: return null
        resolveFrameworkRole(role, mode)?.let { return it }
        return resolveRoleTone(tone)
    }

    private fun frameworkRolesMatchPalettes(): Boolean {
        frameworkRolesTrusted?.let { return it }
        var trusted = true
        var checked = 0
        for (probe in ROLE_PROBES) {
            val descriptor = (if (probe[1] == "light") lightRoles[probe[0]] else darkRoles[probe[0]]) ?: continue
            val framework = readFrameworkRole(probe[0], probe[1])
            val computed = resolveRoleTone(descriptor)
            if (framework == null || computed == null) continue
            checked++
            if (channelDistance(framework, computed) > ROLE_PROBE_TOLERANCE) {
                trusted = false
                break
            }
        }
        if (checked == 0) trusted = false
        frameworkRolesTrusted = trusted
        return trusted
    }

    private fun resolveFrameworkRole(role: String, mode: String): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        if (!frameworkRolesMatchPalettes()) return null
        return readFrameworkRole(role, mode)
    }

    private fun readFrameworkRole(role: String, mode: String): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return try {
            val context = appContext() ?: return null
            val id = context.resources.getIdentifier("system_${role}_$mode", "color", "android")
            if (id == 0) null else context.getColor(id)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveRoleTone(descriptor: String): Int? {
        val separator = descriptor.indexOf(':')
        val palette = descriptor.substring(0, separator)
        val tone = descriptor.substring(separator + 1).toInt()

        toneToShade[tone]?.let { shade -> return paletteColor(palette, shade) }

        val key = paletteColor(palette, 600) ?: return null
        return setLuminance(key, tone.toDouble())
    }

    private fun setLuminance(color: Int, luminance: Double): Int {
        if (luminance < 0.0001 || luminance > 99.9999) {
            return com.google.android.material.color.utilities.ColorUtils.argbFromLstar(luminance)
        }
        val source = Hct.fromInt(color)
        return Hct.from(source.hue, source.chroma, luminance).toInt()
    }

    private fun getCustomPaletteColor(seed: Int, tone: Int): Int? {
        val accent = systemColor("system_accent1_500") ?: return null
        val source = Hct.fromInt(Blend.harmonize(seed, accent))
        val target = Hct.fromInt(accent)
        val matched = Hct.fromInt(Hct.from(source.hue, target.chroma * 0.9, source.tone).toInt())
        return Hct.from(matched.hue, matched.chroma, tone.toDouble()).toInt()
    }

    @JvmStatic
    fun harmonizeColor(@ColorInt baseColor: Int): Int {
        val accent = systemColor("system_accent1_600") ?: return baseColor
        return Blend.harmonize(baseColor, accent)
    }

    private fun softenColorForDarkText(color: Int): Int {
        val neutral = systemColor("system_neutral1_50") ?: return color
        return ColorUtils.blendARGB(color, neutral, DARK_NAME_SOFTEN_RATIO)
    }

    internal fun darkenByPercent(color: Int, percent: Int): Int {
        val normalized = percent.coerceIn(1, 100)
        if (normalized == 100) return color
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[2] = (hsl[2] * normalized / 100f).coerceIn(0f, 1f)
        return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), color ushr 24)
    }

    internal fun channelDistance(a: Int, b: Int): Int = max(
        max(
            abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
        ),
        abs((a and 0xFF) - (b and 0xFF))
    )

    internal fun isAccentToken(token: String): Boolean {
        var t = token
        if (t.startsWith("monet_")) t = t.substring(6)
        if (t.startsWith("on_")) t = t.substring(3)
        return t.startsWith("a1_") || t.startsWith("a2_") || t.startsWith("a3_") ||
                t.startsWith("primary") || t.startsWith("secondary") || t.startsWith("tertiary") ||
                t.startsWith("inverse_primary") || t.startsWith("surface_tint")
    }

    private fun isDigitsOnly(value: String): Boolean = value.isNotEmpty() && value.all { it.isDigit() }

    private fun isAccentPaletteNeutral(): Boolean = try {
        val accent = systemColor("system_accent1_500")
        accent != null && Hct.fromInt(accent).chroma < NEUTRAL_ACCENT_CHROMA_THRESHOLD
    } catch (_: Exception) {
        false
    }

    private fun makeChromaticLink(original: Int): Int {
        val tone = Hct.fromInt(original).tone
        val argb = Hct.from(FALLBACK_LINK_HUE, FALLBACK_LINK_CHROMA, tone).toInt()
        return ColorUtils.setAlphaComponent(argb, original ushr 24)
    }

    @JvmStatic
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    @JvmStatic
    @ColorInt
    fun getSystemAccentColor(index: Int, isDark: Boolean): Int {
        if (!isSupported() || index !in ACCENT_PREFIXES.indices) {
            return 0
        }
        val tone = if (isDark) 200 else 600
        return getColor(ACCENT_PREFIXES[index] + tone)
    }

    @JvmStatic
    @ColorInt
    fun getSecondaryContainerColor(isDark: Boolean): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return ApplicationLoader.applicationContext.getColor(
                if (isDark) android.R.color.system_secondary_container_dark else android.R.color.system_secondary_container_light
            )
        }
        return getColor(if (isDark) "a2_700" else "a2_100")
    }

    @JvmStatic
    @ColorInt
    fun getOnSecondaryContainerColor(isDark: Boolean): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return ApplicationLoader.applicationContext.getColor(
                if (isDark) android.R.color.system_on_secondary_container_dark else android.R.color.system_on_secondary_container_light
            )
        }
        return getColor(if (isDark) "a2_100" else "a2_900")
    }

    @JvmStatic
    @ColorInt
    fun harmonize(@ColorInt color: Int): Int {
        val contextColor = getHarmonizeContextColor()
        if (contextColor == 0) {
            return color
        }
        return MaterialColors.harmonize(color, contextColor)
    }

    @JvmStatic
    @ColorInt
    fun getHarmonizeContextColor(): Int {
        if (!isSupported()) {
            return 0
        }
        var color = harmonizeContextColor
        if (color == 0) {
            color = ApplicationLoader.applicationContext.getColor(android.R.color.system_accent1_600)
            harmonizeContextColor = color
        }
        return color
    }

    @JvmStatic
    fun registerReceiver(context: Context) {
        try {
            harmonizeContextColor = 0
            invalidateCache()
            overlayChangeReceiver.register(context)
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    @JvmStatic
    fun unregisterReceiver(context: Context) {
        try {
            overlayChangeReceiver.unregister(context)
        } catch (_: Exception) {
        }
    }

    /** Re-applies the active Monet theme if the system palette changed while the app was in background. */
    @JvmStatic
    fun refreshMonetThemeIfChanged() {
        if (!isSupported()) return
        val activeTheme = Theme.getActiveTheme()
        if (activeTheme == null || !activeTheme.isMonet) {
            lastMonetColor = 0
            return
        }
        val current = getColor("a1_600")
        if (lastMonetColor == 0) {
            lastMonetColor = current
            return
        }
        if (lastMonetColor == current) return

        invalidateCache()
        harmonizeContextColor = 0
        val isNight = Theme.isCurrentThemeNight()
        Theme.applyTheme(activeTheme, isNight)
        NotificationCenter.getGlobalInstance()
            .postNotificationName(NotificationCenter.needSetDayNightTheme, activeTheme, isNight, null, -1)
        lastMonetColor = current
    }

    private class OverlayChangeReceiver : BroadcastReceiver() {
        private var isRegistered = false

        fun register(context: Context) {
            if (isRegistered) return
            val packageFilter = IntentFilter(ACTION_OVERLAY_CHANGED)
            packageFilter.addDataScheme("package")
            packageFilter.addDataSchemeSpecificPart("android", PatternMatcher.PATTERN_LITERAL)
            context.registerReceiver(this, packageFilter)
            isRegistered = true
        }

        fun unregister(context: Context) {
            if (!isRegistered) return
            context.unregisterReceiver(this)
            isRegistered = false
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (ACTION_OVERLAY_CHANGED == intent.action) {
                harmonizeContextColor = 0
                lastMonetColor = 0
                invalidateCache()
                Theme.refreshMonetColors()
                if (Theme.isCurrentThemeMonet() || Theme.isCurrentAccentMonet()) {
                    Theme.applyTheme(Theme.getActiveTheme(), Theme.isCurrentThemeNight())
                }
            }
        }
    }
}
