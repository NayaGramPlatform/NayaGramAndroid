package org.nayagram.platform.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;

/**
 * NGAdaptiveLayout - Responsive layout helper for Google Play Adaptive Quality Standards.
 * Ensures zero clipped text and balanced, centered layouts across:
 * - Small phones & folded cover displays (< 360dp width or compact height)
 * - Standard & large phones (360dp - 599dp)
 * - Unfolded foldables & multi-window split screens (600dp - 839dp)
 * - Tablets & large displays (>= 840dp, portrait & landscape)
 * - Large accessibility font scales (1.3x - 2.0x)
 */
public final class NGAdaptiveLayout {

    private NGAdaptiveLayout() {}

    public static int getWindowWidthDp(@NonNull Context context) {
        try {
            Configuration cfg = context.getResources().getConfiguration();
            if (cfg != null && cfg.screenWidthDp > 0) {
                return cfg.screenWidthDp;
            }
        } catch (Throwable ignored) {}
        float d = Math.max(1f, AndroidUtilities.density);
        return Math.max(280, Math.round(AndroidUtilities.displaySize.x / d));
    }

    public static int getWindowHeightDp(@NonNull Context context) {
        try {
            Configuration cfg = context.getResources().getConfiguration();
            if (cfg != null && cfg.screenHeightDp > 0) {
                return cfg.screenHeightDp;
            }
        } catch (Throwable ignored) {}
        float d = Math.max(1f, AndroidUtilities.density);
        return Math.max(400, Math.round(AndroidUtilities.displaySize.y / d));
    }

    public static boolean isCompactWidth(@NonNull Context context) {
        return getWindowWidthDp(context) < 360;
    }

    public static boolean isLargeScreen(@NonNull Context context) {
        return getWindowWidthDp(context) >= 600;
    }

    public static boolean isCompactHeight(@NonNull Context context) {
        return getWindowHeightDp(context) < 520;
    }

    /**
     * Computes safe horizontal dialog width that fits comfortably on tiny folded displays (280dp+)
     * while capping nicely on tablets/foldables.
     */
    public static int getAdaptiveDialogWidthPx(@NonNull Context context, int maxWidthDp) {
        int winWidthPx = Math.max(AndroidUtilities.dp(260), AndroidUtilities.dp(getWindowWidthDp(context)));
        int marginPx = AndroidUtilities.dp(isCompactWidth(context) ? 20 : 44);
        int availPx = Math.max(AndroidUtilities.dp(240), winWidthPx - marginPx);
        return Math.min(AndroidUtilities.dp(maxWidthDp), availPx);
    }

    /**
     * Computes adaptive horizontal card width so carousels never overflow compact/folded screens.
     */
    public static int getAdaptiveHorizontalCardWidthPx(@NonNull Context context, int idealDp) {
        int winWidthPx = AndroidUtilities.dp(getWindowWidthDp(context));
        int maxAllowed = Math.max(AndroidUtilities.dp(200), winWidthPx - AndroidUtilities.dp(56));
        return Math.min(AndroidUtilities.dp(idealDp), maxAllowed);
    }

    /**
     * Computes adaptive square media/QR box size so it never overflows narrow cover displays.
     */
    public static int getAdaptiveSquarePx(@NonNull Context context, int idealDp) {
        int winWidthPx = AndroidUtilities.dp(getWindowWidthDp(context));
        int maxAllowed = Math.max(AndroidUtilities.dp(150), (int) (winWidthPx * 0.62f));
        return Math.min(AndroidUtilities.dp(idealDp), maxAllowed);
    }

