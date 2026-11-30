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

from PIL import Image, ImageChops, ImageOps

TileSize = 1024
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


def _edge_weight(size: int) -> Image.Image:
    """1 x size weight for the original: 255 over the middle half, ramping to 0 at both ends."""
    row = Image.new("L", (size, 1))
    row.putdata([round(255 * min(1.0, 2 * (1 - abs(2 * x / (size - 1) - 1)))) for x in range(size)])
    return row


def tile(image: Image.Image, size: int = TileSize) -> Image.Image:
    """Central 85% square, made seamless one axis at a time.

    Each pass blends the image with a copy shifted half a tile along that axis. The shifted copy wraps
    cleanly at the tile edge, where it takes over; its own seam falls in the middle, where the
    original keeps full weight. Shifting along y keeps the x pass's wrap intact.
    """
    w, h = image.size
    side = int(min(w, h) * 0.85)
    left, top = (w - side) // 2, (h - side) // 2
    result = image.crop((left, top, left + side, top + side)).resize((size, size), Image.Resampling.LANCZOS)
    weight = _edge_weight(size).resize((size, size))
    result = Image.composite(result, ImageChops.offset(result, size // 2, 0), weight)
    weight = weight.transpose(Image.Transpose.ROTATE_90)
    return Image.composite(result, ImageChops.offset(result, 0, size // 2), weight)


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
