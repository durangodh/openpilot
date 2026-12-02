#!/usr/bin/env python3
"""The screen recordings (record button, /sdcard/videos) on a web page for another phone or PC on the same Wi-Fi /
hotspot: http://<S20 IP>:8088 -- newest first, each playable in the browser (HTTP ranges, so seeking works) or saved.
Read only: lists and serves *.mp4 from one folder, nothing else. Started by autostart.sh recwebloop (in the chroot,
the folder bind-mounted read-only at /s20videos)."""
import html
import os
import re
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote

DIR = os.environ.get("RECWEB_DIR", "/s20videos")
PORT = int(os.environ.get("RECWEB_PORT", "8088"))
REC = "/s20share/rec.txt"  # the file being recorded right now (rec.txt line 2), not finished yet
NAME = re.compile(r"^[\w.-]+\.mp4$")


def recording_now():
  try:
    with open(REC) as f:
      return f.read().split()[1]
  except (OSError, IndexError):
    return ""


def videos():
  try:
    names = [n for n in os.listdir(DIR) if NAME.match(n)]
  except OSError:
    return []
  out = []
  for n in names:
    try:
      st = os.stat(os.path.join(DIR, n))
    except OSError:
      continue
    out.append((n, st.st_size, st.st_mtime))
  return sorted(out, key=lambda v: v[2], reverse=True)


def page():
  cur = recording_now()
  rows = []
  for n, size, mtime in videos():
    when = time.strftime("%m-%d %H:%M", time.localtime(mtime))
    mb = f"{size / 1e6:.0f} MB"
    e = html.escape(n)
    if n == cur:
      rows.append(f'<li><b>{e}</b> · {mb} · <span class="rec">녹화 중 (멈추면 재생 가능)</span></li>')
      continue
    rows.append(f'<li><b>{e}</b> · {when} · {mb} · <a href="/v/{e}" download>저장</a>'
                f'<video controls preload="none" src="/v/{e}"></video></li>')
  body = "\n".join(rows) if rows else "<p>녹화 파일이 없습니다.</p>"
  return f"""<!doctype html><html lang="ko"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>S20 녹화</title>
<style>body{{font-family:system-ui,sans-serif;margin:16px;background:#111;color:#eee}}a{{color:#6aa7ea}}
ul{{list-style:none;padding:0}}li{{margin:0 0 22px}}video{{display:block;width:100%;max-width:960px;margin-top:6px;background:#000}}
.rec{{color:#e55}}</style></head><body><h2>S20 화면 녹화</h2><p>새 파일이 위 · 3분마다 한 파일</p><ul>
{body}</ul></body></html>""".encode()


class Handler(BaseHTTPRequestHandler):
  def log_message(self, fmt, *args):
    pass

  def do_GET(self):
    if self.path in ("/", "/index.html"):
      b = page()
      self.send_response(200)
      self.send_header("Content-Type", "text/html; charset=utf-8")
      self.send_header("Content-Length", str(len(b)))
      self.send_header("Cache-Control", "no-store")
      self.end_headers()
      self.wfile.write(b)
      return
    m = re.match(r"^/v/([^/?#]+)$", self.path)
    name = unquote(m.group(1)) if m else ""
    if not NAME.match(name):
      self.send_error(404)
      return
    path = os.path.join(DIR, name)
    try:
      f = open(path, "rb")
    except OSError:
      self.send_error(404)
      return
    with f:
      size = os.fstat(f.fileno()).st_size
      start, end = 0, size - 1
      r = re.match(r"^bytes=(\d*)-(\d*)$", self.headers.get("Range", ""))
      if r and (r.group(1) or r.group(2)):
        if r.group(1):
          start = int(r.group(1))
          if r.group(2):
            end = min(int(r.group(2)), size - 1)
        else:  # the last N bytes
          start = max(0, size - int(r.group(2)))
        if start > end:
          self.send_response(416)
          self.send_header("Content-Range", f"bytes */{size}")
          self.end_headers()
          return
        self.send_response(206)
        self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
      else:
        self.send_response(200)
      self.send_header("Content-Type", "video/mp4")
      self.send_header("Accept-Ranges", "bytes")
      self.send_header("Content-Length", str(end - start + 1))
      self.end_headers()
      f.seek(start)
      left = end - start + 1
      try:
        while left > 0:
          chunk = f.read(min(1 << 20, left))
          if not chunk:
            break
          self.wfile.write(chunk)
          left -= len(chunk)
      except (BrokenPipeError, ConnectionResetError):
        pass


def main():
  srv = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
  srv.daemon_threads = True
  print(f"recweb: {DIR} on port {PORT}", file=sys.stderr, flush=True)
  srv.serve_forever()


if __name__ == "__main__":
  main()
