package com.manivr.vision.engine

import android.opengl.GLES11Ext
import android.opengl.GLES30

object GlShaders {

    fun checkGlError(op: String) {
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            throw IllegalStateException("OpenGL error after $op: 0x${Integer.toHexString(error)}")
        }
    }

    fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) {
            throw IllegalStateException("glCreateShader failed for type $type")
        }
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Shader compile error: $log")
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            throw IllegalStateException("glCreateProgram failed")
        }
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        if (linked[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("Program link error: $log")
        }
        checkGlError("linkProgram")
        return program
    }

    fun createExternalOesTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        checkGlError("createExternalOesTexture")
        return texId
    }

    class ExternalOESVideoShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        val uTexture = GLES30.glGetUniformLocation(program, "uTexture")
        val uEyeIndex = GLES30.glGetUniformLocation(program, "uEyeIndex")
        val uStereoMode = GLES30.glGetUniformLocation(program, "uStereoMode")
        val uEyeSwap = GLES30.glGetUniformLocation(program, "uEyeSwap")
        val uForce2D = GLES30.glGetUniformLocation(program, "uForce2D")
        val uUvCropScale = GLES30.glGetUniformLocation(program, "uUvCropScale")
        val uContrast = GLES30.glGetUniformLocation(program, "uContrast")
        val uSaturation = GLES30.glGetUniformLocation(program, "uSaturation")
        val uGamma = GLES30.glGetUniformLocation(program, "uGamma")
        val uBrightness = GLES30.glGetUniformLocation(program, "uBrightness")
        val uBorderHighlight = GLES30.glGetUniformLocation(program, "uBorderHighlight")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            const val STEREO_MONO = 0
            const val STEREO_SBS = 1
            const val STEREO_OU = 2

            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vRawUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vRawUv = aTexCoord;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vRawUv;
uniform samplerExternalOES uTexture;
uniform mat4 uTexMatrix;
uniform int uEyeIndex;
uniform int uStereoMode;
uniform int uEyeSwap;
uniform int uForce2D;
uniform vec2 uUvCropScale;
uniform float uContrast;
uniform float uSaturation;
uniform float uGamma;
uniform float uBrightness;
uniform float uBorderHighlight;
out vec4 fragColor;
void main() {
    vec2 uv = (vRawUv - 0.5) * uUvCropScale + 0.5;
    int effectiveEye = (uForce2D == 1) ? 0 : uEyeIndex;
    if (uEyeSwap == 1) {
        effectiveEye = 1 - effectiveEye;
    }
    if (uStereoMode == 1) {
        uv.x = uv.x * 0.5 + (effectiveEye == 1 ? 0.5 : 0.0);
    } else if (uStereoMode == 2) {
        uv.y = uv.y * 0.5 + (effectiveEye == 0 ? 0.5 : 0.0);
    }
    vec2 transformedUv = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
    vec4 tex = texture(uTexture, transformedUv);
    vec3 color = tex.rgb * uBrightness;
    if (abs(uGamma - 1.0) > 0.005) {
        color = pow(max(color, vec3(0.00001)), vec3(1.0 / max(uGamma, 0.1)));
    }
    if (abs(uContrast - 1.0) > 0.005) {
        color = (color - 0.5) * uContrast + 0.5;
    }
    if (abs(uSaturation - 1.0) > 0.005) {
        float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
        color = mix(vec3(luma), color, uSaturation);
    }
    color = clamp(color, 0.0, 1.0);

    if (uBorderHighlight > 0.01) {
        float edge = min(min(vRawUv.x, 1.0 - vRawUv.x), min(vRawUv.y, 1.0 - vRawUv.y));
        float border = 1.0 - smoothstep(0.004, 0.014, edge);
        color = mix(color, vec3(0.35, 0.78, 1.0), border * uBorderHighlight);
    }
    fragColor = vec4(color, tex.a);
}
"""
        }
    }

    class Photo2DShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTexture = GLES30.glGetUniformLocation(program, "uTexture")
        val uEyeIndex = GLES30.glGetUniformLocation(program, "uEyeIndex")
        val uStereoMode = GLES30.glGetUniformLocation(program, "uStereoMode")
        val uEyeSwap = GLES30.glGetUniformLocation(program, "uEyeSwap")
        val uForce2D = GLES30.glGetUniformLocation(program, "uForce2D")
        val uZoom = GLES30.glGetUniformLocation(program, "uZoom")
        val uPanOffset = GLES30.glGetUniformLocation(program, "uPanOffset")
        val uBrightness = GLES30.glGetUniformLocation(program, "uBrightness")
        val uBorderHighlight = GLES30.glGetUniformLocation(program, "uBorderHighlight")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vRawUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vRawUv = aTexCoord;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec2 vRawUv;
uniform sampler2D uTexture;
uniform int uEyeIndex;
uniform int uStereoMode;
uniform int uEyeSwap;
uniform int uForce2D;
uniform float uZoom;
uniform vec2 uPanOffset;
uniform float uBrightness;
uniform float uBorderHighlight;
out vec4 fragColor;
void main() {
    vec2 zoomedUv = (vRawUv - 0.5) / max(uZoom, 1.0) + 0.5 + uPanOffset;
    if (zoomedUv.x < 0.0 || zoomedUv.x > 1.0 || zoomedUv.y < 0.0 || zoomedUv.y > 1.0) {
        fragColor = vec4(0.01, 0.01, 0.015, 1.0);
        return;
    }
    vec2 uv = vec2(zoomedUv.x, 1.0 - zoomedUv.y);
    int effectiveEye = (uForce2D == 1) ? 0 : uEyeIndex;
    if (uEyeSwap == 1) {
        effectiveEye = 1 - effectiveEye;
    }
    if (uStereoMode == 1) {
        uv.x = uv.x * 0.5 + (effectiveEye == 1 ? 0.5 : 0.0);
    } else if (uStereoMode == 2) {
        uv.y = uv.y * 0.5 + (effectiveEye == 0 ? 0.5 : 0.0);
    }
    vec4 tex = texture(uTexture, uv);
    vec3 color = clamp(tex.rgb * uBrightness, 0.0, 1.0);
    if (uBorderHighlight > 0.01) {
        float edge = min(min(vRawUv.x, 1.0 - vRawUv.x), min(vRawUv.y, 1.0 - vRawUv.y));
        float border = 1.0 - smoothstep(0.004, 0.014, edge);
        color = mix(color, vec3(0.35, 0.78, 1.0), border * uBorderHighlight);
    }
    fragColor = vec4(color, tex.a);
}
"""
        }
    }

    class SpaceNebulaShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTime = GLES30.glGetUniformLocation(program, "uTime")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uMvpMatrix;
