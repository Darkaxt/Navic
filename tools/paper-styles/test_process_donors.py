"""Run: python -I tools/paper-styles/test_process_donors.py (any working directory)."""

import json
import random
import sys
import tempfile
import unittest
from pathlib import Path

from PIL import Image, ImageChops, ImageStat

sys.path.insert(0, str(Path(__file__).resolve().parent))
import process_donors as pd  # noqa: E402


def noisy(size, seed=1):
    rng = random.Random(seed)
    image = Image.new("RGB", size)
    image.putdata([(200 + rng.randint(-40, 40), 180 + rng.randint(-40, 40), 140 + rng.randint(-40, 40)) for _ in range(size[0] * size[1])])
    return image


def mean_abs(a, b):
    diff = ImageChops.difference(a.convert("L"), b.convert("L"))
    return ImageStat.Stat(diff).mean[0]


class ProcessDonorsTest(unittest.TestCase):
    def test_tile_is_seamless(self):
        tile = pd.tile(noisy((300, 260)), size=256)
        self.assertEqual(tile.size, (256, 256))
        left, right = tile.crop((0, 0, 1, 256)), tile.crop((255, 0, 256, 256))
        top, bottom = tile.crop((0, 0, 256, 1)), tile.crop((0, 255, 256, 256))
        # Adjacent pixels across the wrap differ no more than adjacent pixels inside the tile.
        inner = mean_abs(tile.crop((127, 0, 128, 256)), tile.crop((128, 0, 129, 256)))
        self.assertLess(mean_abs(left, right), inner + 3)
        self.assertLess(mean_abs(top, bottom), inner + 3)

    def test_tile_flattens_blotches_that_would_repeat(self):
        # Rag review: one brown spot in the donor showed up in every tile of the page.
        image = noisy((300, 300))
        spot = Image.new("RGB", (60, 60), (110, 80, 50))
        image.paste(spot, (60, 60), Image.new("L", (60, 60), 200))
        tile = pd.tile(image, size=256)
        tone = tile.convert("L").resize((8, 8), Image.Resampling.BOX)
        low, high = tone.getextrema()
        self.assertLess(high - low, 12)

    def test_tile_removes_small_sharp_marks_that_would_repeat(self):
        # Rag review, after flattening: a small sharp spot still repeated in every tile.
        image = noisy((300, 300))
        image.paste((90, 60, 40), (100, 100, 112, 112))
        tile = pd.tile(image, size=256)
        tone = tile.convert("L").resize((32, 32), Image.Resampling.BOX)
        low, high = tone.getextrema()
        self.assertLess(high - low, 16)

    def test_tile_keeps_grain_contrast_across_the_wrap(self):
        # Vellum review: the edge cross-fade averaged two images into flat, visible seam bands.
        tile = pd.tile(noisy((300, 300)), size=256).convert("L")
        band = ImageStat.Stat(tile.crop((24, 64, 40, 192))).stddev[0]
        middle = ImageStat.Stat(tile.crop((120, 64, 136, 192))).stddev[0]
        self.assertGreater(band, middle * 0.85)

    def test_isolate_white_is_transparent(self):
        image = Image.new("RGB", (64, 64), (250, 250, 250))
        image.paste((40, 10, 10), (16, 16, 48, 48))
        mark = pd.isolate(image)
        self.assertEqual(mark.mode, "RGBA")
        self.assertEqual(mark.getpixel((2, 2))[3], 0)
        self.assertEqual(mark.getpixel((32, 32))[3], 255)

    def test_recolor_keeps_alpha(self):
        image = Image.new("RGBA", (8, 8), (128, 128, 128, 90))
        tinted = pd.recolor(image, "#5a1a12")
        self.assertEqual(tinted.getpixel((0, 0))[3], 90)
        r, g, b, _ = tinted.getpixel((0, 0))
        self.assertGreater(r, g)
        self.assertGreater(r, b)

    def test_output_layout_matches_contract(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            donors, out = root / "donors", root / "out"
            (donors / "vellum").mkdir(parents=True)
            noisy((200, 200)).save(donors / "vellum" / "a.jpg")
            noisy((200, 200), seed=2).save(donors / "vellum" / "b.jpg")
            manifest = root / "donors.json"
            manifest.write_text(json.dumps([
                {"file": "vellum/a.jpg", "folder": "stocks/vellum", "role": "paper", "ops": ["tile"]},
                {"file": "vellum/b.jpg", "folder": "stocks/vellum", "role": "paper", "ops": ["tile"]},
                {"file": "vellum/a.jpg", "folder": "effects/blood", "role": "mark", "ops": ["isolate", "recolor:#5a1a12"]},
            ]))
            params = root / "params.json"
            params.write_text(json.dumps({"stocks": {"vellum": {"grain": 0.4}}}))
            pd.process(manifest, donors, out, params)
            self.assertTrue((out / "stocks/vellum/paper-01.webp").is_file())
            self.assertTrue((out / "stocks/vellum/paper-02.webp").is_file())
            self.assertTrue((out / "effects/blood/mark-01.webp").is_file())
            self.assertEqual(json.loads((out / "stocks/vellum/params.json").read_text()), {"grain": 0.4})
            self.assertFalse((out / "effects/blood/params.json").exists())
            with Image.open(out / "stocks/vellum/paper-01.webp") as image:
                self.assertEqual(image.size, (pd.TileSize, pd.TileSize))

    def test_bad_folder_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "donors.json"
            manifest.write_text(json.dumps([{"file": "x.jpg", "folder": "stocks/../x", "role": "paper", "ops": []}]))
            with self.assertRaises(ValueError):
                pd.process(manifest, Path(tmp), Path(tmp) / "out")

    def test_credits_copied(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "rag").mkdir()
            noisy((120, 120)).save(root / "rag" / "a.jpg")
            (root / "rag" / "CREDITS.md").write_text("- a.jpg by aopsan, https://www.magnific.com/free-photo/a.htm\n")
            manifest = root / "donors.json"
            manifest.write_text(json.dumps([{"file": "rag/a.jpg", "folder": "stocks/rag", "role": "paper", "ops": ["tile"]}]))
            pd.process(manifest, root, root / "out")
            self.assertIn("aopsan", (root / "out/stocks/rag/CREDITS.md").read_text())


if __name__ == "__main__":
    unittest.main()
