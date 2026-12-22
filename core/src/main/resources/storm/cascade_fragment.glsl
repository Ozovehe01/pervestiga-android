#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D scene;  // light given off, what stands in the way; with mips
uniform sampler2D above;  // the next cascade, already merged
uniform vec2 grid;        // the light grid's size
uniform int n;
uniform int last;
out vec4 colour;
const float TAU = 6.28318530718;
const float NEAR = 2.4;
void main() {
  float space = exp2(float(n));
  float side = exp2(float(n + 1));                 // tiles a side
  vec2 probes = floor(grid / space);
  vec2 at = gl_FragCoord.xy;
  vec2 tile = floor(at / probes);
  if (tile.x >= side || tile.y >= side) { colour = vec4(0.0); return; }
  vec2 probe = mod(at, probes);                    // centred on .5
  vec2 from = probe * space;
  float ways = side * side;
  float way = tile.x + tile.y * side;
  float turn = (way + 0.5) / ways * TAU;
  vec2 dir = vec2(cos(turn), sin(turn));
  float near = NEAR * (exp2(2.0 * float(n)) - 1.0) / 3.0;
  float far = NEAR * (exp2(2.0 * float(n + 1)) - 1.0) / 3.0;
  // Steps lengthen with the distance, so what one cascade sees at its far end the next sees the same way.
  float light = 0.0, clear = 1.0, t = near;
  for (int i = 0; i < 48 && t < far - 1e-3; i++) {
    float stride = min(max(t * 0.085, 0.8), far - t);
    vec2 p = (from + dir * (t + 0.5 * stride)) / grid;
    if (p.x < 0.0 || p.y < 0.0 || p.x > 1.0 || p.y > 1.0) break;
    vec2 s = textureLod(scene, p, log2(max(max((t + stride) * TAU / ways, stride), 1.0))).rg;
    light += clear * s.r * stride;
    clear *= exp(-s.g * stride * 0.5);
    if (clear < 0.004) break;
    t += stride;
  }
  if (n < last && clear > 0.004) {
    float up = side * 2.0;
    vec2 more = floor(grid / (space * 2.0));
    vec2 q = clamp(from / (space * 2.0), vec2(0.5), more - 0.5);
    float sum = 0.0;
    for (int k = 0; k < 4; k++) {
      float w = way * 4.0 + float(k);
      vec2 t = vec2(mod(w, up), floor(w / up));
      sum += textureLod(above, (t * more + q) / vec2(textureSize(above, 0)), 0.0).r;
    }
    light += clear * sum * 0.25;
  }
  colour = vec4(light, 0.0, 0.0, 0.0);
}
