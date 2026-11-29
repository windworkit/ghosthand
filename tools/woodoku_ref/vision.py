"""Reference (PC-side) vision for Woodoku Blast frames.

Mirrors the algorithms used by the app so fixtures can be produced and checked
on real screencaps. Pure numpy; frames are HxWx3 arrays.
"""
import numpy as np

N = 8  # board size confirmed on device
TRAY_SCALE = 0.401  # tray cell pitch / board cell pitch (cover display)


def lum(a):
    a = a.astype(np.int32)
    return (a[..., 0] * 299 + a[..., 1] * 587 + a[..., 2] * 114) // 1000


def edge_profiles(L, x0, x1, y0, y1):
    sub = L[y0:y1, x0:x1].astype(np.int32)
    gx = np.abs(np.diff(sub, axis=1))
    gy = np.abs(np.diff(sub, axis=0))
    return gx.sum(axis=0), gy.sum(axis=1)


def _smooth(profile):
    k = np.array([1, 2, 3, 2, 1], dtype=float)
    return np.convolve(profile.astype(float), k / k.sum(), mode="same")


def _score(pr, off, p, n):
    idx = np.arange(len(pr))
    seams = np.interp(off + np.arange(n + 1) * p, idx, pr)
    centres = np.interp(off + (np.arange(n) + 0.5) * p, idx, pr)
    interior = seams[1:-1]
    return interior.mean() - centres.mean() + 0.25 * (seams[0] + seams[-1]) / 2 - 0.5 * interior.std()


def best_lattice(profile, n, pmin, pmax, step=0.5):
    pr = _smooth(profile)
    best = (-1e18, 0.0, 0.0)
    p = pmin
    while p <= pmax:
        span = p * n
        for off in range(0, int(len(pr) - span - 1)):
            s = _score(pr, off, p, n)
            if s > best[0]:
                best = (s, float(off), p)
        p += step
    # refine
    s0, off0, p0 = best
    for dp in np.arange(-1.0, 1.001, 0.05):
        for doff in np.arange(-2, 2.001, 0.25):
            o, pp = off0 + doff, p0 + dp
            if o < 0 or o + pp * n >= len(pr) - 1:
                continue
            s = _score(pr, o, pp, n)
            if s > best[0]:
                best = (s, o, pp)
    return best


def longest_runs(mask):
    """Longest run of True per column of a HxW bool mask."""
    H, W = mask.shape
    best = np.zeros(W, int); cur = np.zeros(W, int)
    for y in range(H):
        cur = np.where(mask[y], cur + 1, 0)
        best = np.maximum(best, cur)
    return best


def _frame_pairs(runs, minlen, lo, hi):
    idx = [i for i in range(len(runs)) if runs[i] >= minlen]
    best = None
    for i in idx:
        for j in idx:
            d = j - i
            if lo <= d <= hi:
                s = min(runs[i], runs[j]) + d * 0.01
                if best is None or s > best[0]:
                    best = (s, i, j)
    return best


def find_grid(a, n=N, edge_t=12):
    h, w, _ = a.shape
    L = lum(a)
    short = min(w, h)
    gx = np.abs(L[:, 2:] - L[:, :-2])
    gy = np.abs(L[2:, :] - L[:-2, :])
    rv = longest_runs(gx > edge_t)
    rh = longest_runs((gy > edge_t).T)
    vx = _frame_pairs(rv, short * 0.3, short * 0.45, w)
    if vx is None:
        return None
    _, xl, xr = vx
    xl += 1; xr += 1
    W = xr - xl
    hy = _frame_pairs(rh, short * 0.3, W * 0.97, W * 1.03)
    if hy is None:
        return None
    _, yt, yb = hy
    yt += 1; yb += 1
    H = yb - yt
    # lattice: cells centred inside the frame; pitch in [0.92, 1.0] * inner/n
    _, xprof = edge_profiles(L, xl, xr, yt, yb)[0], None
    gxp, gyp = edge_profiles(L, xl, xr, yt, yb)
    prx, pry = _smooth(gxp), _smooth(gyp)
    best = None
    for p in np.arange(min(W, H) / n * 0.90, min(W, H) / n * 1.0001, 0.1):
        ox = (W - n * p) / 2
        oy = (H - n * p) / 2
        s = _score(prx, ox, p, n) + _score(pry, oy, p, n)
        if best is None or s > best[0]:
            best = (s, p, ox, oy)
    s, p, ox, oy = best
    # joint refinement: pitch +-1.5 px, offsets +-4 px (frames with thick or
    # asymmetric borders are not perfectly centred)
    for pp in np.arange(p - 1.5, p + 1.501, 0.05):
        cx = (W - n * pp) / 2; cy = (H - n * pp) / 2
        bx = max(((_score(prx, cx + d, pp, n), cx + d) for d in np.arange(-4, 4.01, 0.25)))
        by = max(((_score(pry, cy + d, pp, n), cy + d) for d in np.arange(-4, 4.01, 0.25)))
        if bx[0] + by[0] > s:
            s, p, ox, oy = bx[0] + by[0], pp, bx[1], by[1]
    return dict(x0=float(xl + ox), y0=float(yt + oy), pitch=float(p), frame=(int(xl), int(yt), int(xr), int(yb)), score=float(s))


