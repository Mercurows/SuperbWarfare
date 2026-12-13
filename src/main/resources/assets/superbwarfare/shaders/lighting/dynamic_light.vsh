#version 330 core

#moj_import <superbwarfare:dynamic_light_block.glsl>

out vec2 texCoord;
flat out vec4 positionRadius;
flat out vec4 directionStrength;
flat out vec4 colorShadow;
flat out vec4 coneMaskFlash;
flat out vec3 lightView;
flat out ivec2 vehicleRange;

const vec2 corners[6] = vec2[6](
    vec2(0, 0), vec2(1, 0), vec2(1, 1),
    vec2(0, 0), vec2(1, 1), vec2(0, 1)
);

void main() {
    Light light = lights[gl_InstanceID];
    vec2 ndc = mix(light.bounds.xy, light.bounds.zw, corners[gl_VertexID]);
    gl_Position = vec4(ndc, 0.0, 1.0);
    texCoord = ndc * 0.5 + 0.5;

    // Fetch instance data and transform the emitter here, not per covered pixel.
    vehicleRange = ivec2(light.vehicleRange.xy);
    positionRadius = light.positionRadius;
    directionStrength = light.directionStrength;
    colorShadow = light.colorShadow;
    coneMaskFlash = light.coneMaskFlash;
    lightView = (View * vec4(positionRadius.xyz, 1.0)).xyz;
}
