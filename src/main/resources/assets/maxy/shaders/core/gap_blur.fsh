#version 150

// MaxY gap fog (com.maxy.client.GapFog): one direction of a separable Gaussian blur of the mask.
// Direction is the step between taps in texture coordinates.
uniform sampler2D Sampler0;
uniform vec2 Direction;

in vec2 texCoord;

out vec4 fragColor;

const float WEIGHTS[5] = float[](0.2270270270, 0.1945945946, 0.1216216216, 0.0540540541, 0.0162162162);

void main() {
    float value = texture(Sampler0, texCoord).r * WEIGHTS[0];
    for (int i = 1; i < 5; i++) {
        value += texture(Sampler0, texCoord + Direction * float(i)).r * WEIGHTS[i];
        value += texture(Sampler0, texCoord - Direction * float(i)).r * WEIGHTS[i];
    }
    fragColor = vec4(value);
}
