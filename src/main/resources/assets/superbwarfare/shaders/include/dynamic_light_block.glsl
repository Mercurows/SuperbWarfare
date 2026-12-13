// std140: 272-byte header, 64 x 96-byte lights, 192 x 48-byte vehicle boxes.
struct Light {
    vec4 positionRadius;
    vec4 directionStrength;
    vec4 colorShadow;
    vec4 coneMaskFlash;
    vec4 bounds;
    vec4 vehicleRange;
};

layout(std140) uniform DynamicLights {
    mat4 InverseProjection;
    mat4 InverseView;
    mat4 Projection;
    mat4 View;
    vec4 Frame;
    Light lights[64];
    vec4 VehicleRows[576];
};
