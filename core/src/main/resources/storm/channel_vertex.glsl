#version 300 es
precision highp float;
precision highp sampler2D;

layout(location = 0) in vec4 ends;   // x0 y0 x1 y1, in css pixels
layout(location = 1) in vec3 charge; // what runs through it (0 to 1), when the front passes its start and its end
uniform vec2 size;
uniform float front;  // how far the leader has come, 0 to 1
uniform float flash;  // the return stroke, 0 to 1
uniform float rest;   // what stays lit when it is over
uniform float gives;  // 1 when this is the light it gives, 0 when it is how it looks: the trunk lights the ground, the hairlines only show
uniform float least;  // the narrowest line this target can hold, in css pixels
out vec2 across;      // along (px from start), across (px)
out float span;
out float wide;
out float heat;
void main() {
  vec2 a = ends.xy, b = ends.zw;
  float l = max(length(b - a), 1e-4);
  vec2 d = (b - a) / l, n = vec2(-d.y, d.x);
  float w = 0.32 + 3.4 * pow(charge.x, 0.72);
  float drawn = max(w * (1.0 + 0.5 * flash), least);
  float pad = drawn + 1.5;
  vec2 q = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
  float x = mix(-pad, l + pad, q.x), y = mix(-pad, pad, q.y);
  vec2 p = a + d * x + n * y;
  float passed = step(charge.y, front);
  // The leader's head burns; behind it the channel is dim until the return stroke runs back up.
  float head = exp(-max(front - charge.z, 0.0) * 46.0) * (1.0 - smoothstep(0.98, 1.0, front));
  float body = rest * (0.12 + 0.88 * pow(charge.x, 0.35));
  heat = passed * (body + head * 0.9 + flash * (0.25 + 2.6 * pow(charge.x, 0.5))) * (w / drawn) * mix(1.0, 0.25 + 3.4 * charge.x, gives);
  across = vec2(x, y);
  span = l;
  wide = drawn;
  gl_Position = vec4(p.x / size.x * 2.0 - 1.0, 1.0 - p.y / size.y * 2.0, 0.0, 1.0);
}
