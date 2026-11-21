#version 150

// MaxY gap fog (com.maxy.client.GapFog): the blurred mask, upsampled bilinearly, as fog colour
// over the scene.
uniform sampler2D Sampler0;
uniform vec4 FogColor;

in vec2 texCoord;

out vec4 fragColor;

void main() {
    fragColor = vec4(FogColor.rgb, clamp(texture(Sampler0, texCoord).r, 0.0, 1.0));
}
