// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook;

/** Build a low-resolution patch under the subject before the glass shader
 * displaces pixels. Clear pixels outside the patch preserve full photo detail. */
final class WallpaperMask {
    static boolean fill(int[] pixels, int[] mask, int w, int h) {
        int size = w * h;
        int[] queue = new int[size];
        int tail = 0;
        // Keep a safety margin around the soft edges of hair and clothing.
        for (int i = 0; i < size; i++) {
            if ((mask[i] >>> 24) < 12) continue;
            int x = i % w, y = i / w;
            for (int j = Math.max(0, y - 1); j <= Math.min(h - 1, y + 1); j++) {
                for (int k = Math.max(0, x - 1); k <= Math.min(w - 1, x + 1); k++) {
                    pixels[j * w + k] = 0;
                }
            }
        }
        for (int i = 0; i < size; i++) {
            mask[i] = pixels[i] == 0 ? 1 : 0;
            if (mask[i] == 0) queue[tail++] = i;
        }
        if (tail == 0 || tail == size) return false;
        // Multi-source flood fill from the nearest visible background.
        for (int head = 0; head < tail; head++) {
            int i = queue[head], x = i % w;
            if (x > 0) tail = extend(pixels, queue, tail, i, i - 1);
            if (x + 1 < w) tail = extend(pixels, queue, tail, i, i + 1);
            if (i >= w) tail = extend(pixels, queue, tail, i, i - w);
            if (i + w < size) tail = extend(pixels, queue, tail, i, i + w);
        }
        for (int i = 0; i < size; i++) if (mask[i] == 0) pixels[i] = 0;
        return true;
    }

    private static int extend(int[] pixels, int[] queue, int tail, int from, int to) {
        if (pixels[to] == 0) {
            pixels[to] = pixels[from];
            queue[tail++] = to;
        }
        return tail;
    }
}
