#version 330 core

layout(std140) uniform BlastFrame {
    mat4 Projection;
    mat4 View;
    vec4 bursts[64]; // camera-relative origin and seconds, then seed and scale
};

out vec2 local;
out float plumeHeight;
flat out vec4 layer; // atlas frame, opacity, heat bias, kind
flat out float age;
flat out float softness;

const vec2 corners[6] = vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
float hash(float x) {
    x = fract(x * .1031);
    x *= x + 33.33;
    return fract(x * (x + x));
}

void main() {
    int n = gl_InstanceID % 128;
    int base = gl_InstanceID / 128 * 2;
    vec4 burst = bursts[base];
    float seed = bursts[base+1].x;
    float scale = bursts[base+1].y;
    float t = burst.w;
    age = t;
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
        spin = (a-.5)*.8+t*(c-.5)*.65;
        layer = vec4(smokeFrame,.51*(1.0-smoothstep(.39,1.48+.75*b,t)),0,0);
    } else if (n == 41) {
        // One upright plume. The baked flow runs at a constant rate through the fade.
        float swell = 1.0-exp(-2.1*max(t-.52,0.0));
        offset = vec3(.26*t*t,rise-.8-.54*swell,0);
        size = vec2(3.65,3.95)+vec2(2.2,2.05)*swell+.32*t;
        local.x *= a>.5 ? 1.0 : -1.0;
        float opacity = smoothstep(.51,.92,t)*(1.0-smoothstep(1.18,2.48,t));
        layer = vec4(28.0+35.0*clamp((t-.51)/1.97,0.0,1.0),opacity,0,-1);
    } else if (n == 53 || n == 54) {
        offset.y = n == 53 ? rise : .55;
        size = n == 53 ? vec2(3.0+4.0*expand) : vec2(4.4,1.9);
        layer = vec4(0,(n==53 ? .8 : .33)*(1.0-smoothstep(.0,n==53 ? .66 : .35,t)),0,2);
    } else {
        bool spark = n < 104;
        float travel = 1.0-exp(-2.55*t);
        // Keep some flecks close to the fireball while widening the outer spray.
        float reach = spark ? 13.5 : 12.5;
        offset = radial*mix(1.8,reach,a)*travel;
        offset.y = .46+(3.0+11.8*b)*travel-5.35*t*t;
        spin = angle+7.0*t;
        size = spark ? vec2(.058+.071*c) : vec2(.026+.041*c,.055+.039*a);
        softness = .06;
        float life = spark ? .54+.92*b : 1.95;
        float opacity = smoothstep(.045,.16,t)*(1.0-smoothstep(.61*life,life,t));
        layer = vec4(0,opacity*smoothstep(-.12,.25,offset.y),c,spark ? 3 : 4);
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
    gl_Position = Projection*center;
}
