// s20spin: the S20 FE's early boot screen. From the kernel's first seconds until /data is mounted (the long wait for
// the encryption keys) the display still holds the bootloader's charging ring; this draws g_blinker's GENESIS boot
// logo with the spinner turning around it instead (pictures: s20spin.dat from make_assets.py), straight on the
// display (DRM dumb buffer, like Android's charger / recovery), upright for the landscape-mounted phone.
//
// Started by init from the Magisk boot image (s20spin.rc, install.sh). Never holds up the boot:
//   - nothing to do in charger mode (androidboot.mode=charger) or without a display: exits
//   - the panel only shows a new picture when one is committed (command mode: drawing into the shown buffer changes
//     nothing), so it turns the spinner by flipping between two buffers, which needs the display (DRM master)
//   - it gives the display up as soon as /data is mounted, or the display HAL / surfaceflinger runs (18.99 s here,
//     /data at 17.2 s), the last frame stays; it exits a while after the boot animation runs (or 40 s)
//   - hard limit 60 s
// Test: s20spin --render OUT.ppm WIDTH HEIGHT ANGLE_DEG [DAT]   (one frame into a PPM, no display)
//
// Build (static, so it runs before /system is there): gcc -O2 -static -o s20spin s20spin.c -lm
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#include <drm/drm.h>
#include <drm/drm_mode.h>

#define FPS 30
#define REF_W 1080
#define REF_H 2400

typedef struct {
  int cx, cy;                 // spinner centre offset from the screen centre
  uint32_t lx, ly, lw, lh;    // layer position at REF_W x REF_H, size
  uint8_t *layer;             // lw*lh BGRA premultiplied
  uint32_t ts;                // track size
  uint8_t *track;             // ts*ts BGRA premultiplied
} Assets;

static void klog(const char *fmt, ...) {
  char buf[256];
  va_list ap;
  va_start(ap, fmt);
  int n = vsnprintf(buf, sizeof(buf) - 1, fmt, ap);
  va_end(ap);
  if (n < 0) return;
  if (n > (int)sizeof(buf) - 2) n = sizeof(buf) - 2;
  char line[300];
  struct timespec bt;
  clock_gettime(CLOCK_BOOTTIME, &bt);
  int m = snprintf(line, sizeof(line), "[%5.2f] s20spin: %.*s\n", bt.tv_sec + bt.tv_nsec / 1e9, n, buf);
  // the kernel log drops user lines early in the boot (rate limit): also a file (s20bootspin status shows it)
  const char *outs[] = {"/dev/kmsg", "/dev/s20spin.log"};
  for (int i = 0; i < 2; i++) {
    int fd = open(outs[i], O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0644);
    if (fd < 0) continue;
    if (write(fd, line + (i == 0 ? 8 : 0), m - (i == 0 ? 8 : 0)) < 0) {}
    close(fd);
  }
  fprintf(stderr, "s20spin: %.*s\n", n, buf);
}

static double now_s(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec + t.tv_nsec / 1e9;
}

static uint32_t rd32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

static int load_assets(const char *path, Assets *a) {
  FILE *f = fopen(path, "rb");
  if (!f) return -1;
  fseek(f, 0, SEEK_END);
  long n = ftell(f);
  fseek(f, 0, SEEK_SET);
  uint8_t *d = malloc(n);
  if (!d || fread(d, 1, n, f) != (size_t)n) { fclose(f); free(d); return -1; }
  fclose(f);
  if (n < 32 || memcmp(d, "S20S", 4) || rd32(d + 4) != 1) { free(d); return -1; }
  a->cx = (int)rd32(d + 8) - 32768;
  a->cy = (int)rd32(d + 12) - 32768;
  a->lx = rd32(d + 16); a->ly = rd32(d + 20); a->lw = rd32(d + 24); a->lh = rd32(d + 28);
  long off = 32 + (long)a->lw * a->lh * 4;
  if (off + 4 > n) { free(d); return -1; }
  a->layer = d + 32;
  a->ts = rd32(d + off);
  if (off + 4 + (long)a->ts * a->ts * 4 > n) { free(d); return -1; }
  a->track = d + off + 4;
  return 0;
}