out vec3 vDir;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vDir = normalize(aPosition);
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vDir;
uniform float uTime;
out vec4 fragColor;

float hash31(vec3 p) {
    p = fract(p * vec3(443.897, 441.423, 437.195));
    p += dot(p, p.yzx + 19.19);
    return fract((p.x + p.y) * p.z);
}

float starLayer(vec3 dir, float scale, float threshold) {
    vec3 p = dir * scale;
    vec3 id = floor(p);
    vec3 f = fract(p) - 0.5;
    float h = hash31(id);
    if (h < threshold) return 0.0;
    vec3 offset = (vec3(hash31(id + 1.1), hash31(id + 2.3), hash31(id + 3.7)) - 0.5) * 0.6;
    float d = length(f - offset);
    float twinkle = 0.75 + 0.25 * sin(uTime * (1.5 + h * 3.0) + h * 40.0);
    return smoothstep(0.14, 0.0, d) * twinkle;
}

float nebulaField(vec3 p) {
    float n = sin(p.x * 2.1 + uTime * 0.03) * cos(p.y * 2.4 - uTime * 0.02) * sin(p.z * 2.0);
    n += 0.5 * sin(p.x * 4.7 - p.z * 3.9 + uTime * 0.04);
    n += 0.25 * cos(p.y * 8.3 + p.x * 6.1);
    return clamp(n * 0.5 + 0.35, 0.0, 1.0);
}

