package id.framegen.app

/** Semua shader GLSL ES 3.0 untuk pipeline frame generation. */
internal object Shaders {

    /** Vertex shader biasa: quad layar penuh dari gl_VertexID (tanpa buffer). */
    val VS_PLAIN = """#version 300 es
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID & 1) * 2 - 1), float((gl_VertexID >> 1) * 2 - 1));
    vUv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.0, 1.0);
}
"""

    /** Vertex shader untuk tekstur eksternal (SurfaceTexture) dengan matriks transformasi. */
    val VS_OES = """#version 300 es
uniform mat4 uUvMat;
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID & 1) * 2 - 1), float((gl_VertexID >> 1) * 2 - 1));
    vUv = (uUvMat * vec4(p * 0.5 + 0.5, 0.0, 1.0)).xy;
    gl_Position = vec4(p, 0.0, 1.0);
}
"""

    /** Salin frame tangkapan (OES) ke tekstur RGBA biasa. */
    val FS_OES = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
in vec2 vUv;
out vec4 o;
void main() { o = vec4(texture(uTex, vUv).rgb, 1.0); }
"""

    val FS_BLIT = """#version 300 es
precision highp float;
uniform sampler2D uTex;
in vec2 vUv;
out vec4 o;
void main() { o = texture(uTex, vUv); }
"""

    /** Downsample 4x ke luma (kecerahan) untuk estimasi gerak. */
    val FS_LUMA = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform vec2 uTexel;
in vec2 vUv;
out vec4 o;
void main() {
    vec3 c = texture(uTex, vUv + uTexel * vec2(-1.0, -1.0)).rgb
           + texture(uTex, vUv + uTexel * vec2( 1.0, -1.0)).rgb
           + texture(uTex, vUv + uTexel * vec2(-1.0,  1.0)).rgb
           + texture(uTex, vUv + uTexel * vec2( 1.0,  1.0)).rgb;
    float y = dot(c * 0.25, vec3(0.299, 0.587, 0.114));
    o = vec4(y, 0.0, 0.0, 1.0);
}
"""

    /**
     * Estimasi gerak berbasis blok (block matching / SAD).
     * Satu texel keluaran = satu blok 4x4 texel luma (= 16x16 piksel).
     * Keluaran: RG = vektor gerak ter-encode, B = tingkat keyakinan.
     */
    val FS_MV = """#version 300 es
precision highp float;
precision highp int;
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform int uRange;
uniform float uLambda;
uniform float uThresh;
out vec4 o;
void main() {
    ivec2 size = textureSize(uCur, 0);
    ivec2 base = ivec2(gl_FragCoord.xy) * 4;
    float cb[16];
    for (int k = 0; k < 16; k++) {
        ivec2 p = min(base + ivec2(k & 3, k >> 2), size - 1);
        cb[k] = texelFetch(uCur, p, 0).r;
    }
    float best = 1e9;
    ivec2 bd = ivec2(0);
    for (int dy = -uRange; dy <= uRange; dy++) {
        for (int dx = -uRange; dx <= uRange; dx++) {
            float sad = 0.0;
            for (int k = 0; k < 16; k++) {
                ivec2 p = clamp(base + ivec2(k & 3, k >> 2) + ivec2(dx, dy), ivec2(0), size - 1);
                sad += abs(cb[k] - texelFetch(uPrev, p, 0).r);
            }
            float cost = sad + uLambda * float(abs(dx) + abs(dy));
            if (cost < best) { best = cost; bd = ivec2(dx, dy); }
        }
    }
    float conf = 1.0 - clamp((best / 16.0) / uThresh, 0.0, 1.0);
    o = vec4(vec2(bd) / float(uRange) * 0.5 + 0.5, conf, 1.0);
}
"""

    /**
     * Interpolasi frame di waktu t (0..1) antara prev dan cur dengan kompensasi gerak.
     * Objek di cur pada posisi x berasal dari x + d di prev, sehingga pada waktu t
     * posisinya y = x + d(1 - t): sampel prev di y + d*t, sampel cur di y - d*(1 - t).
     * Bila keyakinan rendah, jatuh kembali ke blending biasa.
     */
    val FS_INTERP = """#version 300 es
precision highp float;
uniform sampler2D uPrev;
uniform sampler2D uCur;
uniform sampler2D uMv;
uniform float uT;
uniform float uRange;
uniform vec2 uLumaSize;
in vec2 vUv;
out vec4 o;
void main() {
    vec4 m = texture(uMv, vUv);
    vec2 d = (m.xy - 0.5) * 2.0 * uRange / uLumaSize;
    vec4 a = texture(uPrev, vUv + d * uT);
    vec4 b = texture(uCur, vUv - d * (1.0 - uT));
    vec4 warped = mix(a, b, uT);
    vec4 plain = mix(texture(uPrev, vUv), texture(uCur, vUv), uT);
    o = mix(plain, warped, m.z);
}
"""
}
