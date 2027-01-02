package com.atsuishio.superbwarfare.script

import net.minecraft.resources.ResourceLocation
import net.minecraftforge.fml.ModList
import java.nio.file.Files

/**
 * Render callbacks receive live Java objects. Only installed mods may supply their code.
 * Resource packs can select a script, but must never supply or override its bytes.
 */
internal enum class RenderScriptSource(directory: String) {
    VEHICLE("vehicles"),
    GUN("guns");

    private val pathPattern = Regex("scripts/$directory/(?:[a-z0-9_-]+/)*[a-z0-9_-][a-z0-9_.-]*\\.js")

    fun read(id: ResourceLocation): String? {
        if (!pathPattern.matches(id.path)) return null
        val owner = ModList.get().getModFileById(id.namespace) ?: return null
        val file = owner.file.findResource("assets", id.namespace, id.path)
        return if (Files.isRegularFile(file)) Files.readString(file).trim() else null
    }
}
