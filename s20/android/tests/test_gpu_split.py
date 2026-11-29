"""
The road frame cut from the ultra-wide on the GPU (s20cam/GpuSplit.java) against the CPU path it replaces
(RingWriter.writeSplit / writeWarp on Split's tables): GpuSplit's shader text, run on desktop GL (moderngl), and the
CPU result redone from the tables Split.java itself builds (SplitDump on a desktop JVM), for a made-up ultra-wide with
and without the lens distortion correction, rotated or not, with planar and interleaved chroma. Bilinear weights
differ in the last bit between the GPU and the integer CPU blend: at most 1 level apart, no bias (~80 % equal).
Needs javac / java, android.jar (ANDROID_JAR, for compiling Split) and moderngl with a GL context (xvfb-run).
"""
import os, re, shutil, subprocess, tempfile, unittest

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "src", "s20cam")
ANDROID_JAR = os.getenv("ANDROID_JAR", "/tmp/claude-0/sdk/android-35/android.jar")

SW, SH, OW, OH = 1280, 960, 1928, 1208
K = 2.817
OC = (641.3, 478.6)
# per, L, T, pcx, pcy, nx, ny, k1, k2, k3, p1, p2 (as Split.make: a 4000x3000 sensor seen at 0.32 px per sensor px)
WARP = [0.32, 0.0, 0.0, 2003.0, 1497.0, 2003.0, 1503.0, -0.0191, 0.0221, -0.0218, 0.0003, -0.0002]


def frag_source():
  with open(os.path.join(SRC, "GpuSplit.java")) as f:
    m = re.search(r'FRAG = """\n(.*?)""";', f.read(), re.S)
  return "#version 330\n" + m.group(1)


def tables(tmp, flip, warp):
  out = os.path.join(tmp, f"t{int(flip)}{int(warp)}.bin")
  cp = os.path.join(tmp, "classes") + os.pathsep + ANDROID_JAR
  subprocess.run(["java", "-cp", cp, "s20cam.SplitDump", out, str(SW), str(SH), str(OW), str(OH), str(K), str(OC[0]), str(OC[1]),
                  "1" if flip else "0", "1" if warp else "0", *map(str, WARP)], check=True, capture_output=True)
  raw = np.fromfile(out, dtype="<i4")
  arrays, i = [], 0
  while i < len(raw):
    n = raw[i]
    arrays.append(raw[i + 1:i + 1 + n].astype(np.int64))
    i += 1 + n
  return arrays


def cpu_split(t, Y, U, V):
  """RingWriter.writeSplit: rows scaled horizontally (x256), then blended vertically"""
  xi, xf, yi, yf, cxi, cxf, cyi, cyf = t

  def plane(P, xi, xf, yi, yf, black):
    def hrow(r):
      ok = xi >= 0
      i = np.where(ok, xi, 0)
      v = P[r, i] * (256 - xf) + P[r, np.minimum(i + 1, P.shape[1] - 1)] * xf
      return np.where(ok, v, black << 8)
    out = np.empty((len(yi), len(xi)), np.int64)
    for y, (sy, f) in enumerate(zip(yi, yf)):
      out[y] = black if sy < 0 else (hrow(sy) * (256 - f) + hrow(sy + 1) * f + 32768) >> 16
    return out
  y = plane(Y.astype(np.int64), xi, xf, yi, yf, 16)
  u = plane(U.astype(np.int64), cxi, cxf, cyi, cyf, 128)
  v = plane(V.astype(np.int64), cxi, cxf, cyi, cyf, 128)
  return y, u, v


