"""Copy selected real screencaps into the test fixtures and write expected JSON.

The JSON is produced by the reference reader and then hand-checked against the
overlay images written next to this script's output (see check/). Edit the JSON
by hand if a reading is wrong; tests compare the Kotlin reader to the JSON.
"""
import json, os, shutil, sys
import numpy as np
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import vision  # noqa: E402

CAP = r"C:\Users\kakal\Projects\gh-captures"
OUT = os.path.join(HERE, "..", "..", "app", "src", "test", "resources", "fixtures", "woodoku")
CHECK = os.path.join(CAP, "fixture_check")

# name -> (source, kind, note)
FIXTURES = {
    "cover_l115_start": ("level_start.png", "gameplay", "level 115 start: 6 curtain tiles, empty board, 3 pieces"),
    "cover_l115_crowded": (r"sessions\s5\0052_static.png", "gameplay", "crowded: blocks, butterfly blocks, 3 curtains"),
    "cover_tray2": (r"sessions\s4\0004_static.png", "gameplay", "two pieces left in the tray"),
    "cover_tray1": (r"sessions\s4\0006_static.png", "gameplay", "one piece left in the tray"),
    "cover_diagonal": (r"sessions\s2\0001_static.png", "gameplay", "diagonal 2-cell piece in slot 2"),
    "cover_red_on_red": (r"sessions\s4\0028_static.png", "gameplay", "red Z piece on the red tray background"),
    "cover_single_small": (r"sessions\s6\0001_static.png", "gameplay", "single 3-cell L (tray pitch must not be guessed from it)"),
    "cover_apples_blue": ("after_continue.png", "gameplay", "level 116: blue theme, apple blocks, apple cells in a tray piece"),
    "cover_clear_before": (r"sessions\s4\0006_static.png", "gameplay", "before a move that clears row 5"),
    "cover_clear_after": (r"sessions\s4\0009_static.png", "gameplay", "after the row-5 clear and tray refill"),
    "cover_held_clean": (r"sessions\s4\0002_held.png", "held", "piece held over the board, no highlight"),
    "cover_held_clean_before": (r"sessions\s4\0001_static.png", "gameplay", "static frame before cover_held_clean"),
    "cover_held_highlight": (r"sessions\s3\0003_held.png", "held", "held I5 completing column 7: line highlight in piece colour"),
    "cover_held_highlight_before": (r"sessions\s3\0001_static.png", "gameplay", "static frame before cover_held_highlight"),
    "cover_game_over": ("ad1_after_back.png", "other", "'So Close!' with SHOW SOLUTION (video) and RETRY"),
    "cover_menu": ("launch1.png", "other", "main menu with PLAY LEVEL 115"),
    "cover_ad_playable": (r"sessions\s3\0009_unknown.png", "other", "interstitial playable ad (AdActivity) with an Install button"),
    "cover_level_complete": (r"sessions\s7\0085_static.png", "other", "after level 115 complete: CONTINUE"),
}


def overlay(a, g, occ, pcs, path):
    im = Image.fromarray(a.astype(np.uint8)).convert("RGB")
    d = ImageDraw.Draw(im)
    if g:
        p = g["pitch"]
        for i in range(9):
            d.line([(g["x0"] + i * p, g["y0"]), (g["x0"] + i * p, g["y0"] + 8 * p)], fill=(0, 255, 255), width=2)
            d.line([(g["x0"], g["y0"] + i * p), (g["x0"] + 8 * p, g["y0"] + i * p)], fill=(0, 255, 255), width=2)
        for r in range(8):
            for c in range(8):
                v = int(occ[r][c])
                if v:
                    x = g["x0"] + (c + 0.5) * p; y = g["y0"] + (r + 0.5) * p
                    col = (255, 40, 40) if v == 2 else (40, 255, 40)
                    d.ellipse([x - 14, y - 14, x + 14, y + 14], outline=col, width=5)
    for pc in pcs or []:
        d.rectangle([pc["x0"], pc["y0"], pc["x1"], pc["y1"]], outline=(255, 255, 0), width=3)
        cw = (pc["x1"] - pc["x0"] + 1) / pc["w"]; ch = (pc["y1"] - pc["y0"] + 1) / pc["h"]
        for x, y in pc["cells"]:
            cx = pc["x0"] + (x + 0.5) * cw; cy = pc["y0"] + (y + 0.5) * ch
            d.ellipse([cx - 6, cy - 6, cx + 6, cy + 6], fill=(255, 0, 255))
    im.resize((im.width // 2, im.height // 2)).save(path)


def main():
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(CHECK, exist_ok=True)
    for name, (src, kind, note) in FIXTURES.items():
        a = np.array(Image.open(os.path.join(CAP, src)).convert("RGB"))
        Image.fromarray(a).save(os.path.join(OUT, name + ".png"), optimize=True)
        exp = dict(name=name, kind=kind, note=note, width=int(a.shape[1]), height=int(a.shape[0]))
        g = occ = pcs = None
        if kind in ("gameplay", "held"):
            g = vision.find_grid(a)
            exp["board"] = dict(n=8, x0=round(g["x0"], 1), y0=round(g["y0"], 1), pitch=round(g["pitch"], 2))
            if kind == "gameplay":
                occ, _ = vision.read_board(a, g)
                pcs = vision.tray_pieces(a, g)
                exp["cells"] = ["".join(str(int(v)) for v in row) for row in occ]
                exp["tray"] = [dict(cells=[list(c) for c in pc["cells"]], w=pc["w"], h=pc["h"],
                                    centre=[round(pc["cx"]), round(pc["cy"])]) for pc in pcs]
        path = os.path.join(OUT, name + ".json")
        if os.path.exists(path) and "--force" not in sys.argv:
            print("keep existing", name)
        else:
            json.dump(exp, open(path, "w"), indent=1)
        overlay(a, g, occ if occ is not None else [[0] * 8] * 8, pcs, os.path.join(CHECK, name + ".png"))
        print(name, exp.get("cells"), [t["cells"] for t in exp.get("tray", [])])


if __name__ == "__main__":
    main()
