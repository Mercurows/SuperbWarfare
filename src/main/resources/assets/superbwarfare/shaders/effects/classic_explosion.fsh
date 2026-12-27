#version 330

uniform sampler2D ParticleSheet;
uniform sampler2D FrameBounds;
uniform sampler2D SceneDepthSampler;
flat in int particleFrame;
flat in vec4 particleTint;
in vec2 particleUV;

// The atlas is stitched by Minecraft, so the UVs can change on every reload.
vec2 atlasCorner(int row) {
    vec4 bytes = round(texelFetch(FrameBounds, ivec2(particleFrame, row), 0) * 255.0);
    return (bytes.xz + 256.0 * bytes.yw) / 65535.0;
}

out vec4 fragColor;
void main() {
    if (texelFetch(SceneDepthSampler, ivec2(gl_FragCoord.xy), 0).r <= gl_FragCoord.z) discard;
    vec2 extent = vec2(textureSize(ParticleSheet, 0));
    vec2 lo = round(atlasCorner(0) * extent);
    vec2 hi = round(atlasCorner(1) * extent);
    ivec2 pixel = ivec2(clamp(floor(mix(lo, hi, particleUV)), lo, hi - 1.0));
    vec4 color = texelFetch(ParticleSheet, pixel, 0) * particleTint;
    // CustomFlare uses the soft translucent pass. Other sprites use vanilla's cutoff.
    if (color.a < (particleFrame < 12 ? .003 : .1)) discard;
    fragColor = vec4(color.rgb * color.a, color.a);
}
