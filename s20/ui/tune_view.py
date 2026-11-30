"""
The steering tune master applies now, for the S20 screen's top right "LT(laf/fric) SR(base/live)" and the Remote
HUD app's "LT / FRIC / SR" box (g_blinker shows the applied torque state there, not a value still being learned):
  - LT: torqued's filtered latAccelFactor / friction once controlsd takes them (lateralTorqueParameters valid and
    useParams, as controlsd checks), until then the car's own torque tune from CarParams
  - SR: CarParams' steer ratio / paramsd's live one (controlsd's VehicleModel always uses the live one)
-1 for what is not known yet (no car, not a torque car).
carrot's settings (s20/controls/carrot_lat.py) change what controlsd applies, so they change what is shown too:
LateralTorqueCustom -> the settings' LT, SteerRatioRate / CustomSR -> the live SR controlsd really uses.
"""
_carrot = None


def _carrot_settings(settings):
  global _carrot
  if settings is not None:
    return settings
  if _carrot is None:
    from s20.controls.carrot_lat import Settings
    _carrot = Settings()
  return _carrot.get()


def _ok(sm, name):
  alive = getattr(sm, "alive", {})
  valid = getattr(sm, "valid", {})
  return bool(sm.seen.get(name, False) and valid.get(name, True) and alive.get(name, True))


def applied_tune(sm, settings: dict | None = None) -> dict:
  out = {"laf": -1.0, "friction": -1.0, "learned": False, "sr_base": -1.0, "sr_live": -1.0}
  cp = sm["carParams"] if sm.seen.get("carParams", False) else None
  torque_car = cp is not None and cp.lateralTuning.which() == "torque"
  if torque_car:
    out["laf"], out["friction"] = float(cp.lateralTuning.torque.latAccelFactor), float(cp.lateralTuning.torque.friction)
    out["sr_base"] = float(cp.steerRatio)
  if _ok(sm, "lateralTorqueParameters") and (torque_car or cp is None):
    lt = sm["lateralTorqueParameters"]
    if lt.useParams:
      out["laf"], out["friction"], out["learned"] = float(lt.latAccelFactorFiltered), float(lt.frictionCoefficientFiltered), True
  if cp is not None and not torque_car:
    out["sr_base"] = float(cp.steerRatio)
  if sm.seen.get("vehicleParameters", False):
    out["sr_live"] = float(sm["vehicleParameters"].steerRatio)
  try:
    s = _carrot_settings(settings)
  except Exception:
    s = None
  if s:
    from s20.controls.carrot_lat import steer_ratio
    if torque_car and s.get("LateralTorqueCustom", 0) > 0:
      out["laf"], out["friction"], out["learned"] = s["LateralTorqueAccelFactor"] * 0.001, s["LateralTorqueFriction"] * 0.001, False
      out["custom"] = True
    if out["sr_live"] > 0:
      out["sr_live"] = steer_ratio(out["sr_live"], s.get("SteerRatioRate", 100), s.get("CustomSR", 0))
  return out
