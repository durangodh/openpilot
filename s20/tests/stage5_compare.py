#!/usr/bin/env python3
"""
Stage 5 check: do two compiled driving models give the same outputs? (e.g. the fast IMAGE=1 build vs the IMAGE=0 one)
Runs both pkls on the same inputs and prints the difference of every output.
  python3 s20/tests/stage5_compare.py /tmp/s20_image1.pkl openpilot/selfdrive/modeld/models/driving_tinygrad.pkl
"""
import sys
import numpy as np
from examples.openpilot.helpers import load_pickle, allocate_inputs


def make_inputs(art, seed):
  rng = np.random.default_rng(seed)
  def init(arrays):
    for name, v in arrays.items():
      if np.issubdtype(v.dtype, np.floating): v[...] = rng.standard_normal(v.shape) * 0.5
      elif v.dtype == np.uint8: v[...] = rng.integers(0, 256, v.shape, dtype=np.uint8)
      elif v.dtype == np.bool_: v[...] = rng.integers(0, 2, v.shape)
      else: v[...] = rng.integers(0, 16, v.shape)
  return allocate_inputs(art['input_specs'], init) | {'output_buffers': allocate_inputs(art['output_specs'])}


def run(art, seed):
  ins = make_inputs(art, seed)
  art['run'](**ins)
  return {k: v.numpy().astype(np.float32) for k, v in ins['output_buffers'].items()}


def main():
  a, b = (load_pickle(p, out_of_band=True) for p in sys.argv[1:3])
  worst = 0.0
  for seed in (1, 2, 3):
    oa, ob = run(a, seed), run(b, seed)
    for k in oa:
      x, y = oa[k], ob[k]
      fin = np.isfinite(x).all() and np.isfinite(y).all()
      scale = float(np.abs(y).mean()) + 1e-6
      rel = float(np.abs(x - y).mean()) / scale
      corr = float(np.corrcoef(x.ravel(), y.ravel())[0, 1]) if x.size > 1 and x.std() > 0 and y.std() > 0 else float("nan")
      worst = max(worst, rel)
      print(f"seed {seed} {k:22s} finite={fin} mean|a-b|/mean|b| = {rel:.4f}  max|a-b| = {float(np.abs(x - y).max()):.4f}  corr = {corr:.5f}")
  # both are FLOAT16 models: small differences are normal, a broken kernel gives large ones
  print("RESULT:", "SAME (difference below 2%)" if worst < 0.02 else f"DIFFERENT (worst relative difference {worst:.1%})")


if __name__ == "__main__":
  main()