// the frame without the track: black, logo and text (re-centred when the screen is not REF_W x REF_H)
static void draw_static(uint8_t *buf, uint32_t pitch, int w, int h, const Assets *a) {
  for (int y = 0; y < h; y++) memset(buf + (size_t)y * pitch, 0, (size_t)w * 4);
  int ox = (int)a->lx + (w - REF_W) / 2, oy = (int)a->ly + (h - REF_H) / 2;
  for (uint32_t y = 0; y < a->lh; y++) {
    int dy = oy + (int)y;
    if (dy < 0 || dy >= h) continue;
    for (uint32_t x = 0; x < a->lw; x++) {
      int dx = ox + (int)x;
      if (dx < 0 || dx >= w) continue;
      const uint8_t *s = a->layer + ((size_t)y * a->lw + x) * 4;
      uint8_t *p = buf + (size_t)dy * pitch + (size_t)dx * 4;
      p[0] = s[0]; p[1] = s[1]; p[2] = s[2]; p[3] = 255;  // over black: premultiplied colour as is
    }
  }
}

// the track turned by angle (radians, clockwise on screen) over the static frame bg (same layout as buf)
static void draw_track(uint8_t *buf, const uint8_t *bg, uint32_t pitch, int w, int h, const Assets *a, double angle) {
  int s = (int)a->ts, half = s / 2;
  int cx = w / 2 + a->cx, cy = h / 2 + a->cy;
  double c = cos(angle), sn = sin(angle), hc = (s - 1) / 2.0;
  for (int y = -half; y < s - half; y++) {
    int dy = cy + y;
    if (dy < 0 || dy >= h) continue;
    for (int x = -half; x < s - half; x++) {
      int dx = cx + x;
      if (dx < 0 || dx >= w) continue;
      // source position: the destination turned back by angle
      double sx = c * x + sn * y + hc, sy = -sn * x + c * y + hc;
      size_t o = (size_t)dy * pitch + (size_t)dx * 4;
      const uint8_t *b = bg + o;
      uint8_t *p = buf + o;
      int ix = (int)floor(sx), iy = (int)floor(sy);
      if (ix < -1 || iy < -1 || ix >= s || iy >= s) { p[0] = b[0]; p[1] = b[1]; p[2] = b[2]; continue; }
      double fx = sx - ix, fy = sy - iy;
      double acc[4] = {0, 0, 0, 0};
      for (int k = 0; k < 4; k++) {
        int qx = ix + (k & 1), qy = iy + (k >> 1);
        if (qx < 0 || qy < 0 || qx >= s || qy >= s) continue;
        double wgt = ((k & 1) ? fx : 1 - fx) * ((k >> 1) ? fy : 1 - fy);
        const uint8_t *t = a->track + ((size_t)qy * s + qx) * 4;
        for (int ch = 0; ch < 4; ch++) acc[ch] += wgt * t[ch];
      }
      double inv = 1.0 - acc[3] / 255.0;
      for (int ch = 0; ch < 3; ch++) {
        double v = acc[ch] + b[ch] * inv;
        p[ch] = (uint8_t)(v > 255 ? 255 : v + 0.5);
      }
      p[3] = 255;
    }
  }
}

static int render_test(const char *out, int w, int h, double deg, const char *dat) {
  Assets a;
  if (load_assets(dat, &a)) { fprintf(stderr, "cannot read %s\n", dat); return 1; }
  uint32_t pitch = w * 4;
  uint8_t *buf = calloc((size_t)pitch * h, 1), *bg = calloc((size_t)pitch * h, 1);
  draw_static(bg, pitch, w, h, &a);
  memcpy(buf, bg, (size_t)pitch * h);
  draw_track(buf, bg, pitch, w, h, &a, deg * M_PI / 180);
  FILE *f = fopen(out, "wb");
  if (!f) return 1;
  fprintf(f, "P6\n%d %d\n255\n", w, h);
  for (int i = 0; i < w * h; i++) { uint8_t px[3] = {buf[i * 4 + 2], buf[i * 4 + 1], buf[i * 4]}; fwrite(px, 1, 3, f); }
  fclose(f);
  return 0;
}

// ---- boot state ----
// the whole file: /proc files come a page (4 KB) per read, /proc/1/mounts is longer than that ('/data' at its end)
static int read_file(const char *path, char *buf, size_t n) {
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return -1;
  size_t got = 0;
  for (;;) {
    ssize_t r = read(fd, buf + got, n - 1 - got);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) break;
    got += r;
    if (got >= n - 1) break;
  }
  close(fd);
  buf[got] = 0;
  return (int)got;
}

static int charger_mode(void) {
  static char b[16384];
  const char *files[] = {"/proc/bootconfig", "/proc/cmdline"};
  for (int i = 0; i < 2; i++) {
    if (read_file(files[i], b, sizeof(b)) < 0) continue;
    const char *p = strstr(b, "androidboot.mode");
    if (p && strstr(p, "charger") && strstr(p, "charger") - p < 24) return 1;
  }
  return 0;
}

