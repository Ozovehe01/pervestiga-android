#version 300 es
precision highp float;
precision highp sampler2D;

in vec2 uv;
uniform sampler2D letters;
out vec4 colour;
void main() { colour = vec4(0.0, textureLod(letters, vec2(uv.x, 1.0 - uv.y), 2.0).a, 0.0, 0.0); }
