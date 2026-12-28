package com.os4.musiccover;

/** The shared keyguard layer can also be drawn behind an unlocked shade. */
final class VideoCoverPolicy {
    enum Scene { HIDDEN, EXIT, AWAKE }
    static boolean windowOnly(boolean awake, boolean doze, boolean shrunk) {
        return !awake || doze || shrunk;
    }
    static Scene scene(boolean visible, boolean suppressed, boolean leaving, boolean awake,
                       boolean doze, boolean shrunk) {
        if (!visible || suppressed || windowOnly(awake, doze, shrunk)) return Scene.HIDDEN;
        return leaving ? Scene.EXIT : Scene.AWAKE;
    }
    static float smooth(float t) {
        t = Math.min(1f, Math.max(0f, t));
        return t*t*(3f-2f*t);
    }
    static float card(float progress) { return smooth((progress - .19f) / .53f); }
    static float pill(float progress) { return 1f - smooth((progress - .55f) / .43f); }
    static boolean owns(Object current, Object expected) {
        return current != null && current == expected;
    }
}
