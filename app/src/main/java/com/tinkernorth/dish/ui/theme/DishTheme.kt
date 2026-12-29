// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.
//
// DishTheme.kt. Generated from the Dish design tokens (tokens/src/dish.resolver.json). Do not edit by hand.
// Jetpack Compose theme for Dish on Android: Dish's roles fill Material 3's colour scheme, type roles
// fill Material's type scale (sp), shape roles fill Material's shapes. Wrap every screen in DishTheme { }.
// View screens read the same values from values/dish_tokens.xml until they move to Compose.
package com.tinkernorth.dish.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material.ripple.createRippleModifierNode
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Ground, container and low-power dim colour roles. */
@Immutable
data class DishSurfaceColors(
    val background: Color,
    val surface: Color,
    val surfaceDim: Color,
    val surfaceFloating: Color,
    val controlFill: Color,
    val dimBackground: Color,
    val dimText: Color,
    val dimCard: Color,
)

/** Foreground text, icon and disabled colour roles. */
@Immutable
data class DishContentColors(
    val onSurface: Color,
    val muted: Color,
    val mutedStrong: Color,
    val disabled: Color,
    val disabledFill: Color,
)

/** Signal accent and outline colour roles. */
@Immutable
data class DishSignalColors(
    val primary: Color,
    val primaryStrong: Color,
    val onPrimary: Color,
    val primaryFill: Color,
    val onPrimaryFill: Color,
    val outline: Color,
    val outlineStrong: Color,
    val outlineSubtle: Color,
)

/** Semantic status foreground and fill colour roles. */
@Immutable
data class DishStatusColors(
    val success: Color,
    val successFill: Color,
    val warning: Color,
    val warningFill: Color,
    val error: Color,
    val errorFill: Color,
)

/** Support, brand glyph, scrim, picture ground and state-wash colour roles. */
@Immutable
data class DishChromeColors(
    val pulse: Color,
    val pulseFill: Color,
    val brandGlyph: Color,
    val scrim: Color,
    val pictureGround: Color,
    val hoverWash: Color,
    val pressWash: Color,
)

/** On-screen gamepad component colour roles. */
@Immutable
data class DishGamepadColors(
    val padFaceGreen: Color,
    val padFaceRed: Color,
    val padFaceBlue: Color,
    val padFaceYellow: Color,
    val padFacePink: Color,
    val padThumb: Color,
    val padGlow: Color,
)

/** Touchpad, live-session pill, microphone chip, artwork legibility and touch cursor reticle component colour roles. */
@Immutable
data class DishComponentColors(
    val touchpadOutline: Color,
    val touchpadFinger: Color,
    val sessionPillFill: Color,
    val sessionPillText: Color,
    val micChipLive: Color,
    val artScrim: Color,
    val artOnScrim: Color,
    val touchCursorReticle: Color,
)

/** Telemetry HUD, Play Command Overlay scrims, summon handle, top artwork scrim and pad arrange scrim roles (D-105, D-107, D-108). */
@Immutable
data class DishPlayOverlayColors(
    val telemetryHudScrim: Color,
    val telemetryHudBorder: Color,
    val telemetryHudText: Color,
    val telemetryHudMuted: Color,
    val playOverlayScrim: Color,
    val playSummonHandle: Color,
    val artTopScrim: Color,
    val padArrangeScrim: Color,
)

