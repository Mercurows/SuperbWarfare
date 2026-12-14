#version 330 core

layout(std140) uniform BlastFrame {
    mat4 Projection;
    mat4 View;
    vec4 bursts[128];
};
uniform sampler2D BlastAtlas;
uniform sampler2D SceneDepth;
in vec2 local;
in float plumeHeight;
in vec3 smokeLight;
flat in vec4 layer;
flat in float age;
flat in float ember;
flat in float fireLoss;
flat in float softness;
out vec4 fragColor;

in vec2 pixelGrid;
flat in float gridScale;
flat in mat2 gridToLocal;

// Fixed in the burst's grid: animation changes coverage, never the random seed.
float fleck(vec2 cell) {
    vec3 p = fract(cell.xyx*vec3(.1031,.1030,.0973));
    p += dot(p,p.yzx+33.33);
    return fract((p.x+p.y)*p.z);
}

float clusterNoise(vec2 uv) {
    vec2 cell = floor(uv)+17.0;
    vec2 w = smoothstep(vec2(0),vec2(1),fract(uv));
    return mix(mix(fleck(cell),fleck(cell+vec2(1,0)),w.x),
               mix(fleck(cell+vec2(0,1)),fleck(cell+1.0),w.x),w.y);
}

vec4 tile(float frame, vec2 coord) {
    vec2 cell = vec2(mod(frame,8.0),floor(frame/8.0));
    vec2 uv = .5 + vec2(.497,-.497)*coord;
    // Clamp filtering to the current frame even at 64 pixels per tile.
    vec2 inset = 4.0 / vec2(textureSize(BlastAtlas,0));
    return texture(BlastAtlas,(cell+clamp(uv,inset,1.0-inset))/8.0);
}

