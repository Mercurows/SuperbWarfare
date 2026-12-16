#version 330

layout(std140) uniform EffectView {
    vec4 CameraRight;
    vec4 CameraUp;
    vec4 Geometry;
};
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
#moj_import <lumenfx:srgb.glsl>

in vec2 effectUV;
out vec4 fragColor;

const float TAU = 6.2831853;
const vec3 AMBER = vec3(1.0, 0.31, 0.045);
const vec3 GOLD = vec3(1.0, 0.64, 0.19);
const vec3 HOT = vec3(1.0, 0.91, 0.64);

mat2 spin(float a) {
    float s = sin(a), c = cos(a);
    return mat2(c, s, -s, c);
}

float hash(vec2 p) {
    vec3 q = fract(p.xyx * vec3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise2d(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f*f*(3.0 - 2.0*f);
    return mix(mix(hash(i), hash(i + vec2(1,0)), f.x),
               mix(hash(i + vec2(0,1)), hash(i + 1.0), f.x), f.y);
}

float cloud(vec2 p) {
    mat2 m = mat2(1.6, 1.3, -1.3, 1.6);
    return 0.54*noise2d(p) + 0.27*noise2d(m*p) + 0.13*noise2d(m*m*p) + 0.06*noise2d(m*m*m*p);
}

float bell(float x) { return exp2(-x*x); }

const float DUST_RATE = 1.05;

// Integral of (0.81/r)^1.5 over a linear radial sweep. Accumulate phase,
// not elapsed time times instantaneous speed, which would jump at transitions.
float sweepPhase(float duration, float fromRadius, float toRadius) {
    float a = sqrt(fromRadius), b = sqrt(toRadius);
    return 1.458*duration/(a*b*(a+b));
}

// Distances are in disk radii. Keep the nearest solid across both bands.
void debris(vec3 origin, vec3 ray, float age, float left, float speed, float count,
            float dust, inout vec3 rgb, inout float coverage, inout float nearest) {
    if (age <= 0.0) return;
    // Sweep tangentially before losing altitude. Integrate the increasing
    // angular speed so a long hold never turns into a fixed circular orbit.
    float life = age + left;
    // Bound candidate cells by the ray's footprint through the entire layer.
    // At grazing angles the ray can cross both sides of the orbit.
    float dy = abs(ray.y)>0.00001 ? ray.y : 0.00001;
    vec2 pos = origin.xz-ray.xz*(origin.y/dy);
    float footprint = 0.030/abs(dy);
    float r = length(pos);
    // Each band shares a guiding radius so angular cells never exchange IDs.
    float launch = min(0.85,0.25*life);
    float plungeTime = min(0.45+0.42*(speed-1.0),0.23*life);
    float entryTime = min(2.55,0.34*life);
    float driftTime = life-launch-entryTime-plungeTime;
    float entry = clamp((age-launch)/entryTime,0.0,1.0);
    float drift = clamp((age-launch-entryTime)/driftTime,0.0,1.0);
    float fall = clamp(1.0-left/plungeTime,0.0,1.0);
    float outer = mix(0.81,0.61-0.17*(speed-1.0),entry);
    float inner = mix(outer,0.33-0.10*(speed-1.0),drift);
    float guide = mix(inner,0.096,fall);
    // Catch the dust before descending. Keep the tangential entry duration
    // separate from the brief spin-up so radial timing stays unchanged.
    float spinUp = min(0.24,launch);
    float ramp = min(age,spinUp);
    float coast = min(age,launch)-ramp;
    float dustBoost = DUST_RATE/(TAU*0.12*0.76);
    // Weighted by r^-1.5, the mean radius is sqrt(outer*inner). Blend the
    // faster pickup into the existing 6x plunge without a speed discontinuity.
    float meanBoost = mix(dustBoost,6.0,drift/(1.0+sqrt(inner/outer)));
    float t = 0.76*(dustBoost*(0.5*ramp*ramp/spinUp + coast + sweepPhase(entry*entryTime,0.81,outer))
              + meanBoost*sweepPhase(drift*driftTime,outer,inner)
              + 6.0*sweepPhase(fall*plungeTime,inner,guide));
    if (abs(r-guide)>footprint+0.069) return;
    float u = (atan(pos.y,pos.x+0.000001)/TAU - t*0.12)*count;
    float spread = r<=footprint ? 0.5*count : asin(footprint/r)*count/TAU;
    float first = floor(u-spread);
    int cells = int(min(count,floor(u+spread)-first+1.0));
    for (int i=0; i<cells; ++i) {
        vec2 id = vec2(mod(first+float(i),count),count);
        float h = hash(id), k = hash(id+7.0);
        float elapsed = age-0.37*hash(id+19.0);
        if (elapsed<=0.0) continue;
        float path = guide+(0.105*(k-0.5)+0.032*(h-0.5)*entry)*(1.0-fall);
        float size = min((0.005+0.012*h*h)*28.0/count,1.63*path/count);
        float angle = TAU*(t*0.12+(id.x+0.46+0.08*k)/count);
        vec3 outward = vec3(cos(angle),0.0,sin(angle));
        vec3 offset = origin-path*outward;
        float mid = -dot(offset,ray);
        vec3 closest = offset+mid*ray;
        float d2 = dot(closest,closest);
        if (mid<=0.0 || mid-1.74*size>=nearest) continue;
        if (elapsed<0.48 && d2<0.002) {
            rgb += vec3(0.46,0.27,0.12)*bell(sqrt(d2)/0.023)*bell((elapsed-0.13)/0.105)*dust;
        }
        if (d2>3.0*size*size) continue;

        // Transform the ray to the tumbling cube's local frame. Intersect
        // three pairs of parallel faces, including rays parallel to a face.
        mat2 yaw = spin(t*(k*4.0-2.0)+12.0*h);
        mat2 roll = spin(age*(0.7+1.6*h)+TAU*k);
        vec3 q = closest, v = ray;
        q.xz = yaw*q.xz; v.xz = yaw*v.xz;
        q.xy = roll*q.xy; v.xy = roll*v.xy;
        vec3 inv = (step(vec3(0.0),v)*2.0-1.0)/max(abs(v),vec3(0.000001));
        vec3 enter = -q*inv-size*abs(inv), leave = -q*inv+size*abs(inv);
        float front = max(enter.x,max(enter.y,enter.z));
        float back = min(leave.x,min(leave.y,leave.z));
        if (back<front) continue;

        // Shrink a spherical envelope through the corners as the crust melts.
        float heat = 1.0-smoothstep(0.17,0.54,path+0.035*(h-0.5));
        float melt = smoothstep(0.42,0.96,heat);
        float envelope = size*mix(1.733,1.0,melt);
        if (d2>envelope*envelope) continue;
        float cap = sqrt(max(0.0,envelope*envelope-d2));
        if (front>cap || back< -cap) continue;
        float hit = mid+max(front,-cap);
        if (hit<=0.0 || hit>=nearest) continue;
        vec3 normal = -sign(v)*step(vec3(front),enter);
        normal.xy = transpose(roll)*normal.xy;
        normal.xz = transpose(yaw)*normal.xz;
        if (front< -cap) normal = (closest-cap*ray)/envelope;
        float inward = -dot(normal,outward);
        float facet = 0.055*max(normal.y,0.0)+0.14*max(inward,0.0);
        vec3 rock = vec3(0.014,0.006,0.004)+AMBER*facet;
        float temperature = heat+heat*(1.0-heat)*(0.94*inward+1.8*facet);
        vec3 molten = mix(vec3(0.62,0.026,0.002),GOLD,smoothstep(0.47,0.85,temperature));
        molten = mix(molten,1.7*HOT,smoothstep(0.82,1.0,temperature));
        rock = mix(rock,molten,smoothstep(0.17,0.59,temperature));
        float rim = pow(clamp(1.0+dot(normal,ray),0.0,1.0),3.0);
        rock += GOLD*rim*(0.12+0.25*heat)+AMBER*melt*0.35;
        float emerge = smoothstep(0.055,0.19,elapsed);
        if (emerge<=0.0) continue;
        nearest = hit;
        coverage = emerge;
        rgb = mix(rgb,rock,emerge);
    }
}

// Schwarzschild null orbit in the ray's plane: u = Rs/r, u'' + u = 3u^2/2.
// Integrate to a disk node rather than stepping in world-space distances.
vec2 orbitDerivative(vec2 uv) {
    return vec2(uv.y,uv.x*(1.5*uv.x-1.0));
}
vec2 advanceLight(vec2 uv, float angle) {
    float h = angle/10.0;
    for (int i=0;i<10;++i) {
        vec2 a = orbitDerivative(uv);
        vec2 b = orbitDerivative(uv+0.5*h*a);
        vec2 c = orbitDerivative(uv+0.5*h*b);
        vec2 d = orbitDerivative(uv+h*c);
        uv += (h/6.0)*(a+2.0*(b+c)+d);
        if (uv.x<=0.0 || uv.x>=1.0) break; // escaped or captured
    }
    return uv;
}

// The sprite only bounds rasterization. LumenFX exports its camera-relative
// center in XZY centimetres, but fragment positions in XYZ blocks.
in vec3 effectPosition;
flat in vec3 effectParticleCenter;
void main() {
    vec3 center = effectParticleCenter.xzy*0.01;
    float extent = max(MaterialParameters.z,0.001);
    float rayLength = max(length(effectPosition),0.0001);
    vec3 ray = effectPosition/rayLength;
    float closest = dot(center,ray);
    vec3 radial = (ray*closest-center)/extent;
    vec2 p = vec2(dot(radial,CameraRight.xyz),dot(radial,CameraUp.xyz));
    float s = length(radial);
    float coreAA = clamp(fwidth(s)*0.55,0.001,0.025);
    // Rotate the ray into the disk frame, never the core. Use one angle for
    // the whole emitter so the plane stays flat even off the screen axis.
    vec3 diskCenter = center + vec3(0.0,0.035,0.0);
    vec3 diskRay = ray;
    float horizontal = length(diskCenter.xz);
    float slope = abs(diskCenter.y)/max(horizontal,0.00001);
    float grazing = 1.0-smoothstep(0.0,tan(radians(3.0)),slope);
    if (grazing>0.0 && horizontal>0.00001) {
        vec2 axis = diskCenter.xz/horizontal;
        float angle = radians(1.0)*grazing*(diskCenter.y>0.0 ? -1.0 : 1.0);
        float c = cos(angle), sn = sin(angle);
        float along = dot(ray.xz,axis);
        diskRay.xz += axis*((c-1.0)*along+sn*ray.y);
        diskRay.y = c*ray.y-sn*along;
        diskCenter.xz += axis*((c-1.0)*horizontal+sn*diskCenter.y);
        diskCenter.y = c*diskCenter.y-sn*horizontal;
    }
    float dy = abs(diskRay.y)>0.00001 ? diskRay.y : 0.00001;
    float planeDist = diskCenter.y/dy;
    vec2 disk = (diskRay.xz*planeDist-diskCenter.xz)*vec2(1.0,-1.0)/extent;
    float r = length(disk);
    bool onDisk = planeDist>0.0 && abs(diskRay.y)>0.00001 && r<1.0;
    float aa = clamp(fwidth(r)*0.55,0.001,0.025);
    float t = MaterialParameters.x, left = max(MaterialParameters.y,0.0);
    vec3 rockOrigin = diskCenter*vec3(-1.0,-1.0,1.0)/extent;
    vec3 rockRay = diskRay*vec3(1.0,1.0,-1.0);
    // Restrict work to the vertical extent of the orbit, not a zero-thickness plane.
    float rockMid = -dot(rockOrigin,rockRay);
    vec3 rockClosest = rockOrigin+rockMid*rockRay;
    bool onRocks = t>1.24 && rockMid> -0.94 && dot(rockClosest,rockClosest)<0.94*0.94
                && abs(rockClosest.y)<0.030+0.94*abs(rockRay.y);
    float collapse = 1.0 - smoothstep(0.0,0.92,left);
    // The horizon is born white, opens into shadow, then fills from below.
    // Keep the charged sphere intact after the entire disk has drained.
    float radius = 0.036 + 0.069*smoothstep(0.09,0.71,t) + 0.038*smoothstep(1.0,2.45,t) - 0.028*collapse;
    // Only the captive core shudders. Continuous time noise keeps the motion
    // independent of frame rate and recentres it before the terminal flash.
    float strain = smoothstep(0.49,1.4,t)*smoothstep(0.035,0.18,left);
    // Integrate a rising noise rate (5 + 6u + 15u²) without phase jumps.
    float u = t / max(t + left, 0.001);
    float beat = t*(5.0 + u*(3.0 + 5.0*u));
    vec2 kick = vec2(noise2d(vec2(beat,13.0)), noise2d(vec2(beat*1.17,29.0)))*2.0-1.0;
    float surge = noise2d(vec2(t*4.3,53.0));
    float tension = strain*(0.66 + 0.64*surge + 0.8*collapse);
    vec2 local = p - radius*0.067*tension*kick;
    float pulse = 2.0*noise2d(vec2(beat*0.79,71.0))-1.0;
    radius *= 1.0 + 0.045*tension*pulse;
    float sphereR = max(0.0,s+length(local)-length(p));
    // Treat the visible shadow as b_crit = 3 sqrt(3) Rs / 2. Fade gravity
    // with ignition and collapse. Never read or remap the scene framebuffer.
    float lens = smoothstep(0.48,1.55,t)*smoothstep(0.12,0.65,left);
    float observer = length(diskCenter)/extent;
    lens *= smoothstep(0.35,0.80,observer);
    float rs = radius*0.38490018*lens;
    bool indirect = false;
    if (closest>0.0 && rs>0.0001 && s<1.08 && s>0.055) {
        vec3 eye = -diskCenter/(observer*extent);
        float toward = -dot(eye,diskRay);
        vec3 tangent = diskRay+toward*eye;
        float sine = length(tangent);
        tangent /= max(sine,0.000001);
        float node = mod(atan(-eye.y,tangent.y)+TAU,0.5*TAU);
        vec3 crossing = eye*cos(node)+tangent*sin(node);
        float u0 = rs/observer;
        vec2 orbit = vec2(u0,u0*sqrt(1.0-u0)*toward/max(sine,0.000001));
        orbit = advanceLight(orbit,node);
        // Show the opposite side after a half-turn when the first node
        // lies beyond the outer disk. Keep plunging gas at the inner node.
        if (orbit.x>0.0 && orbit.x<rs && s<0.44 && sphereR>radius) {
            orbit = advanceLight(orbit,0.5*TAU);
            crossing = -crossing;
            indirect = true;
        }
        r = rs/max(orbit.x,0.000001);
        // Continue the gas texture down to the animated shadow. Compress
        // only inner radii; leave foreground crossings and outer arcs intact.
        float gap = (sphereR-radius)/radius;
        float plunge = lens*smoothstep(-0.07,0.0,gap)*(1.0-smoothstep(0.0,0.68,gap));
        float inner = 0.20 + 0.09*clamp(gap,0.0,0.68);
        float hitRadius = r;
        r = mix(r,max(r,inner),plunge);
        onDisk = orbit.x>0.0 && orbit.x<1.0 && r<1.0 && r>2.6*rs;
        disk = crossing.xz*vec2(1.0,-1.0)*r;
        // Use the closest approach for background arcs, not the depth of
        // the flat disk behind the terrain. Foreground hits keep their depth.
        planeDist = closest+min(0.0,dot(crossing,diskRay))*min(hitRadius,1.0)*extent;
        // The orbit is locally straight across one cube. Reconstruct its
        // tangent at the disk crossing for the existing box intersections.
        onRocks = onDisk && t>1.24 && hitRadius<0.96;
        if (onRocks) {
            vec3 angular = tangent*cos(node)-eye*sin(node);
            if (indirect) angular = -angular;
            vec3 direction = normalize(orbit.x*angular-orbit.y*crossing);
            rockRay = direction*vec3(1.0,1.0,-1.0);
            rockOrigin = crossing*vec3(1.0,0.0,-1.0)*hitRadius-rockRay*(planeDist/extent);
        }
    }
    if (!onDisk && !onRocks && (closest<=0.0 || s>=(t>0.65 ? 0.32 : 1.0))) discard;
    if (!onDisk) { disk = vec2(1.1,0.0); r = 1.1; }

    float a = atan(disk.y, disk.x + 0.000001);
    vec2 dir = disk/max(r,0.001);
    // Advect in log-polar coordinates: constant phase moves inward while
    // winding up. Sample the angular dimension on a circle to avoid seams.
    float logR = log(max(0.06,r));
    float clock = t + 0.41*collapse;
    vec2 flow = spin(-DUST_RATE*clock + 1.12*logR)*dir;
    float travel = logR + 0.82*clock;
    float gas = cloud(flow*2.7 + vec2(travel*2.9,0.0));
    vec2 curl = spin(0.52*(gas-0.5) + 0.23*logR)*flow;
    float dust = cloud(curl*5.3 + vec2(travel*5.1,2.5*gas));
    float lane = r + 0.105*(gas-0.5) + 0.048*(dust-0.5);
    float threads = cloud(spin(3.7*lane - clock)*curl*7.0 + vec2(0.0,travel*12.0));
    float veil = smoothstep(0.24,0.77,gas*0.44+dust*0.56);
    float edge = 1.0 - smoothstep(0.65,0.99,r);
    float transmission = smoothstep(2.6,3.4,r/max(rs,0.00001));
    if (indirect) transmission *= 0.74;
    edge *= transmission;
    // The outer dust arrives first. The hot front travels through it;
    // neither the underlying noise nor the debris field scales with it.
    float intake = smoothstep(0.11,0.61,t+0.22*r);
    float heat = smoothstep(0.23,0.61,t-0.79*lane);
    float drain = smoothstep(0.01,0.43,left - 0.38*lane);
    float diskLife = heat*drain;
    float smoke = intake*smoothstep(0.0,0.44,left+0.11-0.24*lane)*edge;
    smoke *= smoothstep(0.12,0.67,t-0.24*lane+0.28*gas);
    float shadow = lens*(1.0-smoothstep(1.04,1.58,sphereR/radius));
    edge = max(edge,shadow);
    float opacity = max(shadow,smoke*(0.69+0.30*veil));
    vec3 rgb = vec3(0.021,0.008,0.005)*opacity;
    vec3 ash = vec3(0.48,0.34,0.23);
    float stream = bell((dust + 0.22*threads - 0.73)/0.075);
    rgb += smoke*ash*(veil*veil*0.59 + stream*veil*0.58)*(0.5+threads);
    rgb += diskLife*bell((lane-0.32)/0.15)*(GOLD*threads*threads*1.15 + ash*gas);
    rgb += HOT*bell((lane-0.37)/0.007)*smoothstep(0.38,0.73,dust)*diskLife;

    vec2 corona = spin(-0.58*t + 0.30*r + 0.042*gas)*dir;
    float fold = cloud(corona*9.0+gas);
    float flame = noise2d(corona*63.0+2.0*fold-t);
    float front = r-0.606-0.14*(fold-0.5)-0.022*(dust-0.5);
    float crown = bell(front/(0.018+0.074*flame))*(0.3+flame*flame);
    rgb += (GOLD*crown + HOT*bell(front/max(aa,0.005))*(0.4+dust))*diskLife*(0.45+0.8*veil);
    float sweep = max(0.0,cos(2.0*a-t*3.7));
    rgb += HOT*bell((lane-0.715+0.19*collapse)/0.009)*sweep*sweep*intake*smoothstep(0.03,0.4,left);
    // The hot front reaches the outer corona by 1.22 s. Small chips rise first.
    float coverage = 0.0;
    float rockDist = 1e10;
    if (onRocks) {
        debris(rockOrigin,rockRay,t-1.51,left,1.0,28.0,dust,rgb,coverage,rockDist);
        debris(rockOrigin,rockRay,t-1.24,left,1.47,53.0,dust,rgb,coverage,rockDist);
        rockDist *= extent;
        edge = max(edge,coverage);
    }
    vec2 sparks = flow*15.0+vec2(0.0,travel*23.0);
    float spark = hash(floor(sparks));
    rgb += HOT*step(0.94,spark)*bell(length(fract(sparks)-0.5)/0.14)*(1.6+1.4*sin(9.0*t+spark*420.0))*smoke;

    float horizon = sphereR-radius;
    float sphereDist = closest-extent*sqrt(max(0.0,radius*radius-sphereR*sphereR));
    float diskFront = onDisk && !indirect && planeDist<sphereDist ? smoke*(0.69+0.30*veil)*transmission : 0.0;
    float sphereMask = 1.0-smoothstep(-coreAA,coreAA,horizon);
    if (rockDist<sphereDist) diskFront = max(diskFront,coverage);
    float hit = onDisk ? planeDist : closest;
    if (coverage>0.0) hit = rockDist;
    if (sphereMask>0.0) hit = min(hit,sphereDist);
    // Convert the sprite depth to the ray hit with Minecraft's 0.05 near plane.
    gl_FragDepth = clamp(gl_FragCoord.z+0.05*gl_FragCoord.w*(1.0-rayLength/max(hit,0.001)),0.0,1.0);
    float light = bell(horizon/0.047)*(0.45+threads) + 1.8*bell(horizon/0.009);
    // Resolve the narrow critical curve without flooding the secondary image.
    light = mix(light,0.20*light+1.5*bell(horizon/max(0.003,coreAA)),lens);
    float impact = 1.0-smoothstep(0.0,0.17,left);
    rgb += (HOT*light + AMBER*bell(horizon/0.12)*0.54)*mix(0.16,1.0,drain)*(1.0-0.92*coverage);
    rgb += HOT*impact*bell(horizon/0.046)*0.58*(1.0-coverage);
    float fill = max(1.0-smoothstep(1.06,1.53,t),1.0-smoothstep(0.30,0.74,left));
    float plasma = noise2d(vec2(local.x*126.0,local.y*21.0-t*9.0));
    float level = local.y/radius + 1.65 - 3.3*fill + (plasma-0.5)*0.94;
    vec3 core = vec3(0.003,0.0008,0.001) + AMBER*0.11*bell(horizon/0.018);
    core += vec3(2.4,2.15,1.8)*(1.0-smoothstep(-0.22,0.22,level)) + GOLD*bell(level/0.3);
    rgb = mix(rgb,core,sphereMask*(1.0-diskFront));
    rgb += fill*HOT*bell(horizon/0.026)*0.48*(1.0-coverage);
    // Short ignition exposure precedes disk formation.
    float flash = smoothstep(0.0,0.086,t)*(1.0-smoothstep(0.10,0.64,t));
    float flareRay = pow(abs(cos(3.0*atan(p.y,p.x+0.000001)+0.22*gas+0.5)),18.0);
    rgb += flash*(HOT*bell(s/0.37)*1.64 + GOLD*(0.55+flareRay+0.22*stream)*bell(s/0.86));
#if !LFX_LINEAR_TARGET
    rgb = linearToSrgb(max(rgb, vec3(0.0)));
#endif
    // Straight alpha leaves uncovered terrain in the framebuffer, never resampled.
    opacity = max(opacity,max(coverage,sphereMask));
    opacity = max(opacity,clamp(max(rgb.r,max(rgb.g,rgb.b)),0.0,1.0));
    rgb /= max(opacity,0.0001);
    float diskAlpha = smoothstep(0.0,0.94,t-0.25*clamp(lane,0.0,1.0));
    float coreAlpha = smoothstep(0.0,0.08,t)*(1.0-smoothstep(0.11,0.24,s));
    float flareAlpha = flash*(1.0-smoothstep(0.15,0.73,s));
    fragColor = vec4(rgb, opacity*max(edge*diskAlpha,max(coreAlpha,flareAlpha)));
}
