#version 150

// MaxY gap fog mask (com.maxy.client.GapFog), drawn into a low-resolution target: the opacity of
// the view ray's path through the box (from the camera at the origin) up to the box face drawn or
// the scene behind it, whichever is nearer. Both faces are drawn and combined by max, so a pixel
// keeps the whole crossing. Sampler0 is the main depth buffer.
uniform sampler2D Sampler0;
uniform mat4 InvProjMat;
uniform vec2 OutSize;
uniform vec3 BoxMin;
uniform vec3 BoxMax;
uniform float Density;
uniform float Fade;

in vec3 relativePos;

out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / OutSize;
    vec4 scene = InvProjMat * vec4(uv * 2.0 - 1.0, texture(Sampler0, uv).r * 2.0 - 1.0, 1.0);
    float sceneDistance = length(scene.xyz / scene.w);
    float len = min(length(relativePos), sceneDistance);
    vec3 dir = normalize(relativePos);
    // Axis-parallel rays: a tiny component instead of 0 keeps the slab test finite.
    vec3 inv = 1.0 / mix(vec3(1.0e-6), dir, greaterThan(abs(dir), vec3(1.0e-6)));
    vec3 t0 = BoxMin * inv;
    vec3 t1 = BoxMax * inv;
    vec3 tNear = min(t0, t1);
    vec3 tFar = max(t0, t1);
    float enter = max(max(tNear.x, tNear.y), max(tNear.z, 0.0));
    float exit = min(min(tFar.x, tFar.y), min(tFar.z, len));
    float alpha = (1.0 - exp(-Density * max(exit - enter, 0.0))) * Fade;
    fragColor = vec4(alpha);
}
