package s20cam.hal;

import android.hardware.camera.device.BufferCache;
import android.hardware.camera.device.BufferRequest;
import android.hardware.camera.device.CameraMetadata;
import android.hardware.camera.device.CaptureRequest;
import android.hardware.camera.device.CaptureResult;
import android.hardware.camera.device.HalStream;
import android.hardware.camera.device.ICameraDevice;
import android.hardware.camera.device.ICameraDeviceCallback;
import android.hardware.camera.device.ICameraDeviceSession;
import android.hardware.camera.device.NotifyMsg;
import android.hardware.camera.device.PhysicalCameraSetting;
import android.hardware.camera.device.RequestTemplate;
import android.hardware.camera.device.Stream;
import android.hardware.camera.device.StreamBuffer;
import android.hardware.camera.device.StreamBufferRet;
import android.hardware.camera.device.StreamConfiguration;
import android.hardware.camera.device.StreamRotation;
import android.hardware.camera.device.StreamType;
import android.hardware.camera.provider.ICameraProvider;
import android.hardware.common.NativeHandle;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

import s20cam.Log;

/**
 * One camera straight from the camera HAL (the vendor's AIDL ICameraProvider, the way the camera service itself talks
 * to it), without the camera service and without copying frames: gralloc buffers go to the HAL in capture requests,
 * each filled buffer goes to the chroot as a dma-buf (unix socket, the fd once per buffer, then only its index) and
 * comes back when the chroot is done with it.
 *
 *   hal [cam=0] [w=1920] [h=1440] [fmt=0x23] [rate=20] [secs=0] [sock=s20cam-hal-<cam>] [focus=1.55] [nbuf=8]
 *
 * rate: capture requests per second (20: the HAL only makes the frames openpilot uses; 0: as fast as buffers come
 * back). secs: stop after this long (0: run until killed).
 *
 * Socket (abstract unix "@sock", little endian), to the client, 64 bytes per frame:
 *   0 'S20F'  4 type (1 frame)  8 buffer index  12 fd attached (1: first time for this buffer)  16 width  20 height
 *  24 stride  28 scanlines (rows before the chroma)  32 gralloc format  36 buffer size  40 int64 frame number
 *  48 int64 sensor timestamp (ns, CLOCK_BOOTTIME)  56 int32 uv offset  60 reserved
 * back from the client, 8 bytes: 'S20R', buffer index (done with it).
 */
public final class HalCam {
  static final String PROVIDER = "android.hardware.camera.provider.ICameraProvider/internal/0";
  static final int MAGIC_FRAME = 0x46303253, MAGIC_RELEASE = 0x52303253;  // "S20F", "S20R"
  static final int STATUS_OK = 0;
  static final int USAGE_CPU_READ_OFTEN = 0x3;
  static final int DATASPACE_JFIF = 0x8c20000;  // HAL_DATASPACE_V0_JFIF, what the camera service gives YUV streams

  private final String cam, sockName;
  private final int width, height, fmt, rate, nbufWanted;
  private final double secs;
  private float focus;

  private ICameraDeviceSession session;
  private Gralloc.Buf[] bufs;
  private boolean[] sentToHal;  // the HAL has had this buffer's handle (after that only its id)
  private boolean[] sentToClient;
  private final ArrayDeque<Integer> free = new ArrayDeque<>();
  private final Map<Integer, Long> shutter = new HashMap<>();   // frame number -> sensor timestamp
  private final Map<Integer, Integer> inFlight = new HashMap<>();  // frame number -> buffer
  private int frameNumber = 0;
  private byte[] settings;      // sent with the first request and after a change, empty otherwise (HAL keeps them)
  private boolean settingsDirty = true;
  private volatile LocalSocket client;
  private OutputStream clientOut;

  // stats
  private long nResults, nErrors, nSent, nDropped, t0 = SystemClock.elapsedRealtime();
  private long lastTs, sumGapNs, nGap, nShutters;
  private boolean firstResult = true;

