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

// The first ten bits of MaterialParameters.y are the random seed.
const int MINI = 0, SMALL = 1, MEDIUM = 2, LARGE = 3, HUGE = 4, GIANT = 5, EPIC = 6;
const int counts[7] = int[7](13,18,72,345,345,700,700);
const vec3 dust = vec3(.667,.631,.592);

bool campSmoke(float t, float key, vec3 r, vec3 spread, float height, float speed,
               inout vec3 offset, inout float radius) {
    float life = 80.0+floor(50.0*r.y);
    if (t >= life) return false;
    offset = gaussian(key)*spread+gaussian(key+713.0)*speed*t;
    offset.y += height+.002*r.x*t-.0000015*t*(t+1.0);
    radius *= 3.0;
    particleFrame = 36+int(12.0*random01(key+561.0));
    particleTint.a = .9-.015*max(0.0,floor(t)-life+61.0);
    return true;
}

bool explosion(float t, float key, vec3 r, float spread, float height, inout vec3 offset, inout float radius) {
    float life = 6.0+floor(4.0*r.y);
    if (floor(t) > life) return false;
    offset = gaussian(key)*spread;
    offset.y += height;
    radius = max(.1,2.0-gaussian(key+713.0).x);
    particleFrame = 20+int(floor(t)*15.0/life);
    particleTint.rgb = vec3(.4+.6*r.x);
    return true;
}

void star(float t, inout float radius) {
    radius *= .75;
    particleFrame = 12+int(mod(floor(t*.5),8.0)+1.0)*7/8;
}

// Reconstruct smoke along the same ballistic path as its parent fragment.
bool debris(int tier, int index, int sampleIndex, float seed, float t, float variation,
            inout vec3 offset, inout float radius) {
    bool epic = tier == EPIC;
    bool medium = tier == MEDIUM;
    float life = medium ? 12.0 : (epic ? 200.0 : 60.0);
    float speed = medium ? .8 : (epic ? 3.2 : 1.6);
    float key = seed+float(index)+840.0;
    float lag = sampleIndex == 0 ? 0.0 : (float(sampleIndex)-.5)*min(t/3.0,epic ? 6.0 : 3.0);
    float birth = t-lag;
    if (birth >= life || birth < 0.0) return false;
    offset = displacement(speed*gaussian(key),vec3(.9408,.9408,.9702),.04,birth);
    offset.y += .5;
    if (offset.y < 0.0) return false;
    if (sampleIndex == 0) {
        star(t,radius);
        radius *= pow(.99,t);
    } else {
        offset.y += .175;
        float fade = medium ? .75 : (epic ? .96 : .91);
        float size = medium ? .1 : (epic ? 1.1 : .4);
        vec3 color = medium ? vec3(.5,.2,0) : vec3(.5,.43,.16);
        flare(lag,life,(epic ? 12.0 : 8.0)+floor(8.0*random01(key)),color*pow(.92,birth),
              fade*pow(.994,birth),size*pow(.99,birth),medium ? .01 : (epic ? .035 : .017),variation,radius);
    }
    return true;
}