def cell_stats(a, g, r, c, frac=0.5):
    p = g["pitch"]
    cx = g["x0"] + (c + 0.5) * p
    cy = g["y0"] + (r + 0.5) * p
    hw = p * frac / 2
    sub = a[int(cy - hw):int(cy + hw), int(cx - hw):int(cx + hw)].reshape(-1, 3).astype(float)
    return sub.mean(axis=0), sub.std(axis=0).mean()


def read_board(a, g, n=N, empty_hint=None, max_empty_value=150):
    """Occupancy by clustering low-variance cell centres. The empty cluster is the
    most populous dark (value < max_empty_value) flat cluster; obstacles and
    blocks are everything else."""
    means = np.zeros((n, n, 3))
    stds = np.zeros((n, n))
    for r in range(n):
        for c in range(n):
            means[r, c], stds[r, c] = cell_stats(a, g, r, c)
    flat = means.reshape(-1, 3)
    sflat = stds.reshape(-1)
    clusters = []  # [centre, members]
    for i in np.argsort(sflat):
        if sflat[i] > 8 or flat[i].max() > max_empty_value:
            continue
        for cl in clusters:
            if np.abs(cl[0] - flat[i]).sum() < 24:
                cl[1].append(i)
                cl[0] = flat[cl[1]].mean(axis=0)
                break
        else:
            clusters.append([flat[i].copy(), [i]])
    clusters.sort(key=lambda cl: -len(cl[1]))
    if empty_hint is not None:
        empty = np.array(empty_hint, float)
        support = 0
        for cl in clusters:
            if np.abs(cl[0] - empty).sum() < 24:
                support = len(cl[1])
    elif clusters:
        empty = clusters[0][0]
        support = len(clusters[0][1])
    else:
        empty = None
        support = 0
    if empty is None:
        occ = np.ones((n, n), int)
    else:
        d = np.abs(means - empty).sum(axis=2)
        occ = ((d > 30) | (stds > 12)).astype(int)
        occ = classify_obstacles(a, g, occ, means, n)
    return occ, dict(empty=None if empty is None else [round(float(v), 1) for v in empty], support=support,
                     means=means, stds=stds)


def seam_darkness(L, g, r, c, horizontal):
    """How much darker the shared border line is than both cell faces next to it.
    horizontal=True: border between (r,c) and (r,c+1); else between (r,c) and (r+1,c)."""
    p = g["pitch"]
    if horizontal:
        x = g["x0"] + (c + 1) * p
        y0, y1 = int(g["y0"] + (r + 0.2) * p), int(g["y0"] + (r + 0.8) * p)
        band = lambda xx: L[y0:y1, int(xx) - 2:int(xx) + 3].mean()
        mid, s1, s2 = band(x), band(x - 0.15 * p), band(x + 0.15 * p)
    else:
        y = g["y0"] + (r + 1) * p
        x0, x1 = int(g["x0"] + (c + 0.2) * p), int(g["x0"] + (c + 0.8) * p)
        band = lambda yy: L[int(yy) - 2:int(yy) + 3, x0:x1].mean()
        mid, s1, s2 = band(y), band(y - 0.15 * p), band(y + 0.15 * p)
    return min(s1, s2) - mid


OBSTACLE_COLOURS = [(106, 70, 153), (85, 50, 175)]  # curtain number-plate half, fabric half
OBSTACLE_TOL = 35