void main() {
    vec3 dir = normalize(vDir);
    float neb1 = nebulaField(dir * 1.4);
    float neb2 = nebulaField(dir.yzx * 2.2 + vec3(1.7, -0.9, 0.4));

    vec3 deepVoid = vec3(0.004, 0.006, 0.014);
    vec3 indigoCloud = vec3(0.07, 0.04, 0.18) * pow(neb1, 2.2);
    vec3 cyanCloud = vec3(0.02, 0.11, 0.19) * pow(neb2, 2.6);

    float s1 = starLayer(dir, 55.0, 0.965);
    float s2 = starLayer(dir + vec3(0.31, -0.17, 0.52), 105.0, 0.975) * 0.7;
    vec3 stars = vec3(0.88, 0.93, 1.0) * (s1 + s2);

    vec3 color = deepVoid + indigoCloud + cyanCloud + stars;
    fragColor = vec4(color, 1.0);
}
"""
        }
    }

    class CinemaHallShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uAmbilightColor = GLES30.glGetUniformLocation(program, "uAmbilightColor")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColorGlow;
uniform mat4 uMvpMatrix;
out vec3 vWorldPos;
out vec3 vNormal;
out vec4 vColorGlow;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vWorldPos = aPosition;
    vNormal = aNormal;
    vColorGlow = aColorGlow;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vWorldPos;
in vec3 vNormal;
in vec4 vColorGlow;
uniform vec3 uAmbilightColor;
out vec4 fragColor;
void main() {
    vec3 screenCenter = vec3(0.0, 0.15, -3.2);
    vec3 toScreen = screenCenter - vWorldPos;
    float dist = length(toScreen);
    vec3 lightDir = toScreen / max(dist, 0.001);
    float ndl = max(dot(normalize(vNormal), lightDir), 0.18);
    float atten = 1.0 / (1.0 + 0.08 * dist * dist);
    vec3 glow = uAmbilightColor * ndl * atten * vColorGlow.a;
    vec3 color = vColorGlow.rgb + glow;
    fragColor = vec4(color, 1.0);
}
"""
        }
    }

    class BarrelDistortionShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uTexture = GLES30.glGetUniformLocation(program, "uTexture")
        val uK1 = GLES30.glGetUniformLocation(program, "uK1")
        val uK2 = GLES30.glGetUniformLocation(program, "uK2")
        val uScale = GLES30.glGetUniformLocation(program, "uScale")
        val uIpdShift = GLES30.glGetUniformLocation(program, "uIpdShift")
        val uAspect = GLES30.glGetUniformLocation(program, "uAspect")
        val uIsSbs = GLES30.glGetUniformLocation(program, "uIsSbs")
        val uChromaticAberration = GLES30.glGetUniformLocation(program, "uChromaticAberration")
        val uWarmth = GLES30.glGetUniformLocation(program, "uWarmth")
        val uBrightness = GLES30.glGetUniformLocation(program, "uBrightness")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
out vec2 vTexCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = aTexCoord;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision highp float;
in vec2 vTexCoord;
uniform sampler2D uTexture;
uniform float uK1;
uniform float uK2;
uniform float uScale;
uniform float uIpdShift;
uniform float uAspect;
uniform int uIsSbs;
uniform vec3 uChromaticAberration;
uniform float uWarmth;
uniform float uBrightness;
out vec4 fragColor;

vec2 distortUv(vec2 centered, float r2, float caFactor) {
    float factor = (1.0 + uK1 * r2 + uK2 * r2 * r2) * caFactor / max(uScale, 0.25);
    return vec2(0.5 + uIpdShift, 0.5) + centered * factor;
}

vec3 applyEyeComfort(vec3 col) {
    vec3 warmTint = mix(vec3(1.0, 1.0, 1.0), vec3(1.0, 0.78, 0.52), clamp(uWarmth, 0.0, 1.0));
    return clamp(col * warmTint * clamp(uBrightness, 0.0, 1.2), 0.0, 1.0);
}

