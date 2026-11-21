#version 150

// MaxY gap fog: fog colour with the opacity of the view ray's path through the box (from the
// camera at the origin) up to this fragment. Both faces are drawn: a front face's path is ~0, a
// back face's is the whole crossing, also with the camera inside the box. The density falls off
// to 0 over Soft blocks toward the box faces, so the fog grows out of its surroundings instead of
// showing the box.
uniform vec4 FogColor;
uniform vec3 BoxMin;
uniform vec3 BoxMax;
uniform float Density;
uniform float Fade;
uniform float Soft;

const int STEPS = 8;

in vec3 relativePos;

out vec4 fragColor;

void main() {
    float len = length(relativePos);
    vec3 dir = relativePos / max(len, 1.0e-4);
    // Axis-parallel rays: a tiny component instead of 0 keeps the slab test finite.
    vec3 inv = 1.0 / mix(vec3(1.0e-6), dir, greaterThan(abs(dir), vec3(1.0e-6)));
    vec3 t0 = BoxMin * inv;
    vec3 t1 = BoxMax * inv;
    vec3 tNear = min(t0, t1);
    vec3 tFar = max(t0, t1);
    float enter = max(max(tNear.x, tNear.y), max(tNear.z, 0.0));
    float exit = min(min(tFar.x, tFar.y), min(tFar.z, len));
    float thickness = max(exit - enter, 0.0);
    // Midpoint samples of the density along the path.
    float stepLen = thickness / float(STEPS);
    float optical = 0.0;
    for (int i = 0; i < STEPS; i++) {
        vec3 p = dir * (enter + (float(i) + 0.5) * stepLen);
        vec3 inside = min(p - BoxMin, BoxMax - p);
        vec3 w = smoothstep(vec3(0.0), vec3(Soft), inside);
        optical += w.x * w.y * w.z;
    }
    float alpha = (1.0 - exp(-Density * optical * stepLen)) * Fade;
    fragColor = vec4(FogColor.rgb, alpha);
}
