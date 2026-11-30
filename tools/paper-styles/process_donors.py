"""Turn donor photographs into reader paper-style textures in Bindery's folder layout.

Public script, private data: donors and outputs live outside this repository (Magnific terms).
Ordinary image processing only (no AI/ML), one image in memory at a time.

    python -I tools/paper-styles/process_donors.py MANIFEST DONORS_ROOT OUT_ROOT [PARAMS_JSON]

MANIFEST (donors.json) lists {"file", "folder", "role", "ops"}:
  file    donor path relative to DONORS_ROOT, e.g. "vellum/grunge-paper-background_5203416.jpg"
  folder  output folder, "stocks/<stock>" or "effects/<effect>"
  role    paper | edge | rim | stain (stocks), mark | edge (effects)
  ops     applied in order: "tile", "isolate", "recolor:#5a1a12", "edge"
Outputs OUT_ROOT/<folder>/<role>-NN.webp (NN numbered per folder and role in manifest order),
plus params.json from PARAMS_JSON (the tuning lab export) and the donors' CREDITS.md.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageFilter, ImageOps

TileSize = 1024
# Tone features wider than about this fraction of a tile (spots, blotches, the photo's vignette) would
# repeat visibly at the tile period, so tiling flattens them to the paper's mean tone.
FlattenRadius = 1 / 40
# Smaller marks (specks, foxing dots) repeat as well: those standing out this many standard deviations
# from the grain are patched with grain from elsewhere in the tile.
SpotThreshold = 3.5
MarkSize = 512
WebpQuality = 82
IsolateOpaqueBelow = 0.80
IsolateClearAbove = 0.92


def load(path: Path, longest: int) -> Image.Image:
    """Opens a large JPEG cheaply: JPEG draft mode decodes at a reduced scale."""
    with Image.open(path) as opened:
        opened.draft("RGB", (longest * 2, longest * 2))
        image = opened.convert("RGB")
    image.thumbnail((longest * 2, longest * 2), Image.Resampling.LANCZOS)
    return image


def _flatten(image: Image.Image) -> np.ndarray:
    """Keeps the grain, drops tone variation broader than FlattenRadius of the tile: float RGB array."""
    pixels = np.asarray(image, dtype=np.float32)
    broad = np.asarray(image.filter(ImageFilter.GaussianBlur(image.width * FlattenRadius)), dtype=np.float32)
    return pixels - broad + pixels.mean(axis=(0, 1))


def _remove_spots(pixels: np.ndarray) -> np.ndarray:
    """Patches marks that stand out from the grain with grain from a quarter-and-a-bit across the tile."""
    size = pixels.shape[0]
    luma = Image.fromarray(np.clip(pixels.mean(axis=2), 0, 255).astype(np.uint8), "L")
    local = np.asarray(luma.filter(ImageFilter.GaussianBlur(max(1, size / 256))), dtype=np.float32)
    deviation = np.abs(local - local.mean())
    marks = Image.fromarray(((deviation > SpotThreshold * deviation.std()) * 255).astype(np.uint8), "L")
    grow = max(3, size // 128) | 1
    marks = marks.filter(ImageFilter.MaxFilter(grow)).filter(ImageFilter.GaussianBlur(grow / 2))
    weight = (np.asarray(marks, dtype=np.float32) / 255)[:, :, None]
    donor = np.roll(pixels, (size * 3 // 8, size * 5 // 8), axis=(0, 1))
    return pixels * (1 - weight) + donor * weight


def _wrap(pixels: np.ndarray, axis: int) -> np.ndarray:
    """Seamless along one axis: blends in a copy shifted half a tile, which wraps cleanly at the edge.

    The weight is 1 for the original over the middle half and ramps to 0 at both ends, where the
    shifted copy takes over; the copy's own seam falls in the middle. Averaging two unrelated grains
    lowers their contrast, so the blend is rescaled by 1 / sqrt(w^2 + (1 - w)^2) around the mean.
    """
    size = pixels.shape[axis]
    x = np.arange(size, dtype=np.float32)
    w = np.clip(2 * (1 - np.abs(2 * x / (size - 1) - 1)), 0, 1)
    w = w.reshape((-1, 1, 1) if axis == 0 else (1, -1, 1))
    mean = pixels.mean(axis=(0, 1))
    shifted = np.roll(pixels, size // 2, axis=axis)
    return mean + ((pixels - mean) * w + (shifted - mean) * (1 - w)) / np.sqrt(w * w + (1 - w) ** 2)


def tile(image: Image.Image, size: int = TileSize) -> Image.Image:
    """Central 85% square, tone-flattened, made seamless one axis at a time (x, then y)."""
    w, h = image.size
    side = int(min(w, h) * 0.85)
    left, top = (w - side) // 2, (h - side) // 2
    square = image.crop((left, top, left + side, top + side)).resize((size, size), Image.Resampling.LANCZOS)
    pixels = _wrap(_wrap(_remove_spots(_flatten(square)), axis=1), axis=0)
    return Image.fromarray(np.clip(pixels + 0.5, 0, 255).astype(np.uint8), "RGB")


def isolate(image: Image.Image) -> Image.Image:
    """White-key to alpha: light paper becomes transparent, the mark stays opaque."""
    rgb = image.convert("RGB")
    rgb.thumbnail((MarkSize, MarkSize), Image.Resampling.LANCZOS)
    low, high = IsolateOpaqueBelow * 255, IsolateClearAbove * 255

    def alpha(value: int) -> int:
        if value <= low:
            return 255
        if value >= high:
            return 0
        return round(255 * (high - value) / (high - low))

    rgba = rgb.convert("RGBA")
    rgba.putalpha(rgb.convert("L").point(alpha))
    return rgba


def recolor(image: Image.Image, hex_color: str) -> Image.Image:
    """Multiply-tints the mark's luminance by the colour, keeping its alpha."""
    rgba = image.convert("RGBA")
    color = tuple(int(hex_color.lstrip("#")[i:i + 2], 16) for i in (0, 2, 4))
    grey = rgba.convert("L")
    tinted = ImageChops.multiply(Image.merge("RGB", (grey, grey, grey)), Image.new("RGB", rgba.size, color))
    tinted.putalpha(rgba.getchannel("A"))
    return tinted


