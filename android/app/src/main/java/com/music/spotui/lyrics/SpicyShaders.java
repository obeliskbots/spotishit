/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.lyrics;

/**
 * The backdrop's shader for OpenGL: the blurred cover, warped by slow noise, with stronger colours,
 * darker towards the edges and with a fine grain against visible steps. {@link SpicyCanvasShader}
 * turns the same text into the form a RuntimeShader takes.
 */
final class SpicyShaders {
    private SpicyShaders() {}

    static final String VERTEX = """
            attribute vec2 a_position;
            varying vec2 v_texCoord;
            void main() {
              gl_Position = vec4(a_position, 0., 1.);
              v_texCoord = vec2((a_position.x + 1.) * .5, (1. - a_position.y) * .5);
            }
            """;

    static final String FRAGMENT = """
            precision highp float;
            uniform sampler2D u_previous;
            uniform sampler2D u_current;
            uniform float u_time;
            uniform float u_blend;
            uniform vec2 u_resolution;
            varying vec2 v_texCoord;

            vec3 mod289(vec3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
            vec2 mod289(vec2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
            vec3 permute(vec3 x) { return mod289(((x*34.0)+1.0)*x); }

            float snoise(vec2 v) {
              const vec4 C = vec4(0.211324865405187, 0.366025403784439,
                                  -0.577350269189626, 0.024390243902439);
              vec2 i = floor(v + dot(v, C.yy));
              vec2 x0 = v - i + dot(i, C.xx);
              vec2 i1 = (x0.x > x0.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
              vec4 x12 = x0.xyxy + C.xxzz;
              x12.xy -= i1;
              i = mod289(i);
              vec3 p = permute(permute(i.y + vec3(0.0, i1.y, 1.0)) + i.x + vec3(0.0, i1.x, 1.0));
              vec3 m = max(0.5 - vec3(dot(x0,x0), dot(x12.xy,x12.xy), dot(x12.zw,x12.zw)), 0.0);
              m = m*m;
              m = m*m;
              vec3 x = 2.0 * fract(p * C.www) - 1.0;
              vec3 h = abs(x) - 0.5;
              vec3 ox = floor(x + 0.5);
              vec3 a0 = x - ox;
              m *= 1.79284291400159 - 0.85373472095314 * (a0*a0 + h*h);
              vec3 g;
              g.x = a0.x * x0.x + h.x * x0.y;
              g.yz = a0.yz * x12.xz + h.yz * x12.yw;
              return 130.0 * dot(m, g);
            }

            float hash(vec3 p) {
              p = fract(p * .1031);
              p += dot(p, p.zyx + 31.32);
              return fract((p.x + p.y) * p.z);
            }

            void main() {
              vec2 uv = v_texCoord;
              float t = u_time * 0.05;

              vec2 center = uv - 0.5;
              float centerWeight = 1.0 - smoothstep(0.0, 0.7, length(center));

              float n1 = snoise(uv * 0.35 + vec2(t, t * 0.7));
              float n2 = snoise(uv * 0.35 + vec2(-t * 0.8, t * 0.5) + vec2(50.0, 50.0));
              float n3 = snoise(uv * 0.9 + vec2(t * 1.2, -t) + vec2(100.0, 0.0));
              float n4 = snoise(uv * 0.9 + vec2(-t, t * 1.1) + vec2(0.0, 100.0));
              vec2 warp = vec2(
                n1 * 0.65 + n3 * 0.35,
                n2 * 0.65 + n4 * 0.35
              ) * centerWeight;

              vec2 warpedUV = uv + warp;
              warpedUV = clamp(warpedUV, 0.0, 1.0);

              vec4 color = mix(texture2D(u_previous, warpedUV), texture2D(u_current, warpedUV), u_blend);
              vec2 c = v_texCoord - .5;
              color.rgb *= 1. - dot(c, c) * .3;
              float gray = dot(color.rgb, vec3(.299, .587, .114));
              color.rgb = mix(vec3(gray), color.rgb, 1.5);
              color.rgb += (hash(vec3(floor(v_texCoord * u_resolution), floor(u_time * 60.))) - .5) * .008;
              gl_FragColor = vec4(clamp(color.rgb, 0., 1.) * .65, 1.);
            }
            """;
}
