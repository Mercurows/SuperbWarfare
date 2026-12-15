#version 330

layout(std140) uniform EffectView {
    vec4 CameraRight;
    vec4 CameraUp;
    vec4 Geometry;
};
#moj_import <lumenfx:material_view.glsl>
#moj_import <lumenfx:material_scene_color.glsl>
#moj_import <lumenfx:srgb.glsl>

in vec2 effectUV;
out vec4 fragColor;

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float r = length(p);
    // Derivatives keep the deflection radial under camera roll and UV flips.
    vec2 gradient = vec2(dFdx(r), dFdy(r));
    float fade = smoothstep(0.18, 0.28, r) * (1.0 - smoothstep(0.62, 1.0, r));
    if (fade <= 0.0) discard;

    vec2 radial = gradient / max(dot(gradient, gradient), 1e-6);
    vec2 offset = radial * (0.048 * fade / r) * vec2(Geometry.w, CameraUp.w);
    vec2 uv = lfx_scene_color_uv(lfx_scene_color_default_uv() + offset);
    vec3 color = lfx_material_scene_color(uv).rgb;
#if !LFX_LINEAR_TARGET
    color = linearToSrgb(color);
#endif
    fragColor = vec4(color, fade);
}