  public HalCam(Map<String, String> o) {
    cam = o.getOrDefault("cam", "0");
    width = Integer.parseInt(o.getOrDefault("w", "1920"));
    height = Integer.parseInt(o.getOrDefault("h", "1440"));
    fmt = Integer.decode(o.getOrDefault("fmt", "0x23"));
    rate = Integer.parseInt(o.getOrDefault("rate", "20"));
    secs = Double.parseDouble(o.getOrDefault("secs", "0"));
    nbufWanted = Integer.parseInt(o.getOrDefault("nbuf", "8"));
    focus = Float.parseFloat(o.getOrDefault("focus", "1.55"));
    sockName = o.getOrDefault("sock", "s20cam-hal-" + cam);
  }

  public void run() throws Exception {
    ICameraProvider provider = ICameraProvider.Stub.asInterface(Hidden.service(PROVIDER));
    if (provider == null) throw new IllegalStateException("no camera provider " + PROVIDER);
    Log.i("hal: provider " + PROVIDER + " version " + provider.getInterfaceVersion());
    String[] ids = provider.getCameraIdList();
    String name = null;
    for (String id : ids) {
      Log.i("hal: camera " + id);
      if (id.endsWith("/" + cam)) name = id;
    }
    if (name == null) throw new IllegalStateException("camera " + cam + " not on the provider");
    ICameraDevice dev = provider.getCameraDeviceInterface(name);
    Metadata ch = Metadata.parse(dev.getCameraCharacteristics().metadata);
    Metadata.Entry bm = ch.get(Metadata.INFO_SUPPORTED_BUFFER_MANAGEMENT_VERSION), pd = ch.get(Metadata.REQUEST_PIPELINE_MAX_DEPTH),
        pr = ch.get(Metadata.REQUEST_PARTIAL_RESULT_COUNT);
    Log.i("hal: " + name + " device version " + dev.getInterfaceVersion() + ", " + ch.entries.size() + " static entries, buffer management "
          + (bm != null ? bm.byte8(0) : -1) + ", pipeline depth " + (pd != null ? pd.byte8(0) : -1) + ", partial results " + (pr != null ? pr.int32(0) : -1));

    session = dev.open(new Callback());
    Log.i("hal: camera " + cam + " open, session version " + session.getInterfaceVersion());

    Stream s = new Stream();
    s.id = 0;
    s.streamType = StreamType.OUTPUT;
    s.width = width;
    s.height = height;
    s.format = fmt;
    s.usage = USAGE_CPU_READ_OFTEN;
    s.dataSpace = DATASPACE_JFIF;
    s.rotation = StreamRotation.ROTATION_0;
    s.physicalCameraId = "";
    s.bufferSize = 0;
    s.groupId = -1;
    s.sensorPixelModesUsed = new int[]{0};  // ANDROID_SENSOR_PIXEL_MODE_DEFAULT
    s.dynamicRangeProfile = 1;              // STANDARD
    s.useCase = 0;                          // DEFAULT
    StreamConfiguration sc = new StreamConfiguration();
    sc.streams = new Stream[]{s};
    sc.operationMode = 0;  // NORMAL
    sc.sessionParams = meta(Metadata.empty());
    sc.streamConfigCounter = 0;
    sc.multiResolutionInputImage = false;
    HalStream[] hs = session.configureStreams(sc);
    HalStream h = hs[0];
    Log.i(String.format("hal: stream %dx%d format %#x -> override format %#x, producer usage %#x, consumer usage %#x, max buffers %d, dataspace %#x",
                        width, height, fmt, h.overrideFormat, h.producerUsage, h.consumerUsage, h.maxBuffers, h.overrideDataSpace));

    int n = Math.max(nbufWanted, h.maxBuffers + 2);
    bufs = new Gralloc.Buf[n];
    sentToHal = new boolean[n];
    sentToClient = new boolean[n];
    long usage = USAGE_CPU_READ_OFTEN | h.producerUsage | h.consumerUsage;
    int allocFmt = h.overrideFormat != 0 ? h.overrideFormat : fmt;
    for (int i = 0; i < n; i++) {
      bufs[i] = Gralloc.allocate(width, height, allocFmt, usage);
      free.add(i);
    }
    Log.i("hal: " + n + " buffers: " + bufs[0].describe());

    Metadata m = Metadata.parse(session.constructDefaultRequestSettings(RequestTemplate.VIDEO_RECORD).metadata);
    Log.i("hal: default request settings: " + m.entries.size() + " entries");
    m.setByte(Metadata.CONTROL_MODE, 1)                      // AUTO
     .setByte(Metadata.CONTROL_AE_MODE, 1)                   // ON (the HAL's auto exposure)
     .setInt32(Metadata.CONTROL_AE_TARGET_FPS_RANGE, 30, 30) // the sensor's fixed 30 fps, exposure up to 33 ms
     .setByte(Metadata.CONTROL_AF_MODE, 0)                   // OFF: fixed focus
     .setFloat(Metadata.LENS_FOCUS_DISTANCE, focus)
     .setByte(Metadata.STATISTICS_FACE_DETECT_MODE, 0)
     .setByte(Metadata.CONTROL_VIDEO_STABILIZATION_MODE, 0)
     .setByte(Metadata.LENS_OPTICAL_STABILIZATION_MODE, 0)
     .setByte(Metadata.CONTROL_CAPTURE_INTENT, 3);           // VIDEO_RECORD
    settings = m.toBytes();

    Thread server = new Thread(this::serve, "hal-sock");
    server.setDaemon(true);
    server.start();

    long period = rate > 0 ? 1000 / rate : 0, next = SystemClock.uptimeMillis(), tLog = SystemClock.elapsedRealtime();
    long end = secs > 0 ? SystemClock.elapsedRealtime() + (long) (secs * 1000) : Long.MAX_VALUE;
    while (SystemClock.elapsedRealtime() < end) {
      Integer b;
      synchronized (this) {
        // no free buffer: all are with the HAL (or the client); keep the log and the end time going meanwhile
        while ((b = free.poll()) == null && SystemClock.elapsedRealtime() < end) {
          wait(100);
          if (SystemClock.elapsedRealtime() - tLog > 5000) {
            Log.w("hal: no free buffer: " + inFlight.size() + " requests with the HAL, " + nResults + " results, " + nShutters + " shutters so far");
            stats();
            tLog = SystemClock.elapsedRealtime();
          }
        }
      }
      if (b == null) break;
      if (period > 0) {
        long now = SystemClock.uptimeMillis();
        if (next > now) SystemClock.sleep(next - now);
        next = Math.max(next + period, SystemClock.uptimeMillis() - period);
      }
      submit(b);
      if (SystemClock.elapsedRealtime() - tLog > 5000) { stats(); tLog = SystemClock.elapsedRealtime(); }
    }
    stats();
    try { session.flush(); } catch (Exception ignored) {}
    session.close();
    Log.i("hal: closed");
  }