// MINI, SMALL and MEDIUM have distinct smoke, explosion and spark counts.
bool compactBurst(int tier, int slot, float seed, float t, float key, vec3 r,
                  inout vec3 offset, inout float radius) {
    bool mini = tier == MINI;
    bool medium = tier == MEDIUM;
    float variation = radius;
    float h = medium ? 1.0 : 0.0;
    int camp = mini ? 2 : 3;
    int smoke = mini ? 1 : (medium ? 6 : 4);
    int blasts = medium ? 4 : 2;
    int sparks = mini ? 7 : 8;
    if (slot < camp) {
        return campSmoke(t,key,r,medium ? vec3(.2,1,.2) : vec3(.1),h,.02,offset,radius);
    } else if (slot < camp+smoke) {
        float life = floor(20.0/(.2+.8*r.y));
        if (t >= life) return false;
        offset = gaussian(key)*(medium ? vec3(.8,1,.8) : vec3(.2));
        offset += displacement(.02*gaussian(key+713.0),vec3(.96),-.004,t);
        offset.y += h;
        radius *= 1.875*min(1.0,32.0*t/life);
        particleFrame = 55-int(7.0*floor(t)/life);
        particleTint.rgb = vec3(.3*r.x);
    } else if (slot < camp+smoke+blasts) {
        return explosion(t,key,r,medium ? 1.0 : .05,h,offset,radius);
    } else if (slot < camp+smoke+blasts+sparks) {
        if (t >= 20.0+floor(40.0*r.y)) return false;
        offset = displacement(.98*(.4+.2*float(tier))*gaussian(key),vec3(.98),.04,t);
        offset.y += .2*h;
        if (offset.y < 0.0) return false;
        star(t,radius);
    } else if (mini) {
        if (t >= 4.0) return false;
        particleFrame = 56;
        radius = 7.1*sin(.785398*t);
        particleTint.a = .6-.125*t;
    } else if (!medium || slot >= 70) {
        bool warm = slot == 71;
        flare(t,10.0,1.0,warm ? vec3(1,.9,.8) : vec3(1),.25,
              medium ? (warm ? 8.0 : 6.0) : 4.0,warm ? .4 : .2,variation,radius);
    } else if (slot == 21) {
        offset = gaussian(key)*vec3(.75,1.2,.75)+displacement(.03*gaussian(key+713.0),vec3(.98),-.002,t);
        offset.y += .5;
        flare(t,40.0,1.0,vec3(.5,.25,0),.85,1.0,.25,variation,radius);
    } else if (slot < 38) {
        offset = gaussian(key)*vec3(2.4,.05,2.4)+displacement(.012*gaussian(key+713.0),vec3(.98),-.002,t);
        flare(t,40.0,8.0+floor(16.0*r.x),dust,.85,.6+.8*r.y,.002,variation,radius);
    } else {
        return debris(tier,(slot-38)%8,(slot-38)/8,seed,t,variation,offset,radius);
    }
    return true;
}

bool shockRing(bool epic, float t, vec3 r, inout vec3 offset, inout float radius) {
    float life = (epic ? 43.0 : 3.0)+floor(3.0*r.y);
    if (floor(t)*2.0 >= life) return false;
    float angle = r.x*6.283185;
    offset = displacement(vec3(cos(angle),0,sin(angle))*(epic ? 24.0 : 20.0),vec3(.833),0.0,t);
    offset.y = epic ? 1.0 : .2;
    radius *= epic ? 10.0 : 6.0;
    particleFrame = 55-int(14.0*floor(t)/life);
    particleTint.a = 1.0-floor(t)*2.0/life;
    return true;
}

// Invert the cumulative count 1+2+...+n for the delayed particle waves.
float waveAt(float index) {
    return floor((1.0+sqrt(1.0+8.0*index))*.5);
}

