"""PC-side reference player for Woodoku Blast over adb.

Usage: python player.py <moves> [session_name]
Captures the active display, reads board + tray, plans with solver.py, drags with
`input motionevent` using a learnt finger->piece model, verifies each placement,
and logs every analysed frame (PNG + JSON) for fixtures.
"""
import io, json, os, subprocess, sys, time
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import vision, solver  # noqa: E402

DEV = ["-s", os.environ.get("GH_SERIAL", "192.168.4.173:40223")]
COVER, INNER = "4630946872173396372", "4630946449689556883"
OUT = os.environ.get("GH_OUT", r"C:\Users\kakal\Projects\gh-captures\sessions")
MODEL_FILE = os.path.join(OUT, "drag_model.json")


def run(args, **kw):
    return subprocess.run(["adb", *DEV, *args], capture_output=True, **kw)


def sh(cmd):
    return run(["shell", cmd]).stdout.decode(errors="replace")


def display_id():
    s = sh("dumpsys device_state | grep -m1 mCommittedState")
    return COVER if "CLOSED" in s else INNER


def capture(did=None):
    did = did or display_id()
    out = run(["exec-out", "screencap", "-p", "-d", did]).stdout
    return np.array(Image.open(io.BytesIO(out)).convert("RGB"))


def foreground():
    s = sh("dumpsys window | grep -m2 mCurrentFocus")
    for line in s.splitlines():
        if "Window{" in line:
            return line.split()[-1].rstrip("}").split("/")[0]
    return ""


class Model:
    """Finger -> held-piece model, in board-pitch units, relative to the touch-down point:
    held bbox centre x = down_x + lift_x + gain_x * (finger_x - down_x)
    held bbox bottom y = down_y + lift_y + gain_y * (finger_y - down_y)
    (bottom anchoring: the I5 piece was lifted 1.5 cells more than the 2-tall T)."""

    def __init__(self, key):
        self.key = key
        data = json.load(open(MODEL_FILE)) if os.path.exists(MODEL_FILE) else {}
        self.samples = data.get(key, {}).get("samples", [])  # [fdx, fdy, hx, hy]
        self.fit()

    def fit(self):
        self.lift = [0.0, -0.6]
        self.gain = [1.415, 1.4445]
        if not self.samples:
            return
        s = np.array(self.samples)
        for ax in (0, 1):
            f, h = s[:, ax], s[:, 2 + ax]
            if len(s) >= 6 and np.ptp(f) > 2.0:
                A = np.vstack([np.ones_like(f), f]).T
                (a, gn), *_ = np.linalg.lstsq(A, h, rcond=None)
                if 1.1 < gn < 1.9:
                    self.lift[ax], self.gain[ax] = float(a), float(gn)
                    continue
            self.lift[ax] = float(np.median(h - self.gain[ax] * f))

    def predict(self, down, finger, p):
        return (down[0] + (self.lift[0] + self.gain[0] * (finger[0] - down[0]) / p) * p,
                down[1] + (self.lift[1] + self.gain[1] * (finger[1] - down[1]) / p) * p)

    def finger_for(self, down, target, p):
        return (down[0] + ((target[0] - down[0]) / p - self.lift[0]) / self.gain[0] * p,
                down[1] + ((target[1] - down[1]) / p - self.lift[1]) / self.gain[1] * p)

    def add(self, down, finger, anchor, p):
        self.samples.append([(finger[0] - down[0]) / p, (finger[1] - down[1]) / p,
                             (anchor[0] - down[0]) / p, (anchor[1] - down[1]) / p])
        self.samples = self.samples[-80:]
        self.fit()
        data = json.load(open(MODEL_FILE)) if os.path.exists(MODEL_FILE) else {}
        data[self.key] = dict(samples=self.samples, lift=self.lift, gain=self.gain)
        json.dump(data, open(MODEL_FILE, "w"), indent=1)


def piece_colour(a, pc):
    tp = pc["tp"]
    cw = (pc["x1"] - pc["x0"] + 1) / pc["w"]
    ch = (pc["y1"] - pc["y0"] + 1) / pc["h"]
    vals = []
    for x, y in pc["cells"]:
        cx = int(pc["x0"] + (x + 0.5) * cw); cy = int(pc["y0"] + (y + 0.5) * ch)
        vals.append(a[cy - 4:cy + 5, cx - 4:cx + 5].reshape(-1, 3).mean(axis=0))
    return np.mean(vals, axis=0)


def cell_centroid(cells):
    return (np.mean([x + 0.5 for x, _ in cells]), np.mean([y + 0.5 for _, y in cells]))


def tray_centroid(pc):
    cw = (pc["x1"] - pc["x0"] + 1) / pc["w"]
    ch = (pc["y1"] - pc["y0"] + 1) / pc["h"]
    mx, my = cell_centroid(pc["cells"])
    return pc["x0"] + mx * cw, pc["y0"] + my * ch