  private static CameraMetadata meta(byte[] b) { CameraMetadata m = new CameraMetadata(); m.metadata = b; return m; }

  private static NativeHandle emptyHandle() {
    NativeHandle h = new NativeHandle();
    h.fds = new ParcelFileDescriptor[0];
    h.ints = new int[0];
    return h;
  }

  private void submit(int b) throws Exception {
    StreamBuffer out = new StreamBuffer();
    out.streamId = 0;
    out.bufferId = b + 1;
    out.buffer = sentToHal[b] ? emptyHandle() : bufs[b].handle();
    out.status = STATUS_OK;
    out.acquireFence = emptyHandle();
    out.releaseFence = emptyHandle();
    StreamBuffer in = new StreamBuffer();
    in.streamId = -1;
    in.buffer = emptyHandle();
    in.acquireFence = emptyHandle();
    in.releaseFence = emptyHandle();
    CaptureRequest r = new CaptureRequest();
    int fn;
    synchronized (this) {
      fn = frameNumber++;
      inFlight.put(fn, b);
    }
    r.frameNumber = fn;
    r.fmqSettingsSize = 0;
    r.settings = meta(settingsDirty ? settings : new byte[0]);
    r.inputBuffer = in;
    r.outputBuffers = new StreamBuffer[]{out};
    r.physicalCameraSettings = new PhysicalCameraSetting[0];
    int done = session.processCaptureRequest(new CaptureRequest[]{r}, new BufferCache[0]);
    if (done != 1) Log.w("hal: request " + fn + ": HAL took " + done);
    if (fn < 3) Log.i("hal: request " + fn + " (buffer " + b + (fn == 0 ? ", settings " + settings.length + " bytes" : "") + ") accepted");
    sentToHal[b] = true;
    settingsDirty = false;
  }

