#version 330

layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
flat out int particleFrame;
flat out vec4 particleTint;
out vec2 particleUV;

const vec2 quad[6] = vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));

// Spawn offsets and velocities are independent Gaussians, as in ParticleTool.sendParticleClient.
float random01(float key) {
    float p = fract(key * .1031);
    p *= p + 33.33;
    return fract(p * (p + p));
}

vec3 gaussian(float key) {
    vec3 u = vec3(random01(key), random01(key+173.0), random01(key+391.0));
    vec3 v = vec3(random01(key+57.0), random01(key+298.0), random01(key+429.0));
    return sqrt(-2.0*log(max(u,vec3(.0001)))) * cos(6.283185*v);
}

vec3 lightSample(float value) {
    return vec3((ivec3(int(value)) >> ivec3(0,8,16)) & ivec3(255)) / 255.0;
}

// Sum tick velocities after gravity and friction; interpolate only the last move.
vec3 displacement(vec3 velocity, vec3 friction, float gravity, float ticks) {
    float n = floor(ticks);
    vec3 retention = pow(friction,vec3(n));
    vec3 travel = (1.0-retention)/(1.0-friction) + fract(ticks)*retention;
    vec3 delta = velocity*travel;
    delta.y -= gravity*(ticks-friction.y*travel.y)/(1.0-friction.y);
    return delta;
}

// CustomFlareParticle: frame and colour advance on ticks, not render frames.
void flare(float time, float life, float speed, vec3 target, float fade, float initial,
           float growth, float variation, out float radius) {
    float n = floor(time);
    particleFrame = n < 1.0 ? 0 : int(mod(floor(n/speed),12.0)+1.0)*11/12;
    particleTint.rgb = mix(target,vec3(1),pow(vec3(.90,.85,.80),vec3(n)));
    particleTint.a = n < life ? pow(fade,n) : 0.0;
    radius = initial*14.0*variation + growth*n;
}

vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {
    // One fixed burst per handle. Keep in sync with the JSON burst size.
    int slot = gl_InstanceID % 345;
    float t = MaterialParameters.x;
    bool large = MaterialParameters.y < 0.0;
    vec3 hidden = Center - position;
    // Skip ten IDs: LARGE leaves the gap after its dust, HUGE after its smoke.
    if (slot >= (large ? 112 : 20)) slot += 10;
    if (t >= 60.0 && slot >= 30 && (slot < 40 || slot >= 52)) return hidden;
    float key = abs(MaterialParameters.y)*7.0 + float(slot);
    float a = random01(key+6.0), b = random01(key+87.0), c = random01(key+19.0);
    float variation = .1+.1*c;
    float radius = variation;
    vec3 offset = vec3(0);
    float roll = a*.031416;
    particleTint = vec4(1);

    if (slot < 30) {
        // CAMPFIRE_COSY_SMOKE: loose central column and a thin ground scatter.
        float life = 80.0+floor(50.0*b);
        if (t >= life) return hidden;
        bool column = slot < 10;
        float width = column ? (large ? .5 : .75) : (large ? 5.0 : 8.0);
        offset = gaussian(key)*vec3(width,column ? (large ? 2.0 : 2.2) : .001,width);
        offset.y += column ? 1.0 : .25;
        offset += gaussian(key+713.0)*(column ? .02 : .01)*t;
        offset.y += .002*a*t - .0000015*t*(t+1.0);
        radius *= 3.0;
        particleFrame = 36+int(12.0*random01(key+561.0));
        particleTint.a = .9-.015*max(0.0,floor(t)-life+61.0);
    } else if (slot < 40) {
        // Vanilla explosion is stationary. xSpeed controls the sprite diameter.
        float life = 6.0+floor(4.0*b);
        if (floor(t) > life) return hidden;
        offset = gaussian(key)*(large ? 1.5 : 2.5);
        offset.y += 1.0;
        radius = max(.1,2.0-gaussian(key+713.0).x);
        particleFrame = 20+int(floor(t)*15.0/life);
        particleTint.rgb = vec3(.4+.6*a);
    } else if (slot < 52) {
        int i = slot-40;
        if (large && i >= 6) return hidden;
        bool warm = i >= (large ? 4 : 8);
        offset = gaussian(key)*vec3(1.3,1.7,1.3);
        offset.y += 1.0;
        offset += displacement(.03*gaussian(key+713.0),vec3(.98),-.002,t);
        flare(t,(large ? 40.0 : 60.0)+(warm ? 20.0 : 0.0),warm ? 3.0 : 1.0,
              warm ? vec3(.25,.125,0) : vec3(.60,.58,.57),large ? .88 : .90,
              1.0,(large ? .20 : .40)+(warm ? .05 : .10),variation,radius);
    } else if (slot < 67) {
        // Five queued bursts of 1, 2, 3, 4 and 5 flares, one tick apart.
        float wave = floor((1.0+sqrt(1.0+8.0*float(slot-52)))*.5);
        float age = t-wave;
        if (age < 0.0) return hidden;
        float width = large ? 1.1 : 1.5;
        offset = gaussian(key)*vec3(width,large ? .4 : .5,width);
        offset.y += large ? 1.3+.8*wave : 2.0+1.2*wave;
        offset += displacement(.06*gaussian(key+713.0),vec3(.98),-.002,age);
        flare(age,(large ? 8.0 : 10.0)*wave,4.0,vec3(.5,.25,0)*(1.0-.2*wave),
              large ? .85 : .90,large ? .7+.08*wave : 1.0+.1*wave,
              large ? .25 : .35,variation,radius);
    } else if (slot < 122) {
        if (t >= 50.0 || (large && slot >= 97)) return hidden;
        offset = gaussian(key)*(large ? vec3(3.2,.05,3.2) : vec3(4,.05,4.2));
        offset += displacement(.024*gaussian(key+713.0),vec3(.98),-.002,t);
        flare(t,50.0,8.0+floor(16.0*a),vec3(.667,.631,.592),.86,.6+.8*b,.003,variation,radius);
    } else if (slot < 272 && t < 3.0) {
        // CustomCloudParticle advances age twice per tick, with two drag factors.
        float life = 3.0+floor(3.0*b);
        if (floor(t)*2.0 >= life) return hidden;
        float angle = a*6.283185;
        offset = displacement(vec3(cos(angle),0,sin(angle))*(large ? 12.0 : 16.0),vec3(.833),0.0,t);
        offset.y = .2;
        radius *= large ? 2.0 : 3.0;
        particleFrame = 55;
        particleTint.a = 1.0-floor(t)*2.0/life;
    } else if (slot < 312) {
        // Reuse the expired cloud ring for six smoke samples on each upward path.
        // Pair positive and negative launches to keep the Gaussian distribution.
        bool trail = slot < 272;
        int index = trail ? (slot-122)%20 : (slot-272)%20;
        if ((large && index >= 13) || (trail && slot >= 242)) return hidden;
        float path = abs(MaterialParameters.y)*7.0+float(index)+272.0;
        vec3 velocity = .8*gaussian(path);
        velocity.y = abs(velocity.y)*(slot < 292 ? 1.0 : -1.0);
        // Distribute the samples along the last 18 ticks of travel. Older puffs
        // expand and darken while fresh ones stay close to the projectile.
        float lag = trail ? (float((slot-122)/20)+.5)*min(t/6.0,3.0) : 0.0;
        float birth = max(0.0,t-lag);
        offset = displacement(velocity,vec3(.9408,.9408,.9702),.04,birth);
        offset.y += trail ? .675 : .5;
        if (offset.y < 0.0) return hidden;
        if (trail) {
            flare(lag,60.0,8.0+floor(8.0*b),vec3(.5,.43,.16)*pow(.92,birth),
                  .91*pow(.994,birth),.13*pow(.99,birth),.014,variation,radius);
        } else {
            radius *= .75*pow(.99,t);
            particleFrame = 12+int(mod(floor(t*.5),8.0)+1.0)*7/8;
        }
    } else if (slot < 352) {
        if ((large && slot >= 332) || t >= 20.0+floor(40.0*b)) return hidden;
        offset = displacement(1.176*gaussian(key),vec3(.98),.04,t);
        offset.y += .2;
        if (offset.y < 0.0) return hidden;
        radius *= .75;
        particleFrame = 12+int(mod(floor(t*.5),8.0)+1.0)*7/8;
    } else {
        if (t >= 10.0 || (slot == 352 && large)) return hidden;
        bool wave = slot == 352;
        bool warm = slot == 354;
        offset.y = wave ? 3.0 : 0.0;
        float size = wave ? 3.0 : (warm ? (large ? 12.0 : 17.0) : (large ? 8.0 : 12.0));
        flare(t,10.0,wave ? 2.0 : 1.0,warm ? vec3(1,.9,.8) : vec3(1),wave ? .50 : .25,
              size,wave ? 20.0 : (warm ? .6 : .3),variation,radius);
    }

    if (particleTint.a < .003 || (ModelViewMat*vec4(Center+offset,1)).z >= -.02) return hidden;
    vec3 ambient = mix(lightSample(MaterialParameters.z),lightSample(MaterialParameters.w),
                       clamp((offset.y-1.0)/7.0,0.0,1.0));
    if (particleFrame < 12) particleTint.rgb *= mix(ambient,vec3(1),particleTint.a);
    if (particleFrame >= 36) particleTint.rgb *= ambient;
    vec2 corner = quad[gl_VertexID];
    particleUV = .5+corner*vec2(-.5,-.5);
    vec2 xy = mat2(cos(roll),sin(roll),-sin(roll),cos(roll))*corner*radius;
    return hidden + offset + transpose(mat3(ModelViewMat))*vec3(xy,0);
}

#if LFX_PARTICLE_MOTION
vec3 lfx_material_vertex_previous(vec3 position, vec3 particleCenter) {
    return lfx_material_vertex_current(position, particleCenter);
}
#endif
