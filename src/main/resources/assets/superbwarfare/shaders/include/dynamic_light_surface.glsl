vec3 viewPosition(vec2 uv, float depth) {
    vec4 p = InverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

float shadowSample(vec2 uv, vec2 rayZ, float thickness, vec3 lightView, vec3 edges) {
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return 0.0;
    float depth = surfaceDepth(uv);
    if (depth >= 0.999999) return 0.0;
    vec4 sampleView = InverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    float sampleZ = sampleView.z / sampleView.w;
    // Test the depth interval covered by the step, not just its midpoint.
    // A steeply projected ray can cross an entire occluder in one texel.
    float farGap = sampleZ - min(rayZ.x, rayZ.y);
    float nearGap = sampleZ - max(rayZ.x, rayZ.y);
    if (farGap <= edges.x || nearGap >= thickness) return 0.0;
    if (LightSelfMask > 0.0 && sampleZ > lightView.z - LightSelfMask) return 0.0;
    if (LightCone.y > LightCone.x && distance(sampleView.xyz / sampleView.w, lightView) < 0.30) return 0.0;
    return smoothstep(edges.x, edges.y, farGap) * (1.0 - smoothstep(edges.z, thickness, nearGap));
}

// The depth buffer only contains the camera-facing skin of the hull. Intersect
// the actual light-to-receiver segment with its proxies, even behind that skin.
float hullVisibility(vec3 delta, float distanceToLight) {
    float visible = 1.0;
    for (int i = 0; i < vehicleRange.y; ++i) {
        int row = 3 * (vehicleRange.x + i);
        vec4 x = vehicleRow(row), y = vehicleRow(row + 1), z = vehicleRow(row + 2);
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


// Walk from the emitter to the biased receiver. Skip the emitter cell (impact
// flashes can start inside a block). Measure the chord for soft grazing edges.
float blockVisibility(vec3 delta, float dist) {
    vec4 grid = field(blockGrid);
    int side = int(grid.w);
    ivec3 cell = ivec3(floor(grid.xyz));
    ivec3 stepDir = ivec3(sign(delta));
    vec3 stride = 1.0 / max(abs(delta), vec3(1e-7));
    vec3 next = (0.5 + sign(delta) * (0.5 - fract(grid.xyz))) * stride;
    float visible = 1.0;
    for (int i = 0; i < 3 * side; ++i) {
        float enter = min(next.x, min(next.y, next.z));
        if (enter >= 1.0) break;
        bvec3 crossed = lessThanEqual(next, vec3(enter));
        cell += ivec3(crossed) * stepDir;
        next += vec3(crossed) * stride;
        if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(side)))) break;
        int column = cell.x + side * cell.z;
        int bits = int(field(blockGrid + 1 + column / 4)[column % 4]);
        if ((bits & (1 << cell.y)) == 0) continue;
        float leave = min(1.0, min(next.x, min(next.y, next.z)));
        visible = min(visible, 1.0 - smoothstep(0.002, 0.075, (leave - enter) * dist));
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
    // Keep the cheap contact path local. A short lifetime doesn't imply a short shadow ray.
    if (Frame.w > 0.5) {
        int count = int(clamp(ceil(pixels * 0.33), 2.0, 8.0));
        vec3 soft = vec3(0.025, 0.075, thickness * 0.7);
        vec2 startZW = vec2(surface.z, 1.0) / startClip.w;
        vec2 endZW = vec2(end.z, 1.0) / endClip.w;
        float blocked = 0.0;
        for (int i = 0; i < count; ++i) {
            float u = (float(i) + 0.5) / float(count);
            float t = u * (0.5 + 0.5 * u) * limit;
            vec2 zw = mix(startZW, endZW, t);
            blocked = max(blocked, shadowSample(startUv + deltaUv * t, vec2(zw.x / zw.y), thickness, light, soft));
            if (blocked >= 0.995) return 0.0;
        }
        return 1.0 - blocked;
    }
    // Interleave three slightly separated rays within one bounded sampling budget.
    // A single missed depth texel no longer switches the entire shadow on or off.
    float maxSteps = MuzzleFlash != 0 ? 60.0 : 144.0;
    int steps = 3 * int(clamp(ceil(pixels / 3.0), 2.0, maxSteps / 3.0));
    vec2 screen = deltaUv * limit / TexelSize;
    vec2 lateral = vec2(-screen.y, screen.x) / max(pixels, 1.0) * TexelSize;
    float stride = limit / float(steps);
    vec2 startZW = vec2(surface.z, 1.0) / startClip.w;
    vec2 endZW = vec2(end.z, 1.0) / endClip.w;
    vec3 edges = vec3(0.035, 0.12, thickness * 0.7);
    vec3 coverage = vec3(0.0);
    for (int i = 0; i < steps; i++) {
        int lane = i % 3;
        float t = (float(i) + 0.5) * stride;
        vec2 uv = startUv + deltaUv * t + lateral * (float(lane) - 1.0) * min(1.6, t * pixels * 0.08);
        vec2 a = mix(startZW, endZW, max(0.0, t - stride * 0.5));
        vec2 b = mix(startZW, endZW, min(limit, t + stride * 0.5));
        float hit = shadowSample(uv, vec2(a.x / a.y, b.x / b.y), thickness, light, edges);
        coverage[lane] = max(coverage[lane], hit);
        if (all(greaterThan(coverage, vec3(0.995)))) return 0.0;
    }
    return 1.0 - dot(coverage, vec3(0.3, 0.4, 0.3));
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
    vec3 left = p - viewPosition(texCoord - tx, surfaceDepth(texCoord - tx));
    vec3 right = viewPosition(texCoord + tx, surfaceDepth(texCoord + tx)) - p;
    vec3 down = p - viewPosition(texCoord - ty, surfaceDepth(texCoord - ty));
    vec3 up = viewPosition(texCoord + ty, surfaceDepth(texCoord + ty)) - p;
    vec3 dx = abs(left.z) < abs(right.z) ? left : right;
    vec3 dy = abs(down.z) < abs(up.z) ? down : up;
    vec3 n = cross(dx, dy);
    // A near-camera hand pixel can cover much less than 1e-5 square units.
    bool hand = Frame.w > 0.5;
    n /= max(length(n), 1e-12);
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
        if (blockGrid > 0) {
            visible = blockVisibility(delta + mat3(InverseView) * n * 0.025, distanceToLight);
            if (visible <= 0.0) return vec3(0.0);
        }
        if (vehicleRange.y > 0) {
            visible = min(visible, hullVisibility(delta, distanceToLight));
            if (visible <= 0.0) return vec3(0.0);
        }
        vec3 start = p + n * 0.035;
        vec3 target = lightView;
        if (vehicleRange.y > 0 && blockGrid > 0) {
            // The hull and terrain already cover the long segment. Restrict depth
            // to contact detail so the visible turret cannot shadow unrelated ground.
            target = mix(start, lightView, min(1.0, 0.65 / max(distanceToLight, 0.001)));
        }
        visible = min(visible, visibility(start, target, LightShadow));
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
    float luma = dot(surface, vec3(0.2126, 0.7152, 0.0722));
    // Shared gain retains the surface hue and leaves black details black.
    vec3 material = mix(surface, vec3(luma), 0.12) / (0.105 + luma);
    float response = energy / (1.0 + energy);
    return material * mix(LightColor, vec3(dot(LightColor, vec3(0.333333))), 0.10) * response * 1.45;
}
