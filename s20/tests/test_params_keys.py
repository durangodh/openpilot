"""Every setting the S20 writes as a plain param file must be a PERSISTENT key in params_keys.h: manager's clear_all
deletes every file in the params dir that is not a key (at each start and onroad/offroad change), which reset the
navigation / HUD settings after every reboot."""
import json, os, re, unittest

from s20.navi import params_extra
from s20.hud import remote_hud
from s20.ui import settings_bridge

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ENTRY = re.compile(r'\{"(\w+)", \{([^,}]+), (\w+)(?:, ([^}]+))?\}\}')


def keys():
  return {m[0]: (m[1], m[2], m[3]) for m in ENTRY.findall(open(os.path.join(ROOT, "openpilot/common/params_keys.h")).read())}


def apilot_names():
  out = []
  def walk(o):
    if isinstance(o, dict):
      if isinstance(o.get("name"), str):
        out.append(o["name"])
      for v in o.values():
        walk(v)
    elif isinstance(o, list):
      for v in o:
        walk(v)
  walk(json.load(open(os.path.join(ROOT, "selfdrive/apilot.json"))))
  return out


class TestParamsKeys(unittest.TestCase):
  def test_extras_persistent_with_defaults(self):
    k = keys()
    want = dict(params_extra.DEFAULTS)
    want.update({p: d for _, p, d, _, _ in remote_hud.HUD_PARAMS})
    for name, default in want.items():
      self.assertIn(name, k, f"{name} missing in params_keys.h: it would be deleted at every start")
      flags, typ, dv = k[name]
      self.assertIn("PERSISTENT", flags, name)
      self.assertNotIn("CLEAR_ON", flags, name)
      self.assertEqual(typ, "INT", name)
      self.assertEqual(dv, f'"{default}"', name)

  def test_settings_app_and_apm_keys_registered(self):
    k = keys()
    for name in [*apilot_names(), *settings_bridge.BOOL_KEYS, *settings_bridge.INT_KEYS]:
      self.assertIn(name, k, f"{name} missing in params_keys.h")
