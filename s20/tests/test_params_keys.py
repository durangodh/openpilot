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
    self.assertTrue(set(want) <= set(params_extra.DEFAULTS))  # one registry: the settings app can set all of them
    for name, default in want.items():
      self.assertIn(name, k, f"{name} missing in params_keys.h: it would be deleted at every start")
      flags, typ, dv = k[name]
      self.assertIn("PERSISTENT", flags, name)
      self.assertNotIn("CLEAR_ON", flags, name)
      self.assertEqual(typ, "INT", name)
      self.assertEqual(dv, f'"{default}"', name)

  def test_every_setting_read_by_name_is_registered(self):
    k, src = keys(), []
    for d, _, files in os.walk(os.path.join(ROOT, "s20")):
      src += [open(os.path.join(d, f), errors="replace").read() for f in files if f.endswith(".py") and not f.startswith("test_")]
    for name in set(re.findall(r'(?:raw_int|get_int|get_raw_int)\("(\w+)"', "\n".join(src))):
      self.assertIn(name, k, f"{name} is read by s20 code but missing in params_keys.h")
      self.assertIn(name, params_extra.DEFAULTS, f"{name} not in params_extra (settings app can not set it)")

  def test_settings_app_and_apm_keys_registered(self):
    k = keys()
    for name in [*apilot_names(), *settings_bridge.BOOL_KEYS, *settings_bridge.INT_KEYS]:
      self.assertIn(name, k, f"{name} missing in params_keys.h")
      # every button of the settings app keeps its last value across reboots (also the developer test modes)
      self.assertIn("PERSISTENT", k[name][0], name)
      self.assertNotIn("CLEAR_ON", k[name][0], name)

  def test_every_hud_setting_on_the_settings_screen(self):
    java = open(os.path.join(ROOT, "s20/ui/app/src/ai/s20/ui/SettingsView.java")).read()
    for name in [*params_extra.HUD_DEFAULTS, "S20Hud"]:
      self.assertIn(f'"{name}"', java, f"{name} has no row in the settings app")

  def test_glb_params_registered(self):
    """g_blinker code (s20/glb) reads and writes its settings by name through Params"""
    k, names = keys(), set()
    d = os.path.join(ROOT, "s20/glb")
    for f in os.listdir(d):
      if f.endswith(".py"):
        src = open(os.path.join(d, f)).read()
        names |= set(re.findall(r"params\.(?:get_bool|get|put_bool|put|remove)\(\s*['\"](\w+)['\"]", src))
        names |= set(re.findall(r"Params\(\)\.(?:get_bool|get)\(\s*['\"](\w+)['\"]", src))
        names |= set(re.findall(r"_param\(\s*['\"](\w+)['\"]", src))
    self.assertGreater(len(names), 10)
    for name in sorted(names):
      self.assertIn(name, k, f"{name} (s20/glb) missing in params_keys.h")
