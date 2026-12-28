// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

/** A native Notes button beside the track details, owned only by the lock-screen card. */
final class LyricsButton {
    private static ViewGroup host;
    private static ImageView button;
    private static LyricsSheetDrawable notesDrawable;
    private static CompanionFaceDrawable companionDrawable;
    private static ValueAnimator animator;
    private static float progress;
    private static boolean requested, canvasControls;
    /** Off the title: under the thumbnail on Canvas, otherwise gone, whatever the tap does. */
    private static boolean besideControls;
    /** The slot it is drawn in: it changes slot at the bottom of a quick shrink-and-fade. */
    private static boolean shownBeside;
    /** How much of it the swap leaves visible: 1 at rest, 0 at the moment it changes slot. */
    private static float swapLook = 1f;
    /** The room the title gives it, eased over the whole swap so the title glides, never jumps. */
    private static float titleShare, titleFrom;
    private static ValueAnimator swap;
    private static boolean swapPastMiddle;
    /** Coming back to the title from nowhere: this swap has only its growing half. */
    private static boolean swapArriving;
    /** Where it rests by the title, kept across unlocks: it grows back there, not on the moving title. */
    /** Where it last rested, and where a jump of its spot holds it until it has faded out. */
    private static float[] restAt, heldAt;
    private static final float JUMP_DP = 6f;
    private static int tint;
    private static final float SIZE_DP = 40f;
    private static final float GAP_DP = 6f;
    private static final float APPEAR_SCALE = 0.6f;
    private static final float BLUR_DP = 8f;
    private static final long SWAP_MS = 220L;

    private static android.view.ViewTreeObserver.OnPreDrawListener watch;

    private static android.view.ViewTreeObserver watched;
    private static long animatorAt;

    private LyricsButton() {}

