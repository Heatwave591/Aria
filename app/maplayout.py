"""Turn a vacuum's per-room floor cells into clean, aligned rectangular tiles.

The vacuum's own map is a noisy pixel grid. For a tidy "tile" view we reduce each room to a
rectangle (its trimmed bounding box), snap nearly-equal edges together so neighbours share a
border, and then make sure no two tiles overlap. Pure functions, so they're testable without
a vacuum.

Coordinates are map-grid cells, y pointing down (same space as the vacuum's own map image,
which is this grid scaled up).
"""
from __future__ import annotations

from collections import Counter
from typing import Iterable

Rect = tuple[int, int, int, int]  # x0, y0, x1, y1 (x1/y1 exclusive)


def trimmed_bbox(cells: Iterable[tuple[int, int]], min_share: float = 0.12) -> Rect | None:
    """Bounding box of a room's cells, ignoring thin strays: a column/row only counts if it holds at
    least `min_share` of the busiest column/row (and at least 2 cells)."""
    cols: Counter[int] = Counter()
    rows: Counter[int] = Counter()
    for x, y in cells:
        cols[x] += 1
        rows[y] += 1
    if not cols:
        return None
    col_min = max(2, int(max(cols.values()) * min_share))
    row_min = max(2, int(max(rows.values()) * min_share))
    xs = [x for x, n in cols.items() if n >= col_min] or list(cols)
    ys = [y for y, n in rows.items() if n >= row_min] or list(rows)
    return min(xs), min(ys), max(xs) + 1, max(ys) + 1


def _snap_values(values: list[int], threshold: int) -> dict[int, int]:
    """Map each value to the (rounded) mean of its cluster; values within `threshold` of the
    previous one share a cluster."""
    mapping: dict[int, int] = {}
    cluster: list[int] = []

    def flush() -> None:
        if cluster:
            target = round(sum(cluster) / len(cluster))
            for v in cluster:
                mapping[v] = target

    for v in sorted(set(values)):
        if cluster and v - cluster[-1] > threshold:
            flush()
            cluster = []
        cluster.append(v)
    flush()
    return mapping


def snap_edges(rects: dict[int, Rect], threshold: int = 6) -> dict[int, Rect]:
    """Align edges: left/right edges that are close together become the same x, same for y."""
    xmap = _snap_values([v for r in rects.values() for v in (r[0], r[2])], threshold)
    ymap = _snap_values([v for r in rects.values() for v in (r[1], r[3])], threshold)
    out = {}
    for rid, (x0, y0, x1, y1) in rects.items():
        nx0, nx1, ny0, ny1 = xmap[x0], xmap[x1], ymap[y0], ymap[y1]
        if nx1 - nx0 >= 2 and ny1 - ny0 >= 2:  # never let snapping collapse a tile
            out[rid] = (nx0, ny0, nx1, ny1)
        else:
            out[rid] = (x0, y0, x1, y1)
    return out


def _overlap(a: Rect, b: Rect) -> Rect | None:
    x0, y0, x1, y1 = max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])
    return (x0, y0, x1, y1) if x0 < x1 and y0 < y1 else None


def resolve_overlaps(
    rects: dict[int, Rect], cells: dict[int, set[tuple[int, int]]], max_rounds: int = 20
) -> dict[int, Rect]:
    """Give each overlapped area to the room that owns more floor cells there; the other tile
    pulls back its nearest edge so the two tiles just touch."""
    rects = dict(rects)
    ids = sorted(rects)
    for _ in range(max_rounds):
        changed = False
        for i, a in enumerate(ids):
            for b in ids[i + 1:]:
                ov = _overlap(rects[a], rects[b])
                if ov is None:
                    continue
                ox0, oy0, ox1, oy1 = ov
                in_a = sum(1 for x, y in cells.get(a, ()) if ox0 <= x < ox1 and oy0 <= y < oy1)
                in_b = sum(1 for x, y in cells.get(b, ()) if ox0 <= x < ox1 and oy0 <= y < oy1)
                if in_a != in_b:
                    winner, loser = (a, b) if in_a > in_b else (b, a)
                else:  # no evidence either way: the smaller, more specific room keeps the area
                    winner, loser = (a, b) if _area(rects[a]) <= _area(rects[b]) else (b, a)
                cut = _pull_back(rects[loser], ov)
                if cut == rects[loser]:
                    continue  # can't be fixed without erasing the tile; leave it
                rects[loser] = cut
                changed = True
        if not changed:
            break
    return rects


def _area(r: Rect) -> int:
    return (r[2] - r[0]) * (r[3] - r[1])


def _pull_back(loser: Rect, ov: Rect) -> Rect:
    """Cut `loser` just clear of the overlap `ov`, choosing the cut that keeps the most area."""
    lx0, ly0, lx1, ly1 = loser
    ox0, oy0, ox1, oy1 = ov
    options = []
    if ox0 - lx0 >= 2:
        options.append((lx0, ly0, ox0, ly1))  # keep the part left of the overlap
    if lx1 - ox1 >= 2:
        options.append((ox1, ly0, lx1, ly1))  # keep the part right of it
    if oy0 - ly0 >= 2:
        options.append((lx0, ly0, lx1, oy0))  # keep the part above it
    if ly1 - oy1 >= 2:
        options.append((lx0, oy1, lx1, ly1))  # keep the part below it
    return max(options, key=_area) if options else loser


def tiles_from_boxes(
    boxes: dict[int, Rect], room_cells: dict[int, set[tuple[int, int]]] | None = None, snap: int = 6
) -> dict[int, Rect]:
    """Align and de-overlap rooms given only their boxes (cells, if known, decide who owns overlaps)."""
    return resolve_overlaps(snap_edges(boxes, snap), room_cells or {})


def build_tiles(room_cells: dict[int, set[tuple[int, int]]], snap: int = 6) -> dict[int, Rect]:
    """room id -> aligned, non-overlapping rectangle."""
    boxes = {rid: b for rid, c in room_cells.items() if (b := trimmed_bbox(c)) is not None}
    return tiles_from_boxes(boxes, room_cells, snap)