/** Every Dish colour role, resolved for one theme. Read these, never palette steps. */
@Immutable
data class DishColors(
    val surfaces: DishSurfaceColors,
    val content: DishContentColors,
    val signal: DishSignalColors,
    val status: DishStatusColors,
    val chrome: DishChromeColors,
    val gamepad: DishGamepadColors,
    val components: DishComponentColors,
    val playOverlay: DishPlayOverlayColors,
) {
    val background: Color get() = surfaces.background
    val surface: Color get() = surfaces.surface
    val surfaceDim: Color get() = surfaces.surfaceDim
    val surfaceFloating: Color get() = surfaces.surfaceFloating
    val controlFill: Color get() = surfaces.controlFill
    val dimBackground: Color get() = surfaces.dimBackground
    val dimText: Color get() = surfaces.dimText
    val dimCard: Color get() = surfaces.dimCard
    val onSurface: Color get() = content.onSurface
    val muted: Color get() = content.muted
    val mutedStrong: Color get() = content.mutedStrong
    val disabled: Color get() = content.disabled
    val disabledFill: Color get() = content.disabledFill
    val primary: Color get() = signal.primary
    val primaryStrong: Color get() = signal.primaryStrong
    val onPrimary: Color get() = signal.onPrimary
    val primaryFill: Color get() = signal.primaryFill
    val onPrimaryFill: Color get() = signal.onPrimaryFill
    val outline: Color get() = signal.outline
    val outlineStrong: Color get() = signal.outlineStrong
    val outlineSubtle: Color get() = signal.outlineSubtle
    val success: Color get() = status.success
    val successFill: Color get() = status.successFill
    val warning: Color get() = status.warning
    val warningFill: Color get() = status.warningFill
    val error: Color get() = status.error
    val errorFill: Color get() = status.errorFill
    val pulse: Color get() = chrome.pulse
    val pulseFill: Color get() = chrome.pulseFill
    val brandGlyph: Color get() = chrome.brandGlyph
    val scrim: Color get() = chrome.scrim
    val pictureGround: Color get() = chrome.pictureGround
    val hoverWash: Color get() = chrome.hoverWash
    val pressWash: Color get() = chrome.pressWash
    val padFaceGreen: Color get() = gamepad.padFaceGreen
    val padFaceRed: Color get() = gamepad.padFaceRed
    val padFaceBlue: Color get() = gamepad.padFaceBlue
    val padFaceYellow: Color get() = gamepad.padFaceYellow
    val padFacePink: Color get() = gamepad.padFacePink
    val padThumb: Color get() = gamepad.padThumb
    val padGlow: Color get() = gamepad.padGlow
    val touchpadOutline: Color get() = components.touchpadOutline
    val touchpadFinger: Color get() = components.touchpadFinger
    val sessionPillFill: Color get() = components.sessionPillFill
    val sessionPillText: Color get() = components.sessionPillText
    val micChipLive: Color get() = components.micChipLive
    val artScrim: Color get() = components.artScrim
    val artOnScrim: Color get() = components.artOnScrim
    val touchCursorReticle: Color get() = components.touchCursorReticle
    val telemetryHudScrim: Color get() = playOverlay.telemetryHudScrim
    val telemetryHudBorder: Color get() = playOverlay.telemetryHudBorder
    val telemetryHudText: Color get() = playOverlay.telemetryHudText
    val telemetryHudMuted: Color get() = playOverlay.telemetryHudMuted
    val playOverlayScrim: Color get() = playOverlay.playOverlayScrim
    val playSummonHandle: Color get() = playOverlay.playSummonHandle
    val artTopScrim: Color get() = playOverlay.artTopScrim
    val padArrangeScrim: Color get() = playOverlay.padArrangeScrim
}

val DishDarkColors =
    DishColors(
        surfaces =
            DishSurfaceColors(
                background = Color(0xFF060818),
                surface = Color(0xFF0C1027),
                surfaceDim = Color(0xFF131A3A),
                surfaceFloating = Color(0xFF131A3A),
                controlFill = Color(0xFF33384E),
                dimBackground = Color(0xFF000000),
                dimText = Color(0xFF8F8A80),
                dimCard = Color(0xFF0A0E1C),
            ),
        content =
            DishContentColors(
                onSurface = Color(0xFFE6ECFF),
                muted = Color(0xFF93A0C8),
                mutedStrong = Color(0xFFA4AFD3),
                disabled = Color(0xFF6C7799),
                disabledFill = Color(0x1FE6ECFF),
            ),
        signal =
            DishSignalColors(
                primary = Color(0xFF4FE3FF),
                primaryStrong = Color(0xFF2C93AD),
                onPrimary = Color(0xFF060818),
                primaryFill = Color(0x244FE3FF),
                onPrimaryFill = Color(0xFF4FE3FF),
                outline = Color(0x2E4FE3FF),
                outlineStrong = Color(0xFF6C7799),
                outlineSubtle = Color(0x1F4FE3FF),
            ),
        status =
            DishStatusColors(
                success = Color(0xFF22C55E),
                successFill = Color(0x2922C55E),
                warning = Color(0xFFF59E0B),
                warningFill = Color(0x29F59E0B),
                error = Color(0xFFFF6B5C),
                errorFill = Color(0x29FF6B5C),
            ),
        chrome =
            DishChromeColors(
                pulse = Color(0xFFFF6FB5),
                pulseFill = Color(0x1FFF6FB5),
                brandGlyph = Color(0xFF8FCFE3),
                scrim = Color(0xCC060818),
                pictureGround = Color(0xFF000000),
                hoverWash = Color(0x14E6ECFF),
                pressWash = Color(0x1FE6ECFF),
            ),
        gamepad =
            DishGamepadColors(
                padFaceGreen = Color(0xFF7DB82A),
                padFaceRed = Color(0xFFE8492F),
                padFaceBlue = Color(0xFF1E9BEA),
                padFaceYellow = Color(0xFFF5A623),
                padFacePink = Color(0xFFE86AA8),
                padThumb = Color(0xFF283160),
                padGlow = Color(0x474FE3FF),
            ),
        components =
            DishComponentColors(
                touchpadOutline = Color(0xB24FE3FF),
                touchpadFinger = Color(0xDB4FE3FF),
                sessionPillFill = Color(0x2922C55E),
                sessionPillText = Color(0xFFE6ECFF),
                micChipLive = Color(0xFFFF6B5C),
                artScrim = Color(0xCC060818),
                artOnScrim = Color(0xFFE6ECFF),
                touchCursorReticle = Color(0xFF4FE3FF),
            ),
        playOverlay =
            DishPlayOverlayColors(
                telemetryHudScrim = Color(0xEB060818),
                telemetryHudBorder = Color(0xFF6C7799),
                telemetryHudText = Color(0xFFE6ECFF),
                telemetryHudMuted = Color(0xFF93A0C8),
                playOverlayScrim = Color(0xAD000000),
                playSummonHandle = Color(0x47FFFFFF),
                artTopScrim = Color(0xA6060818),
                padArrangeScrim = Color(0x2E000000),
            ),
    )