void main() {
    if (uIsSbs == 0) {
        vec4 mono = texture(uTexture, vTexCoord);
        fragColor = vec4(applyEyeComfort(mono.rgb), mono.a);
        return;
    }

    vec2 centered = vTexCoord - vec2(0.5 + uIpdShift, 0.5);
    vec2 metric = vec2(centered.x * uAspect, centered.y);
    float r2 = dot(metric, metric);

    vec2 uvR = distortUv(centered, r2, uChromaticAberration.r);
    vec2 uvG = distortUv(centered, r2, uChromaticAberration.g);
    vec2 uvB = distortUv(centered, r2, uChromaticAberration.b);

    if (uvG.x < 0.0 || uvG.x > 1.0 || uvG.y < 0.0 || uvG.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    float r = (uvR.x >= 0.0 && uvR.x <= 1.0 && uvR.y >= 0.0 && uvR.y <= 1.0)
        ? texture(uTexture, uvR).r : 0.0;
    float g = texture(uTexture, uvG).g;
    float b = (uvB.x >= 0.0 && uvB.x <= 1.0 && uvB.y >= 0.0 && uvB.y <= 1.0)
        ? texture(uTexture, uvB).b : 0.0;

    fragColor = vec4(applyEyeComfort(vec3(r, g, b)), 1.0);
}
"""
        }
    }

    class ReticleAndRayShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uProgress = GLES30.glGetUniformLocation(program, "uProgress")
        val uColor = GLES30.glGetUniformLocation(program, "uColor")
        val uIsRay = GLES30.glGetUniformLocation(program, "uIsRay")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vUv = aTexCoord;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform float uProgress;
uniform vec4 uColor;
uniform int uIsRay;
out vec4 fragColor;

void main() {
    if (uIsRay == 1) {
        float fade = 1.0 - vUv.x;
        fragColor = vec4(uColor.rgb, uColor.a * fade * 0.65);
        return;
    }

    vec2 p = vUv * 2.0 - 1.0;
    float r = length(p);
    float centerDot = 1.0 - smoothstep(0.14, 0.22, r);
    float ringMask = smoothstep(0.55, 0.62, r) * (1.0 - smoothstep(0.84, 0.92, r));

    float angle = atan(p.x, p.y); // 0 at top, clockwise
    if (angle < 0.0) angle += 6.2831853;
    float normAngle = angle / 6.2831853;
    float arc = ringMask * step(normAngle, clamp(uProgress, 0.0, 1.0));

    float baseRing = ringMask * 0.35;
    float alpha = max(centerDot, max(baseRing, arc)) * uColor.a;
    if (alpha < 0.02) discard;

    vec3 col = mix(uColor.rgb, vec3(0.35, 0.92, 1.0), arc);
    fragColor = vec4(col, alpha);
}
"""
        }
    }

    class HandSkeletonShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uColor = GLES30.glGetUniformLocation(program, "uColor")
        val uPointSize = GLES30.glGetUniformLocation(program, "uPointSize")
        val uIsPoint = GLES30.glGetUniformLocation(program, "uIsPoint")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uMvpMatrix;
uniform float uPointSize;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    gl_PointSize = uPointSize;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
uniform vec4 uColor;
uniform int uIsPoint;
out vec4 fragColor;
void main() {
    if (uIsPoint == 1) {
        vec2 c = gl_PointCoord * 2.0 - 1.0;
        float r2 = dot(c, c);
        if (r2 > 1.0) discard;
        float core = 1.0 - smoothstep(0.35, 1.0, r2);
        fragColor = vec4(mix(uColor.rgb, vec3(1.0), core * 0.45), uColor.a * (1.0 - smoothstep(0.7, 1.0, r2)));
    } else {
        fragColor = uColor;
    }
}
"""
        }
    }

    class RadialRingShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTexture = GLES30.glGetUniformLocation(program, "uTexture")
        val uHoveredIndex = GLES30.glGetUniformLocation(program, "uHoveredIndex")
        val uItemCount = GLES30.glGetUniformLocation(program, "uItemCount")
        val uDwellProgress = GLES30.glGetUniformLocation(program, "uDwellProgress")
        val uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uMvpMatrix;
out vec2 vUv;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vUv = aTexCoord;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTexture;
uniform int uHoveredIndex;
uniform int uItemCount;
uniform float uDwellProgress;
uniform float uAlpha;
out vec4 fragColor;

void main() {
    vec2 p = vUv * 2.0 - 1.0;
    float r = length(p);
    if (r > 0.99) discard;

    vec4 tex = texture(uTexture, vec2(vUv.x, 1.0 - vUv.y));
    vec3 col = tex.rgb;
    float alpha = tex.a * uAlpha;

    // Highlight hovered center close (-1) or outer sector (0..uItemCount-1)
    if (uHoveredIndex == -1 && r < 0.25) {
        col = mix(col, vec3(1.0, 0.35, 0.42), 0.35);
        alpha = max(alpha, 0.85 * uAlpha);
    } else if (uHoveredIndex >= 0 && r >= 0.26 && r <= 0.96) {
        float ang = atan(p.y, p.x); // -PI..PI, 0 on +X
        if (ang < 0.0) ang += 6.2831853;
        float sectorSpan = 6.2831853 / float(max(uItemCount, 1));
        int sector = int(floor(ang / sectorSpan));
        if (sector == uHoveredIndex) {
            col = mix(col, vec3(0.32, 0.88, 1.0), 0.32);
            if (uDwellProgress > 0.01 && r > 0.91) {
                float localFrac = (ang - float(sector) * sectorSpan) / sectorSpan;
                if (localFrac <= uDwellProgress) {
                    col = vec3(0.35, 0.96, 1.0);
                    alpha = 0.98 * uAlpha;
                }
            }
        }
    }

    if (alpha < 0.02) discard;
    fragColor = vec4(col, alpha);
}
"""
        }
    }

    class BlinnPhong3DShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uModelMatrix = GLES30.glGetUniformLocation(program, "uModelMatrix")
        val uLightDir = GLES30.glGetUniformLocation(program, "uLightDir")
        val uViewPos = GLES30.glGetUniformLocation(program, "uViewPos")
        val uShininess = GLES30.glGetUniformLocation(program, "uShininess")
        val uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")
        val uTint = GLES30.glGetUniformLocation(program, "uTint")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;