    static float update(View card, boolean show, boolean controls, boolean beside) {
        if (!(card instanceof ViewGroup)) return 0f;
        if (host != card) release();
        // The card can drop our child when it rebuilds itself; held on to, it never came back.
        if (button != null && button.getParent() != host) {
            Xp.log("MCButton: taken off the card, adding it again");
            release();
        }
        canvasControls = controls;
        // Leaving (the next track has no lyrics), it stays in its slot: swapping back to the title
        // on the way out pushed the title right for a moment as the button went.
        if (show) besideControls = controls || beside;
        if (button == null || progress <= 0f) {
            // Nothing on screen to swap: it appears where it belongs.
            if (swap != null) swap.cancel();
            swap = null;
            shownBeside = besideControls;
            swapLook = gone() ? 0f : 1f;
            titleShare = besideControls ? 0f : 1f;
        } else if (shownBeside != besideControls && swap == null) {
            // Between the title and the controls it does not travel: it shrinks, fades and blurs
            // away where it was and grows back the same way where it now belongs, quickly.
            startSwap();
        }
        if (button == null && show) {
            host = (ViewGroup) card;
            button = new ImageView(card.getContext());
            button.setId(View.generateViewId());
            notesDrawable = new LyricsSheetDrawable();
            companionDrawable = new CompanionFaceDrawable();
            button.setImageDrawable(notesDrawable);
            button.setScaleType(ImageView.ScaleType.FIT_CENTER);
            float density = card.getResources().getDisplayMetrics().density;
            int pad = Math.round(8f * density);
            button.setPadding(pad, pad, pad, pad);
            String language = card.getResources().getConfiguration().getLocales().get(0).getLanguage();
            button.setContentDescription(SystemUiLanguage.forLanguage(language, "显示歌词", "Show lyrics", "Hiện lời bài hát"));
            button.setOnClickListener(v -> {
                if (canvasControls) Main.toggleCanvasLyrics();
                else if (!LockLyrics.hasLyrics() && LockLyrics.bpmCompanionAvailable()) {
                    LockLyrics.toggleBpmCompanion();
                    Main.refreshMediaCardForMorph();
                } else Main.openLyricsFromButton();
            });
            button.setAlpha(0f);
            button.setScaleX(APPEAR_SCALE);
            button.setScaleY(APPEAR_SCALE);
            button.setVisibility(View.INVISIBLE);
            int size = Math.round(SIZE_DP * density);
            host.addView(button, new ViewGroup.LayoutParams(size, size));
            // The card writes its own constraints back whenever it likes, not only when we draw.
            if (watch == null) watch = () -> {
                if (button != null) heal();
                return true;
            };
            watched = host.getViewTreeObserver();
            watched.addOnPreDrawListener(watch);
        }
        if (button == null) return 0f;
        // A lyricless BPM companion is a separate action, not a lyrics button.
        boolean companionOnly = !LockLyrics.hasLyrics() && LockLyrics.bpmCompanionAvailable();
        boolean faceAction = companionOnly || LockLyrics.bpmCompanionChosen();
        button.setImageDrawable(faceAction ? companionDrawable : notesDrawable);
        if (notesDrawable != null) notesDrawable.setFilled(LockLyrics.lyricsShowing());
        if (companionDrawable != null) {
            companionDrawable.setFilled(LockLyrics.bpmCompanionShown());
        }
        if (requested != show) {
            requested = show;
            button.setClickable(show);
            button.setFocusable(show);
            button.setImportantForAccessibility(show ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (animator != null) animator.cancel();
            button.setVisibility(View.VISIBLE);
            animator = ValueAnimator.ofFloat(progress, show ? 1f : 0f);
            animator.setDuration(show ? 260L : 200L);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                applyLook();
            });
            animatorAt = android.os.SystemClock.uptimeMillis();
            animator.start();
        }
        boolean hide = LockLyrics.lyricsShowing();
        String language = card.getResources().getConfiguration().getLocales().get(0).getLanguage();
        button.setContentDescription(faceAction
                ? (LockLyrics.bpmCompanionShown()
                    ? SystemUiLanguage.forLanguage(language, "隐藏节拍表情", "Hide beat companion", "Ẩn Kaomoji theo nhịp")
                    : SystemUiLanguage.forLanguage(language, "显示节拍表情", "Show beat companion", "Hiện Kaomoji theo nhịp"))
                : (hide
                    ? SystemUiLanguage.forLanguage(language, "隐藏歌词", "Hide lyrics", "Ẩn lời bài hát")
                    : SystemUiLanguage.forLanguage(language, "显示歌词", "Show lyrics", "Hiện lời bài hát")));
        // The title gives the button room only while it is drawn by the title, eased across the
        // whole swap so the title glides rather than jumping.
        return (SIZE_DP + GAP_DP) * card.getResources().getDisplayMetrics().density * progress * titleShare;
    }

    /**
     * At rest the button must look the way its state says. The card's own layout passes can write
     * alpha and visibility back onto its children, and nothing drew them again until a restart.
     */
    private static void heal() {
        // It has been found on the card at 0x0: nothing to see until SystemUI restarted.
        int size = Math.round(SIZE_DP * button.getResources().getDisplayMetrics().density);
        ViewGroup.LayoutParams lp = button.getLayoutParams();
        if (lp.width != size || lp.height != size) {
            Xp.log("MCButton: sized " + lp.width + "x" + lp.height + " by the card, put back");
            lp.width = lp.height = size;
            button.setLayoutParams(lp);
        } else if (button.getWidth() == 0) {
            // Added in the middle of a layout pass the card may never come back for it.
            Xp.log("MCButton: never laid out, asked=" + button.isLayoutRequested() + ", laid out here");
            int exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
            button.measure(exact, exact);
            button.layout(0, 0, size, size);
        }
        // Seen "running" at 0 for good, with the button never shown: past its time, it is finished.
        if (animator != null && animator.isRunning()) {
            if (android.os.SystemClock.uptimeMillis() - animatorAt < 600L) return;
            Xp.log("MCButton: appearance stuck at " + progress + ", ended");
            animator.end();
        }
        if (swap != null) return;
        // The appearance is at one end or the other once nothing is animating it.
        float end = requested ? 1f : 0f;
        if (progress != end) {
            Xp.log("MCButton: appearance stopped at " + progress + ", finished to " + end);
            progress = end;
        }
        swapLook = gone() ? 0f : 1f;
        float look = progress * swapLook;
        int visibility = !requested && progress == 0f ? View.GONE : look > 0f ? View.VISIBLE : View.INVISIBLE;
        if (Math.abs(button.getAlpha() - look) < .01f && button.getVisibility() == visibility) return;
        Xp.log("MCButton: drawn alpha=" + button.getAlpha() + " vis=" + button.getVisibility()
                + " for look=" + look + ", redrawn");
        applyLook();
    }

    /** For `op lyricstate`: everything that decides whether the button is seen. */
    static String describe() {
        ImageView b = button;
        String state = "progress=" + progress + " swapLook=" + swapLook + " requested=" + requested
                + " beside=" + besideControls + "/" + shownBeside + " canvas=" + canvasControls
                + " swap=" + (swap != null) + " animating=" + (animator != null && animator.isRunning());
        if (b == null) return "button=none " + state;
        return "button=" + b.getWidth() + "x" + b.getHeight() + " lp=" + b.getLayoutParams().width
                + " vis=" + b.getVisibility() + " alpha=" + b.getAlpha() + " layoutAsked=" + b.isLayoutRequested()
                + "/" + host.isLayoutRequested() + " onCard=" + (b.getParent() == host)
                + " host=" + host.getClass().getSimpleName() + " " + state;
    }

    private static void startSwap() {
        swapPastMiddle = false;
        swapArriving = shownBeside && !besideControls && !canvasControls;
        // It grows by the title from the start, not from the slot it left at the middle.
        if (swapArriving) {
            shownBeside = false;
        }
        titleFrom = titleShare;
        swap = ValueAnimator.ofFloat(0f, 1f);
        swap.setDuration(SWAP_MS);
        swap.setInterpolator(new LinearInterpolator());
        swap.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            if (t >= .5f) {
                swapPastMiddle = true;
                shownBeside = besideControls;
            }
            // To or from nowhere there is one half to see, so it takes the whole swap.
            swapLook = gone() ? 1f - t : swapArriving ? t : Math.abs(1f - 2f * t);
            float eased = 1f - (1f - t) * (1f - t);
            titleShare = titleFrom + ((besideControls ? 0f : 1f) - titleFrom) * eased;
            if (t >= 1f) swap = null;
            applyLook();
            Main.refreshMediaCardForMorph();
        });
        swap.start();
    }

    /**
     * Grows out of its own centre where it rests (place keeps it there), blurred and faded in;
     * going, the same way back. A slot swap uses the very same look, only quicker.
     */
    private static void applyLook() {
        ImageView view = button;
        if (view == null) return;
        float look = progress * swapLook;
        view.setAlpha(look);
        float scale = APPEAR_SCALE + (1f - APPEAR_SCALE) * look;
        view.setScaleX(scale);
        view.setScaleY(scale);
        float radius = (1f - look) * BLUR_DP * view.getResources().getDisplayMetrics().density;
        view.setRenderEffect(radius < 0.5f ? null : RenderEffect.createBlurEffect(
                radius, radius, Shader.TileMode.DECAL));
        // shortcut: gone from under the thumbnail, where it covered other apps' extra controls,
        // until that row can be measured for room. Invisible so it takes no touches there either.
        if (!requested && progress == 0f) view.setVisibility(View.GONE);
        else view.setVisibility(look > 0f ? View.VISIBLE : View.INVISIBLE);
        if (host != null) host.postInvalidateOnAnimation();
    }

    static void place(View card, TextView title, TextView artist, View artwork) {
        if (button == null || host != card || title == null || progress <= 0f || gone()) return;
        Layout layout = title.getLayout();
        if (layout == null || layout.getLineCount() == 0) return;
        float density = card.getResources().getDisplayMetrics().density;
        int size = Math.round(SIZE_DP * density);
        float top = position(card, title, false);
        float bottom = artist != null && artist.isShown()
                ? position(card, artist, false) + artist.getHeight() : top + title.getHeight();
        if (!Float.isFinite(top) || !Float.isFinite(bottom)) return;
        float y = (top + bottom - size) / 2f;
        // Its own place, the thumbnail's left edge, wherever the title is drawn: riding the title
        // it moved with every change of song and followed a centred title into the middle.
        float left = artwork == null ? Float.NaN : position(card, artwork, true);
        if (!Float.isFinite(left)) left = card.getPaddingLeft() + 24f * density;
        left = Math.max(card.getPaddingLeft(), left);
        if (shownBeside) {
            float artLeft = artwork == null ? 16f * density : position(card, artwork, true);
            float artWidth = artwork == null ? size : artwork.getWidth();
            float besideLeft = artLeft + (artWidth - size) / 2f;
            View action = null;
            for (String name : new String[]{"actionPlayPause", "actionPrev", "actionNext", "action0", "media_play_pause"}) {
                int id = card.getResources().getIdentifier(name, "id", "com.android.systemui");
                View candidate = id == 0 ? null : card.findViewById(id);
                if (candidate != null && candidate.isShown()) { action = candidate; break; }
            }
            float centre = action == null ? card.getHeight() * .6f
                    : position(card, action, false) + action.getHeight() / 2f;
            left = besideLeft;
            y = centre - size / 2f;
        }
        // Wherever its spot jumps - the controls row of the Canvas player moving, say - it does
        // not ride along: it holds where it was, shrinks away and grows back at the new spot.
        float jump = JUMP_DP * density;
        if (!shownBeside) restAt = null;
        if (swap == null && shownBeside && restAt != null && progress >= 1f
                && (Math.abs(left - restAt[0]) > jump || Math.abs(y - restAt[1]) > jump)) {
            heldAt = restAt;
            startSwap();
        }
        if (swap == null) heldAt = null;
        if (heldAt != null && !swapPastMiddle) {
            left = heldAt[0];
            y = heldAt[1];
        } else restAt = new float[]{left, y};
        // Let the OEM parent own layout; transforms also keep the click target aligned.
        button.setTranslationX(Math.round(left) - button.getLeft());
        button.setTranslationY(Math.round(y) - button.getTop());
        int color = title.getCurrentTextColor();
        if (tint != color) {
            tint = color;
            button.setImageTintList(ColorStateList.valueOf(color));
        }
    }

    /** The slot off the title has no button outside Canvas: it shrinks away where it stands. */
    private static boolean gone() {
        return besideControls && !canvasControls;
    }

    /** Shown, or on its way in, beside the title rather than under the thumbnail. */
    static boolean byTitle() {
        return button != null && requested && !besideControls;
    }

    /** Whether raw screen coordinates land on the visible card action button. */
    static boolean containsPoint(float x, float y) {
        if (button == null || host == null || !button.isShown() || !requested) return false;
        int[] loc = new int[2];
        host.getLocationOnScreen(loc);
        float left = position(host, button, true);
        float top = position(host, button, false);
        if (!Float.isFinite(left) || !Float.isFinite(top)) return false;
        float w = button.getWidth();
        float h = button.getHeight();
        return x >= loc[0] + left && x < loc[0] + left + w
                && y >= loc[1] + top && y < loc[1] + top + h;
    }

    private static float position(View card, View view, boolean horizontal) {
        float value = 0f;
        while (view != null && view != card) {
            value += horizontal ? view.getLeft() + view.getTranslationX()
                    : view.getTop() + view.getTranslationY();
            if (!(view.getParent() instanceof View)) return Float.NaN;
            view = (View) view.getParent();
        }
        return view == card ? value : Float.NaN;
    }

    static void release() {
        if (animator != null) animator.cancel();
        animator = null;
        if (host != null && button != null) {
            // A host taken off the window answers with another observer than the one watched.
            if (watch != null) (watched != null && watched.isAlive() ? watched : host.getViewTreeObserver())
                    .removeOnPreDrawListener(watch);
            host.removeView(button);
        }
        host = null;
        button = null;
        notesDrawable = null;
        companionDrawable = null;
        requested = false;
        canvasControls = false;
        besideControls = false;
        if (swap != null) swap.cancel();
        swap = null;
        shownBeside = false;
        swapLook = 1f;
        swapPastMiddle = false;
        titleFrom = titleShare;
        restAt = heldAt = null;
        titleShare = titleFrom = 0f;
        progress = 0f;
        tint = 0;
    }
}
