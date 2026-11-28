from openpilot.cereal import log
from openpilot.common.hardware.base import HardwareBase

class HardwarePc(HardwareBase):
  def get_device_type(self):
    return "pc"

  def get_thermal_config(self):
    import os
    if os.getenv("S20"):  # s20: the Galaxy S20 FE's thermal zones (s20/thermal.py), else no temperatures at all
      from s20.thermal import s20_thermal_config
      return s20_thermal_config()
    return super().get_thermal_config()

  def get_network_type(self):
    # some stuff is gated on wifi, so just assume for now
    return log.DeviceState.NetworkType.wifi