uniform mat4 uMvpMatrix;
uniform mat4 uModelMatrix;
out vec3 vWorldPos;
out vec3 vWorldNormal;
out vec4 vColor;
void main() {
    vec4 wp = uModelMatrix * vec4(aPosition, 1.0);
    vWorldPos = wp.xyz;
    vWorldNormal = normalize(mat3(uModelMatrix) * aNormal);
    vColor = aColor;
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vWorldPos;
in vec3 vWorldNormal;
in vec4 vColor;
uniform vec3 uLightDir;
uniform vec3 uViewPos;
uniform float uShininess;
uniform float uAlpha;
uniform vec4 uTint;
out vec4 fragColor;
void main() {
    vec3 N = normalize(vWorldNormal);
    vec3 L = normalize(uLightDir);
    vec3 V = normalize(uViewPos - vWorldPos);
    vec3 H = normalize(L + V);

    // Hemisphere ambient (sky blue-white vs warm dark ground)
    float hemi = 0.5 + 0.5 * N.y;
    vec3 ambient = mix(vec3(0.14, 0.14, 0.20), vec3(0.42, 0.48, 0.58), hemi);

    // Directional sun diffuse
    float diff = max(dot(N, L), 0.0);
    vec3 diffuse = vec3(0.95, 0.94, 0.90) * diff;

    // Blinn-Phong specular highlight
    float spec = pow(max(dot(N, H), 0.0), max(uShininess, 4.0));
    vec3 specular = vec3(0.85, 0.90, 1.0) * spec * 0.65;

    vec3 baseRgb = vColor.rgb * uTint.rgb;
    vec3 lit = baseRgb * (ambient + diffuse * 0.85) + specular;
    float outAlpha = clamp(vColor.a * uTint.a * uAlpha, 0.0, 1.0);
    fragColor = vec4(lit, outAlpha);
}
"""
        }
    }

    class NeonRibbonShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uGlowBoost = GLES30.glGetUniformLocation(program, "uGlowBoost")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvpMatrix;
out vec4 vColor;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vColor = aColor;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec4 vColor;
uniform float uGlowBoost;
out vec4 fragColor;
void main() {
    vec3 col = clamp(vColor.rgb * uGlowBoost, 0.0, 1.0);
    fragColor = vec4(col, vColor.a);
}
"""
        }
    }

    class MoonSurfaceShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTime = GLES30.glGetUniformLocation(program, "uTime")
        val uAmbilightColor = GLES30.glGetUniformLocation(program, "uAmbilightColor")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uMvpMatrix;
out vec3 vDir;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vDir = normalize(aPosition);
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vDir;
uniform float uTime;
uniform vec3 uAmbilightColor;
out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(234.34, 435.345));
    p += dot(p, p + 34.23);
    return fract(p.x * p.y);
}

float hash31(vec3 p) {
    p = fract(p * vec3(443.897, 441.423, 437.195));
    p += dot(p, p.yzx + 19.19);
    return fract((p.x + p.y) * p.z);
}

float starLayer(vec3 dir, float scale, float threshold) {
    vec3 p = dir * scale;
    vec3 id = floor(p);
    vec3 f = fract(p) - 0.5;
    float h = hash31(id);
    if (h < threshold) return 0.0;
    vec3 off = (vec3(hash31(id + 1.3), hash31(id + 2.7), hash31(id + 4.1)) - 0.5) * 0.55;
    float d = length(f - off);
    return smoothstep(0.13, 0.0, d);
}

