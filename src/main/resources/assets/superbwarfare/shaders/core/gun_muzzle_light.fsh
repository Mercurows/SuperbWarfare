#version 150

uniform sampler2D SceneColor;
uniform sampler2D SceneDepth;
uniform sampler2D WorldDepth;
uniform mat4 InverseProjection;
uniform mat4 Projection;
uniform mat4 View;
uniform vec2 TexelSize;
uniform int ShaderPackMode;
uniform int Pass;
uniform vec3 LightPosition;
uniform vec3 LightDirection;
uniform float LightRadius;
uniform float LightStrength;
uniform vec2 LightCone;
uniform vec3 LightColor;
// x = 近端光柱的长度，y = 方块遮挡过渡后的灯头可见度。
uniform vec2 FlashlightEffect;
in vec2 texCoord;
out vec4 fragColor;

vec3 viewPosition(vec2 uv, float depth) {
    vec4 p = InverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

// 先求视线在有限光锥内的区间，再在有效区间内采样。远处较窄的光束也不会漏采。
vec2 beamInterval(vec3 ray, vec3 lightView, vec3 lightAxis, float sceneDistance) {
    vec3 offset = -lightView;
    float axisAtCamera = dot(offset, lightAxis);
    float axisSlope = dot(ray, lightAxis);
    vec2 interval = vec2(0.0, sceneDistance);
    if (abs(axisSlope) < 0.00001) {
        if (axisAtCamera < 0.0 || axisAtCamera > FlashlightEffect.x) return vec2(0.0);
    } else {
        float apex = -axisAtCamera / axisSlope;
        float cap = (FlashlightEffect.x - axisAtCamera) / axisSlope;
        interval.x = max(interval.x, min(apex, cap));
        interval.y = min(interval.y, max(apex, cap));
    }
    if (interval.y <= interval.x) return vec2(0.0);

    float coneCosSquared = LightCone.x * LightCone.x;
    // 光锥内满足 a*t*t + 2*b*t + c >= 0，背向的锥已被上面的轴向范围排除。
    float a = axisSlope * axisSlope - coneCosSquared;
    float b = axisAtCamera * axisSlope - coneCosSquared * dot(offset, ray);
    float c = axisAtCamera * axisAtCamera - coneCosSquared * dot(offset, offset);
    if (abs(a) < 0.00001) {
        if (abs(b) < 0.00001) return c >= 0.0 ? interval : vec2(0.0);
        float edge = -c / (2.0 * b);
        if (b > 0.0) interval.x = max(interval.x, edge);
        else interval.y = min(interval.y, edge);
        return interval;
    }

    float discriminant = b * b - a * c;
    if (discriminant <= 0.0) return a > 0.0 ? interval : vec2(0.0);
    float root = sqrt(discriminant);
    float first = (-b - root) / a;
    float second = (-b + root) / a;
    float nearEdge = min(first, second);
    float farEdge = max(first, second);
    if (a < 0.0) {
        interval.x = max(interval.x, nearEdge);
        interval.y = min(interval.y, farEdge);
    } else if (interval.x < nearEdge) {
        interval.y = min(interval.y, nearEdge);
    } else {
        interval.x = max(interval.x, farEdge);
    }
    return interval;
}

float flashlightBeam(vec3 eye, vec3 ray, vec3 lightView, vec3 lightAxis, float sceneDistance) {
    if (FlashlightEffect.x <= 0.01) return 0.0;
    vec2 interval = beamInterval(ray, lightView - eye, lightAxis, sceneDistance);
    float span = interval.y - interval.x;
    if (span <= 0.0) return 0.0;

    const int samples = 8;
    float stepSize = span / float(samples);
    float density = 0.0;
    for (int i = 0; i < samples; i++) {
        vec3 point = eye + ray * (interval.x + (float(i) + 0.5) * stepSize);
        vec3 fromLight = point - lightView;
        float distance = length(fromLight);
        float axialDistance = dot(fromLight, lightAxis);
        float forward = axialDistance / max(distance, 0.0001);
        float cone = smoothstep(LightCone.x, LightCone.y, forward);
        float axial = clamp(axialDistance / FlashlightEffect.x, 0.0, 1.0);
        float fade = smoothstep(0.04, 0.30, distance) * (1.0 - axial);
        // 锥体越宽，视线穿过的距离越长。按相对锥宽修正密度，避免侧看时光柱越往前越亮。
        float relativeWidth = max(axial, 0.15);
        density += cone * fade / relativeWidth;
    }
    const float beamDensity = 0.085;
    return 1.0 - exp(-density * stepSize * min(LightStrength, 3.0) * beamDensity);
}

float flareDepthVisibility(vec2 center, float lightZ) {
    vec2 pixel = center / TexelSize - 0.5;
    vec2 nearest = floor(pixel + 0.5);
    vec2 subpixel = pixel - nearest;
    float visible = 0.0;
    float totalWeight = 0.0;
    // 先比较深度，再按灯头投影对相邻像素加权。轮廓跨过中心时，光晕按可见面积渐变。
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 offset = vec2(x, y);
            vec2 weights = 1.0 - abs(offset - subpixel) / 1.5;
            float weight = weights.x * weights.y;
            vec2 uv = (nearest + offset + 0.5) * TexelSize;
            if (all(greaterThanEqual(uv, vec2(0.0))) && all(lessThanEqual(uv, vec2(1.0)))) {
                float depth = texture(WorldDepth, uv).r;
                float gap = depth < 0.999999 ? viewPosition(uv, depth).z - lightZ : 0.0;
                visible += weight * (1.0 - smoothstep(0.25, 0.55, gap));
            } else {
                visible += weight;
            }
            totalWeight += weight;
        }
    }
    return visible / totalWeight;
}

