/** DirectDrop — Zero-Dependency Offline ISO/IEC 18004 QR Generator (ECC Level M, V1–V10) */
const EXP = new Uint8Array(512);
const LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    EXP[i] = x; LOG[x] = i; x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
}
const gfMul = (a, b) => (a === 0 || b === 0 ? 0 : EXP[LOG[a] + LOG[b]]);
function rsGen(ecCount) {
  let poly = [1];
  for (let i = 0; i < ecCount; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const factor = EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}
function rsEncode(data, ecCount) {
  const gen = rsGen(ecCount);
  const res = [...data, ...new Array(ecCount).fill(0)];
  for (let i = 0; i < data.length; i++) {
    const coef = res[i];
    if (coef !== 0) {
      for (let j = 1; j < gen.length; j++) res[i + j] ^= gfMul(gen[j], coef);
    }
  }
  return res.slice(data.length);
}
const VER_M = [
  [1, 10, 1, 16, 0, 0, []],
  [2, 16, 1, 28, 0, 0, [6, 18]],
  [3, 26, 1, 44, 0, 0, [6, 22]],
  [4, 18, 2, 32, 0, 0, [6, 26]],
  [5, 24, 2, 43, 0, 0, [6, 30]],
  [6, 16, 4, 27, 0, 0, [6, 34]],
  [7, 18, 4, 31, 0, 0, [6, 22, 38]],
  [8, 22, 2, 38, 2, 39, [6, 24, 42]],
  [9, 22, 3, 36, 2, 37, [6, 26, 46]],
  [10, 26, 4, 43, 1, 44, [6, 28, 50]],
];
const FORMAT_M = [0x5412, 0x5125, 0x5e7c, 0x5b4b, 0x45f9, 0x40ce, 0x4f97, 0x4aa0];
const VERSION_INFO = { 7: 0x07c94, 8: 0x085bc, 9: 0x09a99, 10: 0x0a4d3 };

export function encodeQRMatrix(text) {
  const raw = new TextEncoder().encode(text);
  let chosen = null;
  for (const row of VER_M) {
    const [ver, , g1b, g1d, g2b, g2d] = row;
    const dataCap = g1b * g1d + g2b * g2d;
    const headerBits = 4 + (ver <= 9 ? 8 : 16);
    if (headerBits + raw.length * 8 <= dataCap * 8) { chosen = row; break; }
  }
  if (!chosen) throw new Error('QR payload too long');
  const [ver, ecB, g1b, g1d, g2b, g2d, aligns] = chosen;
  const dataCap = g1b * g1d + g2b * g2d;
  const bits = [];
  const push = (val, len) => { for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1); };
  push(0b0100, 4);
  push(raw.length, ver <= 9 ? 8 : 16);
  for (const b of raw) push(b, 8);
  push(0, Math.min(4, dataCap * 8 - bits.length));
  while (bits.length % 8 !== 0) bits.push(0);
  const dataBytes = [];
  for (let i = 0; i < bits.length; i += 8) {
    let v = 0; for (let j = 0; j < 8; j++) v = (v << 1) | bits[i + j];
    dataBytes.push(v);
  }
  const pad = [0xec, 0x11];
  for (let i = 0; dataBytes.length < dataCap; i++) dataBytes.push(pad[i & 1]);
  const blocksD = [], blocksE = [];
  let pos = 0;
  for (const [count, dlen] of [[g1b, g1d], [g2b, g2d]]) {
    for (let k = 0; k < count; k++) {
      const blk = dataBytes.slice(pos, pos + dlen); pos += dlen;
      blocksD.push(blk); blocksE.push(rsEncode(blk, ecB));
    }
  }
  const codewords = [];
  const maxD = Math.max(...blocksD.map((b) => b.length));
  for (let i = 0; i < maxD; i++) for (const b of blocksD) if (i < b.length) codewords.push(b[i]);
  for (let i = 0; i < ecB; i++) for (const e of blocksE) codewords.push(e[i]);
  const size = ver * 4 + 17;
  const mat = Array.from({ length: size }, () => new Uint8Array(size));
  const func = Array.from({ length: size }, () => new Uint8Array(size));
  const setFunc = (r, c, val) => {
    if (r >= 0 && r < size && c >= 0 && c < size) { mat[r][c] = val ? 1 : 0; func[r][c] = 1; }
  };
  const placeFinder = (r0, c0) => {
    for (let dr = -1; dr <= 7; dr++) for (let dc = -1; dc <= 7; dc++) {
      const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
      const onBorder = dr === 0 || dr === 6 || dc === 0 || dc === 6;
      const inCenter = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
      setFunc(r0 + dr, c0 + dc, inOuter && (onBorder || inCenter));
    }
  };
  placeFinder(0, 0); placeFinder(0, size - 7); placeFinder(size - 7, 0);
  for (let i = 8; i < size - 8; i++) { setFunc(6, i, i % 2 === 0); setFunc(i, 6, i % 2 === 0); }
  for (const ar of aligns) for (const ac of aligns) {
    if (func[ar][ac]) continue;
    for (let dr = -2; dr <= 2; dr++) for (let dc = -2; dc <= 2; dc++) {
      setFunc(ar + dr, ac + dc, Math.max(Math.abs(dr), Math.abs(dc)) !== 1);
    }
  }
  for (let i = 0; i < 9; i++) if (i !== 6) { setFunc(8, i, 0); setFunc(i, 8, 0); }
  for (let i = 0; i < 8; i++) { setFunc(8, size - 1 - i, 0); setFunc(size - 1 - i, 8, 0); }
  setFunc(size - 8, 8, 1);
  if (ver >= 7) {
    const vbits = VERSION_INFO[ver];
    for (let i = 0; i < 18; i++) {
      const bit = (vbits >> i) & 1;
      const r = Math.floor(i / 3), c = size - 11 + (i % 3);
      setFunc(r, c, bit); setFunc(c, r, bit);
    }
  }
  const cwBits = [];
  for (const cw of codewords) for (let i = 7; i >= 0; i--) cwBits.push((cw >> i) & 1);
  let bidx = 0, up = true;
  for (let col = size - 1; col > 0; col -= 2) {
    if (col === 6) col -= 1;
    for (let step = 0; step < size; step++) {
      const r = up ? size - 1 - step : step;
      for (const dc of [0, -1]) {
        const c = col + dc;
        if (!func[r][c]) mat[r][c] = bidx < cwBits.length ? cwBits[bidx++] : 0;
      }
    }
    up = !up;
  }
  const maskFn = (m, r, c) => {
    switch (m) {
      case 0: return (r + c) % 2 === 0;
      case 1: return r % 2 === 0;
      case 2: return c % 3 === 0;
      case 3: return (r + c) % 3 === 0;
      case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
      case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
      case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
      default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    }
  };
  const c1 = [[8,0],[8,1],[8,2],[8,3],[8,4],[8,5],[8,7],[8,8],[7,8],[5,8],[4,8],[3,8],[2,8],[1,8],[0,8]];
  const c2 = [[size-1,8],[size-2,8],[size-3,8],[size-4,8],[size-5,8],[size-6,8],[size-7,8],[8,size-8],[8,size-7],[8,size-6],[8,size-5],[8,size-4],[8,size-3],[8,size-2],[8,size-1]];
  let bestGrid = null, bestScore = Infinity;
  for (let m = 0; m < 8; m++) {
    const grid = mat.map((row) => Uint8Array.from(row));
    for (let r = 0; r < size; r++) for (let c = 0; c < size; c++) if (!func[r][c] && maskFn(m, r, c)) grid[r][c] ^= 1;
    const fmt = FORMAT_M[m];
    for (let i = 0; i < 15; i++) {
      const bit = (fmt >> (14 - i)) & 1;
      grid[c1[i][0]][c1[i][1]] = bit; grid[c2[i][0]][c2[i][1]] = bit;
    }
    let score = 0;
    for (let r = 0; r < size; r++) {
      let run = 1;
      for (let c = 1; c < size; c++) {
        if (grid[r][c] === grid[r][c - 1]) { run++; if (run === 5) score += 3; else if (run > 5) score += 1; } else run = 1;
      }
    }
    for (let c = 0; c < size; c++) {
      let run = 1;
      for (let r = 1; r < size; r++) {
        if (grid[r][c] === grid[r - 1][c]) { run++; if (run === 5) score += 3; else if (run > 5) score += 1; } else run = 1;
      }
    }
    for (let r = 0; r < size - 1; r++) for (let c = 0; c < size - 1; c++) {
      const s = grid[r][c] + grid[r][c + 1] + grid[r + 1][c] + grid[r + 1][c + 1];
      if (s === 0 || s === 4) score += 3;
    }
    if (score < bestScore) { bestScore = score; bestGrid = grid; }
  }
  return bestGrid;
}

export function renderQRToCanvas(canvas, text, { size = 196, dark, light } = {}) {
  const grid = encodeQRMatrix(text);
  const n = grid.length;
  const quiet = 4;
  const totalModules = n + quiet * 2;
  const scale = Math.max(2, Math.floor(size / totalModules));
  const px = totalModules * scale;
  canvas.width = px;
  canvas.height = px;
  const ctx = canvas.getContext('2d');
  ctx.imageSmoothingEnabled = false;
  ctx.fillStyle = light || 'white';
  ctx.fillRect(0, 0, px, px);
  ctx.fillStyle = dark || 'black';
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (grid[r][c]) ctx.fillRect((c + quiet) * scale, (r + quiet) * scale, scale, scale);
    }
  }
}