def edge(image: Image.Image, size: int = TileSize) -> Image.Image:
    """Edge-darkening overlay: the donor's own tone, opaque toward the rim and clear in the middle."""
    rgb = ImageOps.fit(image.convert("RGB"), (size, size), Image.Resampling.LANCZOS)
    radial = Image.radial_gradient("L").resize((size, size), Image.Resampling.BICUBIC)
    darkness = ImageOps.invert(rgb.convert("L"))
    alpha = ImageChops.multiply(radial.point(lambda v: min(255, max(0, (v - 150) * 255 // 105))), darkness.point(lambda v: min(255, 80 + v)))
    rgba = rgb.convert("RGBA")
    rgba.putalpha(alpha)
    return rgba


def apply_ops(image: Image.Image, ops: list[str]) -> Image.Image:
    for op in ops:
        name, _, argument = op.partition(":")
        if name == "tile":
            image = tile(image)
        elif name == "isolate":
            image = isolate(image)
        elif name == "recolor":
            image = recolor(image, argument)
        elif name == "edge":
            image = edge(image)
        else:
            raise ValueError(f"unknown op {op!r}")
    return image


def _valid_folder(folder: str) -> bool:
    kind, _, name = folder.partition("/")
    return kind in ("stocks", "effects") and name.isidentifier() and "/" not in name


def process(manifest_path: Path, donors_root: Path, out_root: Path, params_path: Path | None = None) -> list[Path]:
    entries = json.loads(Path(manifest_path).read_text(encoding="utf-8"))
    params = json.loads(Path(params_path).read_text(encoding="utf-8")) if params_path else {}
    written: list[Path] = []
    counters: dict[tuple[str, str], int] = {}
    credits: dict[str, list[Path]] = {}
    for entry in entries:
        folder, role = entry["folder"], entry["role"]
        if not _valid_folder(folder) or not role.isidentifier():
            raise ValueError(f"bad folder or role in {entry}")
        source = Path(donors_root) / entry["file"]
        longest = MarkSize if "isolate" in entry.get("ops", []) else TileSize
        image = apply_ops(load(source, longest), entry.get("ops", []))
        counters[(folder, role)] = counters.get((folder, role), 0) + 1
        target = Path(out_root) / folder / f"{role}-{counters[(folder, role)]:02d}.webp"
        target.parent.mkdir(parents=True, exist_ok=True)
        image.save(target, "WEBP", quality=WebpQuality, method=6)
        image.close()
        written.append(target)
        credit = source.parent / "CREDITS.md"
        if credit.is_file() and credit not in credits.setdefault(folder, []):
            credits[folder].append(credit)
    for folder in {folder for folder, _ in counters}:
        kind, _, name = folder.partition("/")
        folder_params = params.get(kind, {}).get(name)
        if folder_params is not None:
            target = Path(out_root) / folder / "params.json"
            target.write_text(json.dumps(folder_params, indent=2) + "\n", encoding="utf-8")
            written.append(target)
        if credits.get(folder):
            target = Path(out_root) / folder / "CREDITS.md"
            target.write_text("\n\n".join(p.read_text(encoding="utf-8").strip() for p in credits[folder]) + "\n", encoding="utf-8")
            written.append(target)
    return written


if __name__ == "__main__":
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    for path in process(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]) if len(sys.argv) == 5 else None):
        print(path)