def classify_obstacles(a, g, occ, means, n=N, colours=OBSTACLE_COLOURS, tol=OBSTACLE_TOL):
    """Obstacle = textured cell whose centre colour matches a profile obstacle colour
    and which forms a tile with at least one matching neighbour (curtains are 2x2).
    Icons on blocks (butterflies, apples) are textured but block-coloured: blocks."""
    tex = np.zeros((n, n), bool)
    match = np.zeros((n, n), bool)
    for r in range(n):
        for c in range(n):
            tex[r, c] = occ[r, c] > 0 and cell_stats(a, g, r, c, 0.7)[1] > 18
            match[r, c] = tex[r, c] and min(np.abs(means[r, c] - np.array(col)).sum() for col in colours) < tol
    out = occ.copy()
    for r in range(n):
        for c in range(n):
            if not occ[r, c]:
                continue
            nb = any(0 <= r + dr < n and 0 <= c + dc < n and match[r + dr, c + dc]
                     for dr, dc in ((0, 1), (1, 0), (0, -1), (-1, 0)))
            out[r, c] = 2 if match[r, c] and nb else 1
    return out


def tray_pieces(a, g, n=N):
    h, w, _ = a.shape
    p = g["pitch"]
    top = int(g["y0"] + n * p + p * 0.25)
    bot = int(min(h, top + p * 3.2))
    t = a[top:bot].astype(np.int32)
    bg = np.median(t.reshape(-1, 3), axis=0)
    d = np.abs(t - bg).sum(axis=2)
    # adaptive threshold: tray background is patterned, pieces are a minority of pixels
    thr = float(np.clip(np.percentile(d, 75) * 4 + 25, 45, 120))
    m = d > thr
    # drop shadows: darker than the background with the same chromaticity
    lt = lum(t); lb = (bg[0] * 299 + bg[1] * 587 + bg[2] * 114) / 1000
    chrom = t / np.maximum(t.sum(axis=2, keepdims=True), 1)
    bchrom = bg / max(bg.sum(), 1)
    shadow = (lt < lb * 0.85) & (np.abs(chrom - bchrom).sum(axis=2) < 0.12)
    m &= ~shadow
    cols = m.sum(axis=0)
    segs, inseg, gap, s, e = [], False, 0, 0, 0
    for x in range(w):
        if cols[x] > 2:
            if not inseg:
                s = x; inseg = True
            gap = 0; e = x
        elif inseg:
            gap += 1
            if gap > p * 0.3:
                segs.append((s, e)); inseg = False
    if inseg:
        segs.append((s, e))
    pieces = []
    for s, e in segs:
        sub = m[:, s:e + 1]
        ys = np.nonzero(sub.sum(axis=1) > 2)[0]
        if len(ys) == 0:
            continue
        pieces.append(dict(x0=int(s), x1=int(e), y0=int(ys.min() + top), y1=int(ys.max() + top)))
    dims = [pc["x1"] - pc["x0"] + 1 for pc in pieces] + [pc["y1"] - pc["y0"] + 1 for pc in pieces]
    best = None
    # tray pitch = board pitch * tray scale (0.401 measured on Woodoku Blast); refine +-8%
    for tp in np.arange(p * TRAY_SCALE * 0.92, p * TRAY_SCALE * 1.08, 0.1):
        err = sum(abs(dd - (max(1, round((dd + tp * 0.05) / tp)) * tp - tp * 0.05)) for dd in dims)
        if best is None or err < best[0] - 1e-9:
            best = (err, tp)
    tp = best[1] if best else p * 0.4
    for pc in pieces:
        wc = max(1, round((pc["x1"] - pc["x0"] + 1 + tp * 0.05) / tp))
        hc = max(1, round((pc["y1"] - pc["y0"] + 1 + tp * 0.05) / tp))
        cw = (pc["x1"] - pc["x0"] + 1) / wc
        ch = (pc["y1"] - pc["y0"] + 1) / hc
        cells = []
        for yy in range(hc):
            for xx in range(wc):
                cx = int(pc["x0"] + (xx + 0.5) * cw)
                cy = int(pc["y0"] + (yy + 0.5) * ch)
                win = m[cy - top - 3:cy - top + 4, cx - 3:cx + 4]
                if win.mean() > 0.5:
                    cells.append((xx, yy))
        pc.update(w=wc, h=hc, cells=cells, tp=float(tp), cx=(pc["x0"] + pc["x1"]) / 2, cy=(pc["y0"] + pc["y1"]) / 2)
    return pieces