val DishLightColors =
    DishColors(
        surfaces =
            DishSurfaceColors(
                background = Color(0xFFF2F4F8),
                surface = Color(0xFFFFFFFF),
                surfaceDim = Color(0xFFE7ECF6),
                surfaceFloating = Color(0xFFFFFFFF),
                controlFill = Color(0xFFE7ECF6),
                dimBackground = Color(0xFF000000),
                dimText = Color(0xFF8F8A80),
                dimCard = Color(0xFF0A0E1C),
            ),
        content =
            DishContentColors(
                onSurface = Color(0xFF0C1430),
                muted = Color(0xFF5A6680),
                mutedStrong = Color(0xFF4B566E),
                disabled = Color(0xFF8A93A6),
                disabledFill = Color(0x1F0C1430),
            ),
        signal =
            DishSignalColors(
                primary = Color(0xFF0D748E),
                primaryStrong = Color(0xFF0A5E73),
                onPrimary = Color(0xFFFFFFFF),
                primaryFill = Color(0x240D748E),
                onPrimaryFill = Color(0xFF0A5E73),
                outline = Color(0x330D748E),
                outlineStrong = Color(0xFF7E889D),
                outlineSubtle = Color(0x1F0D748E),
            ),
        status =
            DishStatusColors(
                success = Color(0xFF197B39),
                successFill = Color(0x29197B39),
                warning = Color(0xFF916019),
                warningFill = Color(0x29916019),
                error = Color(0xFFC0392B),
                errorFill = Color(0x29C0392B),
            ),
        chrome =
            DishChromeColors(
                pulse = Color(0xFFB83B77),
                pulseFill = Color(0x1FB83B77),
                brandGlyph = Color(0xFF2F7E96),
                scrim = Color(0x8F060818),
                pictureGround = Color(0xFF000000),
                hoverWash = Color(0x140C1430),
                pressWash = Color(0x1F0C1430),
            ),
        gamepad =
            DishGamepadColors(
                padFaceGreen = Color(0xFF7DB82A),
                padFaceRed = Color(0xFFE8492F),
                padFaceBlue = Color(0xFF1E9BEA),
                padFaceYellow = Color(0xFFF5A623),
                padFacePink = Color(0xFFE86AA8),
                padThumb = Color(0xFF283160),
                padGlow = Color(0x474FE3FF),
            ),
        components =
            DishComponentColors(
                touchpadOutline = Color(0xB20D748E),
                touchpadFinger = Color(0xDB0D748E),
                sessionPillFill = Color(0x29197B39),
                sessionPillText = Color(0xFF0C1430),
                micChipLive = Color(0xFF9C271B),
                artScrim = Color(0xCC060818),
                artOnScrim = Color(0xFFE6ECFF),
                touchCursorReticle = Color(0xFF4FE3FF),
            ),
        playOverlay =
            DishPlayOverlayColors(
                telemetryHudScrim = Color(0xEB060818),
                telemetryHudBorder = Color(0xFF6C7799),
                telemetryHudText = Color(0xFFE6ECFF),
                telemetryHudMuted = Color(0xFF93A0C8),
                playOverlayScrim = Color(0xAD000000),
                playSummonHandle = Color(0x47FFFFFF),
                artTopScrim = Color(0xA6060818),
                padArrangeScrim = Color(0x2E000000),
            ),
    )