float craterField(vec2 p, float scale) {
    vec2 gv = fract(p * scale) - 0.5;
    vec2 id = floor(p * scale);
    float h = hash21(id);
    if (h < 0.35) return 0.0;
    vec2 center = (vec2(hash21(id + 3.1), hash21(id + 7.9)) - 0.5) * 0.42;
    float r = 0.16 + 0.22 * fract(h * 13.7);
    float d = length(gv - center) / r;
    float bowl = smoothstep(1.0, 0.2, d) * -0.45;
    float rim = exp(-pow((d - 0.92) * 5.5, 2.0)) * 0.38;
    float lit = dot(normalize(gv - center + 0.0001), normalize(vec2(0.6, 0.7)));
    return bowl + rim * (0.65 + 0.35 * lit);
}

void main() {
    vec3 dir = normalize(vDir);
    float ridge = -0.04 + 0.028 * sin(dir.x * 5.2 + dir.z * 3.1) + 0.012 * cos(dir.x * 13.0 - dir.z * 9.0);

    if (dir.y > ridge) {
        vec3 sky = vec3(0.002, 0.003, 0.006);
        float s1 = starLayer(dir, 62.0, 0.968);
        float s2 = starLayer(dir + vec3(0.21, -0.37, 0.43), 115.0, 0.978) * 0.65;
        sky += vec3(0.86, 0.91, 1.0) * (s1 + s2);

        // Earth hanging in starry sky (upper-right of forward theater view)
        vec3 earthDir = normalize(vec3(0.42, 0.38, -0.82));
        float earthCos = dot(dir, earthDir);
        float earthRadiusCos = 0.992; // ~7.2 deg apparent radius
        if (earthCos > earthRadiusCos) {
            float rimT = clamp((earthCos - earthRadiusCos) / (1.0 - earthRadiusCos), 0.0, 1.0);
            vec3 rightAx = normalize(cross(vec3(0.0, 1.0, 0.0), earthDir));
            vec3 upAx = cross(earthDir, rightAx);
            vec2 eUv = vec2(dot(dir, rightAx), dot(dir, upAx)) / 0.126;
            float z = sqrt(max(0.0, 1.0 - dot(eUv, eUv)));
            vec3 n = normalize(vec3(eUv, z));
            float phase = smoothstep(-0.15, 0.55, dot(n, normalize(vec3(0.75, 0.35, 0.55))));
            float land = sin(eUv.x * 5.2 + uTime * 0.01) * cos(eUv.y * 4.7 - 0.5) + 0.5 * sin(eUv.x * 11.0 - eUv.y * 8.0);
            vec3 oceanCol = vec3(0.05, 0.24, 0.58);
            vec3 landCol = vec3(0.16, 0.38, 0.24);
            vec3 cloudCol = vec3(0.85, 0.92, 0.98);
            vec3 earthBase = mix(oceanCol, landCol, smoothstep(0.15, 0.55, land));
            float clouds = smoothstep(0.35, 0.85, sin(eUv.x * 8.0 - uTime * 0.025 + eUv.y * 4.0) * 0.5 + 0.5);
            earthBase = mix(earthBase, cloudCol, clouds * 0.45);
            float fresnel = pow(1.0 - z, 2.4);
            vec3 earthCol = earthBase * (0.04 + 0.96 * phase) + vec3(0.22, 0.55, 0.95) * fresnel * 0.55 * phase;
            sky = mix(sky, earthCol, smoothstep(0.0, 0.06, rimT));
        } else {
            float halo = smoothstep(0.986, earthRadiusCos, earthCos);
            sky += vec3(0.04, 0.11, 0.22) * halo * 0.45;
        }
        fragColor = vec4(sky, 1.0);
        return;
    }

    float t = -1.65 / min(dir.y - ridge - 0.015, -0.015);
    vec2 groundUv = dir.xz * min(t, 45.0);
    float c1 = craterField(groundUv, 0.28);
    float c2 = craterField(groundUv + vec2(4.2, -1.9), 0.72) * 0.6;
    float grain = (hash21(floor(groundUv * 4.0)) - 0.5) * 0.04;
    float shade = clamp(0.11 + (c1 + c2) * 0.14 + grain, 0.02, 0.26);
    float distFade = exp(-length(groundUv) * 0.032);
    vec3 regolith = vec3(0.76, 0.78, 0.84) * shade * (0.35 + 0.65 * distFade);
    // Subtle screen ambilight reflection near forward lunar plain
    float forwardFocus = pow(max(-dir.z, 0.0), 3.0) * distFade;
    regolith += uAmbilightColor * forwardFocus * 0.14;
    fragColor = vec4(regolith, 1.0);
}
"""
        }
    }

    class StarryOceanShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTime = GLES30.glGetUniformLocation(program, "uTime")
        val uAmbilightColor = GLES30.glGetUniformLocation(program, "uAmbilightColor")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uMvpMatrix;
out vec3 vDir;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vDir = normalize(aPosition);
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vDir;
uniform float uTime;
uniform vec3 uAmbilightColor;
out vec4 fragColor;

float hash31(vec3 p) {
    p = fract(p * vec3(443.897, 441.423, 437.195));
    p += dot(p, p.yzx + 19.19);
    return fract((p.x + p.y) * p.z);
}

float starLayer(vec3 dir, float scale, float threshold) {
    vec3 p = dir * scale;
    vec3 id = floor(p);
    vec3 f = fract(p) - 0.5;
    float h = hash31(id);
    if (h < threshold) return 0.0;
    vec3 off = (vec3(hash31(id + 1.1), hash31(id + 2.3), hash31(id + 3.7)) - 0.5) * 0.55;
    float d = length(f - off);
    float twinkle = 0.72 + 0.28 * sin(uTime * (1.4 + h * 2.5) + h * 35.0);
    return smoothstep(0.14, 0.0, d) * twinkle;
}

vec3 sampleNightSky(vec3 dir) {
    float hGlow = exp(-abs(dir.y) * 9.0);
    vec3 base = mix(vec3(0.004, 0.008, 0.020), vec3(0.020, 0.042, 0.085), hGlow * 0.65);
    float milky = pow(max(0.0, 1.0 - abs(dir.x * 0.65 + dir.y * 0.55 - 0.1)), 4.0);
    base += vec3(0.015, 0.028, 0.055) * milky;
    float s1 = starLayer(dir, 58.0, 0.966);
    float s2 = starLayer(dir + vec3(0.31, -0.17, 0.52), 108.0, 0.976) * 0.65;
    return base + vec3(0.88, 0.94, 1.0) * (s1 + s2);
}

void main() {
    vec3 dir = normalize(vDir);
    if (dir.y > 0.0) {
        vec3 sky = sampleNightSky(dir);
        // Subtle ambient horizon tint from screen
        float fwd = pow(max(-dir.z, 0.0), 4.0) * exp(-dir.y * 12.0);
        sky += uAmbilightColor * fwd * 0.16;
        fragColor = vec4(sky, 1.0);
        return;
    }

    float t = -1.8 / min(dir.y, -0.005);
    float dist = min(t, 65.0);
    vec2 p = dir.xz * dist;
    float waveAtten = exp(-dist * 0.035);

    // 3 fast directional waves for shimmering night ocean
    float w1 = sin(p.x * 1.9 + p.y * 0.7 + uTime * 1.15);
    float w2 = cos(p.x * 1.1 - p.y * 2.3 + uTime * 0.92);
    float w3 = sin(p.x * 3.7 + p.y * 3.1 - uTime * 1.65);
    vec2 slope = vec2(w1 * 0.045 + w3 * 0.025, w2 * 0.045 + w3 * 0.022) * waveAtten;

    vec3 n = normalize(vec3(slope.x, 1.0, slope.y));
    vec3 reflDir = reflect(dir, n);
    reflDir.y = abs(reflDir.y);

    float fresnel = pow(1.0 - max(dot(-dir, n), 0.0), 3.0);
    vec3 reflSky = sampleNightSky(reflDir);
    vec3 deepWater = vec3(0.004, 0.012, 0.026);
    vec3 waterCol = mix(deepWater, reflSky * 0.85, clamp(0.18 + fresnel * 0.75, 0.0, 0.95));

    // Shimmering screen Ambilight reflection path across the water toward -Z
    vec3 screenDir = normalize(vec3(0.0, 0.12, -1.0));
    float specAlign = pow(max(dot(reflDir, screenDir), 0.0), 18.0);
    float shimmer = 0.55 + 0.45 * sin(w1 * 3.0 + w2 * 3.0);
    waterCol += uAmbilightColor * specAlign * shimmer * 0.72;

    fragColor = vec4(waterCol, 1.0);
}
"""
        }
    }

    class CozyRainyNightShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uTime = GLES30.glGetUniformLocation(program, "uTime")
        val uAmbilightColor = GLES30.glGetUniformLocation(program, "uAmbilightColor")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
