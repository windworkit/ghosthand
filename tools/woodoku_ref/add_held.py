"""Copy the reference player's held-piece measurements into the held fixtures."""
import json, os

HERE = os.path.dirname(os.path.abspath(__file__))
D = os.path.join(HERE, "..", "..", "app", "src", "test", "resources", "fixtures", "woodoku")
S = r"C:\Users\kakal\Projects\gh-captures\sessions"
for name, src in [("cover_held_clean", os.path.join(S, "s4", "0002_held.json")),
                  ("cover_held_highlight", os.path.join(S, "s3", "0003_held.json"))]:
    h = json.load(open(src))
    path = os.path.join(D, name + ".json")
    e = json.load(open(path))
    held = dict(before=name + "_before", cells=h["cells"], down=[round(v, 1) for v in h["down"]],
                finger=[round(v, 1) for v in h["finger"]], ratio=round(h["ratio"], 3), clean=h["clean"])
    for k in ("centroid", "target", "anchor"):
        if k in h:
            held[k] = [round(v, 1) for v in h[k]]
    e["held"] = held
    json.dump(e, open(path, "w"), indent=1)
    print(name, held)
