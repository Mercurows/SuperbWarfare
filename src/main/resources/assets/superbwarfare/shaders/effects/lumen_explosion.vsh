#version 330

// EffectHandle.setMaterialParameters populates EffectFrame, not the per-particle
// MaterialData attribute (which is sampled from the emitter's custom curves).
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };

flat out vec2 depthTerms;
out vec2 local;
out float plumeHeight;
out vec3 smokeLight;
out vec2 pixelGrid;
flat out float gridScale;
flat out mat2 gridToLocal;
flat out vec4 layer; // atlas frame, opacity, heat bias, kind
flat out float age;
flat out float ember;
flat out float fireLoss;
flat out float softness;

const vec2 corners[6] = vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
float hash(float x) {
    x = fract(x * .1031);
    x *= x + 33.33;
    return fract(x * (x + x));
}

vec3 blastLight(float rgb) {
    return vec3((ivec3(int(rgb)) >> ivec3(0,8,16)) & ivec3(255)) / 255.0;
}

vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {
    mat4 View = ModelViewMat;
    mat4 Projection = ProjMat;
    depthTerms = vec2(Projection[3].z, Projection[2].z);
    const int instancesPerBurst = 176;
    int slot = gl_InstanceID % instancesPerBurst;
    // Composite the extra billows above the core but below flashes and sparks.
    int n = slot < 42 ? slot : (slot < 90 ? slot + 86 : slot - 48);
    vec4 burst = vec4(Center, MaterialParameters.x);
    float seed = floor(abs(MaterialParameters.y)*.5);
    float scale = abs(MaterialParameters.y)-2.0*seed;
    bool compact = MaterialParameters.y < 0.0;
    // Only ballistic slots retain their original time. Slots 55–70 are smoke tufts.
    bool flying = (n >= 42 && n < 53) || (n >= 71 && n < 128);
    float t = flying ? burst.w : burst.w*1.1;
    // Advance only the residual plume's erosion and billow fade, not its rise.
    float decay = compact ? t+.36*smoothstep(.98,1.64,t) : t;
    age = t;
    // Use burst time, not the slowed thermal clock, for the red transition.
    ember = smoothstep(.76,.98,t);
    // Reuse 16 spark slots for independent tufts peeling off the jets.
    bool tuft = n >= 55 && n < 71;
    if (tuft) n -= 55;
    // Separate the two tiers' texture phases even when their input seeds match.
    // Resolve tuft indices first so each tuft still follows its own jet.
    if (compact) seed = 1000.0*hash(seed+17.37);
    float id = float(n) + seed;
    float a = hash(id), b = hash(id+197.1), c = hash(id+42.5);
    float angle = float(n)*2.39996 + seed;
    if (compact && n < 12) {
        // Broken fans: two tight sprays and scattered outliers.
        angle = seed + (n < 5 ? .94*a : (n < 9 ? 2.48+1.35*a : 4.25+1.76*a));
    }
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
        // Turn from a low inward sweep into a vertical plume. Horizontal
        // velocity dies away before the smoke reaches the column axis.
        if (compact) {
            // Four opposing pairs keep the expanding skirt centred at every seed.
            // smokeFrame was sampled per sheet; keep erosion independent as well.
            float pairIndex = float((n-16)/2);
            float key = seed+16.0+2.0*pairIndex;
            a = hash(key);
            b = hash(key+197.1);
            c = hash(key+42.5);
            float axis = seed+.785398*pairIndex+.24*(hash(key+61.3)-.5);
            radial = vec3(cos(axis),0,sin(axis))*(n%2 == 0 ? 1.0 : -1.0);
        }
        float clock = compact ? t*.88 : t;
        float u = clamp((clock-.23-.16*c)/(1.35+.17*b),0.0,1.0);
        if (compact) {
            // Start inside the stem. Follow its rise instead of accelerating off the ground.
            float curl = smoothstep(.03,.89,u);
            offset = radial*(1.12+.84*a)*(1.0-.37*curl)*expand;
            offset.y = (.45+.12*b)*rise-.46*expand;
            vec2 drift = vec2(.26*t*t,0)+vec2(cos(seed),sin(seed))*.74*smoothstep(.46,1.63,t);
            offset.xz += drift*(.54+.24*curl);
            size = vec2(.72-.10*curl,.86+.16*curl)*((1.65+c)*expand+.18*t);
        } else {
            float bend = u*u*(2.0-u);
            float pull = bend*(2.0-bend);
            float lift = bend*(.20+.80*bend);
            offset = radial*mix(3.0+2.4*a,.64+.50*b,pull)*expand;
            offset.y = (.4+b)*expand+lift*(4.4+1.25*a);
            size = vec2(1.0-.39*pull,1.0+.38*pull)*((1.65+c)*expand+.27*t);
        }
        layer = vec4(smokeFrame,.48*(1.0-smoothstep(.38,.94,u)),hash(id),.125);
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
        float breakup = clamp((decay-1.54)/.92,0.0,1.0);
        float opacity = smoothstep(.51,.92,t)*(1.0-smoothstep(1.18,2.48,min(decay,1.54)));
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
            float opacity = smoothstep(.035,.48+.18*f,u)*(1.0-smoothstep(1.12+.35*a,1.72+.52*e,decay));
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
    if (compact) {
        // Narrow streaks over a low dust skirt, then a compact rising crown.
        // One wind axis per burst ties the two rising lobes to their smoke trail.
        vec3 drift = vec3(cos(seed),0,sin(seed));
        if (n < 16) {
            size.x *= .62;
            layer.y *= n < 12 ? .82 : 0.0;
        } else if (layer.w == 1.0) {
            float lift = smoothstep(.12,.85,t);
            // Break up HUGE's single tall central cap into staggered hot pockets.
            float side = n%3 == 0 ? -1.0 : 1.0;
            // Grow into the crown's footprint; never pull the edges back to cool.
            float bloom = smoothstep(.06,1.04,t);
            offset.xz = (.69*offset.xz + drift.xz*side*expand*(.78+.58*c))*mix(.31,.53,bloom);
            offset.xz += drift.xz*.74*smoothstep(.46,1.63,t);
            offset.y = mix(offset.y,rise+.95*(b-.5),.54*lift)+side*.47*expand;
            size *= vec2(.53+.22*bloom,(.73+.16*c)*(.80+.20*bloom));
            if (n == 28) {
                offset.y -= .55*expand;
                size *= vec2(.87,.72);
                layer.z -= .09;
            } else if (n >= 128) {
                layer.y *= .36+.64*smoothstep(.12,.43,t);
                layer.z += .09*lift;
            }
            // Quench LARGE after ignition without accelerating its outward motion.
            float quench = .32*max(t-.40,0.0);
            age += quench;
            // Finish cooling to dark red before breakup removes the bright rim.
            ember = smoothstep(.43,.67+.065*b,t);
            // As the wave clears, let smoke show through even stacked fire sheets.
            layer.y *= 1.0-.76*smoothstep(.27,.71,t);
            layer.y *= 1.0-smoothstep(.93,1.32,t+quench);
        } else if (layer.w == .25) {
            float bank = dot(offset.xz,drift.xz);
            offset.xz += drift.xz*(.44*expand-.18*bank);
            size.y *= .54+.41*a;
            offset.y *= .62+.36*c;
            layer.y *= 1.0-smoothstep(.86,1.98,t);
        } else if (n == 41 || layer.w == .375) {
            offset.xz *= .83;
            float curl = smoothstep(.46,1.63,t);
            offset.xz += drift.xz*curl*(n == 41 ? .74 : 2.9*b-.62);
            size *= n == 41 ? vec2(.81,.75) : vec2(.89,.79+.21*a);
            layer.y *= .72+.28*smoothstep(.94,1.52,t);
        } else if (n == 53) {
            layer.y *= .66*(1.0-smoothstep(.04,.27,t));
        } else if (layer.w >= 3.0) {
            if (a < .23) layer.y = 0.0;
            size *= .86;
        }
    }
    // Keep the ignition and expansion in real time; slow only thermal decay.
    fireLoss = 0.0;
    if (layer.w == 1.0) {
        // Drive breakup from the pocket's unscaled age, not its thermal clock.
        fireLoss = smoothstep(.53+.10*b,1.40+.14*a,age);
        age -= .74*max(age-.24,0.0);
    }
    vec4 center = View*vec4(burst.xyz+offset*scale,1);
    if (layer.y < .002 || center.z >= -.02) {
        return Center - position;
    }
    float cs = cos(spin), sn = sin(spin);
    vec2 delta = mat2(cs,sn,-sn,cs)*(corners[gl_VertexID]*size);
    // Height above the burst, independent of billboard rotation and camera pitch.
    plumeHeight = offset.y + dot(View[1].xy,delta);
    // Interpolate in world height. Only the initial flash lights the smoke from within.
    vec3 ambient = mix(blastLight(MaterialParameters.z), blastLight(MaterialParameters.w), clamp((plumeHeight-1.0)/7.0,0.0,1.0));
    float clock = burst.w*1.1;
    float flash = .32*(1.0-smoothstep(0.0,.23,clock)) + .68*(1.0-smoothstep(.44,.98,clock));
    smokeLight = mix(ambient,vec3(1.0),flash*vec3(.90,.57,.27));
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
    return Center - position + scale*(offset + transpose(mat3(View))*vec3(delta,0.0));
}

#if LFX_PARTICLE_MOTION
vec3 lfx_material_vertex_previous(vec3 position, vec3 particleCenter) {
    return lfx_material_vertex_current(position, particleCenter);
}
#endif
