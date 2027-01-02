// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook;

/** Pixel geometry shared by the wallpaper texture, its initial crop and pinch bounds. */
final class WallpaperFrame {
    final int width, height, top, fade;
    final float scale;

    WallpaperFrame(int w, int h, int screenWidth, int screenHeight) {
        float fullHeight = w * ((float) screenHeight / screenWidth);
        float visible = Math.min(h, fullHeight);
        // Allow a downward drag on tall photos. Leave at least 62% of the
        // viewport for the image even when the source is a wide panorama.
        float padding = Math.min(visible * .6f, Math.max(visible * .38f, fullHeight - h));
        scale = (float) Math.min(1.0, Math.min(4096.0 / Math.max(w, h + padding),
                Math.sqrt(6_000_000.0 / (w * (h + padding)))));
        width = Math.max(1, Math.round(w * scale));
        height = Math.max(1, Math.round(h * scale));
        top = Math.max(1, Math.round(padding * scale));
        fade = Math.min(height, Math.max(1, Math.round(visible * scale * .14f)));
    }

    // Native center-crop may entirely hide the extension on a tall photo.
    // Keep the original photo's top edge at least 18% down in that case.
    static float startY(float viewportHeight, int imageHeight, int top) {
        return Math.max(0, Math.min((imageHeight - viewportHeight) * .5f, top - viewportHeight * .18f));
    }

    // Map the drawable into the visible photo, then apply the crop matrix.
    // Drawable dimensions may include a density conversion or a canvas downsample.
    static void mapSubject(float[] m, int w, int h, int top, int dw, int dh) {
        float sx = (float) w / dw;
        float sy = (float) (h - top) / dh;
        m[2] += top * m[1];
        m[5] += top * m[4];
        m[0] *= sx;
        m[3] *= sx;
        m[1] *= sy;
        m[4] *= sy;
    }

    // The vertical glass shader adds a horizontal scale about screen center.
    // Clamp the actual crop, then put that extra scale back for the GL renderer.
    static void constrain(float[] m, int w, int h, int screenWidth, int screenHeight) {
        if (!(m[0] > 0 && m[4] > 0)) return;
        float ratio = m[0] / m[4];
        float cx = screenWidth * .5f;
        float cy = screenHeight * .5f;
        float scale = Math.max(m[4], Math.max((float) screenWidth / w, (float) screenHeight / h));
        float factor = scale / m[4];
        float x = cx + (m[2] - cx) / ratio * factor;
        float y = cy + (m[5] - cy) * factor;
        x = Math.min(0, Math.max(screenWidth - w * scale, x));
        y = Math.min(0, Math.max(screenHeight - h * scale, y));
        m[0] = scale * ratio;
        m[4] = scale;
        m[2] = cx + (x - cx) * ratio;
        m[5] = y;
    }
}