def grab_point(pc):
    """Centre of the piece cell closest to the bbox centre (always on the piece)."""
    cw = (pc["x1"] - pc["x0"] + 1) / pc["w"]
    ch = (pc["y1"] - pc["y0"] + 1) / pc["h"]
    best = None
    for x, y in pc["cells"]:
        px, py = pc["x0"] + (x + 0.5) * cw, pc["y0"] + (y + 0.5) * ch
        d = (px - pc["cx"]) ** 2 + (py - pc["cy"]) ** 2
        if best is None or d < best[0]:
            best = (d, px, py)
    return best[1], best[2]


def held_centroid(before, now, colour, limit_y, window=None):
    """Centroid of pixels that changed since `before` and match the piece colour.
    window=(x0, y0, x1, y1) restricts the search (keeps banner ads and far-away
    effects out)."""
    d = np.abs(now.astype(np.int32) - before.astype(np.int32)).sum(axis=2) > 60
    c = np.abs(now.astype(np.int32) - colour.astype(np.int32)).sum(axis=2) < 110
    m = d & c
    m[int(limit_y):] = False
    if window is not None:
        x0, y0, x1, y1 = [int(v) for v in window]
        w = np.zeros_like(m)
        w[max(0, y0):max(0, y1), max(0, x0):max(0, x1)] = True
        m &= w
    ys, xs = np.nonzero(m)
    if len(xs) < 300:
        return None
    return float(xs.mean()), float(ys.mean()), int(len(xs))


class Session:
    def __init__(self, name):
        self.dir = os.path.join(OUT, name)
        os.makedirs(self.dir, exist_ok=True)
        self.n = 0
        self.log = open(os.path.join(self.dir, "log.jsonl"), "a")

    def save(self, a, tag, info):
        self.n += 1
        base = os.path.join(self.dir, f"{self.n:04d}_{tag}")
        Image.fromarray(a.astype(np.uint8)).save(base + ".png", optimize=False, compress_level=1)
        with open(base + ".json", "w") as f:
            json.dump(info, f, indent=1, default=lambda o: o.tolist() if hasattr(o, "tolist") else str(o))
        return base

    def event(self, **kw):
        kw["t"] = round(time.time(), 2)
        self.log.write(json.dumps(kw, default=str) + "\n"); self.log.flush()
        print(json.dumps(kw, default=str))


def analyse(a, empty_hint=None):
    g = vision.find_grid(a)
    if g is None:
        return None
    occ, info = vision.read_board(a, g, empty_hint=empty_hint)
    pcs = vision.tray_pieces(a, g)
    return dict(grid=g, board=occ.tolist(), empty=info["empty"], support=info["support"],
                pieces=[dict(cells=p["cells"], w=p["w"], h=p["h"], bbox=[p["x0"], p["y0"], p["x1"], p["y1"]],
                             tp=p["tp"]) for p in pcs], _pcs=pcs)


def settle(did, prev_board=None, timeout=5.0, empty_hint=None):
    """Wait until two consecutive reads agree on board and tray."""
    t0 = time.time()
    last = None
    while time.time() - t0 < timeout:
        a = capture(did)
        r = analyse(a, empty_hint)
        if r is not None:
            key = (json.dumps(r["board"]), json.dumps([p["cells"] for p in r["pieces"]]))
            if last is not None and key == last[0]:
                return a, r
            last = (key, a, r)
        time.sleep(0.25)
    return (last[1], last[2]) if last else (None, None)


def place(sess, did, model, a, r, idx, row, col):
    g = r["grid"]; p = g["pitch"]
    pc = r["_pcs"][idx]
    colour = piece_colour(a, pc)
    mx, my = cell_centroid(pc["cells"])
    wc, hc_ = pc["w"], pc["h"]
    # target anchor = bbox centre x, bbox bottom y of the piece on the board
    target = (g["x0"] + (col + wc / 2) * p, g["y0"] + (row + hc_) * p)
    down = grab_point(pc)
    lim_y = g["y0"] + 8 * p + 0.2 * p
    H, W, _ = a.shape
    expected_px = len(pc["cells"]) * 0.71 * p * p

    def clamp(f):
        return min(max(f[0], 2), W - 3), min(max(f[1], 2), H - 3)

    finger = clamp(model.finger_for(down, target, p))
    steps = 4
    cmd = [f"input motionevent DOWN {int(down[0])} {int(down[1])}"]
    for k in range(1, steps + 1):
        cmd.append(f"input motionevent MOVE {int(down[0] + (finger[0] - down[0]) * k / steps)} "
                   f"{int(down[1] + (finger[1] - down[1]) * k / steps)}")
    sh("; ".join(cmd))
    released = False
    try:
        for attempt in range(4):
            time.sleep(0.3)
            now = capture(did)
            ax_, ay_ = model.predict(down, finger, p)
            win = (ax_ - wc * p / 2 - 1.5 * p, ay_ - hc_ * p - 1.5 * p, ax_ + wc * p / 2 + 1.5 * p, ay_ + 1.5 * p)
            hc = held_centroid(a, now, colour, lim_y, window=win)
            if hc is None:
                sess.event(ev="held_not_found", attempt=attempt, finger=finger)
                sess.save(now, "held_missing", dict(finger=finger, target=target))
                break
            hx, hy, npx = hc
            # convert centroid to anchor (bbox centre x, bottom y)
            anc = (hx + (wc / 2 - mx) * p, hy + (hc_ - my) * p)
            ratio = npx / expected_px
            clean = 0.8 < ratio < 1.25
            if clean:
                model.add(down, finger, anc, p)
            ex, ey = (target[0] - anc[0]) / p, (target[1] - anc[1]) / p
            sess.event(ev="aim", attempt=attempt, err=[round(ex, 3), round(ey, 3)], finger=[round(v) for v in finger],
                       lift=[round(v, 3) for v in model.lift], gain=[round(v, 3) for v in model.gain],
                       ratio=round(ratio, 2), clean=clean, cells=pc["cells"])
            sess.save(now, "held", dict(finger=finger, target=target, anchor=anc, centroid=[hx, hy], err=[ex, ey],
                                        ratio=ratio, clean=clean, down=down, cells=pc["cells"], grid=g))
            if not clean:
                if ratio > 1.25 and attempt > 0:
                    sh(f"input motionevent UP {int(finger[0])} {int(finger[1])}")
                    released = True
                    break
                finger = clamp(model.finger_for(down, target, p))
                sh(f"input motionevent MOVE {int(finger[0])} {int(finger[1])}")
                continue
            if abs(ex) < 0.2 and abs(ey) < 0.2:
                sh(f"input motionevent UP {int(finger[0])} {int(finger[1])}")
                released = True
                break
            finger = clamp((finger[0] + ex * p / model.gain[0], finger[1] + ey * p / model.gain[1]))
            sh(f"input motionevent MOVE {int(finger[0])} {int(finger[1])}")
    finally:
        if not released:
            sh(f"input motionevent MOVE {int(down[0])} {int(down[1])}; input motionevent UP {int(down[0])} {int(down[1])}")
    return released


