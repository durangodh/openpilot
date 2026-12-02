// Boot animation (Android's, after the Samsung logo until the screen app) and the screen app's start screen logo:
// the GC pilot logo (gcpilot.svg) with its glow slowly pulsing, on black. Boot animation frames are
// turned a quarter clockwise (the panel's portrait pixels) so the logo is upright on the landscape-mounted phone.
//   node s20/ui/bootanim/make_bootanim.js   (needs playwright + python3)
//   -> s20/ui/bootanim/bootanimation.zip, s20/ui/app/logo/gcpilot.png
// Installed by s20/android/autostart.sh (Magisk module s20bootanim replacing /product/media/bootanimation.zip).
const { chromium } = require('playwright');
const fs = require('fs'), path = require('path'), os = require('os'), { execFileSync } = require('child_process');
const HERE = __dirname, SIZE = 720, FPS = 15, FRAMES = 30;  // 2 s per pulse
(async () => {
  const svg = fs.readFileSync(path.join(HERE, 'gcpilot.svg'), 'utf8');
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'gcboot-'));
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: SIZE, height: SIZE }, deviceScaleFactor: 1 });
  for (let i = 0; i < FRAMES; i++) {
    const glow = (0.45 + 0.55 * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / FRAMES))).toFixed(3);
    const s = svg.replace('GLOW', glow).replace('width="320" height="320"', `width="${SIZE * 0.8}" height="${SIZE * 0.8}"`);
    await p.setContent(`<body style="margin:0;background:#000;width:${SIZE}px;height:${SIZE}px;display:flex;align-items:center;justify-content:center;overflow:hidden"><div style="transform:rotate(90deg);line-height:0">${s}</div></body>`);
    await p.screenshot({ path: path.join(tmp, `${String(i).padStart(5, '0')}.png`) });
  }
  // the app's start screen logo: upright, transparent, full glow (the app pulses it itself)
  const q = await b.newPage({ viewport: { width: 640, height: 640 }, deviceScaleFactor: 1 });
  await q.setContent(`<body style="margin:0;background:transparent">${svg.replace('GLOW', '1').replace('width="320" height="320"', 'width="640" height="640"')}</body>`);
  await q.screenshot({ path: path.join(HERE, '../app/logo/gcpilot.png'), omitBackground: true });
  // the home screen sidebar's small mark (where comma's logo was): the G and C only, no road line or lettering
  const mark = svg.replace('GLOW', '0.8').replace(/<text[^>]*>PILOT<\/text>/, '').replace(/<path d="M90,300[^>]*\/>/, '')
    .replace('viewBox="35 52 330 330"', 'viewBox="48 100 284 160"').replace('width="320" height="320"', 'width="480" height="270"');
  const m = await b.newPage({ viewport: { width: 480, height: 270 }, deviceScaleFactor: 1 });
  await m.setContent(`<body style="margin:0;background:transparent">${mark}</body>`);
  await m.screenshot({ path: path.join(HERE, '../app/logo/gcmark.png'), omitBackground: true });
  await b.close();
  execFileSync('python3', ['-c', `
import os, sys, zipfile
tmp, out, size, fps = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as z:  # the boot animation player wants an uncompressed zip
  z.writestr("desc.txt", f"{size} {size} {fps}\\np 0 0 part0\\n")
  for f in sorted(os.listdir(tmp)):
    z.write(os.path.join(tmp, f), "part0/" + f)
print("wrote", out, os.path.getsize(out), "bytes")
`, tmp, path.join(HERE, 'bootanimation.zip'), String(SIZE), String(FPS)], { stdio: 'inherit' });
  fs.rmSync(tmp, { recursive: true });
})();
