"""halcam.HalCamClient against a fake bridge speaking HalCam.java's protocol (a memfd stands in for the dma-buf)."""
import os, socket, struct, sys, threading, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from halcam import MSG, MAGIC_FRAME, MAGIC_RELEASE, HalCamClient  # noqa: E402


class TestHalCam(unittest.TestCase):
  def test_frames_fd_once_and_release(self):
    name = f"s20cam-hal-test-{os.getpid()}"
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind("\0" + name)
    srv.listen(1)
    w, h, stride, scan = 64, 32, 128, 48
    size = stride * scan * 3 // 2
    fd = os.memfd_create("buf")
    os.ftruncate(fd, size)
    os.pwrite(fd, bytes([7]) * 16, 0)
    released = []

    def bridge():
      c, _ = srv.accept()
      c.sendall(struct.pack("<4i6if2i", MAGIC_FRAME, 2, 1928, 1208, 0, 116, 1920, 1208, 4, 0, 2648.0, 1, 0) + bytes(64 - 52))
      for i, (fn, with_fd) in enumerate([(0, True), (1, False)]):
        m = MSG.pack(MAGIC_FRAME, 1, 3, int(with_fd), w, h, stride, scan, 0x11, size, fn, 1000 + fn, stride * scan, 0)
        if with_fd:
          c.sendmsg([m], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, struct.pack("<i", fd))])
        else:
          c.sendall(m)
        released.append(struct.unpack("<2i", c.recv(8)))
      c.close()

    t = threading.Thread(target=bridge)
    t.start()
    cl = HalCamClient(sock=name)
    for fn in (0, 1):
      f = cl.recv()
      g = cl.geometry
      self.assertEqual((g.out_w, g.out_h, g.cut_y, g.cut_w, g.off_x, g.nv21, g.cam), (1928, 1208, 116, 1920, 4, True, 0))
      self.assertAlmostEqual(g.focal, 2648.0)
      self.assertEqual((f.idx, f.width, f.height, f.stride, f.scanlines, f.frame_number, f.sensor_ts), (3, w, h, stride, scan, fn, 1000 + fn))
      self.assertEqual(f.uv_offset, stride * scan)
      self.assertEqual(bytes(f.data[:16]), bytes([7]) * 16)
      cl.sync(f, True)  # not a dma-buf here: ignored
      cl.sync(f, False)
      del f
      cl.release(type("F", (), {"idx": 3})())
    t.join()
    self.assertEqual(released, [(MAGIC_RELEASE, 3), (MAGIC_RELEASE, 3)])
    cl.close()
    srv.close()


if __name__ == "__main__":
  unittest.main()
