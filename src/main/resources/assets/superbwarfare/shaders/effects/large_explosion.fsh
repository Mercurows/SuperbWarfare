#version 330 core

layout(std140) uniform BlastFrame {
    mat4 Projection;
    mat4 View;
    vec4 bursts[64];
};
uniform sampler2D BlastAtlas;
uniform sampler2D SceneDepth;
in vec2 local;
in float plumeHeight;
flat in vec4 layer;
flat in float age;
flat in float softness;
out vec4 fragColor;

vec4 tile(float frame) {
    vec2 cell = vec2(mod(frame,8.0),floor(frame/8.0));
    vec2 uv = .5 + vec2(.497,-.497)*local;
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
        vec4 puff = tile(floor(layer.x));
        puff = mix(puff,tile(ceil(layer.x)),fract(layer.x));
        // Tiles 28–63 pack the continuous plume in GB and dust/jets in RA.
        if (layer.w < -.5) puff = vec4(puff.g,0.0,0.0,puff.b);
        else if (layer.w < .5) puff.b = puff.a*.53;
        alpha = puff.a;
        if (alpha < .004) discard;
        // Restrict deep brown to the foot of the dust bank, below the black soot.
        float h = plumeHeight + (puff.r-.45)*.55 + (.5-alpha)*.28;
        vec3 dust = mix(vec3(.095,.049,.025),vec3(.35,.222,.137),puff.r);
        vec3 soot = mix(vec3(.058,.057,.071),vec3(.266,.27,.29),puff.r);
        rgb = mix(dust,soot,smoothstep(-.16,1.48,h));
        rgb += vec3(.29,.083,.009)*puff.b*(1.0-smoothstep(.03,.59,age));
        if (layer.w > .5) {
            // Broad hot pockets under a cooling skin, with a slower red afterglow.
            float heat = puff.g + layer.z + .47*exp(-age*10.0) - age*(1.71-.5*puff.b);
            float burn = smoothstep(-.1,.15,heat);
            vec3 flame = vec3(1.0,.07+.87*smoothstep(-.03,.39,heat),.015+.81*smoothstep(.34,1.05,heat));
            rgb = mix(rgb,flame,burn) + vec3(.41,.098,.008)*puff.b*(1.0-smoothstep(.24,.78,age));
            alpha = 1.0-(1.0-alpha)*(1.0-alpha);
        }
        rgb *= alpha;
    } else if (layer.w < 3.5) {
        // Additive light in the premultiplied pass, without masking the cloud behind it.
        alpha = 0.0;
        if (layer.w < 2.5) {
            rgb = vec3(1.0,.48,.09)*max(0.0,exp(-4.8*r2)-.009);
        } else {
            float flicker = .71+.29*sin(47.0*age+layer.z*30.0);
            rgb = vec3(1.0,.61,.28)*(2.1*exp(-31.0*r2)+.35*exp(-5.0*r2))*flicker;
        }
    } else {
        alpha = 1.0-smoothstep(.43,.76,r2+local.x*local.y*.6);
        rgb = vec3(.045,.036,.031)*alpha;
    }
    fragColor = vec4(rgb,alpha)*fade;
}
