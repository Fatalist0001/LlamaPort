#!/usr/bin/env python3
"""Generate Obsidian's seamless topographic contour texture.

Restores the original band-limited field and its domain warp, baking thin
silver contours on opaque black. This is the static fallback for renderers
without AGSL; API 33+ builds its deforming contours in TopographyShader.
Periodic sampling and gradients keep repeated fallback tiles seamless.

Run from the repository root: python3 scripts/gen-topography.py
"""

import os

import numpy as np
from PIL import Image

W, H = 540, 1200
SEED = 20261130
LEVELS = 28
LINE_HALF_PX = 0.65
LINE_BOOST_EVERY = 5
LINE_ALPHA = 0.22
INDEX_ALPHA = 0.38


def band(rng, shape, sigma):
    """Periodic noise attenuated by a Gaussian of sigma pixels."""
    n1, n2 = shape
    fy = np.fft.fftfreq(n1)[:, None]
    fx = np.fft.fftfreq(n2)[None, :]
    kernel = np.exp(-2.0 * np.pi ** 2 * sigma * sigma * (fx * fx + fy * fy))
    out = np.real(np.fft.ifft2(np.fft.fft2(rng.standard_normal(shape)) * kernel))
    out -= out.mean()
    std = out.std()
    return out / std if std > 1e-9 else out


def sample(field, xs, ys):
    """Bilinear sampling with wrap-around keeps the warped field periodic."""
    x0, y0 = xs.astype(np.int32), ys.astype(np.int32)
    x1, y1 = (x0 + 1) % W, (y0 + 1) % H
    tx, ty = xs - x0, ys - y0
    return (
        field[y0, x0] * (1 - tx) * (1 - ty)
        + field[y0, x1] * tx * (1 - ty)
        + field[y1, x0] * (1 - tx) * ty
        + field[y1, x1] * tx * ty
    )


def main():
    rng = np.random.default_rng(SEED)
    shape = (H, W)
    field = (
        1.00 * band(rng, shape, 240.0)
        + 0.52 * band(rng, shape, 120.0)
        + 0.24 * band(rng, shape, 58.0)
    )
    warp = band(rng, shape, 300.0)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float64)
    xs = (xx + 62.0 * warp) % W
    ys = (yy + 62.0 * np.roll(warp, 9, axis=1)) % H
    field = sample(field, xs, ys)
    field = np.tanh(field * 0.75)
    field = (field - field.min()) / (field.max() - field.min())

    levels = field * LEVELS
    gy = (np.roll(levels, -1, axis=0) - np.roll(levels, 1, axis=0)) * 0.5
    gx = (np.roll(levels, -1, axis=1) - np.roll(levels, 1, axis=1)) * 0.5
    slope = np.hypot(gx, gy) + 1e-6
    offset = np.abs(levels - np.rint(levels))
    dist_px = offset / slope
    alpha = np.clip((LINE_HALF_PX + 0.9 - dist_px) / 0.9, 0.0, 1.0)
    index = np.rint(levels).astype(np.int64) % LINE_BOOST_EVERY == 0
    alpha *= np.where(index, INDEX_ALPHA, LINE_ALPHA)

    # Opaque pixels avoid a full-screen alpha blending pass in the backdrop.
    grey = np.rint(np.clip(alpha, 0.0, 1.0) * 255).astype(np.uint8)
    rgb = np.repeat(grey[..., None], 3, axis=2)
    out = "app/src/main/res/drawable-nodpi/obsidian_topography.png"
    os.makedirs(os.path.dirname(out), exist_ok=True)
    Image.fromarray(rgb).save(out, optimize=True)
    print(out, (W, H), os.path.getsize(out), "bytes")


if __name__ == "__main__":
    main()