static int data_mounted(void) {
  // init's mounts: started this early, we sit in init's bootstrap mount namespace, which never sees /data
  static char b[131072];
  if (read_file("/proc/1/mounts", b, sizeof(b)) < 0 && read_file("/proc/mounts", b, sizeof(b)) < 0) return 0;
  return strstr(b, " /data ") != NULL;
}

// the panel's backlight: off once the display is taken over from the bootloader's picture (charger / recovery set it
// themselves too); 70 % of its maximum
static void backlight_on(void) {
  DIR *d = opendir("/sys/class/backlight");
  struct dirent *e;
  char path[300], v[32];
  while (d && (e = readdir(d))) {
    if (e->d_name[0] == '.') continue;
    snprintf(path, sizeof(path), "/sys/class/backlight/%s/max_brightness", e->d_name);
    long max = read_file(path, v, sizeof(v)) > 0 ? atol(v) : 255;
    snprintf(path, sizeof(path), "/sys/class/backlight/%s/brightness", e->d_name);
    int fd = open(path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) continue;
    int n = snprintf(v, sizeof(v), "%ld", max * 7 / 10 > 0 ? max * 7 / 10 : 1);
    int ok = write(fd, v, n) == n;
    close(fd);
    klog("backlight %s: %s of %ld%s", e->d_name, v, max, ok ? "" : " (write failed)");
  }
  if (d) closedir(d);
  int fd = open("/sys/class/leds/lcd-backlight/brightness", O_WRONLY | O_CLOEXEC);
  if (fd >= 0) { if (write(fd, "180", 3) < 0) {} close(fd); }
}

// a process whose program name (argv[0] without its directory) contains one of words (NULL-ended): the name it is
// found by, or NULL. argv[0], not comm: comm is cut to 15 characters ('vendor.qti.hard' is also early HALs')
static const char *process_find(const char *const *words, int *pid) {
  DIR *d = opendir("/proc");
  if (!d) return NULL;
  struct dirent *e;
  char path[300], cmd[256];
  const char *found = NULL;
  while (!found && (e = readdir(d))) {
    if (e->d_name[0] < '0' || e->d_name[0] > '9') continue;
    snprintf(path, sizeof(path), "/proc/%s/cmdline", e->d_name);
    if (read_file(path, cmd, sizeof(cmd)) <= 0) continue;  // kernel threads: empty
    const char *base = strrchr(cmd, '/');
    base = base ? base + 1 : cmd;
    for (int i = 0; words[i] && !found; i++) if (strstr(base, words[i])) found = words[i];
    if (found && pid) *pid = atoi(e->d_name);
  }
  closedir(d);
  return found;
}

static const char *process_running(const char *const *words) { return process_find(words, NULL); }

// ---- display ----
typedef struct {
  int fd;
  uint32_t crtc, conn, pitch;
  uint32_t fb[2], handle[2];   // two buffers: one shown, one drawn into
  uint8_t *map[2];
  struct drm_mode_modeinfo mode;
  uint64_t size;
} Display;

