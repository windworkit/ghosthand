import sys, time
import numpy as np
from PIL import Image
sys.path.insert(0, __file__.rsplit("\\", 1)[0] if "\\" in __file__ else ".")
import vision

for f in sys.argv[1:]:
    a = np.array(Image.open(f).convert("RGB"))
    t = time.time()
    g = vision.find_grid(a)
    print(f, {k: (round(v, 2) if isinstance(v, float) else v) for k, v in g.items()}, round(time.time() - t, 2), "s")
    occ, info = vision.read_board(a, g)
    print(occ)
    print("empty", info["empty"], "support", info["support"])
    for pc in vision.tray_pieces(a, g):
        print(" piece", pc["w"], "x", pc["h"], pc["cells"], "tp", round(pc["tp"], 2), "c", pc["cx"], pc["cy"])