def cpu_warp(t, Y, U, V):
  """RingWriter.writeWarp: per-pixel bilinear in the source rectangle"""
  widx, wwt, cidx, cwt, r = t
  rx0, ry0, rw, rh, crx0, cry0, crw, crh = r

  def plane(P, idx, wt, x0, y0, w, h, black, shape):
    a = P[y0:y0 + h, x0:x0 + w].astype(np.int64).ravel()
    ok = idx >= 0
    i = np.where(ok, idx, 0)
    wx, wy = wt >> 9, wt & 511
    top = a[i] * (256 - wx) + a[np.minimum(i + 1, a.size - 1)] * wx
    bot = a[np.minimum(i + w, a.size - 1)] * (256 - wx) + a[np.minimum(i + w + 1, a.size - 1)] * wx
    return np.where(ok, (top * (256 - wy) + bot * wy + 32768) >> 16, black).reshape(shape)
  y = plane(Y, widx, wwt, rx0, ry0, rw, rh, 16, (OH, OW))
  u = plane(U, cidx, cwt, crx0, cry0, crw, crh, 128, (OH // 2, OW // 2))
  v = plane(V, cidx, cwt, crx0, cry0, crw, crh, 128, (OH // 2, OW // 2))
  return y, u, v


def gpu(ctx, Y, U, V, flip, warp, interleaved, used):
  """GpuSplit.render: only Split.used goes up (the rest of each texture is garbage here), one NV12 target, one read"""
  prog = ctx.program(vertex_shader="#version 330\nvoid main() {\n"
                     "  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);\n"
                     "  gl_Position = vec4(p, 0.0, 1.0);\n}\n", fragment_shader=frag_source())
  ctx.pack_alignment = ctx.unpack_alignment = 1

  def tex(arr, comps, rect):
    w, h = arr.shape[1] // comps, arr.shape[0]
    t = ctx.texture((w, h), comps, np.full((h, w * comps), 255, np.uint8).tobytes())  # garbage outside the used rect
    t.repeat_x = t.repeat_y = False
    x, y, rw, rh = rect
    t.write(np.ascontiguousarray(arr[y:y + rh, x * comps:(x + rw) * comps]).tobytes(), viewport=(x, y, rw, rh))
    return t
  ty = tex(Y, 1, used[0:4])
  if interleaved:  # Image planes with pixel stride 2: U plane = U,V,U,V...; V plane = V,U,V,U... (NV12 buffer)
    uv = np.stack([U, V], axis=-1).reshape(U.shape[0], -1)
    vu = np.stack([V, U], axis=-1).reshape(V.shape[0], -1)
    tu, tv = tex(uv, 2, used[4:8]), tex(vu, 2, used[4:8])
  else:
    tu, tv = tex(U, 1, used[4:8]), tex(V, 1, used[4:8])
  for i, t in enumerate((ty, tu, tv)):
    t.use(i)
  for name, val in (("tY", 0), ("tU", 1), ("tV", 2), ("srcSize", (SW, SH)), ("outSize", (OW, OH)), ("k", K), ("oc", OC),
                    ("flipS", -1.0 if flip else 1.0), ("warpOn", 1 if warp else 0), ("wA", (*WARP[0:3], 0.0)),
                    ("wB", tuple(WARP[3:7])), ("wK", tuple(WARP[7:11])), ("wP2", WARP[11])):
    if name in prog:
      prog[name].value = val
  vao = ctx.vertex_array(prog, [])
  w = OW // 4
  fbo = ctx.framebuffer(color_attachments=[ctx.renderbuffer((w, OH * 3 // 2), 4)])
  fbo.use()
  for chroma, row0, h in ((0, 0, OH), (1, OH, OH // 2)):
    ctx.viewport = (0, row0, w, h)
    prog["chroma"].value = chroma
    prog["rowOff"].value = float(row0)
    vao.render(vertices=3)
  nv12 = np.frombuffer(fbo.read(components=4, alignment=1), np.uint8).reshape(OH * 3 // 2, OW).astype(np.int64)
  y, uv = nv12[:OH], nv12[OH:]
  return y, uv[:, 0::2], uv[:, 1::2]


@unittest.skipUnless(shutil.which("javac") and os.path.exists(ANDROID_JAR), "needs javac and android.jar")
class TestGpuSplit(unittest.TestCase):
  @classmethod
  def setUpClass(cls):
    try:
      import moderngl
      cls.ctx = moderngl.create_standalone_context(require=330)
    except Exception as e:  # noqa: BLE001
      raise unittest.SkipTest(f"no GL context: {e}") from None
    cls.tmp = tempfile.TemporaryDirectory()
    classes = os.path.join(cls.tmp.name, "classes")
    subprocess.run(["javac", "--release", "17", "-nowarn", "-cp", ANDROID_JAR, "-d", classes, os.path.join(SRC, "Split.java"),
                    os.path.join(SRC, "Plan.java"), os.path.join(HERE, "SplitDump.java")], check=True, capture_output=True)
    rng = np.random.default_rng(1)
    # a scene with smooth gradients and sharp detail (texture), like a road
    yy, xx = np.mgrid[0:SH, 0:SW]
    cls.Y = np.clip(128 + 60 * np.sin(xx / 37.0) * np.cos(yy / 23.0) + rng.normal(0, 25, (SH, SW)), 0, 255).astype(np.uint8)
    cyy, cxx = np.mgrid[0:SH // 2, 0:SW // 2]
    cls.U = np.clip(128 + 40 * np.sin(cxx / 19.0) + rng.normal(0, 10, (SH // 2, SW // 2)), 0, 255).astype(np.uint8)
    cls.V = np.clip(128 + 40 * np.cos(cyy / 13.0) + rng.normal(0, 10, (SH // 2, SW // 2)), 0, 255).astype(np.uint8)

  @classmethod
  def tearDownClass(cls):
    cls.tmp.cleanup()

  def check(self, flip, warp, interleaved=False):
    *t, used = tables(self.tmp.name, flip, warp)
    ref = (cpu_warp if warp else cpu_split)(t, self.Y, self.U, self.V)
    got = gpu(self.ctx, self.Y, self.U, self.V, flip, warp, interleaved, [int(v) for v in used])
    # only a part of the camera image is uploaded now
    self.assertLess(used[2] * used[3], 0.6 * SW * SH)
    for name, a, b in zip("YUV", ref, got, strict=True):
      self.assertEqual(a.shape, b.shape, name)
      d = a - b
      # rounding of the bilinear blend only: 1 level at most, no bias (a 1 px shift would be ~7 levels on average here)
      self.assertLessEqual(int(np.abs(d).max()), 1, f"{name}: max diff {np.abs(d).max()} (flip {flip}, warp {warp})")
      self.assertLess(float(np.abs(d).mean()), 0.3, name)
      self.assertLess(abs(float(d.mean())), 0.05, name)
      # black outside the camera image is black on both
      self.assertEqual(int(((a == 16) if name == "Y" else (a == 128)).sum() > 0), int(((b == 16) if name == "Y" else (b == 128)).sum() > 0))

  def test_scale(self):
    self.check(flip=False, warp=False)

  def test_scale_rotated(self):
    self.check(flip=True, warp=False)

  def test_lens_corrected(self):
    self.check(flip=False, warp=True)

  def test_lens_corrected_rotated_interleaved(self):
    self.check(flip=True, warp=True, interleaved=True)


if __name__ == "__main__":
  unittest.main()
