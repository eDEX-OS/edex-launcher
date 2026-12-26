// SPDX-License-Identifier: AGPL-3.0-or-later
// Original procedural eDEX backgrounds. All uniforms: uRes (screen px), uTime (s), uPar (parallax -0.5..0.5),
// uBg / uAccent (linear-ish RGB 0..1), uScale (buffer px per screen px).
package dev.nullsect0r.edex.wallpaper

enum class Scene { Grid, Rain, Horizon, Stars, Picture, Video, Pack }

internal object Scenes {
    const val VS = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
"""

    private const val HEAD = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 frag;
uniform vec2 uRes;
uniform float uTime;
uniform float uPar;
uniform float uParY;
uniform vec3 uBg;
uniform vec3 uAccent;
// Off-screen buffer px per screen px (procedural scenes render smaller and are upscaled). FC is the fragment
// position in screen pixels, so pixel-sized details look the same at any buffer scale.
uniform float uScale;
#define FC (gl_FragCoord.xy / uScale)
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float vignette(vec2 uv) { vec2 d = uv - 0.5; return 1.0 - dot(d, d) * 1.1; }
"""

    /** Hex grid with a slow scan band (eDEX boot screen). */
    private const val GRID = HEAD + """
float hexDist(vec2 p) { p = abs(p); return max(dot(p, normalize(vec2(1.0, 1.732))), p.x); }
void main() {
    float s = min(uRes.x, uRes.y);
    vec2 p = (FC - 0.5 * uRes) / s;
    p.x += uPar * 0.35;
    p.y += uParY * 0.35;
    vec2 g = p * 9.0;
    vec2 r = vec2(1.0, 1.732);
    vec2 h = r * 0.5;
    vec2 a = mod(g, r) - h;
    vec2 b = mod(g - h, r) - h;
    vec2 gv = dot(a, a) < dot(b, b) ? a : b;
    vec2 id = g - gv;
    float edge = smoothstep(0.03, 0.0, abs(hexDist(gv) - 0.5));
    float scanY = fract(uTime * 0.05);
    float band = exp(-pow((vUv.y - (1.0 - scanY)) * 9.0, 2.0));
    float pulse = step(0.985, hash(id + floor(uTime * 0.5)));
    vec3 col = uBg;
    col += uAccent * edge * (0.07 + band * 0.45);
    col += uAccent * pulse * (0.5 - hexDist(gv)) * 0.5;
    col += uAccent * band * 0.04;
    frag = vec4(col * vignette(vUv), 1.0);
}
"""

    /** Falling glyph columns. */
    private const val RAIN = HEAD + """
float glyph(vec2 cell, vec2 f, float t) {
    vec2 px = floor(f * vec2(3.0, 5.0));
    float on = step(0.45, hash(cell * 13.1 + px + floor(t * 6.0 + hash(cell) * 10.0)));
    vec2 m = fract(f * vec2(3.0, 5.0));
    float inset = step(0.12, m.x) * step(m.x, 0.88) * step(0.1, m.y) * step(m.y, 0.9);
    return on * inset;
}
void main() {
    float cw = max(uRes.x / 34.0, 10.0);
    vec2 fc = FC + vec2(uPar * uRes.x * 0.25, uParY * uRes.y * 0.2);
    vec2 grid = vec2(cw, cw * 1.5);
    vec2 cell = floor(fc / grid);
    vec2 f = fract(fc / grid);
    float rows = uRes.y / grid.y;
    float speed = 0.25 + hash(vec2(cell.x, 7.0)) * 0.6;
    float head = fract(uTime * speed * 0.35 + hash(vec2(cell.x, 3.0)));
    float y = cell.y / rows;
    float d = fract(y - (1.0 - head));
    float trail = pow(1.0 - d, 6.0);
    float isHead = step(1.0 - 1.5 / rows, 1.0 - d);
    float g = glyph(cell, f, uTime);
    vec3 col = uBg + uAccent * g * trail * 0.55 + vec3(0.85) * g * isHead * 0.6;
    frag = vec4(col * vignette(vUv), 1.0);
}
"""

    /** Synthwave horizon: perspective floor grid and a striped sun. */
    private const val HORIZON = HEAD + """
void main() {
    float s = min(uRes.x, uRes.y);
    vec2 p = (FC - vec2(0.5 * uRes.x, 0.42 * uRes.y)) / s;
    p.x += uPar * 0.3;
    p.y += uParY * 0.1;
    vec3 col = uBg;
    if (p.y < 0.0) {
        float z = 0.25 / -p.y;
        vec2 w = vec2(p.x * z, z + uTime * 0.6);
        vec2 l = abs(fract(w * 1.2) - 0.5) / (fwidth(w * 1.2) * 1.8 * uScale); // same line width on screen at any buffer scale
        float line = 1.0 - min(min(l.x, l.y), 1.0);
        float fade = smoothstep(0.0, 0.25, -p.y);
        col += uAccent * line * fade * 1.1;
        col += uAccent * 0.15 * exp(p.y * 18.0);
    } else {
        vec2 c = p - vec2(0.0, 0.16);
        float r = length(c);
        float sun = smoothstep(0.2, 0.195, r);
        float stripes = step(0.3, fract((p.y) * 28.0 - uTime * 0.2)) + step(0.13, p.y);
        col = mix(col, uAccent * (0.55 + 0.45 * p.y / 0.36), sun * clamp(stripes, 0.0, 1.0));
        col += uAccent * 0.18 * exp(-r * 5.0);
        col += uAccent * 0.12 * exp(-p.y * 22.0);
        vec2 sc = floor(FC / 3.0);
        float star = step(0.9975, hash(sc)) * (0.5 + 0.5 * sin(uTime * 2.0 + hash(sc) * 40.0));
        col += vec3(star) * 0.6 * (1.0 - sun);
    }
    frag = vec4(col * vignette(vUv), 1.0);
}
"""

