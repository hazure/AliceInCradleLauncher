#!/usr/bin/env python3
"""Crop transparent outer margins (+ padding) and downscale dual-theme AICL banners.

Example:
  python3 scripts/generate_brand_banners.py \
      --light-input "docs/brand/白主题AICL banner.png" \
      --dark-input "docs/brand/黑主题AICL banner.png" \
      --res-dir client/android/app/src/main/res \
      --padding-px 8 \
      --target-width 1600
"""

from __future__ import annotations

import argparse
import os
import sys
from PIL import Image


def compute_padded_bbox(
    img: Image.Image,
    padding_px: int,
    alpha_threshold: int,
    label: str,
) -> tuple[int, int, int, int]:
    rgba = img.convert("RGBA")
    alpha = rgba.getchannel("A")
    extrema = alpha.getextrema()
    if extrema[1] < alpha_threshold:
        raise SystemExit(f"{label} has no pixels meeting alpha >= {alpha_threshold} (extrema={extrema})")
    mask = alpha.point(lambda a: 255 if a >= alpha_threshold else 0)
    bbox = mask.getbbox()
    if bbox is None:
        raise SystemExit(f"{label} produced empty bounding box")
    left, top, right, bottom = bbox
    return (
        max(0, left - padding_px),
        max(0, top - padding_px),
        min(rgba.width, right + padding_px),
        min(rgba.height, bottom + padding_px),
    )


def crop_and_scale_banner(
    input_path: str,
    padding_px: int,
    target_width: int,
    alpha_threshold: int,
) -> tuple[Image.Image, dict]:
    if not os.path.isfile(input_path):
        raise SystemExit(f"missing input banner: {input_path}")
    src = Image.open(input_path).convert("RGBA")
    padded_bbox = compute_padded_bbox(src, padding_px, alpha_threshold, input_path)
    cropped = src.crop(padded_bbox)
    scale = target_width / cropped.width
    target_height = max(1, round(cropped.height * scale))
    resized = cropped.resize((target_width, target_height), Image.Resampling.LANCZOS)
    meta = {
        "src_size": src.size,
        "padded_bbox": padded_bbox,
        "cropped_size": cropped.size,
        "out_size": resized.size,
    }
    return resized, meta


def verify_banner(path: str, target_width: int) -> None:
    if not os.path.isfile(path):
        raise SystemExit(f"missing output banner: {path}")
    img = Image.open(path)
    if img.mode != "RGBA":
        raise SystemExit(f"{path} must be RGBA, got {img.mode}")
    if img.width != target_width:
        raise SystemExit(f"{path} width must be {target_width}, got {img.width}")
    alpha = img.getchannel("A")
    ext = alpha.getextrema()
    if ext[0] != 0 or ext[1] == 0:
        raise SystemExit(f"{path} must keep transparent background and visible artwork (alpha={ext})")
    # Check outer corners remain transparent after padded crop + Lanczos resize
    for cx, cy in [(0, 0), (img.width - 1, 0), (0, img.height - 1), (img.width - 1, img.height - 1)]:
        if img.getpixel((cx, cy))[3] != 0:
            raise SystemExit(f"{path} corner ({cx},{cy}) is non-transparent")


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate Android dual-theme AICL banner assets.")
    parser.add_argument("--light-input", default="docs/brand/白主题AICL banner.png")
    parser.add_argument("--dark-input", default="docs/brand/黑主题AICL banner.png")
    parser.add_argument("--res-dir", default="client/android/app/src/main/res")
    parser.add_argument("--output-name", default="ic_aicl_banner.png")
    parser.add_argument("--padding-px", type=int, default=8)
    parser.add_argument("--target-width", type=int, default=1600)
    parser.add_argument("--alpha-threshold", type=int, default=1)
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()

    if args.padding_px < 0 or args.target_width <= 0:
        raise SystemExit("padding-px must be >= 0 and target-width > 0")

    targets = [
        (args.light_input, os.path.join(args.res_dir, "drawable-nodpi", args.output_name), "light"),
        (args.dark_input, os.path.join(args.res_dir, "drawable-night-nodpi", args.output_name), "dark"),
    ]

    if args.verify_only:
        for _, out_path, label in targets:
            verify_banner(out_path, args.target_width)
            img = Image.open(out_path)
            print(f"[OK] verify {label}: {out_path} ({img.width}x{img.height}, {img.mode})")
        return 0

    for src_path, out_path, label in targets:
        os.makedirs(os.path.dirname(out_path), exist_ok=True)
        out_img, meta = crop_and_scale_banner(
            src_path,
            padding_px=args.padding_px,
            target_width=args.target_width,
            alpha_threshold=args.alpha_threshold,
        )
        out_img.save(out_path, "PNG", optimize=True)
        verify_banner(out_path, args.target_width)
        print(
            f"[OK] {label}: {src_path} {meta['src_size']} -> crop {meta['padded_bbox']} "
            f"{meta['cropped_size']} -> {out_path} {meta['out_size']}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
