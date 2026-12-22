#version 300 es
precision highp float;
precision highp sampler2D;

in vec2 uv;
uniform sampler2D cascade;
uniform vec2 grid;
out vec4 colour;
void main() {
  vec2 q = clamp(uv * grid, vec2(0.5), grid - 0.5), whole = vec2(textureSize(cascade, 0));
  float a = textureLod(cascade, q / whole, 0.0).r;                          // up and right
  float b = textureLod(cascade, (q + vec2(grid.x, 0.0)) / whole, 0.0).r;    // up and left
  float c = textureLod(cascade, (q + vec2(0.0, grid.y)) / whole, 0.0).r;    // down and left
  float d = textureLod(cascade, (q + grid) / whole, 0.0).r;                 // down and right
  colour = vec4((a + b + c + d) * 0.25, (a + d - b - c) * 0.25, (a + b - c - d) * 0.25, 1.0);
}