void main() {
    float depth = texelFetch(SceneDepth,ivec2(gl_FragCoord.xy),0).r;
    if (depth <= gl_FragCoord.z) discard;
    float sceneDistance = Projection[3].z / (2.0*depth-1.0+Projection[2].z);
    float fade = smoothstep(0.0,softness,sceneDistance-1.0/gl_FragCoord.w)*layer.y;
    float r2 = dot(local,local);
    vec3 rgb;
    float alpha;
    if (layer.w < 1.5) {
        vec2 coord = local + gridToLocal*(.5-fract(pixelGrid));
        if (layer.w == .25) {
            // Map a tapered bank into the round atlas puff, with rolling notches
            // on the crest and flanks but a comparatively flat contact edge.
            float ridge = clusterNoise(coord*4.7+vec2(layer.z*13.0,-age*.9))-.5;
            float top = smoothstep(-.52,.38,coord.y);
            vec2 bank = vec2(coord.x/(.91-.52*coord.y),coord.y*1.15);
            float radius = mix(max(abs(bank.x),abs(bank.y)),length(bank),.16);
            radius *= 1.0+ridge*(.20+.48*top);
            coord = bank*(radius/max(length(bank),.001));
        }
        float curl = 0.0;
        if (layer.w == .375) {
            curl = clusterNoise(coord*2.6+vec2(layer.z*17.0,-age*.83))-.5;
            coord += vec2(.28,-.25)*curl;
            coord *= 1.04+.56*curl;
        }
        bool breaking = layer.w < -.5 && layer.z > 0.0;
        vec2 lift = vec2(0.0);
        if (breaking) {
            // Trace the trailing lobes back through a faster updraft below the crown.
            // Bend the flow inward at the foot and outward as it reaches the cap.
            float side = smoothstep(-.21,.21,coord.x)*2.0-1.0;
            float lower = 1.0-smoothstep(-.54,.34,coord.y);
            float roll = sin(6.2*coord.y-3.4*layer.z+.6*side);
            lift = lower*layer.z*vec2(side*(.14*roll-.065),.49+.09*sin(9.0*coord.x+2.0*layer.z));
            coord -= lift;
            if (any(greaterThan(abs(coord),vec2(1.0)))) discard;
        }
        vec4 puff = tile(floor(layer.x),coord);
        puff = mix(puff,tile(ceil(layer.x),coord),fract(layer.x));
        // Tiles 28–63 pack the continuous plume in GB and dust/jets in RA.
        if (layer.w < -.5) puff = vec4(puff.g,0.0,0.0,puff.b);
        else if (layer.w < .5) puff.b = puff.a*.53;
        if (puff.a < .055) discard;
        // Neighbouring pixels share a contour instead of punching individual holes.
        // Sample the same burst-space contours regardless of pixel density.
        vec2 clusterUV = (floor(pixelGrid)+.5)*gridScale/3.5;
        float islands = clusterNoise(clusterUV);
        float density = puff.a*mix(.55,1.0,layer.y);
        if (density < .055+(layer.w < -.5 ? .23 : .15)*islands) discard;
        if (layer.w == .125 && layer.y < .48) {
            // Rising gaps eat through the thin foot first, leaving drifting clumps.
            float loss = 1.0-layer.y/.48;
            vec2 flow = coord*vec2(3.25,4.1)+13.0*layer.z-vec2(.28,1.25)*loss;
            float shape = mix(clusterNoise(flow),clusterNoise(flow*1.96+8.3),.30);
            float remaining = .75*shape+.25*puff.a-(1.04-.18*coord.y)*loss;
            if (remaining <= 0.0) discard;
            fade *= smoothstep(.0,.13,remaining);
        }
        if (layer.w == .25 && layer.y < .46) {
            // Each bank has its own fade clock. Split thin areas first, keeping
            // the surviving clumps drifting along the ground as opacity falls.
            float loss = 1.0-layer.y/.46;
            vec2 drift = vec2((layer.z-.5)*1.6,.45)*loss;
            vec2 flow = coord*vec2(4.6,2.9)+layer.z*13.0-drift;
            float shape = mix(clusterNoise(flow),clusterNoise(flow*1.96+8.3),.30);
            float remaining = .78*shape+.22*puff.a-.89*loss;
            if (remaining <= 0.0) discard;
            fade *= smoothstep(.0,.095,remaining);
        }
        // Feather only the trailing stem. Break it into moving tufts before the
        // crown separates, letting the ground dust show through the gaps.
        if (layer.w < -.5 && coord.y < -.10) {
            float foot = (1.0-smoothstep(-.88,-.10,coord.y))*smoothstep(.82,1.42,age);
            float tuft = clusterNoise(coord*7.5-vec2(.42,1.34)*age);
            float coverage = 1.0-foot*(1.76-1.53*tuft);
            fade *= smoothstep(.12,.93,coverage)*(1.0-.34*foot);
        }
        if (fireLoss > 0.0) {
            // Coherent gaps rise through overlapping pockets, exposing smoke.
            // A smaller local contour keeps adjacent sheets from tearing in sync.
            vec2 flow = clusterUV*.72 - vec2(.26,2.35)*fireLoss;
            float shape = mix(clusterNoise(flow),clusterNoise(coord*5.4+layer.z*11.0),.32);
            float remaining = .76*shape+.16*puff.a+.08*puff.g-.98*fireLoss;
            if (remaining <= 0.0) discard;
            fade *= smoothstep(.0,.13,remaining);
        }
        if (breaking) {
            // Fade independently of density so thinning does not punch extra holes.
            fade *= 1.0-smoothstep(0.0,1.0,layer.z);
            // Erode in the same moving coordinates as the animated density.
            vec2 flow = coord*4.2 - vec2(.31,.53)*layer.z;
            float shape = mix(clusterNoise(flow),clusterNoise(flow*1.96+8.3),.32);
            float erosion = .81*layer.z + .20*smoothstep(.78,1.0,layer.z);
            float remaining = .74*shape + .26*puff.a - erosion;
            if (remaining <= 0.0) discard;
            fade *= smoothstep(0.0,.085,remaining);
        }
        // Three discrete swatches for both soot and ground dust.
        float shade = puff.r+.22*(.65-puff.a);
        if (layer.w == .375) {
            shade += (layer.z-.5)*.28+.14*coord.y+.39*curl;
            fade *= smoothstep(.16,.45,puff.a+.18*layer.y-.24*curl);
            fade *= mix(1.0,smoothstep(1.4,5.5,plumeHeight),smoothstep(.87,1.46,age));
        }
        float tone = .5*(step(.26,shade)+step(.52,shade));
        vec3 soot = mix(vec3(.056,.049,.045),vec3(.465,.440,.415),tone);
        vec3 dust = mix(vec3(.135,.078,.059),vec3(.43,.305,.22),tone);
        // Let curls of brown dust and soot overlap instead of cutting at one height.
        float h = plumeHeight + (puff.r-.45)*1.18 + (islands-.5)*1.45 + (.5-puff.a)*.55;
        rgb = mix(dust,soot,smoothstep(-.38,1.65,h))*smokeLight;
        alpha = mix(.65,1.0,step(.31,puff.a));
        rgb += vec3(.23,.065,.008)*step(.27,puff.b)*(1.0-smoothstep(.03,.59,age));
        if (layer.w > .5) {
            // Broad hot pockets under a cooling skin, with a slower red afterglow.
            float heat = puff.g + layer.z + .47*exp(-age*10.0) - age*(1.71-.5*puff.b);
            float burn = smoothstep(-.08,.035,heat);
            vec3 flame = mix(vec3(.78,.135,.035),vec3(1,.39,.04),smoothstep(.08,.12,heat));
            flame = mix(flame,vec3(1,.73,.11),smoothstep(.23,.28,heat));
            flame = mix(flame,vec3(1,.92,.44),smoothstep(.43,.48,heat));
            flame = mix(flame,vec3(1,.99,.83),smoothstep(.65,.71,heat));
            vec3 coal = mix(vec3(.27,.096,.014),vec3(.56,.235,.024),smoothstep(-.04,.32,heat));
            flame = mix(flame,coal,ember);
            // Lose chroma as the embers cool, without dimming the initial flame.
            float luma = dot(flame,vec3(.2126,.7152,.0722));
            flame = mix(flame,vec3(luma),.54*ember);
            rgb = mix(rgb,flame,burn) + vec3(.32,.068,.008)*puff.b*(1.0-smoothstep(.24,.78,age))*(1.0-ember);
            alpha = 1.0-(1.0-alpha)*(1.0-alpha);
        }
        rgb *= alpha;
    } else if (layer.w == 2.25) {
        // White-hot centre occludes the early jets; the thin shell and the
        // oblique pressure ring only add light. Ease back to the normal flash.
        float r = sqrt(r2);
        float wave = ember;
        float radius = 1.02+1.94*(1.0-exp(-26.0*age));
        float hot = 1.0-smoothstep(.075,.195,age);
        float pulse = 1.0-smoothstep(.095,.36,age);
        float nearFade = smoothstep(.6,4.0,1.0/gl_FragCoord.w);
        float core = r/radius;
        alpha = hot*nearFade*(1.0-smoothstep(.978,1.012,core));
        vec3 white = mix(vec3(1.0,.945,1.0),vec3(1.0,.77,.52),smoothstep(.86,1.0,core));
        float glow = .8*(1.0-smoothstep(.0,.66,age))*max(0.0,exp(-4.8*r2/(layer.x*layer.x))-.009);
        rgb = white*alpha + vec3(1.0,.48,.09)*glow*(1.0-alpha);
        float shell = r/(.77*wave);
        float rim = (.52*smoothstep(.74,1.0,shell)+.48*smoothstep(.97,1.0,shell))
            *(1.0-smoothstep(.992,1.012,shell));
        float ring = length(vec2(local.x,local.y/layer.z))/wave;
        float band = smoothstep(.69,.97,ring)*(1.0-smoothstep(.97,1.07,ring));
        float halo = max(0.0,1.0-abs(core-1.0)*1.7);
        rgb += nearFade*(1.0-alpha)*(vec3(1.0,.52,.25)*(.38*hot*halo*halo+.32*pulse*band)
            + vec3(.16,.135,.17)*rim*pulse);
    } else if (layer.w < 3.5) {
        // Additive light in the premultiplied pass, without masking the cloud behind it.
        alpha = 0.0;
        if (layer.w < 2.5) {
            rgb = vec3(1.0,.48,.09)*max(0.0,exp(-4.8*r2)-.009);
        } else {
            float flicker = .71+.29*sin(47.0*age+layer.z*30.0);
            float edge = max(abs(local.x),abs(local.y));
            rgb = mix(vec3(.52,.16,.02),vec3(1.55,1.05,.43),1.0-step(.54,edge))*flicker;
        }
    } else {
        alpha = 1.0;
        rgb = mix(vec3(.052,.039,.032),vec3(.19,.135,.091),step(.3,local.y))*smokeLight;
    }
    fragColor = vec4(rgb,alpha)*fade;
}
