#version 330 core

#moj_import <superbwarfare:dynamic_light_block.glsl>

uniform sampler2D SceneColor;
uniform sampler2D SceneDepth;
uniform sampler2D WorldDepth;

in vec2 texCoord;
flat in vec4 positionRadius;
flat in vec4 directionStrength;
flat in vec4 colorShadow;
flat in vec4 coneMaskFlash;
flat in vec3 lightView;
flat in ivec2 vehicleRange;
out vec4 fragColor;

// Unpack the shared surface-light parameters.
#define TexelSize Frame.xy
#define LightPosition positionRadius.xyz
#define LightRadius positionRadius.w
#define LightDirection directionStrength.xyz
#define LightStrength directionStrength.w
#define LightColor colorShadow.rgb
#define LightShadow colorShadow.w
#define LightCone coneMaskFlash.xy
#define LightSelfMask coneMaskFlash.z
#define MuzzleFlash int(coneMaskFlash.w)

#moj_import <superbwarfare:dynamic_light_surface.glsl>

void main() {
    if (LightStrength <= 0.0 || LightRadius <= 0.0) discard;
    float depth = texture(WorldDepth, texCoord).r;
    if (depth >= 0.999999) discard;
    // Hand draws bind the final depth as WorldDepth and the pre-hand depth as SceneDepth.
    // World draws reverse those bindings. Use complementary masks at the same tolerance.
    bool hand = Frame.w > 0.5;
    bool pack = Frame.z != 0.0;
    if (hand) {
        if (depth + (pack ? 0.000001 : 0.0) >= texture(SceneDepth, texCoord).r) discard;
    } else if (pack && texture(SceneDepth, texCoord).r + 0.000001 < depth) discard;

    vec3 p = viewPosition(texCoord, depth);
    // Translucent world geometry written after depthtex2 can lie beyond the compressed hand frustum.
    if (hand && pack && !(p.z < 0.0)) discard;
    vec3 scene = texture(SceneColor, texCoord).rgb;
    vec3 light = surfaceLighting(p, lightView, scene, LightCone.y > LightCone.x);
    if (max(light.r, max(light.g, light.b)) <= 0.0) discard;
    fragColor = vec4(light * (vec3(1.0) - clamp(scene, vec3(0.0), vec3(1.0))), 0.0);
}