def focus():
    s = sh("dumpsys window | grep -E 'mCurrentFocus=Window'")
    for line in s.splitlines():
        if "Window{" in line:
            return line.split()[-1].rstrip("}")
    return ""


def main():
    moves = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    name = sys.argv[2] if len(sys.argv) > 2 else time.strftime("s%Y%m%d_%H%M%S")
    sess = Session(name)
    did = display_id()
    a0 = capture(did)
    model = Model(f"{a0.shape[1]}x{a0.shape[0]}")
    empty_hint = None
    placed = 0
    fails = 0
    while placed < moves:
        fg = focus()
        if fg.startswith("com.tripledot.blockbash/") and "UnityPlayerActivity" not in fg:
            sess.event(ev="ad_activity", act=fg)
            sess.save(capture(did), "ad", dict(activity=fg))
            time.sleep(1.0); sh("input keyevent BACK"); time.sleep(2.0)
            continue
        if not fg.startswith("com.tripledot.blockbash/"):
            sess.event(ev="not_foreground", act=fg); break
        a, r = settle(did, empty_hint=empty_hint)
        if r is None or not r["pieces"] or r["support"] < 1:
            base = sess.save(a if a is not None else a0, "unknown", dict(r={k: v for k, v in (r or {}).items() if k != "_pcs"}))
            sess.event(ev="not_gameplay", frame=base); break
        if empty_hint is None and r["support"] >= 8:
            empty_hint = r["empty"]
        pieces = [p["cells"] for p in r["pieces"]]
        plan, score = solver.solve(r["board"], pieces)
        info = {k: v for k, v in r.items() if k != "_pcs"}
        info["plan"] = plan; info["score"] = score
        base = sess.save(a, "static", info)
        sess.event(ev="read", frame=os.path.basename(base), board="".join("".join(map(str, row)) for row in r["board"]),
                   pieces=pieces, plan=plan)
        if not plan:
            sess.event(ev="no_move"); break
        idx, row, col = plan[0]
        before_bits = solver.board_to_bits(r["board"])
        blocks = solver.board_to_bits(r["board"], value=1)
        obs = solver.board_to_bits(r["board"], value=2)
        mask = 0
        for x, y in pieces[idx]:
            mask |= 1 << ((row + y) * 8 + (col + x))
        expect_blocks, lines = solver.apply(blocks, mask)
        expect = expect_blocks | obs
        ok = place(sess, did, model, a, r, idx, row, col)
        a2, r2 = settle(did, empty_hint=empty_hint)
        if r2 is None:
            sess.event(ev="after_unreadable"); break
        got = solver.board_to_bits(r2["board"])
        tray_changed = [p["cells"] for p in r2["pieces"]] != pieces
        if got == expect:
            placed += 1; fails = 0
            sess.event(ev="placed", n=placed, piece=idx, at=[row, col], lines=lines)
        elif got == before_bits and not tray_changed:
            fails += 1
            sess.event(ev="rejected", released=ok, fails=fails)
            if fails >= 4:
                break
        else:
            placed += 1
            diff = bin(got ^ expect).count("1")
            sess.save(a2, "mismatch", dict(expect=solver.bits_to_board(expect), got=r2["board"], lines=lines))
            sess.event(ev="mismatch", n=placed, cells=diff, lines=lines, tray_changed=tray_changed)
    sess.event(ev="done", placed=placed)


if __name__ == "__main__":
    main()
