package com.multichat.deck.ui.theme

import androidx.compose.ui.graphics.Color

val EmeraldPrimary = Color(0xFF10B981)
val EmeraldDark = Color(0xFF059669)
val EmeraldContainerDark = Color(0xFF064E3B)
val EmeraldContainerLight = Color(0xFFD1FAE5)

val CyanBusiness = Color(0xFF0EA5E9)
val WhatsAppBlueTick = Color(0xFF34B7F1)
val CyanContainerDark = Color(0xFF0C4A6E)
val CyanContainerLight = Color(0xFFE0F2FE)

val AmberNeedsReply = Color(0xFFF59E0B)
val AmberContainerDark = Color(0xFF451A03)
val AmberContainerLight = Color(0xFFFEF3C7)

val SlateBackgroundDark = Color(0xFF0B111A)
val SlateSurfaceDark = Color(0xFF131C2A)
val SlateSurfaceElevatedDark = Color(0xFF1A2538)
val SlateOutlineDark = Color(0xFF283548)

val AmoledBackground = Color(0xFF000000)
val AmoledSurface = Color(0xFF090D12)
val AmoledSurfaceElevated = Color(0xFF121821)
val AmoledOutline = Color(0xFF1E293B)

val LightBackground = Color(0xFFF4F7FA)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceElevated = Color(0xFFEBF0F6)
val LightOutline = Color(0xFFD0D9E4)

val CardLabelColors = listOf(
    Color(0xFF10B981), // Emerald
    Color(0xFF0EA5E9), // Sky
    Color(0xFFF59E0B), // Amber
    Color(0xFFEC4899), // Rose
    Color(0xFF8B5CF6), // Violet
    Color(0xFFEF4444)  // Coral
)

val GroupSenderPalette = listOf(
    Color(0xFF34D399),
    Color(0xFF38BDF8),
    Color(0xFFFBBF24),
    Color(0xFFF472B6),
    Color(0xFFA78BFA),
    Color(0xFFFB7185),
    Color(0xFF2DD4BF),
    Color(0xFFFB923C)
)

fun senderColorFor(senderJid: String): Color {
    val idx = (senderJid.hashCode().let { if (it < 0) -it else it }) % GroupSenderPalette.size
    return GroupSenderPalette[idx]
}
