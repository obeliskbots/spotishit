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

/** The living backdrop's shader in the form a RuntimeShader takes. */
public final class SpicyCanvasShader {
    /** The inputs as OpenGL declares them; a RuntimeShader names the size of each picture as well. */
    private static final String INPUTS = """
            precision highp float;
            uniform sampler2D u_previous;
            uniform sampler2D u_current;
            """;
    private static final String CANVAS_INPUTS = """
            uniform shader u_previous;
            uniform shader u_current;
            uniform vec2 u_previousSize;
            uniform vec2 u_currentSize;
            """;

    private static final String POSITION = "varying vec2 v_texCoord;\n";
    private static final String MAIN = "void main() {\n";
    private static final String CANVAS_MAIN =
            "vec4 main(vec2 pixel) {\n  vec2 v_texCoord = pixel / u_resolution;\n";
    private static final String RESULT = "gl_FragColor = ";

    private SpicyCanvasShader() {}

    public static String source() {
        String original = SpicyShaders.FRAGMENT;
        String source = replace(original, INPUTS, CANVAS_INPUTS);
        source = replace(source, POSITION, "");
        source = replace(source, MAIN, CANVAS_MAIN);
        source = replace(source, RESULT, "return ");
        source = replace(source,
                "texture2D(u_previous, warpedUV)", "u_previous.eval(warpedUV * u_previousSize)");
        source = replace(source,
                "texture2D(u_current, warpedUV)", "u_current.eval(warpedUV * u_currentSize)");
        return source.replace("vec2", "float2").replace("vec3", "float3").replace("vec4", "float4");
    }

    /** Replaces a part that has to be there, so that a changed original cannot be translated by half. */
    private static String replace(String source, String part, String replacement) {
        if (!source.contains(part)) {
            throw new IllegalStateException("The backdrop shader has no \"" + part.trim() + "\"");
        }
        return source.replace(part, replacement);
    }
}
