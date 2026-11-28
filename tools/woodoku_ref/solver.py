"""Bitboard block-puzzle solver for an n x n board (reference for the app's solver)."""
import itertools

N = 8


def masks(n=N):
    rows = [sum(1 << (r * n + c) for c in range(n)) for r in range(n)]
    cols = [sum(1 << (r * n + c) for r in range(n)) for c in range(n)]
    return rows, cols


ROWS, COLS = masks()
FULL = (1 << (N * N)) - 1


def board_to_bits(occ, n=N, value=None):
    """value=None: any non-empty cell; otherwise only cells equal to value."""
    b = 0
    for r in range(n):
        for c in range(n):
            v = occ[r][c]
            if (v if value is None else v == value):
                b |= 1 << (r * n + c)
    return b


def bits_to_board(b, n=N):
    return [[(b >> (r * n + c)) & 1 for c in range(n)] for r in range(n)]


def placements(cells, n=N):
    """All (r, c, mask) placements of a cell list [(x, y), ...] (x=col, y=row)."""
    w = max(x for x, _ in cells) + 1
    h = max(y for _, y in cells) + 1
    out = []
    for r in range(n - h + 1):
        for c in range(n - w + 1):
            m = 0
            for x, y in cells:
                m |= 1 << ((r + y) * n + (c + x))
            out.append((r, c, m))
    return out


def apply(b, m, obstacles=0):
    """Place mask m on block bits b. Lines complete only from block bits, so any line
    that contains an obstacle cell never clears (observed for Woodoku Blast curtains)."""
    b |= m
    cleared = 0
    clr = 0
    for rm in ROWS:
        if (b & rm) == rm:
            clr |= rm; cleared += 1
    for cm in COLS:
        if (b & cm) == cm:
            clr |= cm; cleared += 1
    return b & ~clr, cleared


PROBE_SHAPES = [
    [(0, 0), (1, 0), (2, 0), (0, 1), (1, 1), (2, 1), (0, 2), (1, 2), (2, 2)],  # 3x3
    [(0, 0), (1, 0), (2, 0), (3, 0), (4, 0)],
    [(0, 0), (0, 1), (0, 2), (0, 3), (0, 4)],
    [(0, 0), (1, 0), (0, 1), (1, 1)],
    [(0, 0), (1, 0), (2, 0), (0, 1), (0, 2)],
    [(0, 0), (1, 0), (2, 0), (2, 1), (2, 2)],
    [(0, 0), (0, 1), (0, 2), (1, 2), (2, 2)],
    [(2, 0), (2, 1), (2, 2), (1, 2), (0, 2)],
]
PROBE_PL = [placements(s) for s in PROBE_SHAPES]
PROBE_W = [6, 4, 4, 2, 2, 2, 2, 2]


def evaluate(b, n=N, obstacles=0):
    b = b | obstacles
    empty = n * n - bin(b).count("1")
    holes = 0
    perim = 0
    for r in range(n):
        for c in range(n):
            if (b >> (r * n + c)) & 1:
                continue
            nb = 0
            for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                rr, cc = r + dr, c + dc
                if rr < 0 or cc < 0 or rr >= n or cc >= n or (b >> (rr * n + cc)) & 1:
                    nb += 1
            perim += nb
            if nb == 4:
                holes += 1
    fit = 0
    for pl, w in zip(PROBE_PL, PROBE_W):
        if any((b & m) == 0 for _, _, m in pl):
            fit += w
    return empty * 1.0 - holes * 6.0 - perim * 0.6 + fit * 3.0


def solve(occ, pieces, n=N):
    """pieces: list of cell lists. Returns best plan: list of (piece_index, r, c), score."""
    b0 = board_to_bits(occ, n, value=1)
    obs = board_to_bits(occ, n, value=2)
    pls = [placements(p, n) for p in pieces]
    best = (-1e18, [])
    seen = {}

    def rec(b, remaining, plan, lines):
        nonlocal best
        if not remaining:
            s = lines * 40 + (lines * lines * 10) + evaluate(b, obstacles=obs)
            if s > best[0]:
                best = (s, list(plan))
            return
        key = (b, tuple(sorted(remaining)))
        if key in seen and seen[key] >= lines:
            return
        seen[key] = lines
        placed_any = False
        for i in remaining:
            for r, c, m in pls[i]:
                if (b | obs) & m:
                    continue
                placed_any = True
                nb, cl = apply(b, m)
                plan.append((i, r, c))
                rec(nb, [j for j in remaining if j != i], plan, lines + cl)
                plan.pop()
        if not placed_any:
            # dead end: score partial plan heavily penalised by unplaced pieces
            s = lines * 40 + evaluate(b, obstacles=obs) - 1000 * len(remaining)
            if s > best[0]:
                best = (s, list(plan))

    rec(b0, list(range(len(pieces))), [], 0)
    return best[1], best[0]