    /** Drifting starfield with faint terminal noise. */
    private const val STARS = HEAD + """
void main() {
    vec3 col = uBg;
    for (int i = 0; i < 3; i++) {
        float layer = float(i) + 1.0;
        vec2 fc = FC + vec2(uPar * uRes.x * 0.1 * layer, uTime * 6.0 * layer + uParY * uRes.y * 0.1 * layer);
        float cell = 26.0 / layer * 1.5;
        vec2 id = floor(fc / cell);
        vec2 f = fract(fc / cell) - 0.5;
        float h = hash(id + layer * 17.0);
        vec2 o = vec2(hash(id + 3.1), hash(id + 9.7)) - 0.5;
        float d = length(f - o * 0.7);
        float star = step(0.93, h) * smoothstep(0.08 * layer * 0.6, 0.0, d);
        col += mix(vec3(0.9), uAccent, 0.6) * star * (0.55 + 0.3 * layer);
    }
    float n = hash(floor(FC / 2.0) + floor(uTime * 12.0));
    col += uAccent * (n - 0.5) * 0.025;
    float line = smoothstep(0.004, 0.0, abs(fract(vUv.y * 3.0 - uTime * 0.03) - 0.5) * 0.02);
    col += uAccent * line * 0.03;
    frag = vec4(col * vignette(vUv), 1.0);
}
"""

    /** User picture: cover-fit, parallax pan, light theme tint. */
    const val PICTURE = HEAD + """
uniform sampler2D uTex;
uniform vec2 uTexSize;
void main() {
    float sa = uRes.x / uRes.y;
    float ta = uTexSize.x / uTexSize.y;
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 scale = sa < ta ? vec2(sa / ta, 1.0) : vec2(1.0, ta / sa);
    float slack = 1.0 - scale.x;
    uv = uv * scale + vec2(slack * (0.5 + uPar), (1.0 - scale.y) * 0.5);
    vec3 col = texture(uTex, uv).rgb;
    col = mix(col, col * (0.75 + 0.25 * uAccent), 0.35);
    frag = vec4(col, 1.0);
}
"""

    /** User video: external OES texture from MediaPlayer, cover-fit, parallax pan, light tint. */
    const val VIDEO = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
out vec4 frag;
uniform vec2 uRes;
uniform float uPar;
uniform vec3 uAccent;
uniform samplerExternalOES uTex;
uniform vec2 uTexSize;
uniform mat4 uSt;
void main() {
    float sa = uRes.x / uRes.y;
    float ta = uTexSize.x / max(uTexSize.y, 1.0);
    vec2 scale = sa < ta ? vec2(sa / ta, 1.0) : vec2(1.0, ta / sa);
    float slack = 1.0 - scale.x;
    vec2 uv = vUv * scale + vec2(slack * (0.5 + uPar), (1.0 - scale.y) * 0.5);
    vec3 col = texture(uTex, (uSt * vec4(uv, 0.0, 1.0)).xy).rgb;
    col = mix(col, col * (0.75 + 0.25 * uAccent), 0.35);
    frag = vec4(col, 1.0);
}
"""

    /** Depth pack (.evopack.zip): flat image displaced by its depth map for parallax around the focus depth. */
    const val PACK = HEAD + """
uniform sampler2D uTex;
uniform sampler2D uDepth;
uniform vec2 uTexSize;
uniform float uFocus;
uniform float uMaxd;
void main() {
    float sa = uRes.x / uRes.y;
    float ta = uTexSize.x / uTexSize.y;
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 scale = sa < ta ? vec2(sa / ta, 1.0) : vec2(1.0, ta / sa);
    scale *= 0.94; // headroom for displacement
    uv = uv * scale + (1.0 - scale) * 0.5;
    vec2 par = vec2(uPar, -uParY * 3.0) * 0.18 * (0.5 + uMaxd);
    float d = texture(uDepth, uv).r;
    vec2 p = uv + par * (d - uFocus);
    d = texture(uDepth, p).r;
    p = uv + par * (d - uFocus);
    vec3 col = texture(uTex, p).rgb;
    col = mix(col, col * (0.75 + 0.25 * uAccent), 0.25);
    frag = vec4(col, 1.0);
}
"""

    /** Upscales the off-screen buffer of a procedural scene to the window (bilinear). */
    const val BLIT = """#version 300 es
precision mediump float;
in vec2 vUv;
out vec4 frag;
uniform sampler2D uTex;
void main() { frag = vec4(texture(uTex, vUv).rgb, 1.0); }
"""

    fun fragment(scene: Scene): String = when (scene) {
        Scene.Grid -> GRID
        Scene.Rain -> RAIN
        Scene.Horizon -> HORIZON
        Scene.Stars -> STARS
        Scene.Picture -> PICTURE
        Scene.Video -> VIDEO
        Scene.Pack -> PACK
    }
}