private val DarkScheme: ColorScheme =
    darkColorScheme(
        primary = DishDarkColors.primary,
        onPrimary = DishDarkColors.onPrimary,
        primaryContainer = DishDarkColors.primaryFill,
        onPrimaryContainer = DishDarkColors.onPrimaryFill,
        secondary = DishDarkColors.primaryStrong,
        onSecondary = DishDarkColors.onPrimary,
        secondaryContainer = DishDarkColors.primaryFill,
        onSecondaryContainer = DishDarkColors.onPrimaryFill,
        tertiary = DishDarkColors.primary,
        onTertiary = DishDarkColors.onPrimary,
        background = DishDarkColors.background,
        onBackground = DishDarkColors.onSurface,
        surface = DishDarkColors.surface,
        onSurface = DishDarkColors.onSurface,
        surfaceVariant = DishDarkColors.surfaceDim,
        onSurfaceVariant = DishDarkColors.muted,
        surfaceContainerLowest = DishDarkColors.background,
        surfaceContainerLow = DishDarkColors.surface,
        surfaceContainer = DishDarkColors.surface,
        surfaceContainerHigh = DishDarkColors.surfaceDim,
        surfaceContainerHighest = DishDarkColors.surfaceDim,
        surfaceDim = DishDarkColors.surfaceDim,
        outline = DishDarkColors.outlineStrong,
        outlineVariant = DishDarkColors.outline,
        error = DishDarkColors.error,
        onError = DishDarkColors.onPrimary,
        scrim = DishDarkColors.scrim,
    )

private val LightScheme: ColorScheme =
    lightColorScheme(
        primary = DishLightColors.primary,
        onPrimary = DishLightColors.onPrimary,
        primaryContainer = DishLightColors.primaryFill,
        onPrimaryContainer = DishLightColors.onPrimaryFill,
        secondary = DishLightColors.primaryStrong,
        onSecondary = DishLightColors.onPrimary,
        secondaryContainer = DishLightColors.primaryFill,
        onSecondaryContainer = DishLightColors.onPrimaryFill,
        tertiary = DishLightColors.primary,
        onTertiary = DishLightColors.onPrimary,
        background = DishLightColors.background,
        onBackground = DishLightColors.onSurface,
        surface = DishLightColors.surface,
        onSurface = DishLightColors.onSurface,
        surfaceVariant = DishLightColors.surfaceDim,
        onSurfaceVariant = DishLightColors.muted,
        surfaceContainerLowest = DishLightColors.background,
        surfaceContainerLow = DishLightColors.surface,
        surfaceContainer = DishLightColors.surface,
        surfaceContainerHigh = DishLightColors.surfaceDim,
        surfaceContainerHighest = DishLightColors.surfaceDim,
        surfaceDim = DishLightColors.surfaceDim,
        outline = DishLightColors.outlineStrong,
        outlineVariant = DishLightColors.outline,
        error = DishLightColors.error,
        onError = DishLightColors.onPrimary,
        scrim = DishLightColors.scrim,
    )

/** Theme-invariant translucent mobile gamepad and mouse overlay colours over live video (D-107). */
object DishPadOverlayColors {
    val fill = Color(0x52060818)
    val stroke = Color(0xC7E6ECFF)
    val halo = Color(0x80000000)
    val activeFill = Color(0x664FE3FF)
}

/** Theme-invariant dark-cinema Play Pill and live overlay chrome colour roles (D-110). */
@Immutable
data class DishPlayPillColors(
    val surface: Color,
    val text: Color,
    val muted: Color,
    val success: Color,
    val disabled: Color,
    val keySurface: Color,
    val border: Color,
)

