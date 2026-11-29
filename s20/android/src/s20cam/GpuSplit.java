package s20cam;

import android.media.Image;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES30;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The road frame cut from the ultra-wide on the GPU instead of the CPU (RingWriter.writeSplit / writeWarp were one busy
 * CPU core and most of the phone's heat with the ultra-wide on). Same mapping as Split's tables: the camera's YUV
 * planes are uploaded as they are (no RGB round trip), a fragment shader does the cut, the x2.8 bilinear scale and the
 * lens distortion correction, and one glReadPixels writes the NV12 frame straight into the ring slot. One RGBA target
 * outW/4 x outH*3/2 is the NV12 layout itself (a row of it = outW bytes):
 *   rows 0 .. outH-1        (pass Y) : each fragment = 4 luma pixels of a row
 *   rows outH .. outH*3/2-1 (pass UV): each fragment = 2 chroma pixels (U, V, U, V) of an NV12 row
 * Latency: only the source pixels the frame reads are uploaded (Split.used), one read back, and the context asks for
 * high GPU priority (EGL_IMG_context_priority) so the frame does not wait behind the driving model's GPU work.
 * Runs on the thread that calls render() (the road frame's ImageReader thread), with its own EGL pbuffer context.
 * The shader text is also run on desktop GL by s20/android/tests/test_gpu_split.py against Split's CPU tables.
 */
final class GpuSplit {
  // SHADER_BEGIN
  static final String FRAG = """
      precision highp float;
      uniform sampler2D tY;
      uniform sampler2D tU;
      uniform sampler2D tV;
      uniform vec2 srcSize;   // luma plane of the source image (px)
      uniform vec2 outSize;   // road frame (px)
      uniform float k;        // output px per source px
      uniform vec2 oc;        // optical center in source luma px
      uniform float flipS;    // 1, or -1 when rotated 180
      uniform int chroma;     // 0: luma pass, 1: chroma pass
      uniform float rowOff;   // first target row of this pass
      uniform int warpOn;     // lens distortion correction
      uniform vec4 wA;        // per, L, T, -
      uniform vec4 wB;        // pcx, pcy, nx, ny
      uniform vec4 wK;        // k1, k2, k3, p1
      uniform float wP2;      // p2
      out vec4 frag;

      // output pixel (i, j) of a plane (sub 1: luma, 2: chroma) -> continuous source luma pixels (Split.positions / map)
      vec2 srcPos(vec2 ij, float sub, vec2 size) {
        vec2 xy = oc + flipS * ((ij + 0.5 - size * 0.5) * sub / k);
        if (warpOn == 1) {  // Camera2 LENS_DISTORTION, as Split.make's warp
          float xi = ((xy.x / wA.x + wA.y) - wB.x) / wB.z, yi = ((xy.y / wA.x + wA.z) - wB.y) / wB.w;
          float r2 = xi * xi + yi * yi, rad = 1.0 + r2 * (wK.x + r2 * (wK.y + r2 * wK.z));
          float xc = xi * rad + 2.0 * wK.w * xi * yi + wP2 * (r2 + 2.0 * xi * xi);
          float yc = yi * rad + 2.0 * wP2 * xi * yi + wK.w * (r2 + 2.0 * yi * yi);
          xy = vec2((wB.x + xc * wB.z - wA.y) * wA.x, (wB.y + yc * wB.w - wA.z) * wA.x);
        }
        return xy;
      }

      // bilinear at continuous plane pixels p, black outside the image (Split.cell: clamped to the edge pixels)
      float samp(sampler2D t, vec2 p, vec2 size, float black) {
        if (p.x < 0.0 || p.y < 0.0 || p.x >= size.x || p.y >= size.y) return black;
        vec2 q = clamp(p - 0.5, vec2(0.0), size - 1.0);
        return texture(t, (q + 0.5) / size).r;
      }

      void main() {
        vec2 fc = floor(gl_FragCoord.xy) - vec2(0.0, rowOff);
        if (chroma == 0) {
          vec4 y;
          for (int n = 0; n < 4; n++)
            y[n] = samp(tY, srcPos(vec2(fc.x * 4.0 + float(n), fc.y), 1.0, outSize), srcSize, 16.0 / 255.0);
          frag = y;
        } else {
          vec2 cs = srcSize * 0.5, co = outSize * 0.5;
          vec4 uv;
          for (int n = 0; n < 2; n++) {
            vec2 p = srcPos(vec2(fc.x * 2.0 + float(n), fc.y), 2.0, co) * 0.5;
            uv[2 * n] = samp(tU, p, cs, 128.0 / 255.0);
            uv[2 * n + 1] = samp(tV, p, cs, 128.0 / 255.0);
          }
          frag = uv;
        }
      }
      """;
  // SHADER_END
  static final String VERT = "#version 300 es\nvoid main() {\n"
      + "  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);\n"
      + "  gl_Position = vec4(p, 0.0, 1.0);\n}\n";

  private final Split sp;
  private EGLDisplay dpy;
  private EGLContext ctx;
  private EGLSurface surf;
  private int prog, texY, texU, texV, fbo, rb, vao;
  private int uChroma, uRowOff;
  private int priority = -1;      // the GPU priority the context got (EGL_CONTEXT_PRIORITY_LEVEL_IMG), -1 unknown
  private int chromaFormat = -1;  // GL_RED (pixel stride 1) or GL_RG (2: interleaved planes)
  private ByteBuffer last;        // the last row of a plane, when the buffer ends before a full row of texels
  private long ns, upNs, n;       // render / upload time, for the log

  GpuSplit(Split sp) {
    this.sp = sp;
    if (sp.outW % 4 != 0 || sp.outH % 2 != 0) throw new IllegalArgumentException("road frame " + sp.outW + "x" + sp.outH);
    egl();
    prog = program(VERT, "#version 300 es\n" + FRAG);
    GLES30.glUseProgram(prog);
    GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "tY"), 0);
    GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "tU"), 1);
    GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "tV"), 2);
    GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "srcSize"), sp.srcW, sp.srcH);
    GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "outSize"), sp.outW, sp.outH);
    GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "k"), sp.k);
    GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "oc"), sp.ocx, sp.ocy);
    GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "flipS"), sp.flip ? -1f : 1f);
    float[] w = sp.gl;
    GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "warpOn"), w != null ? 1 : 0);
    if (w != null) {
      GLES30.glUniform4f(GLES30.glGetUniformLocation(prog, "wA"), w[0], w[1], w[2], 0f);
      GLES30.glUniform4f(GLES30.glGetUniformLocation(prog, "wB"), w[3], w[4], w[5], w[6]);
      GLES30.glUniform4f(GLES30.glGetUniformLocation(prog, "wK"), w[7], w[8], w[9], w[10]);
      GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "wP2"), w[11]);
    }
    uChroma = GLES30.glGetUniformLocation(prog, "chroma");
    uRowOff = GLES30.glGetUniformLocation(prog, "rowOff");
    int[] t = new int[3];
    GLES30.glGenTextures(3, t, 0);
    texY = t[0]; texU = t[1]; texV = t[2];
    texture(0, texY, GLES30.GL_R8, GLES30.GL_RED, sp.srcW, sp.srcH);
    rb = target(sp.outW / 4, sp.outH * 3 / 2);
    fbo = fbo(rb);
    int[] v = new int[1];
    GLES30.glGenVertexArrays(1, v, 0);
    vao = v[0];
    GLES30.glBindVertexArray(vao);
    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4);
    check("setup");
  }

  /** the road frame for img as NV12 (outW x outH*3/2 bytes) into nv12, a direct buffer at its position */
  void render(Image img, ByteBuffer nv12) {
    long t0 = System.nanoTime();
    Image.Plane[] p = img.getPlanes();
    int ups = p[1].getPixelStride();
    if (ups != p[2].getPixelStride() || (ups != 1 && ups != 2)) throw new IllegalStateException("chroma pixel stride " + ups);
    if (chromaFormat < 0) {
      chromaFormat = ups == 1 ? GLES30.GL_RED : GLES30.GL_RG;
      int internal = ups == 1 ? GLES30.GL_R8 : GLES30.GL_RG8;
      texture(1, texU, internal, chromaFormat, sp.srcW / 2, sp.srcH / 2);
      texture(2, texV, internal, chromaFormat, sp.srcW / 2, sp.srcH / 2);
    }
    int[] u = sp.used;
    upload(0, texY, p[0], GLES30.GL_RED, 1, u[0], u[1], u[2], u[3]);
    upload(1, texU, p[1], chromaFormat, ups, u[4], u[5], u[6], u[7]);
    upload(2, texV, p[2], chromaFormat, ups, u[4], u[5], u[6], u[7]);
    long t1 = System.nanoTime();
    int w = sp.outW / 4;
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
    pass(0, 0, w, sp.outH);
    pass(1, sp.outH, w, sp.outH / 2);
    GLES30.glReadPixels(0, 0, w, sp.outH * 3 / 2, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, nv12);  // row 0 first
    check("frame");
    long t2 = System.nanoTime();
    upNs += t1 - t0;
    ns += t2 - t0;
    n++;
  }

  /** "gpu 4.2 ms (upload 1.0, priority high)" (means since the last call) */
  String stats() {
    String s = String.format("gpu %.1f ms (upload %.1f, priority %s)", n > 0 ? ns / 1e6 / n : 0.0, n > 0 ? upNs / 1e6 / n : 0.0,
        priority == 0x3101 ? "high" : priority == 0x3102 ? "medium" : priority == 0x3103 ? "low" : "?");
    ns = 0; upNs = 0; n = 0;
    return s;
  }

  void release() {
    if (dpy == null) return;
    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
    if (surf != null) EGL14.eglDestroySurface(dpy, surf);
    if (ctx != null) EGL14.eglDestroyContext(dpy, ctx);
    dpy = null;
  }

  private void pass(int chroma, int row0, int w, int h) {
    GLES30.glViewport(0, row0, w, h);
    GLES30.glUniform1i(uChroma, chroma);
    GLES30.glUniform1f(uRowOff, row0);
    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
  }

  /**
   * the used rectangle (x, y, w, h in texels) of a camera plane into its texture: rows by the row stride, the last row
   * on its own (the plane's buffer may end before a full row of texels)
   */
  private void upload(int unit, int tex, Image.Plane pl, int format, int ps, int x, int y, int w, int h) {
    ByteBuffer b = pl.getBuffer();
    int rs = pl.getRowStride();
    if (rs % ps != 0) throw new IllegalStateException("row stride " + rs + " / pixel stride " + ps);
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
    if (h > 1) {
      GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rs / ps);
      b.position(y * rs + x * ps);
      GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, x, y, w, h - 1, format, GLES30.GL_UNSIGNED_BYTE, b);
      GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0);
    }
    int off = (y + h - 1) * rs + x * ps, need = w * ps;
    ByteBuffer row;
    if (b.capacity() - off >= need) {
      b.position(off);
      row = b;
    } else {  // interleaved chroma: the plane's buffer stops at its last sample, one byte short of a full RG texel
      if (last == null || last.capacity() < need) last = ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder());
      last.clear();
      for (int i = 0; i < need; i++) last.put(off + i < b.capacity() ? b.get(off + i) : 0);
      last.position(0);
      row = last;
    }
    GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, x, y + h - 1, w, 1, format, GLES30.GL_UNSIGNED_BYTE, row);
    b.position(0);
  }

  private static void texture(int unit, int tex, int internal, int format, int w, int h) {
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, w, h, 0, format, GLES30.GL_UNSIGNED_BYTE, null);
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
  }

  private static int target(int w, int h) {
    int[] r = new int[1];
    GLES30.glGenRenderbuffers(1, r, 0);
    GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, r[0]);
    GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, w, h);
    return r[0];
  }

  private static int fbo(int rb) {
    int[] f = new int[1];
    GLES30.glGenFramebuffers(1, f, 0);
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0]);
    GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, rb);
    int st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
    if (st != GLES30.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("framebuffer status " + st);
    return f[0];
  }

  private void egl() {
    dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
    int[] ver = new int[2];
    if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new IllegalStateException("eglInitialize");
    int[] attr = {EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                  EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
    EGLConfig[] cfg = new EGLConfig[1];
    int[] num = new int[1];
    if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, num, 0) || num[0] < 1) throw new IllegalStateException("eglChooseConfig");
    // high GPU priority (Adreno: the frame is not queued behind the driving model's kernels), plain if refused
    String ext = EGL14.eglQueryString(dpy, EGL14.EGL_EXTENSIONS);
    if (ext != null && ext.contains("EGL_IMG_context_priority"))
      ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT,
          new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, 0x3100 /* PRIORITY_LEVEL_IMG */, 0x3101 /* HIGH_IMG */, EGL14.EGL_NONE}, 0);
    if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT)
      ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
    if (ctx == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("eglCreateContext");
    int[] pr = new int[1];
    if (EGL14.eglQueryContext(dpy, ctx, 0x3100, pr, 0)) priority = pr[0];
    surf = EGL14.eglCreatePbufferSurface(dpy, cfg[0], new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
    if (surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new IllegalStateException("eglMakeCurrent");
  }

  private static int program(String vs, String fs) {
    int p = GLES30.glCreateProgram();
    GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs));
    GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs));
    GLES30.glLinkProgram(p);
    int[] ok = new int[1];
    GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
    if (ok[0] == 0) throw new IllegalStateException("link: " + GLES30.glGetProgramInfoLog(p));
    return p;
  }

  private static int shader(int type, String src) {
    int s = GLES30.glCreateShader(type);
    GLES30.glShaderSource(s, src);
    GLES30.glCompileShader(s);
    int[] ok = new int[1];
    GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
    if (ok[0] == 0) throw new IllegalStateException("compile: " + GLES30.glGetShaderInfoLog(s));
    return s;
  }

  private static void check(String where) {
    int e = GLES30.glGetError();
    if (e != GLES30.GL_NO_ERROR) throw new IllegalStateException("GL error 0x" + Integer.toHexString(e) + " at " + where);
  }
}
