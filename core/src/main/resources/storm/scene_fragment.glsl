#version 300 es
precision highp float;
precision highp sampler2D;

in vec2 uv;
uniform sampler2D light;    // from GATHER
uniform sampler2D channel;  // the channel at full size
uniform sampler2D letters;  // the letters at full size; with mips
uniform sampler2D earth;    // from GROUND
uniform vec2 size;          // css pixels
uniform vec3 ground;        // the page's own colours, linear
uniform vec3 ink;
uniform float day;          // 0 storm-dark, 1 daylight
uniform float live;         // how much of the light is a discharge happening now: it is blue, what stays is white
out vec4 colour;

float hash(vec2 p) {
  vec3 q = fract(vec3(p.xyx) * 0.1031);
  q += dot(q, q.yzx + 33.33);
  return fract((q.x + q.y) * q.z);
}
vec3 srgb(vec3 c) { return mix(c * 12.92, 1.055 * pow(max(c, vec3(1e-5)), vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c)); }

void main() {
  vec2 px = vec2(uv.x, 1.0 - uv.y) * size;       // css pixels, down from the top
  vec3 l = textureLod(light, uv, 0.0).rgb;
  float f = l.r;
  vec2 from = l.gb / max(f, 1e-4);               // toward the light, y up
  vec3 cold = mix(vec3(1.0), vec3(0.62, 0.8, 1.0), live);

  // Ground.
  vec4 made = textureLod(earth, uv, 0.0);
  vec3 nrm = vec3(made.rg * 2.0 - 1.0, 0.0);
  nrm.z = sqrt(max(1.0 - dot(nrm.xy, nrm.xy), 0.0));
  float mist = made.b;
  // Low and raking where the light all comes one way, overhead where it comes from everywhere.
  vec3 way = normalize(vec3(from * 2.0, 0.55));
  float lit = max(dot(nrm, way), 0.0);
  float shine = pow(max(dot(nrm, normalize(way + vec3(0, 0, 1))), 0.0), 60.0);
  vec3 dark = ground + cold * f * (0.012 + 0.11 * lit * lit + 0.05 * shine + 0.03 * mist * mist);
  // By day the sky lights everything; the discharge lifts it and what stands in its way holds it back.
  float held = f / (f + 0.35);
  vec3 bright = ground * (0.80 + 0.10 * (lit - 0.5) + 0.20 * held + 0.03 * (mist - 0.5));
  vec3 c = mix(dark, bright, day);

  // Letters: flat, and exactly as bright as the light that reaches them. A letter stops the light, so
  // what falls on it is read just outside it, from all sides, and the brightest side wins.
  vec2 at = vec2(uv.x, 1.0 - uv.y);
  float k = textureLod(letters, at, 0.0).a;
  if (k > 0.0) {
    float sum = 0.0, all = 0.0;
    for (int i = 0; i < 12; i++) {
      float a = float(i) * 2.39996, r = 5.0 + 2.6 * float(i);
      vec2 o = vec2(cos(a), sin(a)) * r;
      float open = 1.0 - textureLod(letters, at + o / size, 1.0).a;
      sum += open * textureLod(light, uv + vec2(o.x, -o.y) / size, 0.0).r;
      all += open;
    }
    float near = sum / max(all, 0.5);
    vec3 face = ink * (0.60 + 0.55 * near / (near + 0.30) + 0.04 * (made.a - 0.5));
    face = mix(face, face * cold * 1.35, live * 0.6);
    c = mix(c, mix(face, ink, day), k);
  }

  // The channel: white-hot where most runs through it.
  float q = textureLod(channel, uv, 0.0).r;
  vec3 hot = mix(cold, vec3(1.0), clamp(q * 0.6, 0.0, 1.0)) * q;
  vec3 burnt = mix(c, ink, clamp(q * 1.15, 0.0, 1.0));
  c = mix(c + hot * 1.25, mix(burnt, vec3(1.0), clamp(live * q * 0.7, 0.0, 1.0)), day);

  // Highlights roll off instead of clipping; the lower edge settles into the page.
  c = mix(c, 1.0 - exp(-c * 1.12), step(day, 0.5) * smoothstep(0.35, 1.0, max(c.r, max(c.g, c.b))));
  c = mix(ground, c, smoothstep(0.0, 90.0, size.y - px.y));
  // Half a step of noise, so slow gradients don't band.
  colour = vec4(srgb(c) + (hash(gl_FragCoord.xy) + hash(gl_FragCoord.yx + 7.7) - 1.0) / 255.0, 1.0);
}
