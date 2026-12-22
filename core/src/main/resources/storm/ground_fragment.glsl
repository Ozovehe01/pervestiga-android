#version 300 es
precision highp float;
precision highp sampler2D;

in vec2 uv;
uniform vec2 size;
out vec4 colour;

float hash(vec2 p) {
  vec3 q = fract(vec3(p.xyx) * 0.1031);
  q += dot(q, q.yzx + 33.33);
  return fract((q.x + q.y) * q.z);
}
float noise(vec2 p) {
  vec2 i = floor(p), f = p - i;
  f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
  return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
}
float fbm(vec2 p, int o) {
  float s = 0.0, a = 0.5;
  for (int i = 0; i < o; i++) { s += a * noise(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p + 17.3; a *= 0.5; }
  return s;
}
// Forged and split: ridges where two noises meet, fine grain on top.
float relief(vec2 p) {
  vec2 q = p * 0.0052;
  q += 0.9 * vec2(fbm(q + 3.1, 3), fbm(q + 9.7, 3));
  float ridge = 1.0 - abs(2.0 * fbm(q * 1.7, 5) - 1.0);
  return ridge * ridge * 5.0 + fbm(p * 0.045, 4) * 5.0 + fbm(p * 0.21, 3) * 1.1;
}

void main() {
  vec2 px = vec2(uv.x, 1.0 - uv.y) * size;
  float h = relief(px), e = 1.1;
  vec2 slope = vec2(relief(px + vec2(e, 0)) - h, h - relief(px + vec2(0, e))) / e;
  vec3 nrm = normalize(vec3(-slope * 0.9, 1.0));
  float mist = fbm(px * 0.0031 + 1.4 * fbm(px * 0.0024, 3), 5);
  colour = vec4(nrm.xy * 0.5 + 0.5, smoothstep(0.28, 0.78, mist), fbm(px * vec2(0.55, 0.035), 4));
}
