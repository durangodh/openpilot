"""
g_blinker's Params calls (EON 0.8 API) on the S20's params: get(name, encoding=None) -> bytes / str / None, get_bool,
put, put_bool, remove. Plain files in the params dir like params_extra (APM writes them the same way), so g_blinker
code keeps its exact semantics. Every name used must also be a PERSISTENT key in params_keys.h
(s20/tests/test_params_keys.py), or manager's clear_all deletes it.
"""
import os

from s20.navi import params_extra


class Params:
  def __init__(self, d: str | None = None):
    self.d = d

  def _path(self, key: str) -> str:
    return os.path.join(self.d or params_extra.params_dir(), key)

  def get(self, key: str, block: bool = False, encoding: str | None = None):
    try:
      with open(self._path(key), "rb") as f:
        raw = f.read()
    except OSError:
      return None
    return raw.decode(encoding, "replace") if encoding else raw

  def get_bool(self, key: str) -> bool:
    return (self.get(key) or b"").strip() in (b"1", b"true", b"True")

  def put(self, key: str, value) -> None:
    data = value if isinstance(value, bytes) else str(value).encode()
    path = self._path(key)
    try:
      with open(path + ".tmp", "wb") as f:
        f.write(data)
      os.replace(path + ".tmp", path)
    except OSError:
      pass

  def put_bool(self, key: str, value: bool) -> None:
    self.put(key, b"1" if value else b"0")

  def remove(self, key: str) -> None:
    try:
      os.unlink(self._path(key))
    except OSError:
      pass

  delete = remove
