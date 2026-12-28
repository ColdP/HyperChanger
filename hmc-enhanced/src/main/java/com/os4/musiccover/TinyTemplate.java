// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.view.View;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * The MIX Flip's outer screen lock screen, SystemUI's "tiny keyguard".
 *
 * Its picture is not the wallpaper engine's: each lock style (BaseTinyTemplateView) paints its
 * own crop in an ImageView (mWallpaperLayer), with an overlay and a depth subject above it, all
 * over the wallpaper window that already holds the cover. While the cover backdrop is on they
 * are hidden, so the outer screen shows the same cover the inner one does.
 *
 * shortcut: only the backdrop; the cover card, lyrics and controls are not on the outer screen
 * yet, the OEM's small media card stays.
 */
final class TinyTemplate {

    private TinyTemplate() {
    }

    private static final String CLS = "com.android.keyguard.tinyPanel.templates.BaseTinyTemplateView";
    private static final String CLS_CONTROLLER =
            "com.android.keyguard.tinyPanel.TinyKeyguardPanelViewControllerImpl";
    private static final String[] LAYERS = {"mWallpaperLayer", "mWallpaperCoverLayer", "mDepthViewLayer"};
    private static final List<WeakReference<View>> sViews = new ArrayList<>();
    /** The template picture layers this class hid behind the cover. Main thread only. */
    private static final java.util.Set<View> sHiddenLayers =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final String CLS_FACE = "com.miui.keyguard.biometrics.faceunlock.MiuiKeyguardFaceUnlockView";
    /** The outer screen's face views this class has lined up with the date. */
    private static final java.util.Set<View> sLeftFaces =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** Face views stacked by the lenses: no room for the hint, the icon alone says it. */
    private static final java.util.Set<View> sNoHint =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** Every outer screen face view the clock row has placed, by the lenses or on the row. */
    private static final java.util.Set<View> sOuterFaces =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void install(ClassLoader cl) {
        try {
            Class<?> cls = Xp.findClass(CLS, cl);
            Xp.hookAllConstructors(cls, chain -> {
                Object r = chain.proceed();
                synchronized (sViews) {
                    sViews.add(new WeakReference<>((View) chain.getThisObject()));
                }
                return r;
            });
            // The layers are made and refilled here, after a fold and on every style change.
            Xp.hookAll(cls, "bindWallpaperAndDepth", chain -> {
                Object r = chain.proceed();
                apply((View) chain.getThisObject(), covered());
                return r;
            });
            // The controller paints the template pager black on every lock screen show, under
            // the templates' own pictures; with those see-through the black would be all there is.
            Xp.hookAll(Xp.findClass(CLS_CONTROLLER, cl), "updateKeyguardWallpaperStateAnim", chain -> {
                Object r = chain.proceed();
                if (Boolean.TRUE.equals(chain.getArgs().get(1))) sync();
                return r;
            });
            // Music on: the outer player stays up through AOD and is just there on wake. The OEM
            // fades the list out on sleep and slides each row in on wake; undo both at once.
            Xp.hookAll(Xp.findClass(CLS_CONTROLLER, cl), "startWakingUpOrSleepAnimation", chain -> {
                Object r = chain.proceed();
                if (!sMediaHeld) return r;
                Object c = chain.getThisObject();
                for (String f : new String[]{"mFlipRowContainer", "mTinyNotifInfoLayer"}) {
                    Object v = Xp.getObjectField(c, f);
                    if (v instanceof View) {
                        ((View) v).animate().cancel();
                        ((View) v).setAlpha(1f);
                    }
                }
                Object rows = Xp.getObjectField(c, "mFlipRowContainerController");
                if (rows != null) Xp.callMethod(rows, "handleCancelWakeUpAnim");
                return r;
            });
            // A rotation (or density change) throws the clock's views away and inflates new ones,
            // which the row has never seen: line those up too.
            Class<?> clock = Xp.findClass("com.miui.clock.tiny.TinyMiuiClockController", cl);
            for (String m : new String[]{"changeRotation", "addClockView"}) {
                Xp.hookAll(clock, m, chain -> {
                    Object r = chain.proceed();
                    sync();
                    return r;
                });
            }
            Xp.hookAll(Xp.findClass(CLS_CLASSIC, cl), "setClockStyleInfo", chain -> {
                Object r = chain.proceed();
                View v = (View) chain.getThisObject();
                sClassic.add(v);
                try {
                    tint(v);
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "tiny clock colour left as it was: " + t);
                }
                return r;
            });
            Xp.log(Main.TAG + "tiny keyguard hooked");
        } catch (Throwable t) {
            // Every phone without an outer screen lands here.
            Xp.log(Main.TAG + "tiny keyguard not hooked: " + t);
        }
        hookFaceHint(cl);
        hookBlend(cl);
        hookEdgeCamera(cl);
        hookFaceExit(cl);
    }

    // ------------------------------------------------------------------ the camera

    /** Where the corner swipe went down, and which way it runs: away from the lenses' corner. */
    private static boolean sCorner, sFlipX, sFlipY;
    private static float sDownX, sDownY;

    /**
     * The camera button gone, its drag kept: a swipe out of the free strip beside the lenses runs
     * the OEM's own button drag, splash preview and all, and the corner the button sat in is free.
     * The OEM decides a drag is the camera's in onInterceptTouchEvent, from a touch down inside
     * the button's circle (mIsOnIconTouchDown); everything after reads only that flag. Its drag
     * counts only rightwards and upwards, from the bottom-left button: a strip on the right or at
     * the top hands it the swipe mirrored, and the preview grows from where the finger went down.
     */
    private static void hookEdgeCamera(ClassLoader cl) {
        try {
            Class<?> button = Xp.findClass("com.android.keyguard.widget.TinyCameraView", cl);
            Xp.hookAllConstructors(button, chain -> {
                Object r = chain.proceed();
                View v = (View) chain.getThisObject();
                // Off the screen rather than faded: the OEM fades it itself, and its circle, read
                // from where it is drawn, goes along and catches no touch.
                v.setTranslationX(-100000f);
                v.addOnLayoutChangeListener((x, l, t, rr, b, ol, ot, or, ob) -> x.setTranslationX(-100000f));
                return r;
            });
            Xp.hookAll(Xp.findClass("com.android.keyguard.tinyPanel.TinyKeyguardPanelViewControllerImpl$TouchHandler", cl),
                    "onInterceptTouchEvent", chain -> {
                Object r = chain.proceed();
                Object e = chain.getArgs().get(0);
                if (!(e instanceof android.view.MotionEvent)) return r;
                android.view.MotionEvent ev = (android.view.MotionEvent) e;
                if (ev.getActionMasked() != android.view.MotionEvent.ACTION_DOWN) return r;
                sCorner = false;
                if (!Boolean.FALSE.equals(r)) return r;
                try {
                    Object panel = Xp.getObjectField(chain.getThisObject(), "this$0");
                    Object camera = Xp.getObjectField(panel, "mTinyKeyguardCameraViewController");
                    View root = ((View) Xp.getObjectField(camera, "mTinyCameraIconView")).getRootView();
                    android.graphics.Rect lens = lens(root);
                    if (lens == null) return r;
                    // The strip: the lenses' width, from them to the screen's far edge.
                    boolean above = lens.top > 0;
                    if (ev.getX() < lens.left || ev.getX() > lens.right) return r;
                    if (above ? ev.getY() > lens.top : ev.getY() < lens.bottom) return r;
                    if (!Boolean.TRUE.equals(Xp.callMethod(panel, "isOnKeyguard$1"))) return r;
                    sCorner = true;
                    sDownX = ev.getX();
                    sDownY = ev.getY();
                    sFlipX = lens.exactCenterX() > root.getWidth() / 2f;
                    sFlipY = above;
                    Xp.setBooleanField(camera, "mIsOnIconTouchDown", true);
                    CornerCamera.down(root, sFlipX);
                    Object anim = Xp.getObjectField(camera, "mTinyAnimCameraView");
                    if (anim != null) {
                        Object inner = Xp.getObjectField(anim, "mMiuiKeyguardCameraView");
                        android.os.Handler h = (android.os.Handler) Xp.getObjectField(anim, "mThreadHandler");
                        if (inner instanceof View && h != null) h.postAtFrontOfQueue(() -> ((View) inner).setAlpha(0f));
                    }
                    return true;
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "tiny corner camera skipped: " + t);
                    return r;
                }
            });
            // The hidden OEM preview's window blur would sit over the page as well: the page's own
            // blur, under it, is the only one.
            Xp.hookAll(Xp.findClass("com.android.keyguard.BaseMiuiKeyguardCameraViewInternal", cl),
                    "applyBlurRatio", chain -> null);
            // Its preview, shutter and icon never show: kept unseen on every frame it lays out,
            // on its own thread, the first one included.
            Xp.hookAll(Xp.findClass("com.android.keyguard.MiuiTinyKeyguardCameraView$MiuiKeyguardCameraViewInternal", cl),
                    "updateViews", chain -> {
                Object r = chain.proceed();
                View inner = (View) chain.getThisObject();
                inner.setAlpha(0f);
                // Hidden outright, not only faded: its blur views blur what is behind them, the
                // page included, at any alpha.
                if (inner instanceof android.view.ViewGroup) {
                    android.view.ViewGroup g = (android.view.ViewGroup) inner;
                    for (int i = 0; i < g.getChildCount(); i++) g.getChildAt(i).setVisibility(View.INVISIBLE);
                }
                return r;
            });
            // The lock screen back from the camera: the page folds back the way it came.
            Xp.hookAll(Xp.findClass("com.android.keyguard.BaseMiuiKeyguardCameraViewInternal$2", cl),
                    "onKeyguardOccludedChanged", chain -> {
                Object r = chain.proceed();
                if (Boolean.FALSE.equals(chain.getArgs().get(0))) Main.main().post(CornerCamera::back);
                return r;
            });
            // The camera closing: the earliest word of it is the mediator's unocclude runner
            // (class id 1) starting, frames ahead of the occluded change above.
            try {
                Xp.hookAll(Xp.findClass("com.android.systemui.keyguard.KeyguardViewMediator$7", cl), "onAnimationStart", chain -> {
                    try {
                        if (field(chain.getThisObject(), "$r8$classId").getInt(chain.getThisObject()) == 1) {
                            Main.main().postAtFrontOfQueue(CornerCamera::closing);
                        }
                    } catch (Throwable t) {
                        Xp.log(Main.TAG + "tiny camera closing unread: " + t);
                    }
                    return chain.proceed();
                });
            } catch (Throwable t) {
                Xp.log(Main.TAG + "tiny camera closing not hooked: " + t);
            }
            Class<?> controller = Xp.findClass("com.android.keyguard.TinyKeyguardCameraViewController", cl);
            Xp.hookAll(controller, "onTouchMove", chain -> {
                if (!sCorner) return chain.proceed();
                Object[] args = chain.getArgs().toArray();
                if (args.length != 2 || !(args[0] instanceof Float)) return chain.proceed();
                try {
                    Object anim = Xp.getObjectField(chain.getThisObject(), "mTinyAnimCameraView");
                    if (anim != null) {
                        Object inner = Xp.getObjectField(anim, "mMiuiKeyguardCameraView");
                        android.os.Handler h = (android.os.Handler) Xp.getObjectField(anim, "mThreadHandler");
                        // Ahead of this move on the camera view's own thread: the preview grows
                        // from the finger, not from the bottom-left corner the button was in.
                        if (inner != null && h != null) h.post(() -> {
                            try {
                                java.lang.reflect.Field fx = field(inner, "mIconInitCenterX");
                                java.lang.reflect.Field fy = field(inner, "mIconInitCenterY");
                                fx.setFloat(inner, sDownX);
                                fy.setFloat(inner, sDownY);
                                // Its preview stays unseen: the 17 Pro style page is what shows.
                                if (inner instanceof View) ((View) inner).setAlpha(0f);
                            } catch (Throwable t) {
                                Xp.log(Main.TAG + "tiny corner camera start left as it was: " + t);
                            }
                        });
                    }
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "tiny corner camera start left as it was: " + t);
                }
                float x = (Float) args[0], y = (Float) args[1];
                CornerCamera.move(sFlipX ? sDownX - x : x - sDownX);
                if (sFlipX) args[0] = 2f * sDownX - x;
                if (sFlipY) args[1] = 2f * sDownY - y;
                return chain.proceed(args);
            });
            Xp.hookAll(Xp.findClass("com.android.keyguard.tinyPanel.TinyKeyguardPanelViewControllerImpl$TouchHandler", cl),
                    "onTouchEvent", chain -> {
                Object e = chain.getArgs().get(0);
                if (!sCorner || !(e instanceof android.view.MotionEvent)) return chain.proceed();
                int action = ((android.view.MotionEvent) e).getActionMasked();
                if (action != android.view.MotionEvent.ACTION_UP && action != android.view.MotionEvent.ACTION_CANCEL) {
                    return chain.proceed();
                }
                sCorner = false;
                boolean open = false;
                Object camera = null, anim = null;
                try {
                    Object panel = Xp.getObjectField(chain.getThisObject(), "this$0");
                    camera = Xp.getObjectField(panel, "mTinyKeyguardCameraViewController");
                    anim = Xp.getObjectField(camera, "mTinyAnimCameraView");
                    Object inner = anim == null ? null : Xp.getObjectField(anim, "mMiuiKeyguardCameraView");
                    // The OEM's own verdict, set as its drag passed its threshold.
                    open = action == android.view.MotionEvent.ACTION_UP && inner != null
                            && field(inner, "mIsActive").getBoolean(inner);
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "tiny corner camera verdict unread: " + t);
                }
                if (!open) {
                    CornerCamera.up(false);
                    return chain.proceed();
                }
                // Opening, the 17 Pro's way: the page fills and settles first, then the camera
                // comes. The OEM's release, which starts it, is held back and handed over later.
                Object r;
                try {
                    Xp.setBooleanField(camera, "mTouchDownInitial", false);
                    r = chain.proceed();
                } finally {
                    try {
                        Xp.setBooleanField(camera, "mTouchDownInitial", true);
                    } catch (Throwable ignored) {
                        // Read back by nothing before the next touch down sets it again.
                    }
                }
                CornerCamera.up(true);
                final Object view = anim;
                Main.main().postDelayed(() -> {
                    try {
                        Class<?> lam = Xp.findClass("com.android.keyguard.MiuiTinyKeyguardCameraView$$ExternalSyntheticLambda1",
                                view.getClass().getClassLoader());
                        java.lang.reflect.Constructor<?> k = lam.getDeclaredConstructor(int.class);
                        k.setAccessible(true);
                        Object release = k.newInstance(1);
                        field(release, "f$0").set(release, view);
                        ((android.os.Handler) Xp.getObjectField(view, "mThreadHandler")).post((Runnable) release);
                    } catch (Throwable t) {
                        Xp.log(Main.TAG + "tiny corner camera release lost: " + t);
                    }
                }, 420L);
                return r;
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "tiny corner camera not hooked: " + t);
        }
    }

    private static java.lang.reflect.Field field(Object o, String name) throws NoSuchFieldException {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // Declared further up.
            }
        }
        throw new NoSuchFieldException(name);
    }

    /**
     * Face not recognised: the OEM shows "Swipe up to unlock" beside the icon and slides icon,
     * ring and text left by half their width, so the pair sits centred. With the icon already
     * moved to the date's left edge that slide took it, and half the text, off the screen. On a
     * face view lined up here the icon stays put and the text comes in from it, rightwards.
     */
    private static void hookFaceHint(ClassLoader cl) {
        try {
            Class<?> cls = Xp.findClass(CLS_FACE, cl);
            int n = 0;
            // A nest accessor (-$$Nest$mstartFaceUnlockTimeOutAnimation) whose name D8 owns.
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                if (!m.getName().endsWith("startFaceUnlockTimeOutAnimation")) continue;
                Xp.hook(m, chain -> {
                    Object r = chain.proceed();
                    Object face = java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            ? chain.getArgs().get(0) : chain.getThisObject();
                    try {
                        if (face instanceof View && sLeftFaces.contains(face)) keepIconStill(face, false);
                        else if (face instanceof View && sNoHint.contains(face)) keepIconStill(face, true);
                    } catch (Throwable t) {
                        Xp.log(Main.TAG + "tiny face hint left as it was: " + t);
                    }
                    return r;
                });
                n++;
            }
            if (n == 0) throw new NoSuchMethodException("startFaceUnlockTimeOutAnimation");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "tiny face hint not hooked: " + t);
        }
    }

    private static void keepIconStill(Object face, boolean hide) throws ReflectiveOperationException {
        Class<?> c = face.getClass();
        while (c != null && !CLS_FACE.equals(c.getName())) c = c.getSuperclass();
        if (c == null) return;
        java.lang.reflect.Field fa = c.getDeclaredField("mFaceUnlockTimeOutAni");
        java.lang.reflect.Field ft = c.getDeclaredField("mHintTV");
        fa.setAccessible(true);
        ft.setAccessible(true);
        Object set = fa.get(face);
        View hint = (View) ft.get(face);
        if (!(set instanceof android.animation.AnimatorSet)) return;
        for (android.animation.Animator a : ((android.animation.AnimatorSet) set).getChildAnimations()) {
            if (!(a instanceof android.animation.ObjectAnimator)) continue;
            android.animation.ObjectAnimator o = (android.animation.ObjectAnimator) a;
            if (o.getTarget() == hint && hide) {
                o.setFloatValues(0f, 0f);
                hint.setAlpha(0f);
            } else if (o.getTarget() == hint) {
                // From under the icon's right edge, fading in, instead of from the middle.
                o.setFloatValues(-hint.getHeight() * 0.5f, 0f);
                hint.setAlpha(0f);
                hint.animate().alpha(1f).setDuration(o.getDuration()).start();
            } else {
                o.setFloatValues(0f, 0f);
            }
        }
    }

    private static boolean covered() {
        return Main.coverModeOn() && !CoverBackdrop.hidden();
    }

    static void sync() {
        boolean on = covered();
        for (View v : sClassic.toArray(new View[0])) {
            v.post(() -> {
                try {
                    if (!tint(v) && sTinted.remove(v)) {
                        // The cover went: the OEM's own colours, from its own style info.
                        Xp.callMethod(v, "setClockStyleInfo", Xp.getObjectField(v, "mClassicClockInfo"));
                    }
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "tiny clock colour left as it was: " + t);
                }
            });
        }
        synchronized (sViews) {
            for (int i = sViews.size() - 1; i >= 0; i--) {
                View v = sViews.get(i).get();
                if (v == null) sViews.remove(i);
                // At once on the main thread: posted, the OEM's black pager (painted on every lock
                // screen show, see updateKeyguardWallpaperStateAnim) showed for frames into the AOD.
                else if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) apply(v, on);
                else v.post(() -> apply(v, on));
            }
        }
    }

    private static void apply(View template, boolean on) {
        try {
            FlipRings.INSTANCE.ensure(template.getContext());
        } catch (Throwable t) {
            Xp.log(Main.TAG + "flip rings skipped: " + t);
        }
        // shortcut: the black is not put back when the cover goes; the template's own full-screen
        // picture is opaque again by then. Restore it if a style turns out to rely on it.
        if (on) {
            int pager = template.getResources().getIdentifier(
                    "tiny_keyguard_templates_viewpager", "id", "com.android.systemui");
            for (android.view.ViewParent p = template.getParent(); p instanceof View; p = p.getParent()) {
                if (((View) p).getId() == pager) {
                    // The inner screen's dim over the cover, at the same strength, under the clock.
                    ((View) p).setBackgroundColor(android.graphics.Color.argb(dimAlpha(), 0, 0, 0));
                    break;
                }
            }
        }
        for (String name : LAYERS) {
            try {
                Object layer = Xp.getObjectField(template, name);
                if (!(layer instanceof View)) continue;
                View v = (View) layer;
                // Hidden, not faded: the OEM sets these layers' alpha back to 1 itself on the way
                // into the AOD (resetAnim, applyAlphaForWallpaper), and that one frame of its own
                // picture stayed on screen as a flash. Only what was hidden here is shown again.
                if (on && v.getVisibility() == View.VISIBLE) {
                    v.setVisibility(View.INVISIBLE);
                    sHiddenLayers.add(v);
                } else if (!on && sHiddenLayers.remove(v)) {
                    v.setVisibility(View.VISIBLE);
                }
            } catch (Throwable ignored) {
                // A style without that layer.
            }
        }
        try {
            clockRow(template);
        } catch (Throwable t) {
            // Never SystemUI's crash: a style laid out unlike the classic one is left alone.
            Xp.log(Main.TAG + "tiny clock row skipped: " + t);
        }
    }

    // ------------------------------------------------------------------ the clock colour

    private static int dimAlpha() {
        return Math.max(0, Math.min(255, Math.round(Main.sWallpaperDim * 2.55f)));
    }

    private static final String CLS_CLASSIC = "com.miui.clock.tiny.classic.ClassicClockView";
    private static final String CLS_BLUR = "com.miui.clock.tiny.utils.MiuiBlurUtils";
    private static final java.util.Set<View> sClassic =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final java.util.Set<View> sTinted =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /**
     * The inner clock's way with colour on the outer one, while the cover is behind it: the hue
     * from the cover and the light side of the blend, over the cover dimmed as the inner one is.
     * The OEM picks the side from the wallpaper, which the cover hides. False when the OEM's
     * colouring stands.
     */
    private static boolean tint(View v) throws ReflectiveOperationException {
        int color = tintColor(v);
        if (color == 0) return false;
        // Through the OEM's own setter, which the hook below brings to the same colour anyway.
        java.lang.reflect.Method m = Xp.findClass(CLS_BLUR, v.getClass().getClassLoader()).getMethod(
                "setMemberBlendColors", int.class, int.class, View.class, boolean.class);
        for (String f : new String[]{"mDateWeek", "mClockTime"}) {
            Object t = Xp.getObjectField(v, f);
            if (t instanceof View) m.invoke(null, color, android.graphics.Color.WHITE, t, false);
        }
        Object battery = Xp.getObjectField(v, "mBatteryView");
        if (battery != null) Xp.callMethod(battery, "setViewBlur", false, color, android.graphics.Color.WHITE);
        sTinted.add(v);
        return true;
    }

    /** The blend colour for [v]'s text with the cover behind it; 0 when the OEM's stands. */
    private static int tintColor(View v) throws ReflectiveOperationException {
        int cover = Main.coverTint();
        if (!covered() || cover == 0) return 0;
        // Its blend is only there with the system blur on; without, the text is a plain colour.
        if (android.provider.Settings.Secure.getInt(v.getContext().getContentResolver(),
                "background_blur_enable", 0) != 1) return 0;
        Object info = Xp.getObjectField(v, "mClassicClockInfo");
        if (info == null) return 0;
        boolean turned = Integer.valueOf(2).equals(Xp.getObjectField(info, "mRotation"));
        int blend = (Integer) Xp.getObjectField(info, turned ? "blendColor180" : "blendColor0");
        if (blend == 0) blend = -1;
        float[] hsv = new float[3], hue = new float[3];
        android.graphics.Color.colorToHSV(blend, hsv);
        android.graphics.Color.colorToHSV(cover, hue);
        hsv[0] = hue[0];
        hsv[1] = hue[1];
        return android.graphics.Color.HSVToColor(hsv);
    }

    /**
     * Every blend the OEM sets on the outer clock's text, whatever the path (a wake re-sets it
     * without going through setClockStyleInfo): the cover's hue and the light side, as the inner
     * clock over its dimmed cover (ClockBackdropContrast).
     */
    private static void hookBlend(ClassLoader cl) {
        try {
            Xp.hookAll(Xp.findClass(CLS_BLUR, cl), "setMemberBlendColors", chain -> {
                Object[] args = chain.getArgs().toArray();
                if (args.length == 4 && args[2] instanceof View) {
                    try {
                        for (View p = (View) args[2]; p != null;
                             p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                            if (!sClassic.contains(p)) continue;
                            int color = tintColor(p);
                            if (color != 0) {
                                args[0] = color;
                                args[3] = false;
                                sTinted.add(p);
                            }
                            break;
                        }
                    } catch (Throwable t) {
                        Xp.log(Main.TAG + "tiny clock colour left as it was: " + t);
                    }
                }
                return chain.proceed(args);
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "tiny clock blend not hooked: " + t);
        }
    }

    // ------------------------------------------------------------------ the clock row

    private static final java.util.Map<View, Boolean> sWatched = new java.util.WeakHashMap<>();

    private static int id(View v, String name) {
        return v.getResources().getIdentifier(name, "id", "com.android.systemui");
    }

    /**
     * The outer screen's clock the iOS way: the big time shrunk to the date's size and set before
     * it on its line, the status (charging) after it, the face icon at the date's left edge. Moved
     * by transforms only, which the OEM's tiny clock never sets (it animates alpha), so its own
     * layout and minute updates stand; each of those lays the views out again and this re-runs.
     */
    private static void clockRow(View template) {
        View layer;
        try {
            layer = (View) Xp.getObjectField(template, "mTinyClockLayer");
        } catch (Throwable t) {
            return;
        }
        if (layer == null) return;
        // The pets and doodle styles use their own views under the same ids: TextViews only.
        View clockView = layer.findViewById(id(layer, "clock_time"));
        View dateView = layer.findViewById(id(layer, "date_week"));
        TextView clock = clockView instanceof TextView ? (TextView) clockView : null;
        TextView date = dateView instanceof TextView ? (TextView) dateView : null;
        View status = layer.findViewById(id(layer, "classic_battery"));
        View panel = template.getRootView().findViewById(id(layer, "tiny_keyguard_panel_view"));
        View face = panel == null ? null : panel.findViewById(id(layer, "miui_keyguard_face_unlock_view"));
        for (View v : new View[]{clock, date, status, face}) {
            if (v != null && sWatched.put(v, Boolean.TRUE) == null) {
                v.addOnLayoutChangeListener((x, l, t, r, b, ol, ot, or, ob) -> {
                    try {
                        clockRow(template);
                    } catch (Throwable e) {
                        Xp.log(Main.TAG + "tiny clock row skipped: " + e);
                    }
                });
            }
        }
        if (face != null) sOuterFaces.add(face);
        if (clock == null || date == null || date.getWidth() == 0) return;
        android.graphics.Rect lens = lens(layer);
        boolean strip = lens != null && mediaShown(layer.getRootView());
        // The camera over the lock screen hides the media card for a while: the clock stays put.
        if (CornerCamera.busy() && sStrip.get(layer) != null) strip = sStrip.get(layer);
        Boolean was = sStrip.put(layer, strip);
        if (was != null && was != strip) startSpring();
        if (face != null && sFaceStrip != strip) {
            sFaceStrip = strip;
            refreshFace(face);
        }
        clock.setPivotX(0f);
        clock.setPivotY(0f);
        // The OEM's battery gives way to HMC-E's own status, drawn in the date's overlay so the
        // glass the date is drawn through is the status's too. Scaled away, not faded: the OEM
        // animates the battery's alpha itself.
        if (status != null) put(status, 0f, 0f, Main.sFlipStatus || strip ? 0f : 1f);
        StatusDrawable.on(date, Main.sFlipStatus, layer, strip);
        if (strip) stripLayout(layer, lens, clock, date, face);
        else rowLayout(layer, clock, date, face);
        sShift.put(layer, shift(clock, face));
        if (sShiftWatch.put(layer, Boolean.TRUE) == null) {
            // The OEM slides the clock's parents (up for the always-on display, down again on
            // waking) without a new layout; the stack, placed by the lenses, holds still through it.
            layer.getViewTreeObserver().addOnPreDrawListener(() -> {
                Float was2 = sShift.get(layer);
                if (Boolean.TRUE.equals(sStrip.get(layer)) && was2 != null
                        && was2 != shift(layer.findViewById(id(layer, "clock_time")),
                        template.getRootView().findViewById(id(layer, "miui_keyguard_face_unlock_view")))) {
                    try {
                        clockRow(template);
                    } catch (Throwable e) {
                        Xp.log(Main.TAG + "tiny clock row skipped: " + e);
                    }
                }
                return true;
            });
        }
    }

    private static final java.util.Map<View, Float> sShift = new java.util.WeakHashMap<>();
    private static final java.util.Map<View, Boolean> sShiftWatch = new java.util.WeakHashMap<>();

    /** The parents' own translations, summed: what placed() counts in beyond the layout. */
    private static float shift(View clock, View face) {
        float sum = 0f;
        for (View v : new View[]{clock, face}) {
            if (v == null) continue;
            float[] p = placed(v), l = laidOut(v);
            sum += p[0] - l[0] + p[1] - l[1];
        }
        return sum;
    }

    /**
     * Music on: the clock stacked in the free strip along the lenses (above them; with the screen
     * turned 180 degrees, below them, the stack turned with it: face icon by the lenses, the
     * notification icons by the far edge), leaving the screen's top to the media card. The big time scaled to the
     * strip's width, the date and, a line under it, the status, centred on the lenses, and the face
     * icon under them all, where it fades out once the face is recognised (see fadeFace()).
     */
    private static void stripLayout(View layer, android.graphics.Rect lens, TextView clock, TextView date,
                                    View face) {
        float margin = 20f * layer.getResources().getDisplayMetrics().density;
        float cx = lens.exactCenterX();
        // Laid out upright from the far edge; with the slab running down from the top (the screen
        // turned), each block is put mirrored, from the bottom edge up (see flip()).
        sFlipH = lens.top > 0 ? Float.NaN : layer.getRootView().getHeight();
        String time = clock.getText().toString();
        float w = clock.getPaint().measureText(time);
        float s = w <= 0f ? 1f : Math.min(1f, (lens.width() - 2f * margin) / w);
        // The date, the big time under it, the status under that, set by their ink (the fonts'
        // ascents and descents leave uneven room), a line's gap apart. y from the block's top.
        float line = margin * 0.45f;
        String day = date.getText().toString();
        android.graphics.Rect ink = new android.graphics.Rect();
        date.getPaint().getTextBounds(day, 0, day.length(), ink);
        float cap = -ink.top;
        float dateBase = cap;
        float dw = date.getPaint().measureText(day);
        float clockTop = dateBase + ink.bottom + line;
        clock.getPaint().getTextBounds(time, 0, time.length(), ink);
        float clockBase = clockTop - ink.top * s;
        float block = clockBase + ink.bottom * s;
        if (Main.sFlipStatus) {
            // Drawn by the date, a line under the time's ink.
            block += line + cap;
            StatusDrawable.drop(date, block - dateBase);
        }
        // The icon row, the date-time-status block and the face icon, spaced evenly through the
        // strip from the screen's edge to the lenses: edge, gaps and the lenses' clearance alike.
        android.widget.LinearLayout row = icons(layer, date, margin, lens.width() - 2f * margin);
        // The icons coming or going: the date block springs to its new place, as between layouts.
        Boolean hadRow = sHadRow.put(layer, row != null);
        boolean rowIn = hadRow != null && hadRow != (row != null);
        if (rowIn) startSpring();
        int size = Math.round(date.getTextSize());
        View iv = null;
        if (face != null && face.getWidth() > 0) {
            // The icon itself: the face view runs well below it, with room for the hint.
            try {
                iv = (View) Xp.getObjectField(face, "mFaceIV");
            } catch (Throwable ignored) {
                // Laid out unlike the OEM's: the face view stands in for its icon.
            }
            if (iv == null || iv.getWidth() == 0) iv = face;
        }
        float glyph = iv == null ? 0f : iv.getHeight();
        float strip = lens.top > 0 ? lens.top : layer.getRootView().getHeight() - lens.bottom;
        // Spaced as if the icon row were there: without it, the date block moves up into its place
        // and the face icon stays put.
        float used = block + size + glyph;
        int blocks = 2 + (iv == null ? 0 : 1);
        float gap = Math.max(margin * 0.5f, (strip - used) / (blocks + 1));
        float y = gap;
        if (row != null) {
            int n = row.getChildCount();
            float rw = n * size + (n - 1) * Math.round(margin * 0.4f);
            float[] at = placed(row);
            put(row, cx - rw / 2f - at[0], flip(y, size) - at[1], 1f);
            if (rowIn) {
                // Fades in where it stands, not flown in from the layer's corner.
                sFrom.remove(row);
                set(row, sTarget.get(row));
                row.setAlpha(0f);
                row.animate().alpha(1f).setDuration(250).start();
            }
            y += size + gap;
        }
        // The date, time and status as one block, turned as one.
        float d = flip(y, block);
        float[] at = placed(date);
        put(date, cx - dw / 2f - (at[0] + date.getTotalPaddingLeft()), dateBase + d - (at[1] + date.getBaseline()), 1f);
        at = placed(clock);
        put(clock, cx - w * s / 2f - (at[0] + clock.getTotalPaddingLeft() * s),
                clockBase + d - (at[1] + clock.getBaseline() * s), s);
        y += block + gap;
        if (row == null) y += size + gap;
        if (iv != null) {
            float[] fa = placed(face), in = laidOut(iv), out = laidOut(face);
            fa[0] += in[0] - out[0];
            fa[1] += in[1] - out[1];
            put(face, cx - (fa[0] + iv.getWidth() / 2f), flip(y, glyph) - fa[1], Float.NaN);
            sLeftFaces.remove(face);
            sNoHint.add(face);
            // Far below the strip its parents give it.
            unclip(face, layer);
        }
    }

    /** The screen's height with the screen turned (stripLayout), NaN upright. Main thread only. */
    private static float sFlipH = Float.NaN;

    /** A block's top, [top] from the far edge upright, mirrored from the bottom edge when turned. */
    private static float flip(float top, float h) {
        return Float.isNaN(sFlipH) ? top : sFlipH - top - h;
    }

    // ------------------------------------------------------------------ the face icon's exit

    private static final java.util.Set<View> sFaded =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** The clock stacked by the lenses: the face icon shows through the scan, not only on a miss. */
    private static boolean sFaceStrip;

    /**
     * The OEM's wake-up pop (0.6 to full size, fading in) scales the whole face view about its
     * middle, which, the view being as wide as the screen's left part, is far from the icon moved
     * under the clock: it flew in from there. The same pop again, about the icon.
     */
    private static final java.util.Set<android.view.animation.Animation> sPops =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private static void iconPivot(View face) {
        android.view.animation.Animation a = face.getAnimation();
        if (!(a instanceof android.view.animation.AnimationSet) || a.hasEnded() || sPops.contains(a)) return;
        View iv;
        try {
            iv = (View) Xp.getObjectField(face, "mFaceIV");
        } catch (Throwable t) {
            return;
        }
        if (iv == null || iv.getWidth() == 0) return;
        pop(face, iv, a.getDuration(), a.getInterpolator());
    }

    private static void pop(View face, View iv, long duration, android.view.animation.Interpolator in) {
        float[] at = laidOut(iv), out = laidOut(face);
        // The animation's matrix goes on before the view's translation, which so moves the pivot
        // too: given back, or the icon grows in from the translation's far end.
        float px = at[0] - out[0] + iv.getWidth() / 2f + face.getTranslationX();
        float py = at[1] - out[1] + iv.getHeight() / 2f + face.getTranslationY();
        android.view.animation.AnimationSet set = new android.view.animation.AnimationSet(true);
        set.addAnimation(new android.view.animation.AlphaAnimation(0f, 1f));
        set.addAnimation(new android.view.animation.ScaleAnimation(0.6f, 1f, 0.6f, 1f,
                android.view.animation.Animation.ABSOLUTE, px, android.view.animation.Animation.ABSOLUTE, py));
        set.setDuration(duration);
        set.setInterpolator(in);
        sPops.add(set);
        face.startAnimation(set);
    }

    private static final java.util.Map<View, Runnable> sPopLater = new java.util.WeakHashMap<>();

    /**
     * Waking, the OEM grows the whole panel's window in from the screen's middle, a surface the
     * views never see move: the icon, out by the lenses, swept in from the middle with it. Held
     * out of sight (by its transition alpha, which the OEM leaves alone) until the panel stands,
     * then popped where it is.
     */
    private static void popAfterPanel(View face) {
        Runnable was = sPopLater.remove(face);
        if (was != null) face.removeCallbacks(was);
        face.setTransitionAlpha(0f);
        Runnable r = () -> {
            sPopLater.remove(face);
            face.setTransitionAlpha(1f);
            try {
                View iv = (View) Xp.getObjectField(face, "mFaceIV");
                if (iv != null && iv.getWidth() > 0 && face.isShown()) {
                    pop(face, iv, 350L, new android.view.animation.OvershootInterpolator(1.4f));
                }
            } catch (Throwable t) {
                // Shown without its pop.
            }
        };
        sPopLater.put(face, r);
        face.postDelayed(r, 450L);
    }

    /** The OEM's own pass over the icon, which the GONE hook below then answers. */
    private static void refreshFace(View face) {
        try {
            Xp.callMethod(face, "updateFaceUnlockIconStatus");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "tiny face icon not refreshed: " + t);
        }
    }

    /**
     * Face recognised: under the stacked clock the icon has said what it had to, and goes, fading
     * and blurring out after the OEM's tick has played. It comes back with the next wake.
     */
    private static void hookFaceExit(ClassLoader cl) {
        try {
            // On the outer screen the OEM keeps the icon GONE while it scans and shows it only on a
            // miss. Stacked under the clock it shows from the start, so the fade below has something
            // to fade; on a lock screen with face unlock on, and not once it has faded.
            Xp.hookAll(Xp.findClass(CLS_FACE, cl), "setVisibility", chain -> {
                View v = (View) chain.getThisObject();
                if (sFaceStrip && (int) chain.getArgs().get(0) == View.GONE && !sFaded.contains(v)
                        && android.provider.Settings.Secure.getInt(v.getContext().getContentResolver(),
                        "face_unlcok_apply_for_lock", 0) == 1
                        && (boolean) Xp.callMethod(Xp.getObjectField(v, "mUpdateMonitorInjector"), "isKeyguardShowing")) {
                    Object r = chain.proceed(new Object[]{View.VISIBLE});
                    iconPivot(v);
                    return r;
                }
                Object r = chain.proceed();
                // Shown by the OEM itself (a miss, or waking), with the same pop.
                if (sOuterFaces.contains(v)) iconPivot(v);
                return r;
            });
            Xp.hookAll(Xp.findClass(CLS_FACE + "$2", cl), "onBiometricAuthenticated", chain -> {
                Object r = chain.proceed();
                if (!"FACE".equals(String.valueOf(chain.getArgs().get(0)))) return r;
                Object face = Xp.getObjectField(chain.getThisObject(), "this$0");
                // By the lenses (music) or on the row alike: the padlock blurs out the same way.
                if (!(face instanceof View) || !sOuterFaces.contains(face)) return r;
                View v = (View) face;
                sFaded.add(v);
                float blur = 16f * v.getResources().getDisplayMetrics().density;
                android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
                a.setStartDelay(1100L);
                a.setDuration(420L);
                a.setInterpolator(new android.view.animation.DecelerateInterpolator());
                a.addUpdateListener(an -> {
                    float t = (float) an.getAnimatedValue();
                    if (!sFaded.contains(v)) {
                        an.cancel();
                        return;
                    }
                    // The transition alpha: the OEM sets the plain one back to 1 on its own (back from
                    // the camera, say), which showed the blurred icon again.
                    v.setTransitionAlpha(1f - t);
                    float r2 = t * blur;
                    v.setRenderEffect(r2 < 1f || t >= 1f ? null : android.graphics.RenderEffect.createBlurEffect(
                            r2, r2, android.graphics.Shader.TileMode.DECAL));
                });
                a.start();
                return r;
            });
            Xp.hookAll(Xp.findClass(CLS_FACE + "$1", cl), "onStartedWakingUp", chain -> {
                Object r = chain.proceed();
                Object face = Xp.getObjectField(chain.getThisObject(), "this$0");
                if (face instanceof View && sFaded.remove(face)) {
                    ((View) face).setRenderEffect(null);
                    ((View) face).setTransitionAlpha(1f);
                    refreshFace((View) face);
                }
                if (face instanceof View && sOuterFaces.contains(face)) popAfterPanel((View) face);
                return r;
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "tiny face exit not hooked: " + t);
        }
    }

    /** The iOS row: the time at the date's size before it on its line, the face icon above. */
    // ------------------------------------------------------------------ notification icons

    /** The outer list's notifications held back while music is on (MediaCardRuntime): their apps, newest first. */
    private static volatile java.util.List<String> sNotifIcons = java.util.Collections.emptyList();
    private static final java.util.Map<View, android.widget.LinearLayout> sIconRows = new java.util.WeakHashMap<>();

    /** Any thread: the list is merged off the main one. */
    static void notifIcons(java.util.List<String> apps) {
        if (apps.equals(sNotifIcons)) return;
        sNotifIcons = apps;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(TinyTemplate::sync);
    }

    /**
     * The held-back notifications' apps in a row over the date, their own icons as HyperOS shows
     * them, each as tall as its text, as many as fit in [width]: the row, shown, for stripLayout to
     * place, or null when there are none.
     */
    private static android.widget.LinearLayout icons(View layer, TextView date, float margin, float width) {
        java.util.List<String> icons = sNotifIcons;
        int size = Math.round(date.getTextSize());
        int gap = Math.round(margin * 0.4f);
        int fit = (int) ((width + gap) / (size + gap));
        if (icons.size() > fit) icons = icons.subList(0, Math.max(0, fit));
        android.widget.LinearLayout row = sIconRows.get(layer);
        if (icons.isEmpty() || !(layer instanceof android.view.ViewGroup)) {
            if (row != null) row.setVisibility(View.GONE);
            return null;
        }
        if (row == null) {
            row = new android.widget.LinearLayout(layer.getContext());
            sIconRows.put(layer, row);
        }
        // Turning the screen, the OEM empties the layer and fills it again: the row went with it.
        if (row.getParent() != layer) {
            if (row.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) row.getParent()).removeView(row);
            ((android.view.ViewGroup) layer).addView(row, new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (!icons.equals(row.getTag())) {
            row.removeAllViews();
            for (int i = 0; i < icons.size(); i++) {
                android.widget.ImageView iv = new android.widget.ImageView(layer.getContext());
                try {
                    iv.setImageDrawable(layer.getContext().getPackageManager().getApplicationIcon(icons.get(i)));
                } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                    continue;
                }
                android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(size, size);
                if (row.getChildCount() > 0) lp.leftMargin = gap;
                row.addView(iv, lp);
            }
            row.setTag(icons);
        }
        if (row.getChildCount() == 0) {
            row.setVisibility(View.GONE);
            return null;
        }
        row.setVisibility(View.VISIBLE);
        return row;
    }

    private static void rowLayout(View layer, TextView clock, TextView date, View face) {
        android.widget.LinearLayout icons = sIconRows.get(layer);
        if (icons != null) icons.setVisibility(View.GONE);
        // The OEM's own layout, put back after the stack by the lenses.
        put(clock, 0f, 0f, 1f);
        put(date, 0f, 0f, 1f);
        if (face != null && face.getWidth() > 0) {
            float tx = 0f;
            if (Main.sFlipFaceLeft) {
                // The icon is drawn centred in a strip as wide as the screen's free left part.
                float icon = Math.min(face.getHeight(), face.getWidth());
                float faceLeft = laidOut(face)[0] + (face.getWidth() - icon) / 2f;
                float dateLeft = laidOut(date)[0] + date.getTotalPaddingLeft();
                tx = dateLeft - faceLeft;
            }
            put(face, tx, 0f, Float.NaN);
            sNoHint.remove(face);
            if (Main.sFlipFaceLeft) {
                sLeftFaces.add(face);
                unclip(face, layer);
            } else {
                sLeftFaces.remove(face);
            }
        }
    }

    /**
     * Where [v] stands in its window with its own translation left out: the strip is a place on
     * the screen, and the OEM keeps the clock's frame moved down (97.5 px, a resting translation).
     */
    private static float[] placed(View v) {
        float[] at = laidOut(v);
        for (android.view.ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) {
            at[0] += ((View) p).getTranslationX();
            at[1] += ((View) p).getTranslationY();
        }
        return at;
    }

    /** The face's hint runs beside the icon, past the strip the face view was given. */
    private static void unclip(View face, View layer) {
        for (android.view.ViewParent v = face.getParent(); v instanceof android.view.ViewGroup
                && v != layer.getRootView(); v = v.getParent()) {
            ((android.view.ViewGroup) v).setClipChildren(false);
        }
    }

    /** The lenses' cutout in window coordinates, turned with the screen; null on other screens. */
    private static android.graphics.Rect lens(View v) {
        android.view.WindowInsets in = v.getRootWindowInsets();
        android.view.DisplayCutout cut = in == null ? null : in.getDisplayCutout();
        if (cut == null) return null;
        View root = v.getRootView();
        for (android.graphics.Rect r : cut.getBoundingRects()) {
            // The outer screen's lens block is a tall slab; a punch hole is no strip to sit in.
            if (r.width() > root.getWidth() / 4 && r.height() > root.getHeight() / 3) return r;
        }
        return null;
    }

    // ------------------------------------------------------------------ media card

    private static final java.util.Set<View> sMedia =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** The outer screen's media card, bound: the clock moves aside while it shows. */
    static void media(View card) {
        if (sMedia.add(card)) {
            card.addOnLayoutChangeListener((x, l, t, r, b, ol, ot, or, ob) -> sync());
            card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    sync();
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    sync();
                }
            });
        }
        sync();
    }

    /**
     * The outer list holds a media card (MediaCardRuntime's merge hook): known before the card is
     * laid out, which on the way back to the lock screen comes a frame or two after the clock.
     * Read from that alone, the clock stood in its row for those frames and then flew to the strip.
     */
    private static volatile boolean sMediaHeld;

    /** Any thread. */
    static void mediaHeld(boolean held) {
        if (held == sMediaHeld) return;
        sMediaHeld = held;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(TinyTemplate::sync);
    }

    private static boolean mediaShown(View root) {
        if (sMediaHeld) return true;
        for (View v : sMedia) {
            if (v.isAttachedToWindow() && v.isShown() && v.getRootView() == root) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ spring

    private static final java.util.Map<View, Boolean> sStrip = new java.util.WeakHashMap<>();
    private static final java.util.Map<View, Boolean> sHadRow = new java.util.WeakHashMap<>();
    private static final java.util.Map<View, float[]> sTarget = new java.util.WeakHashMap<>();
    private static final java.util.Map<View, float[]> sFrom = new java.util.WeakHashMap<>();
    private static android.animation.ValueAnimator sSpring;

    /** Underdamped spring, settled (0.3%) by the end of its 650 ms. */
    private static final android.animation.TimeInterpolator SPRING = t -> {
        double s = t * 0.65, z = 0.72, w = 13.0, wd = w * Math.sqrt(1 - z * z);
        return (float) (1 - Math.exp(-z * w * s) * (Math.cos(wd * s) + z * w / wd * Math.sin(wd * s)));
    };

    /** [v]'s transform; while the clock moves between its two places, where the spring heads. */
    private static void put(View v, float tx, float ty, float scale) {
        float[] to = {tx, ty, scale};
        sTarget.put(v, to);
        if (sSpring == null || !sSpring.isRunning()) set(v, to);
    }

    private static void set(View v, float[] to) {
        v.setTranslationX(to[0]);
        v.setTranslationY(to[1]);
        // NaN: a scale the OEM owns (the face icon's).
        if (!Float.isNaN(to[2])) {
            v.setScaleX(to[2]);
            v.setScaleY(to[2]);
        }
    }

    private static void startSpring() {
        if (sSpring != null) sSpring.cancel();
        sFrom.clear();
        for (View v : sTarget.keySet()) {
            sFrom.put(v, new float[]{v.getTranslationX(), v.getTranslationY(), v.getScaleX()});
        }
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(650);
        a.setInterpolator(SPRING);
        a.addUpdateListener(an -> {
            float p = (float) an.getAnimatedValue();
            for (java.util.Map.Entry<View, float[]> e : sTarget.entrySet()) {
                float[] from = sFrom.get(e.getKey()), to = e.getValue();
                if (from == null) {
                    set(e.getKey(), to);
                    continue;
                }
                set(e.getKey(), new float[]{from[0] + (to[0] - from[0]) * p, from[1] + (to[1] - from[1]) * p,
                        Float.isNaN(to[2]) ? Float.NaN : from[2] + (to[2] - from[2]) * p});
            }
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator an) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                if (cancelled) return;
                for (java.util.Map.Entry<View, float[]> e : sTarget.entrySet()) set(e.getKey(), e.getValue());
            }
        });
        sSpring = a;
        a.start();
    }

    /**
     * Where the layout put [v] in its window, translations left out: the screen position moves
     * with the panel's own entrance animation, and a gap measured mid-way stayed that size.
     */
    private static float[] laidOut(View v) {
        float x = 0f, y = 0f;
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            x += p.getLeft() - (p == v ? 0 : p.getScrollX());
            y += p.getTop() - (p == v ? 0 : p.getScrollY());
        }
        return new float[]{x, y};
    }

    /** The status after the outer date: do-not-disturb and charging, in the date's own paint. */
    private static final class StatusDrawable extends android.graphics.drawable.Drawable {
        private static final java.util.Map<TextView, StatusDrawable> ON = new java.util.WeakHashMap<>();
        private final TextView date;
        private final android.text.TextPaint paint =
                new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        private StatusDrawable(TextView date) {
            this.date = date;
        }

        /** Under the date, centred, instead of after it: the clock stacked by the lenses. */
        private boolean below;
        /** The date's own height, before a status line under it made it taller; -1 not taller. */
        private int h = -1, tall = -1;
        /** How far under the date's own line the status is drawn; 0 the line straight under it. */
        private float drop;

        /** The status that far under the date: under the big time, the date being on top. */
        static void drop(TextView date, float px) {
            StatusDrawable d = ON.get(date);
            if (d == null || !d.below) return;
            d.drop = px;
            date.setBottom(date.getTop() + (int) Math.ceil(d.h + px));
            d.tall = date.getHeight();
            d.setBounds(0, 0, date.getWidth(), date.getHeight());
            d.invalidateSelf();
        }

        static void on(TextView date, boolean want, View layer, boolean below) {
            StatusDrawable d = ON.get(date);
            if (!want) {
                if (d != null) {
                    date.getOverlay().remove(d);
                    ON.remove(date);
                }
                return;
            }
            if (d == null) {
                d = new StatusDrawable(date);
                ON.put(date, d);
                date.getOverlay().add(d);
                DateStatus.setOuterListener(TinyTemplate::sync);
                // Drawn past the date's right edge: nothing between it and the clock layer clips.
                for (View v = date; v != null && v != layer && v.getParent() instanceof android.view.ViewGroup;
                     v = (View) v.getParent()) {
                    ((android.view.ViewGroup) v.getParent()).setClipChildren(false);
                }
            }
            // The overlay draws inside the date's bounds only: the date is widened, from its left,
            // by the status. Its text starts at the left, so nothing in it moves; the next
            // layout puts the width back and this, run from that layout, widens it again.
            d.paint.set(date.getPaint());
            d.below = below;
            // A layout puts the height back; until then a taller date is the one made so here.
            if (date.getHeight() != d.tall) d.h = date.getHeight();
            float text = d.paint.measureText(date.getText().toString());
            float status = DateStatus.drawOuter(null, d.paint, DateStatus.outerSegments(date.getContext()), d.h);
            float need = date.getTotalPaddingLeft() + (below ? Math.max(text, status)
                    : text + d.paint.measureText(" ") + status) + 2f;
            if (date.getWidth() < need) date.setRight(date.getLeft() + (int) Math.ceil(need));
            if (below && date.getHeight() == d.h) {
                date.setBottom(date.getTop() + d.h + date.getLineHeight());
                d.tall = date.getHeight();
            }
            d.setBounds(0, 0, date.getWidth(), date.getHeight());
            d.invalidateSelf();
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            try {
                paint.set(date.getPaint());
                paint.setColor(date.getCurrentTextColor());
                float text = paint.measureText(date.getText().toString());
                java.util.List<kotlin.Pair<Integer, String>> segs = DateStatus.outerSegments(date.getContext());
                canvas.save();
                if (below) {
                    float w = DateStatus.drawOuter(null, paint, segs, h);
                    canvas.translate(date.getTotalPaddingLeft() + (text - w) / 2f, drop > 0f ? drop : date.getLineHeight());
                } else {
                    canvas.translate(date.getTotalPaddingLeft() + text + paint.measureText(" "), 0f);
                }
                DateStatus.drawOuter(canvas, paint, segs, h);
                canvas.restore();
            } catch (Throwable t) {
                Xp.log(Main.TAG + "tiny status not drawn: " + t);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
}
