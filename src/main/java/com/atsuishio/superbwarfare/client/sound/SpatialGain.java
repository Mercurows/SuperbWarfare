package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.sound.SpatialAcoustics;
import net.minecraft.client.resources.sounds.SoundInstance;

/** Only spatial channels normalize their gain before entering vanilla's clamped category mixer. */
public interface SpatialGain {
    static float restore(SoundInstance sound, float mixed) {
        return sound instanceof SpatialGain ? mixed * SpatialAcoustics.MAX_GAIN : mixed;
    }
}
