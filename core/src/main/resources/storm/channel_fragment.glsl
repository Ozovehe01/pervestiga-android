#version 300 es
precision highp float;
precision highp sampler2D;

in vec2 across;
in float span;
in float wide;
in float heat;
uniform float soft; // the edge's width in css pixels: one pixel of the target
out vec4 colour;
void main() {
  float d = length(vec2(max(max(-across.x, across.x - span), 0.0), across.y));
  float k = 1.0 - smoothstep(wide * 0.5 - soft * 0.5, wide * 0.5 + soft * 0.5, d);
  colour = vec4(heat * k, 0.0, 0.0, 0.0);
}
