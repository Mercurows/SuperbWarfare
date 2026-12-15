#version 330
#moj_import <lumenfx:srgb.glsl>

in vec2 effectUV;
in vec4 effectParticle;
in vec3 effectPosition;
flat in vec3 effectParticleCenter;
out vec4 fragColor;

float bell(float x) { return exp2(-x*x); }

// Unequal velocities and lengths; the heads continue after the tails burn out.
float ejecta(float angle, float r, float t, float count) {
    float u = angle*count/6.2831853;
    float seed = fract(sin(mod(floor(u),count)*43.71)*814.13);
    float speed = 1.0-exp(-6.2*t);
    float travel = speed*(0.31+0.59*seed);
    float tail = (0.024+0.19*seed)*(1.0-speed);
    float width = max(0.06,0.22*seed);
    float line = bell((fract(u)-0.5)/width);
    return line*(bell((r-travel)/0.005) + 0.64*bell((r-travel+tail)/max(0.006,tail)));
}

void main() {
    vec2 p = 2.0*effectUV-1.0;
    float r = length(p);
    if (r>=1.0) discard;
    float plane = effectParticleCenter.z*0.01;
    float nearSide = max(0.0,abs(effectPosition.y)-abs(plane));
    gl_FragDepth = max(0.0,gl_FragCoord.z-(1.0-gl_FragCoord.z)*(nearSide+0.075)/max(abs(plane),0.1));
    float t = effectParticle.x*0.86;
    float a = atan(p.y,p.x+0.000001);
    float pulse = smoothstep(0.056,0.086,t)*(1.0-smoothstep(0.13,0.52,t));
    float peak = pulse*(1.0-smoothstep(0.10,0.24,t));
    float shell = 0.072+0.76*(1.0-exp(-5.5*t));
    float shock = bell((r-shell)/0.017)*(1.0-smoothstep(0.035,0.24,t));
    float sparks = ejecta(a,r,t,143.0) + ejecta(a+2.1,r,t*0.8,89.0);
    float rays = pow(abs(cos(3.0*a+0.15*sin(a*7.0+9.0*t))),28.0);
    float fade = 1.0-smoothstep(0.35,0.85,t);
    float star = rays*bell(r/(0.06+0.08*fade)) + bell(p.y/0.003)*bell(p.x/0.19);
    float fans = 0.5+0.5*sin(11.0*a+sin(17.0*a)+t*19.0);
    vec3 hot = vec3(1.0,0.88,0.69);
    // Only the amber halo falls off steeply from the centre; keep the
    // shock front and ejected sparks independent of its radial opacity.
    float haloAlpha = pow(1.0-r, 3.0);
    vec3 halo = vec3(1.0,0.48,0.25)*pulse*0.32;
    vec3 rgb = hot*(shock*0.08 + sparks*(0.04+fans*0.6)*(1.0-smoothstep(0.09,0.37,t)));
    rgb += hot*(1.55*bell(r/(0.058+0.04*peak)) + star*(0.12+0.35*fade))*fade*fade;
    rgb += hot*peak*bell(r/0.20)*0.415;
#if !LFX_LINEAR_TARGET
    rgb = mix(linearToSrgb(rgb),linearToSrgb(rgb+halo),haloAlpha);
#else
    rgb += halo*haloAlpha;
#endif
    fragColor = vec4(rgb,1.0-smoothstep(0.81,1.0,r));
}