val DishPlayPill =
    DishPlayPillColors(
        surface = Color(0xEB0C1027),
        text = Color(0xFFE6ECFF),
        muted = Color(0xFF93A0C8),
        success = Color(0xFF4ADE80),
        disabled = Color(0xFF6C7799),
        keySurface = Color(0xFF242B3D),
        border = Color(0xFF6C7799),
    )

/** Theme-invariant QR code quiet-zone backing and module ink for camera scannability in all themes (D-114). */
object DishQrColors {
    val quietZone = Color(0xFFFFFFFF)
    val module = Color(0xFF000000)
}

/** A deterministic dark-cinema fallback art gradient stop pair (D-104, D-108). */
@Immutable
data class DishFallbackStop(
    val start: Color,
    val end: Color,
)

/** 8 deterministic dark-cinema fallback art stops indexed by unsigned 64-bit FNV-1a(asciiLower(appId)) & 7. */
object DishFallbackPalette {
    val stops: List<DishFallbackStop> =
        listOf(
            DishFallbackStop(start = Color(0xFF141B3A), end = Color(0xFF0A0E22)),
            DishFallbackStop(start = Color(0xFF0F2933), end = Color(0xFF08161E)),
            DishFallbackStop(start = Color(0xFF261738), end = Color(0xFF120B1F)),
            DishFallbackStop(start = Color(0xFF162442), end = Color(0xFF0B1224)),
            DishFallbackStop(start = Color(0xFF301E16), end = Color(0xFF170E0B)),
            DishFallbackStop(start = Color(0xFF122B22), end = Color(0xFF091712)),
            DishFallbackStop(start = Color(0xFF331622), end = Color(0xFF180A11)),
            DishFallbackStop(start = Color(0xFF1E2538), end = Color(0xFF0F131F)),
        )
}

/** Dish's ten type roles in sp. Material's slots below point at them; mono roles have no Material slot. */
object DishType {
    val display =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W600,
            fontSize = 28.sp,
            lineHeight = 36.sp,
        )
    val title =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W600,
            fontSize = 22.sp,
            lineHeight = 28.sp,
        )
    val heading =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W500,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            letterSpacing = 0.15.sp,
        )
    val body =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W400,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            letterSpacing = 0.5.sp,
        )
    val detail =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W400,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.25.sp,
        )
    val detailTabular = detail.dishTabular()
    val buttonLabel =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W500,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.1.sp,
        )
    val caption =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.W400,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.4.sp,
        )
    val eyebrow =
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.W600,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            letterSpacing = 1.5.sp,
            fontFeatureSettings = "tnum",
        )
    val mono =
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.W400,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontFeatureSettings = "tnum",
        )
    val monoDetail =
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.W400,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontFeatureSettings = "tnum",
        )
    val numeric =
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.W600,
            fontSize = 24.sp,
            lineHeight = 32.sp,
            fontFeatureSettings = "tnum",
        )
}

/** Returns this [TextStyle] with tabular figures so changing numbers keep one width (D-38). */
fun TextStyle.dishTabular(): TextStyle = copy(fontFeatureSettings = "tnum")

// titleSmall, labelMedium and labelLarge stay Material's own (D-22): status words, fact labels and buttons, 500.
val DishTypography =
    Typography(
        headlineMedium = DishType.display,
        headlineSmall = DishType.numeric,
        titleLarge = DishType.title,
        titleMedium = DishType.heading,
        bodyLarge = DishType.body,
        bodyMedium = DishType.detail,
        bodySmall = DishType.caption,
        labelSmall = DishType.eyebrow,
    )

/** Material's shapes from Dish's shape roles. extraLarge stays Material's own: sheets keep theirs. */
val DishShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
    )

object DishShape {
    val chip = RoundedCornerShape(6.dp)
    val control = RoundedCornerShape(10.dp)
    val card = RoundedCornerShape(12.dp)
    val large = RoundedCornerShape(16.dp)
    val tile = RoundedCornerShape(10.dp)
    val dialog = RoundedCornerShape(10.dp)
    val floating = RoundedCornerShape(24.dp)
    val pill = RoundedCornerShape(percent = 50)
    val bar = RoundedCornerShape(2.dp)
}

