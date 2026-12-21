package com.qaxlabs.openphotos.ui.theme

import androidx.compose.ui.graphics.Color

// ── Google Photos-Inspired Material 3 Palette ─────────────────────────────────
// Retains legacy token names (Void, Panel, Ink, Mist, Signal, Aurora, Ember)
// mapped to clean Google Photos dark/light tonal surfaces so all screens share
// a cohesive, familiar photo gallery aesthetic.

/** Dark canvas background (Google Material 3 dark surface). */
val Void = Color(0xFF131314)

/** Elevated tonal card / sheet surface. */
val Panel = Color(0xFF1E1F20)

/** Higher tonal container (chips, nav bar, search bar). */
val SurfaceContainerHigh = Color(0xFF282A2C)

/** Primary text / icons on dark. */
val Ink = Color(0xFFE3E3E3)

/** Secondary text, timestamps, captions on dark. */
val Mist = Color(0xFFC4C7C5)

/** Primary accent — Google Blue (dark mode). */
val Signal = Color(0xFFA8C7FA)

/** Secondary accent — Backed up / cloud synced (Google Green). */
val Aurora = Color(0xFF6DD58C)

/** Error / destructive — Google Red (dark mode). */
val Ember = Color(0xFFF2B8B5)

// ── Light mode equivalents (Google Photos Light) ──────────────────────────────
val Paper = Color(0xFFFFFFFF)
val PanelLight = Color(0xFFF0F4F9)
val SurfaceContainerHighLight = Color(0xFFE9EEF6)
val InkLight = Color(0xFF1F1F1F)
val MistLight = Color(0xFF444746)
val SignalLight = Color(0xFF0B57D0)
val AuroraLight = Color(0xFF146C2E)
val EmberLight = Color(0xFFB3261E)
