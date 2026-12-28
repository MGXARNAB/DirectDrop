package com.mgxarnab.directdrop.util;

import android.graphics.Bitmap;
import android.graphics.Color;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

// ISO/IEC 18004 QR encoder (ECC level M, versions 1-10)
public final class QrEncoder {
    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    private static final int[][] VER_M = {
            {1, 10, 1, 16, 0, 0},
            {2, 16, 1, 28, 0, 0},
            {3, 26, 1, 44, 0, 0},
            {4, 18, 2, 32, 0, 0},
            {5, 24, 2, 43, 0, 0},
            {6, 16, 4, 27, 0, 0},
            {7, 18, 4, 31, 0, 0},
            {8, 22, 2, 38, 2, 39},
            {9, 22, 3, 36, 2, 37},
            {10, 26, 4, 43, 1, 44}
    };

    private static final int[][] ALIGNS = {
            {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
            {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}
    };

    private static final int[] FORMAT_M = {
            0x5412, 0x5125, 0x5e7c, 0x5b4b, 0x45f9, 0x40ce, 0x4f97, 0x4aa0
    };

    private static final int[] VERSION_INFO = {
            0, 0, 0, 0, 0, 0, 0, 0x07c94, 0x085bc, 0x09a99, 0x0a4d3
    };

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    private QrEncoder() {}

    private static int gfMul(int a, int b) {
        return (a == 0 || b == 0) ? 0 : EXP[LOG[a] + LOG[b]];
    }

    private static int[] rsGen(int ecCount) {
        int[] poly = new int[]{1};
        for (int i = 0; i < ecCount; i++) {
            int[] next = new int[poly.length + 1];
            int factor = EXP[i];
            for (int j = 0; j < poly.length; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= gfMul(poly[j], factor);
            }
            poly = next;
        }
        return poly;
    }

    private static int[] rsEncode(int[] data, int ecCount) {
        int[] gen = rsGen(ecCount);
        int[] res = new int[data.length + ecCount];
        System.arraycopy(data, 0, res, 0, data.length);
        for (int i = 0; i < data.length; i++) {
            int coef = res[i];
            if (coef != 0) {
                for (int j = 1; j < gen.length; j++) {
                    res[i + j] ^= gfMul(gen[j], coef);
                }
            }
        }
        int[] ec = new int[ecCount];
        System.arraycopy(res, data.length, ec, 0, ecCount);
        return ec;
    }

    public static byte[][] encodeMatrix(String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int chosenIdx = -1;
        for (int i = 0; i < VER_M.length; i++) {
            int[] row = VER_M[i];
            int dataCap = row[2] * row[3] + row[4] * row[5];
            int headerBits = 4 + (row[0] <= 9 ? 8 : 16);
            if (headerBits + raw.length * 8 <= dataCap * 8) {
                chosenIdx = i;
                break;
            }
        }
        if (chosenIdx < 0) throw new IllegalArgumentException("QR payload too long");

        int[] row = VER_M[chosenIdx];
        int ver = row[0], ecB = row[1], g1b = row[2], g1d = row[3], g2b = row[4], g2d = row[5];
        int dataCap = g1b * g1d + g2b * g2d;

        int[] bits = new int[dataCap * 8];
        int bitLen = 0;
        bitLen = pushBits(bits, bitLen, 0b0100, 4);
        bitLen = pushBits(bits, bitLen, raw.length, ver <= 9 ? 8 : 16);
        for (byte b : raw) bitLen = pushBits(bits, bitLen, b & 0xFF, 8);
        bitLen = pushBits(bits, bitLen, 0, Math.min(4, dataCap * 8 - bitLen));
        while (bitLen % 8 != 0) bits[bitLen++] = 0;

        int[] dataBytes = new int[dataCap];
        int byteCount = bitLen / 8;
        for (int i = 0; i < byteCount; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | bits[i * 8 + j];
            dataBytes[i] = v;
        }
        int[] pad = new int[]{0xec, 0x11};
        for (int i = byteCount, p = 0; i < dataCap; i++, p++) dataBytes[i] = pad[p & 1];

        List<int[]> blocksD = new ArrayList<>();
        List<int[]> blocksE = new ArrayList<>();
        int pos = 0;
        int[][] groups = new int[][]{{g1b, g1d}, {g2b, g2d}};
        for (int[] g : groups) {
            for (int k = 0; k < g[0]; k++) {
                int[] blk = new int[g[1]];
                System.arraycopy(dataBytes, pos, blk, 0, g[1]);
                pos += g[1];
                blocksD.add(blk);
                blocksE.add(rsEncode(blk, ecB));
            }
        }

        int maxD = Math.max(g1d, g2d);
        List<Integer> codewords = new ArrayList<>(dataCap + (g1b + g2b) * ecB);
        for (int i = 0; i < maxD; i++) {
            for (int[] b : blocksD) if (i < b.length) codewords.add(b[i]);
        }
        for (int i = 0; i < ecB; i++) {
            for (int[] e : blocksE) codewords.add(e[i]);
        }

        int size = ver * 4 + 17;
        byte[][] mat = new byte[size][size];
        boolean[][] func = new boolean[size][size];

        placeFinder(mat, func, size, 0, 0);
        placeFinder(mat, func, size, 0, size - 7);
        placeFinder(mat, func, size, size - 7, 0);
        for (int i = 8; i < size - 8; i++) {
            setFunc(mat, func, size, 6, i, (i & 1) == 0);
            setFunc(mat, func, size, i, 6, (i & 1) == 0);
        }
        for (int ar : ALIGNS[chosenIdx]) {
            for (int ac : ALIGNS[chosenIdx]) {
                if (func[ar][ac]) continue;
                for (int dr = -2; dr <= 2; dr++) {
                    for (int dc = -2; dc <= 2; dc++) {
                        setFunc(mat, func, size, ar + dr, ac + dc, Math.max(Math.abs(dr), Math.abs(dc)) != 1);
                    }
                }
            }
        }
        for (int i = 0; i < 9; i++) {
            if (i != 6) {
                setFunc(mat, func, size, 8, i, false);
                setFunc(mat, func, size, i, 8, false);
            }
        }
        for (int i = 0; i < 8; i++) {
            setFunc(mat, func, size, 8, size - 1 - i, false);
            setFunc(mat, func, size, size - 1 - i, 8, false);
        }
        setFunc(mat, func, size, size - 8, 8, true);
        if (ver >= 7) {
            int vbits = VERSION_INFO[ver];
            for (int i = 0; i < 18; i++) {
                boolean bit = ((vbits >> i) & 1) == 1;
                int r = i / 3, c = size - 11 + (i % 3);
                setFunc(mat, func, size, r, c, bit);
                setFunc(mat, func, size, c, r, bit);
            }
        }

        int totalCwBits = codewords.size() * 8;
        int bidx = 0;
        boolean up = true;
        for (int col = size - 1; col > 0; col -= 2) {
            if (col == 6) col--;
            for (int step = 0; step < size; step++) {
                int r = up ? (size - 1 - step) : step;
                for (int dc = 0; dc >= -1; dc--) {
                    int c = col + dc;
                    if (!func[r][c]) {
                        int val = 0;
                        if (bidx < totalCwBits) {
                            int cw = codewords.get(bidx >> 3);
                            val = (cw >> (7 - (bidx & 7))) & 1;
                            bidx++;
                        }
                        mat[r][c] = (byte) val;
                    }
                }
            }
            up = !up;
        }

        int[][] c1 = {{8, 0}, {8, 1}, {8, 2}, {8, 3}, {8, 4}, {8, 5}, {8, 7}, {8, 8}, {7, 8}, {5, 8}, {4, 8}, {3, 8}, {2, 8}, {1, 8}, {0, 8}};
        int[][] c2 = {{size - 1, 8}, {size - 2, 8}, {size - 3, 8}, {size - 4, 8}, {size - 5, 8}, {size - 6, 8}, {size - 7, 8},
                {8, size - 8}, {8, size - 7}, {8, size - 6}, {8, size - 5}, {8, size - 4}, {8, size - 3}, {8, size - 2}, {8, size - 1}};

        byte[][] bestGrid = null;
        int bestScore = Integer.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            byte[][] grid = new byte[size][size];
            for (int r = 0; r < size; r++) {
                System.arraycopy(mat[r], 0, grid[r], 0, size);
                for (int c = 0; c < size; c++) {
                    if (!func[r][c] && maskBit(m, r, c)) grid[r][c] ^= 1;
                }
            }
            int fmt = FORMAT_M[m];
            for (int i = 0; i < 15; i++) {
                byte bit = (byte) ((fmt >> (14 - i)) & 1);
                grid[c1[i][0]][c1[i][1]] = bit;
                grid[c2[i][0]][c2[i][1]] = bit;
            }
            int score = penaltyScore(grid, size);
            if (score < bestScore) {
                bestScore = score;
                bestGrid = grid;
            }
        }
        return bestGrid;
    }

