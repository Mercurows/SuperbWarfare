#version 150

// 低画质模拟图传（FPV/无人机）：
//  - 640x360 像素化（比初版更精细）
//  - 屏幕像素级、逐帧独立的随机噪点（每帧重新随机，不会整体平移）
//  - 随机发生的信号故障（条带撕裂、白噪块、亮度突变，模拟卡顿）
//  - 降饱和、色差、暗角

uniform sampler2D DiffuseSampler;
uniform float DroneTime;

in vec2 texCoord;
out vec4 fragColor;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float hash31(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

void main() {
    float t = DroneTime;
    vec2 res = vec2(textureSize(DiffuseSampler, 0));
    float frame = floor(t * 30.0);

    // 随机信号故障窗口：约每 0.4 秒重新抽一次，约 15% 的时间处于故障状态
    float gSeed = floor(t * 2.4);
    float gRand = hash12(vec2(gSeed, 11.7));
    float glitch = step(0.9625, gRand);

    vec2 uv = texCoord;

    // 故障时按水平条带横向撕裂并整帧偏移，模拟信号错位/卡顿
    float band = floor(texCoord.y * 14.0);
    uv.x += (hash12(vec2(band, gSeed + 1.3)) - 0.5) * 0.09 * glitch;
    uv.x += (hash12(vec2(gSeed, 2.0)) - 0.5) * 0.02 * glitch;

    // CRT 扫描线逐行随机横向抖动（细分到 1 像素行）
    float lineIndex = floor(texCoord.y * res.y);
    uv.x += (hash12(vec2(lineIndex, mod(frame, 4096.0))) - 0.5) * (0.0012 + 0.003 * glitch);

    // 低分辨率图传（像素化，640x360）
    vec2 lowRes = vec2(640.0, 360.0);
    vec2 pixelUv = floor(uv * lowRes) / lowRes + 0.5 / lowRes;

    // 轻微色差
    vec2 ca = vec2(1.0 / res.x, 0.0);
    vec3 color;
    color.r = texture(DiffuseSampler, clamp(pixelUv + ca, 0.0, 1.0)).r;
    color.g = texture(DiffuseSampler, clamp(pixelUv, 0.0, 1.0)).g;
    color.b = texture(DiffuseSampler, clamp(pixelUv - ca, 0.0, 1.0)).b;

    // 低清模拟图传色彩：降饱和、压对比、略偏绿灰
    float luma = dot(color, vec3(0.299, 0.587, 0.114));
    color = mix(vec3(luma), color, 0.72);
    color = mix(vec3(0.46, 0.52, 0.46), color, 0.85);
    color *= 0.94;

    // 细腻噪点：屏幕像素级 + 每帧独立随机种子。噪点只由 (像素, 帧号) 决定，
    // 不对 UV 做整体偏移，因此不会出现"从右上到左下平移"的方向感。
    vec2 pixel = floor(uv * res);
    float frameSeed = mod(frame, 4096.0);
    float n1 = hash31(vec3(pixel, frameSeed)) - 0.5;
    float n2 = hash31(vec3(floor(uv * res * 0.5), mod(frameSeed + 17.0, 4096.0))) - 0.5;
    float noiseAmount = 0.05 + 0.07 * glitch;
    color += (n1 * 0.72 + n2 * 0.28) * noiseAmount;

    // 扫描线已移除，只保留像素化、噪点与随机信号故障

    // 信号故障：随机亮块/白噪，模拟画面卡顿
    float block = step(0.6, hash12(vec2(floor(texCoord.y * 6.0) + gSeed, floor(t * 24.0))));
    color = mix(color, vec3(0.66), glitch * block * 0.5);

    // 暗角
    vec2 centered = texCoord * 2.0 - 1.0;
    color *= 1.0 - dot(centered, centered) * 0.20;

    fragColor = vec4(color, 1.0);
}