  private synchronized void stats() {
    double t = (SystemClock.elapsedRealtime() - t0) / 1000.0;
    Log.i(String.format("hal: %.1f frames/s from the HAL, %.1f/s to the client, %d dropped (client busy), %d errors, frame gap %.1f ms%s",
                        nResults / t, nSent / t, nDropped, nErrors, nGap > 0 ? sumGapNs / 1e6 / nGap : 0.0, client != null ? ", client on" : ""));
    nResults = nSent = nDropped = nErrors = 0; sumGapNs = nGap = 0;
    t0 = SystemClock.elapsedRealtime();
  }

  /** a filled buffer: to the client if one is connected and free to take it, else straight back to the HAL */
  private void deliver(int b, int fn, long ts) {
    boolean sent = false;
    LocalSocket c = client;
    if (c != null) {
      try {
        ByteBuffer m = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        Gralloc.Buf g = bufs[b];
        boolean withFd = !sentToClient[b];
        m.putInt(MAGIC_FRAME).putInt(1).putInt(b).putInt(withFd ? 1 : 0).putInt(g.width).putInt(g.height).putInt(g.stride)
         .putInt(g.scanlines).putInt(g.format).putInt(g.size).putLong(fn).putLong(ts).putInt(g.stride * g.scanlines).putInt(0);
        synchronized (c) {
          if (withFd) c.setFileDescriptorsForSend(new FileDescriptor[]{g.fds[0].getFileDescriptor()});
          clientOut.write(m.array());
          clientOut.flush();
          if (withFd) c.setFileDescriptorsForSend(null);
        }
        sentToClient[b] = true;
        sent = true;
        synchronized (this) { nSent++; }
      } catch (Exception e) {
        Log.w("hal: client gone: " + e);
        dropClient();
      }
    }
    if (!sent) release(b);
  }

  private synchronized void release(int b) {
    free.add(b);
    notifyAll();
  }

  private synchronized void dropClient() {
    LocalSocket c = client;
    client = null;
    if (c != null) try { c.close(); } catch (Exception ignored) {}
    // buffers the client still held come back; a new client gets the fds again
    for (int i = 0; i < bufs.length; i++) {
      if (sentToClient[i] && !free.contains(i) && !inFlight.containsValue(i)) free.add(i);
      sentToClient[i] = false;
    }
    notifyAll();
  }

