"""Zero-dependency pure-Python QR Code generator (Byte mode, EC Level L, Versions 1-6)."""

from __future__ import annotations

from typing import List, Optional, Tuple

# (version, total_data_codewords, ec_codewords_per_block, alignment_centers)
_VERSION_SPEC: List[Tuple[int, int, int, Tuple[int, ...]]] = [
    (1, 19, 7, ()),
    (2, 34, 10, (6, 18)),
    (3, 55, 15, (6, 22)),
    (4, 80, 20, (6, 26)),
    (5, 108, 26, (6, 30)),
    (6, 136, 18, (6, 34)),  # V6-L uses 2 blocks of (68 data, 18 EC)
]

# GF(256) with primitive polynomial 0x11D
_GF_EXP = [0] * 512
_GF_LOG = [0] * 256
_x = 1
for _i in range(255):
    _GF_EXP[_i] = _x
    _GF_LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _GF_EXP[_i] = _GF_EXP[_i - 255]


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _GF_EXP[_GF_LOG[a] + _GF_LOG[b]]


def _rs_generator(degree: int) -> List[int]:
    poly = [1]
    for i in range(degree):
        nxt = [0] * (len(poly) + 1)
        factor = _GF_EXP[i]
        for j, coeff in enumerate(poly):
            nxt[j] ^= coeff
            nxt[j + 1] ^= _gf_mul(coeff, factor)
        poly = nxt
    return poly


def _rs_encode(data: List[int], ec_count: int) -> List[int]:
    gen = _rs_generator(ec_count)
    res = list(data) + [0] * ec_count
    for i in range(len(data)):
        coef = res[i]
        if coef != 0:
            for j in range(1, len(gen)):
                res[i + j] ^= _gf_mul(gen[j], coef)
    return res[len(data):]


def _format_bits(mask: int) -> int:
    # EC Level L = 01
    data = (0b01 << 3) | (mask & 0x7)
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ (0x537 if (rem >> 9) & 1 else 0)
    return ((data << 10) | rem) ^ 0x5412


