#version 330 core

layout(std140) uniform BlastFrame {
    mat4 Projection;
    mat4 View;
    vec4 bursts[64]; // camera-relative origin and seconds, then seed and scale
};

out vec2 local;
out float plumeHeight;
out vec2 pixelGrid;
flat out float gridScale;
flat out mat2 gridToLocal;
flat out vec4 layer; // atlas frame, opacity, heat bias, kind
flat out float age;
flat out float ember;
flat out float softness;

const vec2 corners[6] = vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
float hash(float x) {
    x = fract(x * .1031);
    x *= x + 33.33;
    return fract(x * (x + x));
}

void main() {
    const int instancesPerBurst = 176;
    int slot = gl_InstanceID % instancesPerBurst;
    int base = gl_InstanceID / instancesPerBurst * 2;
    // Composite the extra billows above the core but below flashes and sparks.
    int n = slot < 42 ? slot : (slot < 90 ? slot + 86 : slot - 48);
    vec4 burst = bursts[base];
    float seed = bursts[base+1].x;
    float scale = bursts[base+1].y;
    float t = burst.w;
    age = t;
    // Use burst time, not the slowed thermal clock, for the red transition.
    ember = smoothstep(.76,.98,t);
    // Reuse 16 spark slots for independent tufts peeling off the jets.
    bool tuft = n >= 55 && n < 71;
    if (tuft) n -= 55;
    float id = float(n) + seed;
    float a = hash(id), b = hash(id+197.1), c = hash(id+42.5);
    float angle = float(n)*2.39996 + seed;
    vec3 radial = vec3(cos(angle),0,sin(angle));
    float expand = 1.0-exp(-8.5*t);
    float rise = 2.6*expand + 3.25*t;
    vec3 offset = vec3(0);
    float spin = 0.0;
    vec2 size;
    softness = .55;
    local = corners[gl_VertexID];
    // Atlas: rising fire [0..27], diffusing soot [28..39], two jets [40..51,52..63].
    float smokeFrame = 28.0 + 11.0*clamp(.21*a+t*(.38+.25*c),0.0,1.0);
    if (n < 16) {
        float spread = smoothstep(.12+.18*a,.77+.42*b,t);
        vec3 tip = (radial*(2.1+6.7*a)+vec3(0,4.1+5.7*b,0))*(1.0-exp(-(6.0+3.0*c)*t));
        tip.xz += vec2(-radial.z,radial.x)*(c-.5)*spread*3.0;
        offset = tip*(.5+.16*spread);
        offset.y += t*(.5+b);
        vec2 axis = (mat3(View)*tip).xy;
        spin = atan(-axis.x,axis.y+.0001);
        size = vec2((1.42+c)*expand+(1.7+a)*spread,length(axis)*.56+.12);
        local.x *= a>.5 ? 1.0 : -1.0;
        float frame = (c>.5 ? 40.0 : 52.0)+11.0*spread;
        layer = vec4(frame,(.86-.23*c)*(1.0-smoothstep(.27,.69+.38*a,t)),0,0);
        if (tuft) {
            offset = tip*(.48+.39*c+.14*spread);
            offset.y += t*(.5+a);
            spin += (b-.5)*spread*2.4;
            size = vec2(.56+.92*spread,1.03+1.08*spread)*expand;
            layer = vec4(smokeFrame,.32*smoothstep(.21,.47,t)*(1.0-smoothstep(.48,.95+.3*b,t)),0,0);
        }
    } else if (n < 24) {
        // Ground smoke entrains into the narrower, faster central updraft.
        float pull = smoothstep(.19+.32*c,1.32+.48*b,t);
        offset = radial*mix(3.0+2.4*a,.45+b,pull)*expand;
        offset.y = (.4+b)*expand+pull*(4.9+2.6*a);
        size = vec2(1.0-.32*pull,1.0+.53*pull)*((1.65+c)*expand+.37*t);
        layer = vec4(smokeFrame,.58*(1.0-smoothstep(.53,1.16+.4*a,t)),0,0);
    } else if (n < 29) {
        bool cap = n == 28;
        offset = cap ? vec3(0,rise,0) : radial*(1.55*expand);
        if (!cap) offset.y = (.27+.56*b)*rise+.26;
        offset.x += .26*t*t;
        size = vec2((cap ? 3.52 : 2.0+.75*c)*(.18+.82*expand)+.48*t);
        spin = (a-.5)*.6;
        local.x *= b>.5 ? 1.0 : -1.0;
        float frame = 27.0*(1.0-exp(-(1.1+.59*a)*t));
        layer = vec4(frame,1.0-smoothstep(.64,cap ? 1.06 : 1.28,t),cap ? .09 : .22*c-.15,1);
    } else if (n < 41) {
        offset = radial*(3.8+2.8*a)*(1.0-exp(-4.2*t));
        offset.y = .35+.4*b+.32*t;
        size = vec2(1.28,.79)*((1.65+b)*expand+.85*t);
        // Keep the broad base level; kind .25 marks the ground banks only.
        spin = (a-.5)*.12;
        layer = vec4(smokeFrame,.51*(1.0-smoothstep(.39,1.48+.75*b,t)),c,.25);
    } else if (n == 41) {
        // One upright plume. The baked flow runs at a constant rate through the fade.
        float swell = 1.0-exp(-2.1*max(t-.52,0.0));
        offset = vec3(.26*t*t,rise-.8-.54*swell,0);
        size = vec2(3.65,3.95)+vec2(2.2,2.05)*swell+.32*t;
        local.x *= a>.5 ? 1.0 : -1.0;
        // Spread sideways without expanding the foot back down against the updraft.
        float breakup = clamp((t-1.54)/.92,0.0,1.0);
        float opacity = smoothstep(.51,.92,t)*(1.0-smoothstep(1.18,2.48,min(t,1.54)));
        size.x *= 1.0+.19*breakup;
        offset.y += .8*breakup;
        layer = vec4(28.0+35.0*clamp((t-.51)/1.97,0.0,1.0),opacity,breakup,-1);
    } else if (n >= 128) {
        // Unequal clusters in 3D, not evenly spaced points around the silhouette.
        float d = hash(id+76.4), e = hash(id+137.7), f = hash(id+31.6);
        float az = d*6.283185;
        vec3 dir = vec3(cos(az),0,sin(az));
        spin = (e-.5)*1.5;
        local.x *= f>.5 ? -1.0 : 1.0;
        if (n < 142) {
            float u = max(0.0,t-.015-.19*f);
            float grow = 1.0-exp(-9.0*u);
            offset = dir*(.65+2.55*sqrt(a))*grow;
            offset.y = rise*(.32+.79*b)+u*.9;
            size = vec2(1.0,.78+.52*e)*(.82+1.38*c)*grow;
            float opacity = smoothstep(.0,.13,u)*(1.0-smoothstep(.72,1.16+.34*e,u));
            layer = vec4(27.0*(1.0-exp(-u*(1.5+b))),.88*opacity,.25*c-.02,1);
            age = u+.07;
        } else if (n < 166) {
            // Form inside the column before revealing the rim. Late billows used
            // to grow fastest while crossing the silhouette at full opacity.
            float u = max(0.0,t-.36-.33*f);
            float roll = 1.0-exp(-1.85*u);
            float height = .51+.62*b;
            offset = dir*(.48+3.33*sqrt(a))*roll*height;
            offset.x += .26*t*t;
            offset.y = rise*height-1.25+roll*(.52+1.54*e);
            float growth = 1.0-exp(-3.15*u);
            size = vec2(.74+.54*f,.8+.38*d)*(.88+1.65*c)*growth*(1.0+.16*u);
            float opacity = smoothstep(.035,.48+.18*f,u)*(1.0-smoothstep(1.12+.35*a,1.72+.52*e,t));
            layer = vec4(28.0+11.0*min(1.0,.32*a+u*(.44+.31*b)),.86*opacity,e,.375);
        } else {
            float u = max(0.0,t-.05-.28*f);
            float spread = 1.0-exp(-5.3*u);
            offset = dir*(2.8+4.25*a)*spread;
            offset.y = .35+1.14*b+u*(.42+.76*e);
            spin *= .26;
            size = vec2(1.22,.72+.42*b)*(.94+1.27*c)*spread;
            float opacity = smoothstep(.0,.15,u)*(1.0-smoothstep(.38,1.21+.64*b,t));
            layer = vec4(smokeFrame,.68*opacity,c,.25);
        }
    } else if (n == 53 && t < .36) {
        // Reuse the upper flash sheet for the white core and both wave fronts.
        float glowSize = 3.0+4.0*expand;
        float wave = 2.1+8.8*(1.0-exp(-6.4*t));
        // The core and both wave fronts expand about the burst origin.
        offset.y = 0.0;
        size = vec2(max(glowSize,1.24*wave));
        local *= size;
        ember = wave; // Flash-only payload, in burst units.
        float aspect = mix(.35,1.0,View[1].z*View[1].z);
        layer = vec4(glowSize,1.0,aspect,2.25);
    } else if (n == 53 || n == 54) {
        // Only the residual glow follows the rising flame after the wave ends.
        offset.y = n == 53 ? rise*smoothstep(.36,.54,t) : .55;
        size = n == 53 ? vec2(3.0+4.0*expand) : vec2(4.4,1.9);
        layer = vec4(0,(n==53 ? .8 : .33)*(1.0-smoothstep(.0,n==53 ? .66 : .35,t)),0,2);
    } else {
        bool spark = n < 104;
        float travel = 1.0-exp(-2.55*t);
        // Keep some flecks close to the fireball while widening the outer spray.
        float reach = spark ? 13.5 : 12.5;
        offset = radial*mix(1.8,reach,a)*travel;
        offset.y = .46+(3.0+11.8*b)*travel-5.35*t*t;
        size = spark ? vec2(.056+.065*c) : vec2(.042+.042*c,.052+.045*a);
        softness = .06;
        float life = spark ? .54+.92*b : 1.95;
        float opacity = smoothstep(.045,.16,t)*(1.0-smoothstep(.61*life,life,t));
        layer = vec4(0,opacity*smoothstep(-.12,.25,offset.y),c,spark ? 3 : 4);
    }
    // Keep the ignition and expansion in real time; slow only thermal decay.
    if (layer.w == 1.0) {
        age -= .74*max(age-.24,0.0);
    }
    vec4 center = View*vec4(burst.xyz+offset*scale,1);
    if (layer.y < .002 || center.z >= -.02) {
        gl_Position = vec4(2,2,2,1);
        return;
    }
    float cs = cos(spin), sn = sin(spin);
    vec2 delta = mat2(cs,sn,-sn,cs)*(corners[gl_VertexID]*size);
    // Height above the burst, independent of billboard rotation and camera pitch.
    plumeHeight = offset.y + dot(View[1].xy,delta);
    center.xy += delta*scale;
    // All sheets share one square lattice projected onto the burst's view plane.
    // Undo each sheet's rotation and mirroring only when looking up its atlas data.
    vec3 origin = (View*vec4(burst.xyz,1)).xyz;
    // Measure the original cell as a fraction of viewport height. Using one
    // depth per burst also keeps overlapping sheets aligned as FOV changes.
    float depth = max(-origin.z,1.0);
    float basePitch = .195*scale;
    float projected = .5*abs(Projection[1].y)*basePitch/depth;
    // Soft minimum of the original pitch and a 1% close-up screen cap.
    // Preserve the midrange; at long range grow cells by at most 35%.
    float limit = .010/max(projected,.00001);
    float knee = max(.20-abs(1.0-limit),0.0);
    gridScale = min(1.0,limit)-knee*knee/.80;
    gridScale += .35*(1.0-smoothstep(.0015,.004,projected));
    // Subdivide each adaptive cell 2x2 without moving the distance thresholds.
    gridScale *= .5;
    float pitch = basePitch*gridScale;
    float ratio = depth/(-center.z);
    pixelGrid = (center.xy*ratio-origin.xy)/pitch;
    vec2 stepUV = local*corners[gl_VertexID]*pitch/(ratio*scale*max(size,vec2(.001)));
    gridToLocal = mat2(stepUV*vec2(cs,-sn),stepUV*vec2(sn,cs));
    gl_Position = Projection*center;
}