vec3 flashlightFlare(vec3 lightView, float face) {
    if (FlashlightEffect.y <= 0.0 || lightView.z >= -0.05 || face <= 0.0) return vec3(0.0);
    vec4 clip = Projection * vec4(lightView, 1.0);
    vec2 center = clip.xy / clip.w * 0.5 + 0.5;
    float distance = length(lightView);
    float range = distance / LightRadius;
    float headOn = smoothstep(LightCone.x, LightCone.y, face);
    float nearFade = smoothstep(0.05, 0.22, -lightView.z);
    float rangeFade = 1.0 - smoothstep(0.42, 1.0, range);
    vec2 pixel = (texCoord - center) * vec2(TexelSize.y / TexelSize.x, 1.0);

    // 白色灯芯、冷色光晕和轻微星芒。进入光锥时逐渐扩散成远光灯般的白幕。
    float spread = mix(0.046, 0.29, headOn) * mix(1.25, 0.72, smoothstep(2.0, 35.0, distance));
    float radius = length(pixel) / spread;
    float visibility = FlashlightEffect.y * flareDepthVisibility(center, lightView.z);
    float core = exp(-radius * radius * mix(52.0, 13.0, headOn));
    float halo = exp(-radius * radius * 2.5);
    float veil = exp(-radius * radius * 0.45) * headOn;
    float angle = atan(pixel.y, pixel.x + 0.00001);
    float streak = pow(abs(cos(angle * 3.0 + 0.38)), 18.0) * exp(-radius * 5.0);
    float gain = LightStrength * nearFade * rangeFade;
    float white = 1.0 - exp(-gain * core * mix(2.3, 8.0, headOn));
    float glare = 1.0 - exp(-gain * (halo * mix(0.20, 2.7, headOn) + veil * 0.55 + streak * 0.65));
    vec3 tint = mix(LightColor, vec3(0.67, 0.84, 1.0), 0.48);
    return mix(tint * glare, vec3(1.0), white) * visibility * smoothstep(0.0, 0.35, face);
}

void main() {
    if (Pass == 2) {
        fragColor = vec4(texture(SceneColor, texCoord).rgb, 0.0);
        return;
    }
    if (LightStrength <= 0.0) discard;
    float depth = texture(WorldDepth, texCoord).r;
    bool hasSurface = depth < 0.999999;
    // Iris hands use a different projection and are lit through their own material shader.
    if (ShaderPackMode != 0 && texture(SceneDepth, texCoord).r + 0.000001 < depth) discard;

    vec3 lightView = (View * vec4(LightPosition, 1.0)).xyz;
    vec3 scene = texture(SceneColor, texCoord).rgb;
    vec3 p = hasSurface ? viewPosition(texCoord, depth) : vec3(0.0);
    // 投影矩阵也可能包含视角摇晃的平移。用它还原视线的真实起点。
    vec4 eyePoint = InverseProjection * vec4(0.0, 0.0, 1.0, 0.0);
    vec3 eye = eyePoint.xyz / eyePoint.w;
    vec3 ray = normalize(viewPosition(texCoord, 0.5) - eye);
    vec3 lightAxis = normalize(mat3(View) * LightDirection);
    vec3 toEye = eye - lightView;
    float face = dot(toEye / max(length(toEye), 0.0001), lightAxis);
    // 从灯后沿光轴看时，整段光束会投影成圆斑。侧面才逐渐呈现可见的散射光。
    float beamFacing = smoothstep(-0.45, 0.15, face);
    float sceneDistance = hasSurface ? length(p - eye) : length(toEye) + FlashlightEffect.x;
    float beam = beamFacing > 0.0 ? flashlightBeam(eye, ray, lightView, lightAxis, sceneDistance) * beamFacing : 0.0;
    vec3 scatter = mix(LightColor, vec3(0.72, 0.86, 1.0), 0.42) * beam;
    vec3 glare = flashlightFlare(lightView, face);
    vec3 light = scatter + (vec3(1.0) - scatter) * glare;
    if (max(light.r, max(light.g, light.b)) <= 0.0) discard;
    vec3 headroom = vec3(1.0) - clamp(scene, vec3(0.0), vec3(1.0));
    fragColor = vec4(light * headroom, 0.0);
}
