vec3 viewPosition(vec2 uv, float depth) {
    vec4 p = InverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

float shadowSample(vec2 uv, float rayZ, float thickness, vec3 lightView, vec3 edges) {
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return 0.0;
    float depth = texture(WorldDepth, uv).r;
    if (depth >= 0.999999) return 0.0;
    vec4 sampleView = InverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    float sampleZ = sampleView.z / sampleView.w;
    float gap = sampleZ - rayZ;
    // 在做软边插值和手电自遮挡判断前丢掉不可能遮住光线的深度。
    if (gap <= edges.x || gap >= thickness) return 0.0;
    if (LightSelfMask > 0.0 && sampleZ > lightView.z - LightSelfMask) return 0.0;
    if (LightCone.y > LightCone.x && distance(sampleView.xyz / sampleView.w, lightView) < 0.30) return 0.0;
    return smoothstep(edges.x, edges.y, gap) * (1.0 - smoothstep(edges.z, thickness, gap));
}

// Filter occlusion comparisons, never raw depth: interpolating foreground and
// background depth would invent an occluder between unrelated surfaces.
float filteredShadow(vec2 uv, float rayZ, float thickness, vec3 lightView, vec3 edges) {
    vec2 footprint = TexelSize * 2.0;
    vec2 grid = uv / footprint - 0.5;
    vec2 base = (floor(grid) + 0.5) * footprint;
    vec2 weight = fract(grid);
    float a = shadowSample(base, rayZ, thickness, lightView, edges);
    float b = shadowSample(base + vec2(footprint.x, 0.0), rayZ, thickness, lightView, edges);
    float c = shadowSample(base + vec2(0.0, footprint.y), rayZ, thickness, lightView, edges);
    float d = shadowSample(base + footprint, rayZ, thickness, lightView, edges);
    return mix(mix(a, b, weight.x), mix(c, d, weight.x), weight.y);
}

// The depth buffer only contains the camera-facing skin of the hull. Intersect
// the actual light-to-receiver segment with its proxies, even behind that skin.
float hullVisibility(vec3 delta, float distanceToLight) {
    float visible = 1.0;
    for (int i = 0; i < vehicleRange.y; ++i) {
        int row = 3 * (vehicleRange.x + i);
        vec4 x = VehicleRows[row], y = VehicleRows[row + 1], z = VehicleRows[row + 2];
        vec3 origin = vec3(x.w, y.w, z.w);
        vec3 ray = vec3(dot(x.xyz, delta), dot(y.xyz, delta), dot(z.xyz, delta));
        vec3 inv = mix(vec3(-1.0), vec3(1.0), greaterThanEqual(ray, vec3(0.0))) / max(abs(ray), vec3(1e-7));
        vec3 a = (-1.0 - origin) * inv, b = (1.0 - origin) * inv;
        vec3 lo = min(a, b), hi = max(a, b);
        float enter = max(0.0, max(max(lo.x, lo.y), lo.z));
        float leave = min(1.0, min(min(hi.x, hi.y), hi.z));
        // Fade grazing hits and tolerate small model/proxy differences at the receiver.
        visible = min(visible, 1.0 - smoothstep(0.045, 0.16, (leave - enter) * distanceToLight));
        if (visible <= 0.0) break;
    }
    return visible;
}


// A fixed sampling pattern is stable across frames and needs no temporal history.
float visibility(vec3 surface, vec3 light, float thickness) {
    // March uniformly in screen space, with perspective-correct ray depth.
    // Uniform world-space steps can jump over a thin fence and form sawtooth shadows.
    vec3 end = light;
    if (end.z > -0.05) end = mix(surface, end, (-0.05 - surface.z) / (end.z - surface.z));
    vec4 startClip = Projection * vec4(surface, 1.0);
    vec4 endClip = Projection * vec4(end, 1.0);
    vec2 startUv = startClip.xy / startClip.w * 0.5 + 0.5;
    vec2 deltaUv = endClip.xy / endClip.w * 0.5 + 0.5 - startUv;
    float limit = 1.0;
    for (int axis = 0; axis < 2; axis++) {
        if (deltaUv[axis] > 0.000001) limit = min(limit, (1.0 - startUv[axis]) / deltaUv[axis]);
        if (deltaUv[axis] < -0.000001) limit = min(limit, -startUv[axis] / deltaUv[axis]);
    }
    limit = clamp(limit, 0.0, 1.0);
    float pixels = length(deltaUv * limit / TexelSize);
    // Short flashes: one depth fetch per step, with receiver-biased spacing for hand contact shadows.
    // Keep the branch outside the loop so persistent lights retain their four-tap filter.
    if (MuzzleFlash != 0) {
        bool hand = Frame.w > 0.5;
        int count = int(clamp(ceil(pixels * 0.33), 2.0, hand ? 8.0 : 16.0));
        vec3 soft = vec3(0.025, 0.075, thickness * 0.7);
        vec2 startZW = vec2(surface.z, 1.0) / startClip.w;
        vec2 endZW = vec2(end.z, 1.0) / endClip.w;
        float blocked = 0.0;
        for (int i = 0; i < count; ++i) {
            float u = (float(i) + 0.5) / float(count);
            float t = (hand ? u * (0.5 + 0.5 * u) : u) * limit;
            vec2 zw = mix(startZW, endZW, t);
            blocked = max(blocked, shadowSample(startUv + deltaUv * t, zw.x / zw.y, thickness, light, soft));
            if (blocked >= 0.995) return 0.0;
        }
        return 1.0 - blocked;
    }
    int steps = int(clamp(ceil(pixels), 16.0, 128.0));
    vec3 edges = vec3(0.035, 0.16, thickness * 0.65);
    float visible = 1.0;
    for (int i = 0; i < steps; i++) {
        float t = (float(i) + 0.5) / float(steps) * limit;
        vec2 uv = startUv + deltaUv * t;
        float reciprocalW = mix(1.0 / startClip.w, 1.0 / endClip.w, t);
        float rayZ = mix(surface.z / startClip.w, end.z / endClip.w, t) / reciprocalW;
        visible = min(visible, 1.0 - filteredShadow(uv, rayZ, thickness, light, edges));
        if (visible <= 0.005) return 0.0;
    }
    return visible;
}

vec3 surfaceLighting(vec3 p, vec3 lightView, vec3 scene, bool spot) {
    vec3 world = (InverseView * vec4(p, 1.0)).xyz;
    vec3 delta = world - LightPosition;
    float distanceToLight = length(delta);
    if (distanceToLight >= LightRadius) return vec3(0.0);
    float forward = dot(delta / max(distanceToLight, 0.0001), LightDirection);
    float cone = spot ? smoothstep(LightCone.x, LightCone.y, forward) : 1.0;
    if (cone <= 0.0) return vec3(0.0);

    // Prefer the neighbour on the same surface at silhouettes and block edges.
    vec2 tx = vec2(TexelSize.x, 0.0);
    vec2 ty = vec2(0.0, TexelSize.y);
    vec3 left = p - viewPosition(texCoord - tx, texture(WorldDepth, texCoord - tx).r);
    vec3 right = viewPosition(texCoord + tx, texture(WorldDepth, texCoord + tx).r) - p;
    vec3 down = p - viewPosition(texCoord - ty, texture(WorldDepth, texCoord - ty).r);
    vec3 up = viewPosition(texCoord + ty, texture(WorldDepth, texCoord + ty).r) - p;
    vec3 dx = abs(left.z) < abs(right.z) ? left : right;
    vec3 dy = abs(down.z) < abs(up.z) ? down : up;
    vec3 n = cross(dx, dy);
    // A near-camera hand pixel can cover much less than 1e-5 square units.
    bool hand = Frame.w > 0.5;
    n /= max(length(n), hand ? 1e-12 : 0.00001);
    if (dot(n, -p) < 0.0) n = -n;
    vec3 toLight = lightView - p;
    float facing = dot(n, toLight / max(length(toLight), 0.0001));
    float diffuse = hand ? clamp((facing + 0.25) / 1.25, 0.0, 1.0) : max(facing, 0.0);
    if (diffuse <= 0.0) return vec3(0.0);
    // Keep the near field strong; roll off smoothly only towards the radius boundary.
    float normalizedDistance = distanceToLight / LightRadius;
    float falloff = 1.0 - normalizedDistance * normalizedDistance;
    float visible = 1.0;
    if (LightShadow > 0.0) {
        if (vehicleRange.y > 0) {
            visible = min(visible, hullVisibility(delta, distanceToLight));
            if (visible <= 0.0) return vec3(0.0);
        }
        visible = min(visible, visibility(p + n * 0.035, lightView, LightShadow));
    }

    float angular = mix(0.65, 1.0, smoothstep(-0.3, 0.8, forward));
    float energy = 2.2 * LightStrength * falloff * falloff * diffuse * angular * cone * visible;
    if (hand) {
        float range = 1.0 - normalizedDistance;
        energy = 8.0 * LightStrength * diffuse * range * sqrt(range) * visible;
    }
    if (!(energy > 0.0) || isinf(energy)) return vec3(0.0);
    // Scene colour already contains ambient darkness. Lift that attenuation before
    // applying a new light, retaining texture contrast instead of multiplying darkness twice.
    vec3 surface = max(scene, vec3(0.0));
    vec3 material = vec3(0.08) + 0.77 * surface / (surface + vec3(0.12));
    // A bounded response keeps brighter texture texels brighter even at high light strength.
    float response = 1.0 - exp(-energy);
    return material * LightColor * response;
}