uniform mat4 uMvpMatrix;
out vec3 vDir;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    vDir = normalize(aPosition);
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec3 vDir;
uniform float uTime;
uniform vec3 uAmbilightColor;
out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(127.1, 311.7));
    p += dot(p, p + 41.3);
    return fract(p.x * p.y);
}

float rainLayer(vec2 uv, float cols, float speed) {
    vec2 st = vec2(uv.x * cols, uv.y * cols * 0.25 + uTime * speed);
    vec2 id = floor(st);
    vec2 f = fract(st);
    float h = hash21(id);
    if (h < 0.62) return 0.0;
    float xOff = (h - 0.81) * 1.4;
    float dx = abs(f.x - 0.5 - xOff);
    float streak = smoothstep(0.055, 0.0, dx) * smoothstep(0.05, 0.35, f.y) * smoothstep(0.98, 0.45, f.y);
    return streak * (0.4 + 0.6 * fract(h * 17.3));
}

void main() {
    vec3 dir = normalize(vDir);

    // Minimalist dark penthouse interior silhouette: ceiling/floor & slim panoramic window mullions
    float az = atan(dir.x, -dir.z);
    float elev = dir.y;
    float ceilingMask = smoothstep(0.46, 0.52, elev);
    float sillMask = smoothstep(-0.24, -0.30, elev);
    float mullion = smoothstep(0.018, 0.008, abs(fract((az + 0.52) / 1.04) - 0.5));
    float frameMask = clamp(max(max(ceilingMask, sillMask), mullion), 0.0, 1.0);

    // Outside rainy night sky & distant city bokeh
    vec3 skyCol = mix(vec3(0.018, 0.022, 0.038), vec3(0.005, 0.007, 0.015), smoothstep(-0.1, 0.5, elev));
    float skylineH = -0.09 + 0.07 * floor(fract(sin(floor(az * 14.0)) * 43.2) * 3.0) * 0.33;
    if (elev < skylineH) {
        skyCol *= 0.45;
    }

    // Distant warm amber & cool cyan city bokeh lights near horizon
    vec2 cityUv = vec2(az * 18.0, elev * 32.0);
    vec2 cId = floor(cityUv);
    vec2 cF = fract(cityUv) - 0.5;
    float ch = hash21(cId);
    if (elev < 0.04 && elev > -0.26 && ch > 0.72) {
        vec2 cOff = (vec2(hash21(cId + 2.1), hash21(cId + 5.3)) - 0.5) * 0.45;
        float d = length(cF - cOff);
        float bokeh = smoothstep(0.32, 0.08, d) * 0.28;
        vec3 bCol = (fract(ch * 9.1) > 0.38) ? vec3(1.0, 0.66, 0.28) : vec3(0.32, 0.76, 1.0);
        skyCol += bCol * bokeh;
    }

    // Animated rain streaks on panoramic glass
    vec2 glassUv = vec2(az * 1.4, elev);
    float r1 = rainLayer(glassUv, 26.0, 0.85);
    float r2 = rainLayer(glassUv + vec2(0.37, 0.19), 42.0, 1.25) * 0.65;
    vec3 rainGlow = (vec3(0.35, 0.48, 0.68) + uAmbilightColor * 0.45) * (r1 + r2) * 0.28;

    vec3 outsideCol = skyCol + rainGlow;
    vec3 interiorCol = vec3(0.012, 0.012, 0.016) + uAmbilightColor * max(-dir.z, 0.0) * 0.08;
    vec3 finalCol = mix(outsideCol, interiorCol, frameMask);

    fragColor = vec4(finalCol, 1.0);
}
"""
        }
    }

    class ParticleShader {
        val program = linkProgram(VERTEX_SRC, FRAGMENT_SRC)
        val uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        val uPointSize = GLES30.glGetUniformLocation(program, "uPointSize")
        val uIsPoint = GLES30.glGetUniformLocation(program, "uIsPoint")

        fun release() = GLES30.glDeleteProgram(program)

        companion object {
            private const val VERTEX_SRC = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvpMatrix;
uniform float uPointSize;
out vec4 vColor;
void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
    gl_PointSize = uPointSize;
    vColor = aColor;
}
"""
            private const val FRAGMENT_SRC = """#version 300 es
precision mediump float;
in vec4 vColor;
uniform int uIsPoint;
out vec4 fragColor;
void main() {
    if (uIsPoint == 1) {
        vec2 c = gl_PointCoord * 2.0 - 1.0;
        float r2 = dot(c, c);
        if (r2 > 1.0) discard;
        float falloff = 1.0 - smoothstep(0.2, 1.0, r2);
        fragColor = vec4(mix(vColor.rgb, vec3(1.0), falloff * 0.35), vColor.a * falloff);
    } else {
        fragColor = vColor;
    }
}
"""
        }
    }
}