/** The spacing ladder (sN = N x 2) and the semantic steps components read. */
object DishSpace {
    val s0 = 0.dp
    val s1 = 2.dp
    val s2 = 4.dp
    val s3 = 6.dp
    val s4 = 8.dp
    val s5 = 10.dp
    val s6 = 12.dp
    val s8 = 16.dp
    val s10 = 20.dp
    val s12 = 24.dp
    val s16 = 32.dp
    val s20 = 40.dp
    val s24 = 48.dp
    val pageInset = 16.dp
    val cardInset = 16.dp
    val cardInsetDense = 12.dp
    val cardGap = 12.dp
    val sectionGap = 24.dp
    val rowGap = 4.dp
    val clusterGap = 8.dp
    val pageInsetMedium = 24.dp
    val target = 48.dp
    val statusDot = 8.dp
}

/** Component and icon sizes in dp. */
object DishSize {
    val target = 48.dp
    val tvFocusRing = 3.dp
    val handheldNavBar = 48.dp
    val handheldPromptBar = 36.dp
    val statusDot = 8.dp
    val glyphSm = 16.dp
    val glyphMd = 20.dp
    val glyphLg = 28.dp
    val glyphXl = 40.dp
}

/** Window size classes, adaptive layout caps and desktop window bounds in dp. */
object DishLayout {
    val windowMedium = 600.dp
    val windowExpanded = 840.dp
    val windowLarge = 1200.dp
    val windowXlarge = 1600.dp
    val windowHeightCompact = 480.dp
    val windowHeightMedium = 900.dp
    val cardMinWidth = 328.dp
    val contentMaxReading = 680.dp
    val contentMaxGrid = 1440.dp
    val sheetMaxWidth = 560.dp
    val windowMinWidth = 640.dp
    val windowMinHeight = 560.dp
    val windowDefaultWidth = 1040.dp
    val windowDefaultHeight = 660.dp
    val desktopCardWidth = 340.dp
    val setupColumn = 600.dp
    val floatingBarMaxWidth = 520.dp
    val tvSafeXApple = 90.dp
    val tvSafeYApple = 60.dp
    val tvSafeXAndroid = 48.dp
    val tvSafeYAndroid = 27.dp
    val tvDrawerWidth = 380.dp
    val handheldDrawerWidth = 340.dp
    val desktopInspectorWidth = 340.dp
    val posterCardMinWidth = 156.dp
    val tvHaloGutterAndroid = 16.dp
    val tvHaloGutterApple = 24.dp
    val tvPosterCardWidthAndroid = 140.dp
    val tvLauncherCardWidthAndroid = 224.dp
    val tvHeroCardMinWidth = 280.dp
    val touchEdgeSafeInset = 24.dp
    val touchExclusionMaxHeight = 200.dp
}

/** State-layer and disabled opacities. */
object DishOpacity {
    const val HOVER = 0.08f
    const val PRESSED = 0.12f
    const val DRAGGED = 0.16f
    const val DISABLED = 0.38f
    const val TOUCH_OVERLAY_DEFAULT = 0.4f
    const val TOUCH_OVERLAY_ACTIVE = 0.75f
    const val TOUCH_PILL_IDLE = 0.24f
}

/** Motion durations, easings and press scale. */
object DishMotion {
    const val INSTANT_MILLIS = 80
    const val FAST_MILLIS = 120
    const val NORMAL_MILLIS = 250
    const val PULSE_MILLIS = 750
    const val BUSY_MILLIS = 1200
    const val TOAST_MILLIS = 4000
    const val PRESS_SCALE = 0.97f
    const val TV_FOCUS_SCALE = 1.07f
    const val HANDHELD_FOCUS_SCALE = 1.04f
    val standard = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val decelerate = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
    val accelerate = CubicBezierEasing(0.3f, 0.0f, 1.0f, 1.0f)
    val linear = CubicBezierEasing(0.0f, 0.0f, 1.0f, 1.0f)
}

/** A shadow for one theme (D-39): its colour, offset, blur and spread. View screens keep Material's elevation. */
@Immutable
data class DishShadow(
    val color: Color,
    val offsetX: Dp,
    val offsetY: Dp,
    val blur: Dp,
    val spread: Dp,
)

object DishShadows {
    val floatingDark =
        DishShadow(
            color = Color(0x52000000),
            offsetX = 0.dp,
            offsetY = 6.dp,
            blur = 16.dp,
            spread = 0.dp,
        )
    val floatingLight =
        DishShadow(
            color = Color(0x290C1430),
            offsetX = 0.dp,
            offsetY = 6.dp,
            blur = 16.dp,
            spread = 0.dp,
        )
    val overlayDark =
        DishShadow(
            color = Color(0x73000000),
            offsetX = 0.dp,
            offsetY = 12.dp,
            blur = 32.dp,
            spread = 0.dp,
        )
    val overlayLight =
        DishShadow(
            color = Color(0x330C1430),
            offsetX = 0.dp,
            offsetY = 12.dp,
            blur = 32.dp,
            spread = 0.dp,
        )
}

