package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.sighs.apricityui.init.Document

private const val VANILLA_FONT_CLASS = "force-vanilla-font"

fun Document.applyFontConfig() {
    val classes = body?.classList ?: return
    val enabled = DisplayConfig.FORCE_VANILLA_FONT.get()
    if (classes.contains(VANILLA_FONT_CLASS) != enabled) {
        classes.toggle(VANILLA_FONT_CLASS, enabled)
    }
}

fun guiFontFamily(customFamily: String): String =
    if (DisplayConfig.FORCE_VANILLA_FONT.get()) "Minecraft" else customFamily