static int display_open(Display *dp) {
  memset(dp, 0, sizeof(*dp));
  dp->fd = -1;
  for (int i = 0; i < 150 && dp->fd < 0; i++) {  // the display driver may come up after us: up to 15 s
    dp->fd = open("/dev/dri/card0", O_RDWR | O_CLOEXEC);
    if (dp->fd < 0) usleep(100000);
  }
  if (dp->fd < 0) { klog("no /dev/dri/card0"); return -1; }
  klog("display device open");
  ioctl(dp->fd, DRM_IOCTL_SET_MASTER, 0);
  struct drm_mode_card_res res = {0};
  if (ioctl(dp->fd, DRM_IOCTL_MODE_GETRESOURCES, &res) || !res.count_connectors || !res.count_crtcs) { klog("no resources"); return -1; }
  uint32_t *conns = calloc(res.count_connectors, 4), *crtcs = calloc(res.count_crtcs, 4), *encs = calloc(res.count_encoders + 1, 4);
  uint32_t *fbs = calloc(res.count_fbs + 1, 4);
  res.connector_id_ptr = (uintptr_t)conns; res.crtc_id_ptr = (uintptr_t)crtcs;
  res.encoder_id_ptr = (uintptr_t)encs; res.fb_id_ptr = (uintptr_t)fbs;
  if (ioctl(dp->fd, DRM_IOCTL_MODE_GETRESOURCES, &res)) { klog("resources"); return -1; }
  for (uint32_t i = 0; i < res.count_connectors && !dp->conn; i++) {
    struct drm_mode_get_connector c = {.connector_id = conns[i]};
    if (ioctl(dp->fd, DRM_IOCTL_MODE_GETCONNECTOR, &c) || c.connection != 1 || !c.count_modes) continue;
    struct drm_mode_modeinfo *modes = calloc(c.count_modes, sizeof(*modes));
    uint32_t *cencs = calloc(c.count_encoders + 1, 4);
    uint32_t *props = calloc(c.count_props + 1, 4);
    uint64_t *vals = calloc(c.count_props + 1, 8);
    c.modes_ptr = (uintptr_t)modes; c.encoders_ptr = (uintptr_t)cencs;
    c.props_ptr = (uintptr_t)props; c.prop_values_ptr = (uintptr_t)vals;
    if (ioctl(dp->fd, DRM_IOCTL_MODE_GETCONNECTOR, &c)) continue;
    uint32_t crtc = 0;
    if (c.encoder_id) {  // the encoder the bootloader's picture goes through
      struct drm_mode_get_encoder e = {.encoder_id = c.encoder_id};
      if (!ioctl(dp->fd, DRM_IOCTL_MODE_GETENCODER, &e)) crtc = e.crtc_id;
    }
    for (uint32_t k = 0; !crtc && k < c.count_encoders; k++) {
      struct drm_mode_get_encoder e = {.encoder_id = cencs[k]};
      if (ioctl(dp->fd, DRM_IOCTL_MODE_GETENCODER, &e)) continue;
      for (uint32_t j = 0; j < res.count_crtcs; j++) if (e.possible_crtcs & (1u << j)) { crtc = crtcs[j]; break; }
    }
    if (!crtc) continue;
    dp->conn = c.connector_id;
    dp->crtc = crtc;
    dp->mode = modes[0];
    struct drm_mode_crtc cur = {.crtc_id = crtc};
    if (!ioctl(dp->fd, DRM_IOCTL_MODE_GETCRTC, &cur) && cur.mode_valid) dp->mode = cur.mode;  // keep the running mode
  }
  if (!dp->conn) { klog("no connected display"); return -1; }
  for (int i = 0; i < 2; i++) {
    struct drm_mode_create_dumb cd = {.width = dp->mode.hdisplay, .height = dp->mode.vdisplay, .bpp = 32};
    if (ioctl(dp->fd, DRM_IOCTL_MODE_CREATE_DUMB, &cd)) { klog("create dumb: %s", strerror(errno)); return -1; }
    dp->handle[i] = cd.handle; dp->pitch = cd.pitch; dp->size = cd.size;
    struct drm_mode_fb_cmd fb = {.width = cd.width, .height = cd.height, .pitch = cd.pitch, .bpp = 32, .depth = 24, .handle = cd.handle};
    if (ioctl(dp->fd, DRM_IOCTL_MODE_ADDFB, &fb)) { klog("addfb: %s", strerror(errno)); return -1; }
    dp->fb[i] = fb.fb_id;
    struct drm_mode_map_dumb md = {.handle = cd.handle};
    if (ioctl(dp->fd, DRM_IOCTL_MODE_MAP_DUMB, &md)) { klog("map dumb"); return -1; }
    dp->map[i] = mmap(0, cd.size, PROT_READ | PROT_WRITE, MAP_SHARED, dp->fd, md.offset);
    if (dp->map[i] == MAP_FAILED) { klog("mmap"); return -1; }
  }
  return 0;
}

static int display_set(Display *dp, int i) {
  struct drm_mode_crtc sc = {.set_connectors_ptr = (uintptr_t)&dp->conn, .count_connectors = 1, .crtc_id = dp->crtc,
                             .fb_id = dp->fb[i], .mode_valid = 1, .mode = dp->mode};
  return ioctl(dp->fd, DRM_IOCTL_MODE_SETCRTC, &sc) ? -errno : 0;
}

// show buffer i: a page flip (the next refresh), or a full mode set when the driver has no flip; -errno on failure
// (-EBUSY: the last flip is still pending, try again next frame)
static int display_flip(Display *dp, int i, int *use_set) {
  if (!*use_set) {
    struct drm_mode_crtc_page_flip pf = {.crtc_id = dp->crtc, .fb_id = dp->fb[i]};
    if (!ioctl(dp->fd, DRM_IOCTL_MODE_PAGE_FLIP, &pf)) return 0;
    if (errno == EBUSY) return -EBUSY;
    klog("page flip: %s, mode set every frame instead", strerror(errno));
    *use_set = 1;
  }
  return display_set(dp, i);
}

