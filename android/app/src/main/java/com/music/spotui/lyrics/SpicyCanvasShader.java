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

final class SpicyCanvasShader {
    private SpicyCanvasShader(){}
    static String source(){return port(SpicyShaders.FRAGMENT);}
    static String port(String source){
        String prefix="precision highp float;uniform sampler2D u_previous;uniform sampler2D u_current;";
        if(!source.startsWith(prefix)||!source.contains("varying vec2 v_texCoord;")||!source.contains("void main(){")||!source.contains("gl_FragColor="))throw new IllegalStateException("Original backdrop shader changed");
        String result=source.substring(prefix.length()).replace("varying vec2 v_texCoord;","");
        result="uniform shader u_previous;uniform shader u_current;uniform vec2 u_previousSize;uniform vec2 u_currentSize;"+result;
        result=result.replace("texture2D(u_previous,warpedUV)","u_previous.eval(warpedUV*u_previousSize)").replace("texture2D(u_current,warpedUV)","u_current.eval(warpedUV*u_currentSize)");
        result=result.replace("void main(){","vec4 main(vec2 pixel){vec2 v_texCoord=pixel/u_resolution;").replace("gl_FragColor=","return ");
        result=result.replace("vec2","float2").replace("vec3","float3").replace("vec4","float4");
        if(result.contains("sampler2D")||result.contains("texture2D")||result.contains("gl_FragColor")||result.contains("varying"))throw new IllegalStateException("Backdrop translation incomplete");
        return result;
    }
}