def make_qr_matrix(text: str) -> List[List[bool]]:
    raw = text.encode("utf-8")
    spec = None
    for s in _VERSION_SPEC:
        # 4-bit mode + 8-bit length + 8*len(raw) + 4-bit terminator
        if len(raw) + 2 <= s[1]:
            spec = s
            break
    if spec is None:
        raw = raw[:132]
        spec = _VERSION_SPEC[-1]

    ver, data_cw, ec_per_block, align = spec
    size = 17 + 4 * ver

    # Build bit stream
    bits: List[int] = []
    def _append_bits(val: int, length: int) -> None:
        for i in range(length - 1, -1, -1):
            bits.append((val >> i) & 1)

    _append_bits(0b0100, 4)        # Byte mode
    _append_bits(len(raw), 8)
    for b in raw:
        _append_bits(b, 8)
    cap_bits = data_cw * 8
    _append_bits(0, min(4, cap_bits - len(bits)))
    while len(bits) % 8 != 0:
        bits.append(0)
    codewords = [0] * (len(bits) // 8)
    for i in range(len(codewords)):
        v = 0
        for j in range(8):
            v = (v << 1) | bits[i * 8 + j]
        codewords[i] = v
    pad_bytes = (0xEC, 0x11)
    pi = 0
    while len(codewords) < data_cw:
        codewords.append(pad_bytes[pi & 1])
        pi += 1

    # RS blocks (Version 1-5: 1 block; Version 6-L: 2 blocks of 68 data + 18 EC)
    if ver == 6:
        b1, b2 = codewords[:68], codewords[68:]
        e1, e2 = _rs_encode(b1, ec_per_block), _rs_encode(b2, ec_per_block)
        final_cw: List[int] = []
        for i in range(68):
            final_cw.append(b1[i])
            final_cw.append(b2[i])
        for i in range(ec_per_block):
            final_cw.append(e1[i])
            final_cw.append(e2[i])
    else:
        final_cw = codewords + _rs_encode(codewords, ec_per_block)

    # Create module matrix & function mask
    grid: List[List[Optional[bool]]] = [[None] * size for _ in range(size)]
    is_func = [[False] * size for _ in range(size)]

    def _set_func(r: int, c: int, val: bool) -> None:
        if 0 <= r < size and 0 <= c < size:
            grid[r][c] = val
            is_func[r][c] = True

    def _draw_finder(r0: int, c0: int) -> None:
        for dr in range(-1, 8):
            for dc in range(-1, 8):
                r, c = r0 + dr, c0 + dc
                if 0 <= r < size and 0 <= c < size:
                    dark = (
                        (0 <= dr <= 6 and 0 <= dc <= 6)
                        and (dr in (0, 6) or dc in (0, 6) or (2 <= dr <= 4 and 2 <= dc <= 4))
                    )
                    _set_func(r, c, dark)

    _draw_finder(0, 0)
    _draw_finder(0, size - 7)
    _draw_finder(size - 7, 0)

    # Timing patterns
    for i in range(8, size - 8):
        _set_func(6, i, i % 2 == 0)
        _set_func(i, 6, i % 2 == 0)

    # Alignment patterns
    for r0 in align:
        for c0 in align:
            if is_func[r0][c0]:
                continue
            for dr in range(-2, 3):
                for dc in range(-2, 3):
                    dark = max(abs(dr), abs(dc)) != 1
                    _set_func(r0 + dr, c0 + dc, dark)

    # Reserve format info & dark module
    for i in range(9):
        if i != 6:
            _set_func(8, i, False)
            _set_func(i, 8, False)
    for i in range(8):
        _set_func(8, size - 1 - i, False)
        _set_func(size - 1 - i, 8, False)
    _set_func(size - 8, 8, True)

    # Place data bits
    all_bits: List[int] = []
    for cw in final_cw:
        for b in range(7, -1, -1):
            all_bits.append((cw >> b) & 1)
    bi = 0
    up = True
    col = size - 1
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if up else range(size)
        for row in rows:
            for c in (col, col - 1):
                if not is_func[row][c]:
                    val = bool(all_bits[bi]) if bi < len(all_bits) else False
                    bi += 1
                    # Apply mask 0 ((r + c) % 2 == 0)
                    if (row + c) % 2 == 0:
                        val = not val
                    grid[row][c] = val
        up = not up
        col -= 2

    # Write format bits for mask 0
    fmt = _format_bits(0)
    for i in range(6):
        bit = bool((fmt >> i) & 1)
        _set_func(8, i, bit)
        _set_func(size - 1 - i, 8, bit)
    _set_func(8, 7, bool((fmt >> 6) & 1))
    _set_func(8, 8, bool((fmt >> 7) & 1))
    _set_func(7, 8, bool((fmt >> 8) & 1))
    for i in range(9, 15):
        bit = bool((fmt >> i) & 1)
        _set_func(14 - i, 8, bit)
        _set_func(8, size - 15 + i, bit)
    _set_func(size - 8, 8, True)

    return [[bool(cell) for cell in row] for row in grid]


def make_qr_svg(text: str, fg: str = "#001D33", bg: str = "#FFFFFF", quiet: int = 3) -> str:
    mat = make_qr_matrix(text)
    n = len(mat)
    vb = n + quiet * 2
    rects = []
    for r in range(n):
        for c in range(n):
            if mat[r][c]:
                rects.append(f'<rect x="{c + quiet}" y="{r + quiet}" width="1" height="1" rx="0.18"/>')
    body = "".join(rects)
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vb} {vb}" shape-rendering="crispEdges">'
        f'<rect width="{vb}" height="{vb}" fill="{bg}" rx="2"/>'
        f'<g fill="{fg}">{body}</g></svg>'
    )
