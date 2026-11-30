"""Utilities for reading real time clocks and keeping soft real time constraints."""
import gc
import os
import sys
import time

from setproctitle import getproctitle

from openpilot.common.utils import MovingAverage
from openpilot.common.hardware import PC

# s20: the Galaxy S20 FE counts as PC, but its SD865 has comma's core layout (0-3 little, 4-6 big, 7 prime): pin and
# prioritize like a comma device. Not fatal there (an Android cgroup may refuse real-time scheduling): logged once.
S20 = os.getenv("S20") is not None
_s20_warned = False


def _rt_platform() -> bool:
  return sys.platform == 'linux' and (not PC or S20)


def _s20_failed(what: str, e: OSError) -> None:
  global _s20_warned
  if not _s20_warned:
    _s20_warned = True
    print(f"s20 realtime: {getproctitle()}: {what} failed ({e}), running without it", file=sys.stderr)


# time step for each process
DT_CTRL = 0.01  # controlsd
DT_MDL = 0.05  # model
DT_HW = 0.5  # hardwared and manager
DT_DMON = 0.05  # driver monitoring


class Priority:
  # CORE 2
  # - modeld = 55
  # - camerad = 54
  CTRL_LOW = 51 # plannerd & radard

  # CORE 3
  # - pandad = 55
  CTRL_HIGH = 53


def drop_realtime() -> None:
  if _rt_platform():
    try:
      os.sched_setscheduler(0, os.SCHED_OTHER, os.sched_param(0))
    except OSError as e:
      if not S20:
        raise
      _s20_failed("SCHED_OTHER", e)


def set_core_affinity(cores: list[int]) -> None:
  if _rt_platform():
    try:
      os.sched_setaffinity(0, cores)
    except OSError as e:
      if not S20:
        raise
      _s20_failed(f"cores {cores}", e)
    if S20:
      _s20_keep_affinity(cores)


def _s20_keep_affinity(cores: list[int]) -> None:
  """s20: Qualcomm core_ctl parks idle big / prime cores and the kernel then moves (or refuses) a process pinned there;
  put this process's main thread back on its cores every 5 s once they are online again"""
  import threading
  pid = os.getpid()
  want = set(cores)

  def keep():
    while True:
      time.sleep(5.0)
      try:
        if os.sched_getaffinity(pid) != want:
          os.sched_setaffinity(pid, cores)
      except OSError:
        pass
  threading.Thread(target=keep, name="s20_affinity", daemon=True).start()


def config_realtime_process(cores: int | list[int], priority: int) -> None:
  gc.disable()
  if _rt_platform():
    try:
      os.sched_setscheduler(0, os.SCHED_FIFO, os.sched_param(priority))
    except OSError as e:
      if not S20:
        raise
      _s20_failed(f"SCHED_FIFO {priority}", e)
  c = cores if isinstance(cores, list) else [cores, ]
  set_core_affinity(c)


class Ratekeeper:
  def __init__(self, rate: float, print_delay_threshold: float | None = 0.0) -> None:
    """Rate in Hz for ratekeeping. print_delay_threshold must be nonnegative."""
    self._interval = 1. / rate
    self._print_delay_threshold = print_delay_threshold
    self._frame = 0
    self._remaining = 0.0
    self._process_name = getproctitle()
    self._last_monitor_time = -1.
    self._next_frame_time = -1.

    self.avg_dt = MovingAverage(100)
    self.avg_dt.add_value(self._interval)

  @property
  def frame(self) -> int:
    return self._frame

  @property
  def remaining(self) -> float:
    return self._remaining

  @property
  def lagging(self) -> bool:
    expected_dt = self._interval * (1 / 0.9)
    return self.avg_dt.get_average() > expected_dt

  # Maintain loop rate by calling this at the end of each loop
  def keep_time(self) -> bool:
    lagged = self.monitor_time()
    if self._remaining > 0:
      time.sleep(self._remaining)
    return lagged

  # Monitors the cumulative lag, but does not enforce a rate
  def monitor_time(self) -> bool:
    if self._last_monitor_time < 0:
      self._next_frame_time = time.monotonic() + self._interval
      self._last_monitor_time = time.monotonic()

    prev = self._last_monitor_time
    self._last_monitor_time = time.monotonic()
    self.avg_dt.add_value(self._last_monitor_time - prev)

    lagged = False
    now = time.monotonic()
    remaining = self._next_frame_time - now
    if remaining < -self._interval:
      # more than a frame behind (e.g. a stall): resync instead of running catch-up frames back-to-back
      self._next_frame_time = now + self._interval
    else:
      self._next_frame_time += self._interval
    if self._print_delay_threshold is not None and remaining < -self._print_delay_threshold:
      print(f"{self._process_name} lagging by {-remaining * 1000:.2f} ms")
      lagged = True
    self._frame += 1
    self._remaining = remaining
    return lagged