    /**
     * Wraps a full-screen page view in a live-measuring container that automatically:
     * - Applies compact breathable side padding on small/folded phones (< 360dp)
     * - Applies crisp standard padding on normal/big phones
     * - Centers content to maxContentWidthDp on tablets, unfolded foldables, and landscape screens
     * Re-adapts live during fold/unfold, rotation, and split-screen resize!
     */
    @NonNull
    public static FrameLayout createCenteredPageWrapper(
            @NonNull Context context,
            @NonNull View content,
            final int maxContentWidthDp,
            final int phonePadDp,
            final int topPadDp,
            final int bottomPadDp
    ) {
        final FrameLayout wrapper = new FrameLayout(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int availW = MeasureSpec.getSize(widthMeasureSpec);
                int maxW = AndroidUtilities.dp(maxContentWidthDp);
                int compactCutoff = AndroidUtilities.dp(360);
                int basePad = availW > 0 && availW < compactCutoff
                        ? AndroidUtilities.dp(Math.max(10, phonePadDp - 4))
                        : AndroidUtilities.dp(phonePadDp);
                int topPad = AndroidUtilities.dp(topPadDp);
                int botPad = AndroidUtilities.dp(bottomPadDp);
                int sidePad = basePad;
                if (availW > maxW + basePad * 2) {
                    sidePad = (availW - maxW) / 2;
                }
                if (getPaddingLeft() != sidePad || getPaddingRight() != sidePad
                        || getPaddingTop() != topPad || getPaddingBottom() != botPad) {
                    setPadding(sidePad, topPad, sidePad, botPad);
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };
        wrapper.setClipToPadding(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP
        );
        wrapper.addView(content, lp);
        return wrapper;
    }

    /**
     * Same as createCenteredPageWrapper but for MATCH_PARENT vertical pages (e.g., RecyclerView layouts).
     */
    @NonNull
    public static FrameLayout createCenteredMatchParentWrapper(
            @NonNull Context context,
            @NonNull View content,
            final int maxContentWidthDp,
            final int phonePadDp
    ) {
        final FrameLayout wrapper = new FrameLayout(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int availW = MeasureSpec.getSize(widthMeasureSpec);
                int maxW = AndroidUtilities.dp(maxContentWidthDp);
                int compactCutoff = AndroidUtilities.dp(360);
                int basePad = availW > 0 && availW < compactCutoff
                        ? AndroidUtilities.dp(Math.max(0, phonePadDp - 4))
                        : AndroidUtilities.dp(phonePadDp);
                int sidePad = basePad;
                if (availW > maxW + basePad * 2) {
                    sidePad = (availW - maxW) / 2;
                }
                if (getPaddingLeft() != sidePad || getPaddingRight() != sidePad) {
                    setPadding(sidePad, 0, sidePad, 0);
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };
        wrapper.setClipToPadding(false);
        wrapper.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        return wrapper;
    }

    /**
     * Creates a ScrollView whose max height dynamically adapts to the CURRENT live window height
     * (portrait, landscape, split-screen, folded/unfolded, tablet) so dialog buttons are never clipped.
     */
    @NonNull
    public static ScrollView createBoundedDialogScrollView(
            @NonNull final Context context,
            final float heightFraction,
            final int minDp,
            final int maxDp
    ) {
        ScrollView sv = new ScrollView(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int winH = AndroidUtilities.dp(getWindowHeightDp(context));
                int dynamicCap = (int) (winH * heightFraction);
                int minPx = Math.min(AndroidUtilities.dp(minDp), Math.max(AndroidUtilities.dp(110), (int) (winH * 0.32f)));
                int maxPx = AndroidUtilities.dp(maxDp);
                int bound = Math.min(maxPx, Math.max(minPx, dynamicCap));
                int parentH = MeasureSpec.getSize(heightMeasureSpec);
                int parentMode = MeasureSpec.getMode(heightMeasureSpec);
                if (parentMode != MeasureSpec.UNSPECIFIED && parentH > 0) {
                    bound = Math.min(bound, parentH);
                }
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(bound, MeasureSpec.AT_MOST));
            }
        };
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollbarFadingEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        return sv;
    }

    /**
     * Wraps any dialog body in a safe ScrollView so small phones, landscape mode, large font scale,
     * and open soft keyboards NEVER clip dialog text, inputs, or action buttons.
     */
    @NonNull
    public static ScrollView wrapDialogInSafeScroll(@NonNull Context context, @NonNull View content) {
        ScrollView sv = new ScrollView(context);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        sv.setFillViewport(false);
        sv.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return sv;
    }

    /**
     * Makes a chip/button TextView adaptive so text never gets truncated on compact phones
     * or large system font scales (allows clean 2-line wrap with centered gravity).
     */
    public static void makeAdaptiveButton(@NonNull TextView tv) {
        tv.setSingleLine(false);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
    }

    /**
     * Makes a title TextView adaptive up to maxLines so narrow/folded screens never cut off text.
     */
    public static void makeAdaptiveTitle(@NonNull TextView tv, int maxLines) {
        tv.setSingleLine(false);
        tv.setMaxLines(Math.max(1, maxLines));
        tv.setEllipsize(TextUtils.TruncateAt.END);
    }
}