  private void serve() {
    try (LocalServerSocket ss = new LocalServerSocket(sockName)) {
      Log.i("hal: frames on @" + sockName);
      while (true) {
        LocalSocket c = ss.accept();
        if (client != null) { Log.w("hal: a second client, closing the first"); dropClient(); }
        clientOut = c.getOutputStream();
        client = c;
        Log.i("hal: client connected");
        InputStream in = c.getInputStream();
        byte[] r = new byte[8];
        try {
          while (true) {
            int got = 0;
            while (got < 8) { int k = in.read(r, got, 8 - got); if (k < 0) throw new java.io.EOFException(); got += k; }
            ByteBuffer bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN);
            int magic = bb.getInt(), idx = bb.getInt();
            if (magic == MAGIC_RELEASE && idx >= 0 && idx < bufs.length) release(idx);
          }
        } catch (Exception e) {
          Log.i("hal: client disconnected");
          if (client == c) dropClient();
        }
      }
    } catch (Exception e) {
      Log.w("hal: socket @" + sockName + ": " + e);
    }
  }

  /** wait for a release fence (a sync file: readable once the HAL's write is done), then close it */
  private static void waitFence(NativeHandle h) {
    if (h == null || h.fds == null) return;
    for (ParcelFileDescriptor f : h.fds) {
      try {
        StructPollfd p = new StructPollfd();
        p.fd = f.getFileDescriptor();
        p.events = (short) OsConstants.POLLIN;
        Os.poll(new StructPollfd[]{p}, 1000);
      } catch (Exception ignored) {
      } finally {
        try { f.close(); } catch (Exception ignored) {}
      }
    }
  }

  private static void closeHandle(NativeHandle h) {
    if (h == null || h.fds == null) return;
    for (ParcelFileDescriptor f : h.fds) try { f.close(); } catch (Exception ignored) {}
  }

  private final class Callback extends ICameraDeviceCallback.Stub {
    @Override public int getInterfaceVersion() { return ICameraDeviceCallback.VERSION; }
    @Override public String getInterfaceHash() { return ICameraDeviceCallback.HASH; }

    @Override public void notify(NotifyMsg[] msgs) {
      for (NotifyMsg m : msgs) {
        if (m.getTag() == NotifyMsg.shutter) {
          synchronized (HalCam.this) { shutter.put(m.getShutter().frameNumber, m.getShutter().timestamp); nShutters++; }
        } else if (m.getTag() == NotifyMsg.error) {
          synchronized (HalCam.this) { nErrors++; }
          Log.w("hal: error frame " + m.getError().frameNumber + " stream " + m.getError().errorStreamId + " code " + m.getError().errorCode);
        }
      }
    }

    @Override public void processCaptureResult(CaptureResult[] results) {
      for (CaptureResult r : results) {
        if (firstResult) {
          firstResult = false;
          Log.i("hal: first result: frame " + r.frameNumber + ", " + (r.outputBuffers != null ? r.outputBuffers.length : 0) + " buffers, metadata "
                + (r.result != null && r.result.metadata != null ? r.result.metadata.length : 0) + " bytes (+" + r.fmqResultSize + " in the queue), partial " + r.partialResult);
        }
        closeHandle(r.inputBuffer != null ? r.inputBuffer.releaseFence : null);
        if (r.outputBuffers == null) continue;
        for (StreamBuffer sb : r.outputBuffers) {
          closeHandle(sb.buffer);
          closeHandle(sb.acquireFence);
          waitFence(sb.releaseFence);
          // which buffer: by frame number (the HAL need not echo bufferId: this one returns 0, the camera service
          // also tracks buffers by frame number and stream)
          int b;
          long ts;
          synchronized (HalCam.this) {
            Integer fb = inFlight.remove(r.frameNumber);
            b = fb != null ? fb : (int) sb.bufferId - 1;
            Long t = shutter.remove(r.frameNumber);
            ts = t != null ? t : 0;
            nResults++;
            if (ts > 0 && lastTs > 0 && ts > lastTs) { sumGapNs += ts - lastTs; nGap++; }
            if (ts > 0) lastTs = ts;
          }
          if (b < 0 || b >= bufs.length) { Log.w("hal: result for an unknown buffer (frame " + r.frameNumber + ", id " + sb.bufferId + ")"); continue; }
          if (sb.status != STATUS_OK) { synchronized (HalCam.this) { nErrors++; } release(b); continue; }
          deliver(b, r.frameNumber, ts);
        }
      }
    }

    @Override public int requestStreamBuffers(BufferRequest[] bufReqs, StreamBufferRet[] buffers) {
      return 4;  // FAILED_UNKNOWN: buffers come with the requests (no HAL buffer management)
    }

    @Override public void returnStreamBuffers(StreamBuffer[] buffers) {
      for (StreamBuffer sb : buffers) {
        closeHandle(sb.buffer);
        int b = (int) sb.bufferId - 1;
        if (b >= 0 && b < bufs.length) release(b);
      }
    }
  }
}
