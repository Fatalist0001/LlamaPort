#!/usr/bin/env python3
"""Generate the static topographic contour backdrop for Obsidian.

Synthesises a band-limited value field, warps it a little, then draws the
isolines of that field as thin silver strokes on transparency. Nothing is
traced from an existing image; the whole texture is computed here.

Run: python3 scripts/gen-topography.py
"""

import os

import numpy as np
from PIL import Image

W, H = 540, 1200
SEED = 20261130
LEVELS = 46            # how many contour lines span the frame
LINE_HALF_PX = 0.95    # half thickness of a regular contour
LINE_BOOST_EVERY = 5   # every n-th contour is an index line (brighter)
SILVER = (214, 216, 220)  # baked stroke colour, so Compose needs no tint pass


def band(rng, shape, sigma):
    """Band-limited noise: white noise attenuated by a Gaussian of `sigma` px."""
    n1, n2 = shape
    fy = np.fft.fftfreq(n1)[:, None]
    fx = np.fft.fftfreq(n2)[None, :]
    kernel = np.exp(-2.0 * np.pi ** 2 * sigma * sigma * (fx * fx + fy * fy))
    out = np.real(np.fft.ifft2(np.fft.fft2(rng.standard_normal(shape)) * kernel))
    out -= out.mean()
    std = out.std()
    return out / std if std > 1e-9 else out


def main():
    rng = np.random.default_rng(SEED)
    shape = (H, W)

    # Three octaves only: enough curvature, still smooth between neighbours.
    field = (
        1.00 * band(rng, shape, 240.0)
        + 0.52 * band(rng, shape, 120.0)
        + 0.24 * band(rng, shape, 58.0)
    )

    # Domain warp makes the loops meander instead of being scaled-up blobs.
    warp = band(rng, shape, 300.0)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float64)
    xs = np.clip(xx + 62.0 * warp, 0, W - 1).astype(np.int32)
    ys = np.clip(yy + 62.0 * np.roll(warp, 9, axis=1), 0, H - 1).astype(np.int32)
    field = field[ys, xs]

    field = np.tanh(field * 0.75)
    field = (field - field.min()) / (field.max() - field.min())

    levels = field * LEVELS
    gy, gx = np.gradient(levels)
    slope = np.hypot(gx, gy) + 1e-6
    offset = np.abs(levels - np.rint(levels))
    dist_px = offset / slope

    alpha = np.clip((LINE_HALF_PX + 0.9 - dist_px) / 0.9, 0.0, 1.0)

    index = np.rint(levels).astype(np.int64) % LINE_BOOST_EVERY == 0
    alpha *= np.where(index, 0.30, 0.155)

    # Lift the middle of the frame so the texture lives where glass floats.
    ramp = np.linspace(0.0, 1.0, H) ** 0.6
    middle = np.sin(np.pi * np.clip((ramp - 0.02) / 0.96, 0.0, 1.0)) ** 0.5
    alpha *= (0.45 + 0.55 * middle)[:, None]

    rgba = np.zeros((H, W, 4), dtype=np.uint8)
    rgba[..., 0:3] = SILVER
    rgba[..., 3] = (np.clip(alpha, 0.0, 1.0) * 255).astype(np.uint8)

    out = "app/src/main/res/drawable-nodpi/obsidian_topography.png"
    os.makedirs(os.path.dirname(out), exist_ok=True)
    Image.fromarray(rgba, mode="RGBA").save(out, optimize=True)
    print(out, Image.open(out).size, os.path.getsize(out), "bytes")


if __name__ == "__main__":
    main()