int main(int argc, char **argv) {
  char dat[512];
  if (argc >= 6 && !strcmp(argv[1], "--render"))
    return render_test(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]), argc > 6 ? argv[6] : "s20spin.dat");
  // pictures next to the binary
  ssize_t n = readlink("/proc/self/exe", dat, sizeof(dat) - 16);
  if (n <= 0) return 0;
  dat[n] = 0;
  char *slash = strrchr(dat, '/');
  strcpy(slash ? slash + 1 : dat, "s20spin.dat");
  if (charger_mode()) { klog("charger mode, nothing to do"); return 0; }
  Assets a;
  if (load_assets(dat, &a)) { klog("no pictures (%s)", dat); return 0; }
  double t0 = now_s();
  Display dp;
  if (display_open(&dp)) return 0;
  int w = dp.mode.hdisplay, h = dp.mode.vdisplay;
  uint8_t *bg = malloc((size_t)dp.pitch * h);
  if (!bg) return 0;
  draw_static(bg, dp.pitch, w, h, &a);
  for (int i = 0; i < 2; i++) memcpy(dp.map[i], bg, (size_t)dp.pitch * h);
  draw_track(dp.map[0], bg, dp.pitch, w, h, &a, 0);  // the first frame with its spinner
  int err = display_set(&dp, 0);
  if (err) { klog("setcrtc: %s", strerror(-err)); return 0; }
  backlight_on();
  klog("showing %dx%d after %.1f s", w, h, now_s() - t0);
  // what ends our hold on the display, well before the display HAL (composer, ~19 s here) wants it: /data mounted
  // (~17 s), Magisk's daemon (post-fs-data); late: composer, surfaceflinger, the boot animation
  static const char *const takers[] = {"magiskd", "composer", "surfaceflinger", "bootanim", NULL};
  const char *who = NULL;
  int shown = 0, use_set = 0;
  long frame = 1, flips = 0, busy = 0, fails = 0;
  for (;;) {
    double t = now_s();
    if (frame % 3 == 0) {  // every 0.1 s
      if (data_mounted()) { klog("/data mounted after %.1f s", t - t0); break; }
      who = process_running(takers);
      if (who) { klog("%s runs after %.1f s", who, t - t0); break; }
    }
    if (t - t0 > 60) { klog("time limit"); break; }
    int next = !shown;
    draw_track(dp.map[next], bg, dp.pitch, w, h, &a, 2 * M_PI * (double)(frame % FPS) / FPS);  // one turn per second
    err = display_flip(&dp, next, &use_set);
    if (!err) { shown = next; flips++; frame++; }
    else if (err == -EBUSY) busy++;
    else if (++fails > 30) { klog("cannot show frames (%s): the logo stays", strerror(-err)); break; }
    double left = 1.0 / FPS - (now_s() - t);
    if (left > 0) usleep((useconds_t)(left * 1e6));
  }
  // give the display up: the shown frame stays until the display HAL takes the screen over
  int dropped = ioctl(dp.fd, DRM_IOCTL_DROP_MASTER, 0) == 0;
  klog("%ld frames (%s, %ld busy, %ld failed), display given up: %s", flips, use_set ? "mode set" : "page flip", busy,
       fails, dropped ? "yes" : strerror(errno));
  // too late: the display HAL started while the display was ours, could not take it and leaves the screen black for
  // good. Restart it (init starts it again, surfaceflinger follows) now that the display is free
  if (who && strcmp(who, "magiskd")) {
    static const char *const hal[] = {"composer", NULL};
    int pid = 0;
    if (process_find(hal, &pid) && pid > 1) {
      usleep(200000);
      klog("display HAL started before we let go: restarting it (pid %d): %s", pid, kill(pid, SIGKILL) ? strerror(errno) : "ok");
    }
  }
  // our buffers go when we exit (and the screen with them if still ours): stay until the boot animation has drawn
  static const char *const anim[] = {"bootanim", NULL};
  double t1 = now_s();
  while (now_s() - t1 < 40 && !process_running(anim)) usleep(200000);
  klog("boot animation %s after %.1f s more", process_running(anim) ? "runs" : "not seen", now_s() - t1);
  sleep(8);
  return 0;
}