/** Resolves the theme-appropriate floating elevation shadow token for [colors]. */
fun dishFloatingShadow(colors: DishColors): DishShadow =
    if (colors == DishLightColors) DishShadows.floatingLight else DishShadows.floatingDark

/** Resolves the theme-appropriate overlay elevation shadow token for [colors]. */
fun dishOverlayShadow(colors: DishColors): DishShadow = if (colors == DishLightColors) DishShadows.overlayLight else DishShadows.overlayDark

val LocalDishColors = staticCompositionLocalOf { DishDarkColors }

private val DishRippleAlpha =
    RippleAlpha(
        draggedAlpha = DishOpacity.DRAGGED,
        focusedAlpha = DishOpacity.PRESSED,
        hoveredAlpha = DishOpacity.HOVER,
        pressedAlpha = DishOpacity.PRESSED,
    )

// Material3 1.5 deprecated RippleConfiguration(rippleAlpha=); DishSurfaceRipple wires DishRippleAlpha via LocalIndication.
private val DishRippleConfig = RippleConfiguration(color = Color.Unspecified)

/**
 * Custom [IndicationNodeFactory] backed directly by [createRippleModifierNode] and Dish's
 * press-wash opacity tokens. When [color] is [Color.Unspecified], resolves [LocalDishColors]'s
 * `onSurface` dynamically at draw time without recomposing on theme changes.
 */
@Immutable
class DishRippleNodeFactory(
    val color: Color = Color.Unspecified,
    val bounded: Boolean = true,
    val radius: Dp = Dp.Unspecified,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        DishRippleDelegatingNode(
            interactionSource = interactionSource,
            bounded = bounded,
            radius = radius,
            explicitColor = color,
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DishRippleNodeFactory) return false
        return color == other.color && bounded == other.bounded && radius == other.radius
    }

    override fun hashCode(): Int {
        var result = color.hashCode()
        result = 31 * result + bounded.hashCode()
        result = 31 * result + radius.hashCode()
        return result
    }
}

/** Explicit colour ripple factory for filled/tonal/text controls so ripples match foreground ink. */
typealias DishColorRipple = DishRippleNodeFactory

/** Default theme-aware surface ripple provided through [LocalIndication]. */
val DishSurfaceRipple: IndicationNodeFactory = DishRippleNodeFactory()

private class DishRippleDelegatingNode(
    private val interactionSource: InteractionSource,
    private val bounded: Boolean,
    private val radius: Dp,
    private val explicitColor: Color,
) : DelegatingNode(),
    CompositionLocalConsumerModifierNode {
    private var delegatedRipple: DelegatableNode? = null

    override fun onAttach() {
        if (delegatedRipple == null) {
            delegatedRipple =
                delegate(
                    createRippleModifierNode(
                        interactionSource = interactionSource,
                        bounded = bounded,
                        radius = radius,
                        color = DishRippleColorProducer(explicitColor, ::resolveSurfaceColor),
                        rippleAlpha = ::dishRippleAlpha,
                    ),
                )
        }
    }

    private fun resolveSurfaceColor(): Color = currentValueOf(LocalDishColors).onSurface
}

private class DishRippleColorProducer(
    private val explicitColor: Color,
    private val fallback: () -> Color,
) : ColorProducer {
    override fun invoke(): Color = if (explicitColor.isSpecified) explicitColor else fallback()
}

private fun dishRippleAlpha(): RippleAlpha = DishRippleAlpha

/** Dish's theme. Dynamic colour stays off: Dish is brand-led. Read roles with DishTheme.colors. */
@Composable
fun DishTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DishDarkColors else DishLightColors
    CompositionLocalProvider(LocalDishColors provides colors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = DishTypography,
            shapes = DishShapes,
        ) {
            CompositionLocalProvider(
                LocalIndication provides DishSurfaceRipple,
                LocalRippleConfiguration provides DishRippleConfig,
                content = content,
            )
        }
    }
}

object DishTheme {
    val colors: DishColors
        @Composable
        @ReadOnlyComposable
        get() = LocalDishColors.current
}