bool giantBurst(int slot, float seed, float t, float key, vec3 r, inout vec3 offset, inout float radius) {
    float variation = radius;
    if (slot < 40) {
        bool column = slot < 20;
        return campSmoke(t,key,r,column ? vec3(.75,2.2,.75) : vec3(12,.001,12),
                         column ? 1.0 : .25,column ? .02 : .01,offset,radius);
    } else if (slot < 70) {
        return explosion(t,key,r,5.0,1.0,offset,radius);
    } else if (slot < 102) {
        bool warm = slot >= 90;
        offset = gaussian(key)*vec3(5.2,1.5,5.2)+displacement(.03*gaussian(key+713.0),vec3(.98),-.002,t);
        offset.y += 1.0;
        flare(t,100.0,warm ? 2.0 : 1.0,warm ? vec3(.25,.125,0) : vec3(.6,.58,.57),
              .89,2.0,warm ? .8 : .6,variation,radius);
    } else if (slot < 177) {
        offset = gaussian(key)*vec3(10,.05,10.2)+displacement(.024*gaussian(key+713.0),vec3(.98),-.002,t);
        flare(t,50.0,8.0+floor(16.0*r.x),dust,.86,.6+.8*r.y,.003,variation,radius);
    } else if (slot < 217) {
        float i = slot < 187 ? waveAt(float(slot-177)) : float(5+(slot-187)/5);
        float age = t-i;
        if (age < 0.0) return false;
        float width = 3.0+.01*i*i;
        offset = gaussian(key)*vec3(width,.5,width)+displacement(.09*gaussian(key+713.0),vec3(.98),-.002,age);
        offset.y += 1.0+2.2*i-.05*i*i;
        flare(age,4.0*i,2.0,vec3(.5,.25,0)*(1.0-.1*i),.87,2.4+.03*i*i,.3+.04*i,variation,radius);
    } else if (slot < 367) {
        float i = waveAt(float(slot-217)*55.0/150.0);
        if (t < i) return false;
        offset = gaussian(key)*vec3(i+10.0,.05,i+10.0);
        offset.y -= .5;
        flare(t-i,80.0,4.0+floor(12.0*r.x),dust,.93,1.2+1.8*r.y,.02,variation,radius);
    } else if (slot < 517 && t < 3.0) {
        return shockRing(false,t,r,offset,radius);
    } else if (slot < 597) {
        int index = slot < 517 ? slot-367 : slot-517;
        return debris(GIANT,index%80,slot < 517 ? 1+index/80 : 0,seed,t,variation,offset,radius);
    } else if (slot < 697) {
        if (t >= 20.0+floor(40.0*r.y)) return false;
        offset = displacement(1.96*gaussian(key),vec3(.98),.04,t);
        offset.y += .2;
        if (offset.y < 0.0) return false;
        star(t,radius);
    } else {
        bool wave = slot == 697, warm = slot == 699;
        offset.y = wave ? 3.0 : 0.0;
        flare(t,wave ? 10.0 : 15.0,wave ? 2.0 : 1.0,warm ? vec3(1,.9,.8) : vec3(1),
              wave ? .5 : .4,wave ? 4.0 : (warm ? 26.0 : 18.0),wave ? 30.0 : (warm ? .7 : .35),variation,radius);
    }
    return true;
}

// Stratified samples preserve the original 24-tick sequence without scheduling
// thousands of client tasks. The expanding ring later supplies debris trails.
bool epicBurst(int slot, float seed, float t, float key, vec3 r, inout vec3 offset, inout float radius) {
    float variation = radius;
    if (slot < 183) {
        float i = waveAt(float(slot)*276.0/183.0);
        if (t < i || t >= i+100.0) return false;
        offset = gaussian(key)*vec3(5.0*i,.05,5.0*i);
        offset.y -= 1.0;
        flare(t-i,100.0,4.0+floor(12.0*r.x),dust,.95,4.0+6.0*r.y,.02,variation,radius);
    } else if (slot < 327 && t < 23.0) {
        return shockRing(true,t,r,offset,radius);
    } else if (slot < 423) {
        int index = slot < 327 ? slot-183 : slot-327;
        return debris(EPIC,index%96,slot < 327 ? 1+index/96 : 0,seed,t,variation,offset,radius);
    } else if (slot < 519) {
        float i = float((slot-423)/8);
        if (t < i) return false;
        bool column = (slot-423)%8 < 4;
        float width = column ? 4.5-.15*i : 6.0+1.2*i;
        offset = gaussian(key)*vec3(width,column ? 1.2 : .7,width);
        offset.y += column ? 5.0*i : .5;
        float heat = column ? .6-i/24.0 : .4-i/48.0;
        flare(t-i,200.0,14.0,vec3(heat,.5*heat,0),.95,column ? 2.6 : 2.1,.075,variation,radius);
    } else if (slot < 687) {
        // Three overlapping cap layers, spread over ticks 9..15.
        int layer = (slot-519)%3;
        float k = waveAt(float((slot-519)/6));
        float age = t-8.0-k;
        if (age < 0.0) return false;
        float width = 3.0+(1.1+.1*float(layer))*k;
        float height = vec3(3.2,1.5,1.3)[layer]+vec3(.5,.4,.3)[layer]*k;
        offset = gaussian(key)*vec3(width,height,width);
        offset.y += vec3(50,54,44)[layer];
        flare(age,200.0,13.0+float(layer),vec3(.25,.125,0)*exp2(-float(layer)),
              .95-.01*float(layer),layer == 2 ? 4.5 : 8.0,vec3(.025,.007,.01)[layer],variation,radius);
    } else if (slot < 699) {
        float age = t-float((slot-687)/2);
        if (age < 0.0) return false;
        bool warm = slot%2 == 0;
        offset = 2.0*gaussian(key);
        if (warm) offset.y += 3.0;
        flare(age,warm ? 40.0 : 20.0,warm ? 12.0 : 4.0,warm ? vec3(1,.9,.8) : vec3(1),
              warm ? .87 : .5,warm ? 100.0 : 45.0,.4,variation,radius);
    } else {
        offset.y = 3.0;
        flare(t,50.0,8.0,vec3(1),.9,60.0,80.0,variation,radius);
    }
    return true;
}

vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {
    // One fixed burst per handle. Keep in sync with the JSON burst size.
    int tier = clamp(int(MaterialParameters.y) >> 10,MINI,EPIC);
    float seed = float(int(MaterialParameters.y) & 1023)*7.0;
    int slot = gl_InstanceID % counts[tier];
    float t = MaterialParameters.x;
    bool large = tier == LARGE;
    vec3 hidden = Center - position;
    particleFrame = 0;
    particleTint = vec4(1);
    particleUV = vec2(0);
    // Skip ten IDs: LARGE leaves the gap after its dust, HUGE after its smoke.
    if (large || tier == HUGE) {
        if (slot >= (large ? 112 : 20)) slot += 10;
        if (t >= 60.0 && slot >= 30 && (slot < 40 || slot >= 52)) return hidden;
    }
    float key = seed + float(slot);
    float a = random01(key+6.0), b = random01(key+87.0), c = random01(key+19.0);
    float variation = .1+.1*c;
    float radius = variation;
    vec3 offset = vec3(0);
    float roll = a*.031416;

    if (tier <= MEDIUM) {
        if (!compactBurst(tier,slot,seed,t,key,vec3(a,b,c),offset,radius)) return hidden;
    } else if (tier == GIANT) {
        if (!giantBurst(slot,seed,t,key,vec3(a,b,c),offset,radius)) return hidden;
    } else if (tier == EPIC) {
        if (!epicBurst(slot,seed,t,key,vec3(a,b,c),offset,radius)) return hidden;
    } else if (slot < 30) {
        bool column = slot < 10;
        float width = column ? (large ? .5 : .75) : (large ? 5.0 : 8.0);
        vec3 spread = vec3(width,column ? (large ? 2.0 : 2.2) : .001,width);
        if (!campSmoke(t,key,vec3(a,b,c),spread,column ? 1.0 : .25,column ? .02 : .01,offset,radius)) return hidden;
    } else if (slot < 40) {
        if (!explosion(t,key,vec3(a,b,c),large ? 1.5 : 2.5,1.0,offset,radius)) return hidden;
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
        float path = seed+float(index)+272.0;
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
    const float lightSpan[7] = float[7](1.0,1.0,3.0,7.0,7.0,17.0,53.0);
    vec3 ambient = mix(lightSample(MaterialParameters.z),lightSample(MaterialParameters.w),
                       clamp((offset.y-1.0)/lightSpan[tier],0.0,1.0));
    if (particleFrame < 12) particleTint.rgb *= mix(ambient,vec3(1),particleTint.a);
    if (particleFrame >= 36 && particleFrame != 56) particleTint.rgb *= ambient;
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
