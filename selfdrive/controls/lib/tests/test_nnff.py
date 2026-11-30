"""NNFF (carrot-wip / twilsonco) on the DH model: loads, behaves like a steering feedforward."""
import math
import types

from selfdrive.controls.lib.nnff import NNFeedforward, load_model
from selfdrive.modeld.constants import T_IDXS


def model_data(lat_accel=0.0, roll=0.0):
  n = len(T_IDXS)
  return types.SimpleNamespace(orientation=types.SimpleNamespace(x=[roll] * n, y=[0.0] * n),
                               acceleration=types.SimpleNamespace(y=[lat_accel] * n))


def test_dh_has_a_model_other_cars_do_not():
  assert load_model("GENESIS G80 2017") is not None
  assert load_model("GENESIS 2015-2016") is not None
  assert load_model("HYUNDAI SONATA 2020") is None


def test_torque_is_monotonic_and_symmetric():
  m = load_model("GENESIS G80 2017")
  for v in (10.0, 20.0, 30.0):
    out = [m.evaluate([v, a, 0.0, 0.0] + [a] * 7 + [0.0] * 7) for a in (-2.0, -1.0, 0.0, 1.0, 2.0)]
    assert out == sorted(out)
    assert abs(out[2]) < 0.02
    assert abs(out[0] + out[4]) < 0.05
    assert 0.3 < out[4] < 1.0


def test_feedforward_follows_the_plan_and_error_is_zero_on_target():
  nn = NNFeedforward(load_model("GENESIS G80 2017"))
  for _ in range(50):
    ff, err = nn.update(20.0, 0.0, 1.5, 1.5, 1.5, 0.0, 0.0, 0.0, model_data(1.5), 0.3)
  assert math.isfinite(ff) and ff > 0.2
  assert abs(err) < 1e-6
  ff_r, err = nn.update(20.0, 0.0, -1.5, -1.5, -1.0, -0.5, 0.0, 0.0, model_data(-1.5), 0.3)
  assert ff_r < 0 and err < 0          # car turning less than asked to the right: more right torque


def test_reset_clears_history():
  nn = NNFeedforward(load_model("GENESIS G80 2017"))
  nn.update(20.0, 0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0, model_data(1.0), 0.3)
  nn.reset()
  assert len(nn.lat_accel_desired) == 0 and len(nn.rolls) == 0