    public static Bitmap renderBitmap(String text, int targetSizePx) {
        byte[][] grid = encodeMatrix(text);
        int n = grid.length;
        int quiet = 4;
        int total = n + quiet * 2;
        int scale = Math.max(4, targetSizePx / total);
        int px = total * scale;
        int[] pixels = new int[px * px];
        for (int i = 0; i < pixels.length; i++) pixels[i] = Color.WHITE;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (grid[r][c] == 1) {
                    int y0 = (r + quiet) * scale;
                    int x0 = (c + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        int off = (y0 + dy) * px + x0;
                        for (int dx = 0; dx < scale; dx++) pixels[off + dx] = Color.BLACK;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, px, 0, 0, px, px);
        return bmp;
    }

    private static int pushBits(int[] bits, int len, int val, int count) {
        for (int i = count - 1; i >= 0; i--) bits[len++] = (val >> i) & 1;
        return len;
    }

    private static void setFunc(byte[][] mat, boolean[][] func, int size, int r, int c, boolean val) {
        if (r >= 0 && r < size && c >= 0 && c < size) {
            mat[r][c] = (byte) (val ? 1 : 0);
            func[r][c] = true;
        }
    }

    private static void placeFinder(byte[][] mat, boolean[][] func, int size, int r0, int c0) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                boolean inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
                boolean onBorder = dr == 0 || dr == 6 || dc == 0 || dc == 6;
                boolean inCenter = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
                setFunc(mat, func, size, r0 + dr, c0 + dc, inOuter && (onBorder || inCenter));
            }
        }
    }

    private static boolean maskBit(int m, int r, int c) {
        switch (m) {
            case 0: return ((r + c) & 1) == 0;
            case 1: return (r & 1) == 0;
            case 2: return (c % 3) == 0;
            case 3: return ((r + c) % 3) == 0;
            case 4: return (((r / 2) + (c / 3)) & 1) == 0;
            case 5: return ((r * c) % 2) + ((r * c) % 3) == 0;
            case 6: return ((((r * c) % 2) + ((r * c) % 3)) & 1) == 0;
            default: return ((((r + c) % 2) + ((r * c) % 3)) & 1) == 0;
        }
    }

    private static int penaltyScore(byte[][] grid, int size) {
        int score = 0;
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (grid[r][c] == grid[r][c - 1]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (grid[r][c] == grid[r - 1][c]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                int s = grid[r][c] + grid[r][c + 1] + grid[r + 1][c] + grid[r + 1][c + 1];
                if (s == 0 || s == 4) score += 3;
            }
        }
        return score;
    }
}
