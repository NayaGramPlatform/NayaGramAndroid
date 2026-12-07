package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.ui.Stars.StarsController.findAttribute;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.AnimatedFloat;
import org.telegram.ui.Components.ButtonBounce;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Interactive 3D orbital crystal-bubble NFT gifts around the profile avatar.
 * Models official Telegram-iOS / Cherrygram 3-ring tilted orbital mechanics,
 * serene zero-gravity cruise, direct under-finger elastic grab-to-grow tether,
 * soft collision bounces, and crystal-clear pastel glass soap-bubble rendering.
 */
public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    // ---- Calm, silky Telegram-iOS / Cherrygram orbital constants (logical dp) ----
    private static final double TWO_PI = Math.PI * 2.0;
    private static final double CRUISE_SPEED = 0.165;         // rad/s (~38s serene Cherrygram/iOS hands-free orbit)
    private static final double MAX_SPEED = 1.15;             // rad/s (calm silky fling, never rapid)
    private static final float REFERENCE_RADIUS_DP = 138.0f;
    private static final float GRAB_REACH = 1.18f;
    private static final double TAP_DURATION_SEC = 0.50;
    private static final float TAP_MAX_DIST_DP = 8.0f;
    private static final float EDGE_SWIPE_BACK_DP = 16.0f;
    private static final float SPIN_DECISION_DP = 8.0f;
    private static final double PRESENCE_STIFFNESS = 140.0;
    private static final double PRESENCE_DAMPING = 11.5;
    private static final int DROP_PATH_STEPS = 64;

    private static final class OrbitRing {
        final float radiusDp;
        final double sinTilt;
        final double cosTilt;
        final double sinRoll;
        final double cosRoll;
        final float sizeDp;

        OrbitRing(float radiusDp, double tiltDeg, double rollDeg, float sizeDp) {
            this.radiusDp = radiusDp;
            double t = Math.toRadians(tiltDeg);
            double r = Math.toRadians(rollDeg);
            this.sinTilt = Math.sin(t);
            this.cosTilt = Math.cos(t);
            this.sinRoll = Math.sin(r);
            this.cosRoll = Math.cos(r);
            this.sizeDp = sizeDp;
        }

        void point(double angle, float cx, float cy, float scale, float[] outXYZ) {
            double r = radiusDp * scale;
            double x = Math.cos(angle) * r;
            double y = Math.sin(angle) * r * sinTilt;
            double z = Math.sin(angle) * r * cosTilt;
            outXYZ[0] = cx + (float) (x * cosRoll - y * sinRoll);
            outXYZ[1] = cy + (float) (x * sinRoll + y * cosRoll);
            outXYZ[2] = (float) z;
        }

        double nearestFront(float px, float py, float cx, float cy, float scale, float[] scratch) {
            double best = Math.PI * 0.5;
            float bestDist = Float.MAX_VALUE;
            for (int step = 0; step <= 72; step++) {
                double a = Math.PI * (0.08 + 0.84 * step / 72.0);
                point(a, cx, cy, scale, scratch);
                float d = (float) Math.hypot(scratch[0] - px, scratch[1] - py);
                if (d < bestDist) {
                    bestDist = d;
                    best = a;
                }
            }
            return best;
        }

        void tangent(double angle, float cx, float cy, float scale, float[] outXY, float[] scratchA, float[] scratchB) {
            point(angle + 0.001, cx, cy, scale, scratchA);
            point(angle - 0.001, cx, cy, scale, scratchB);
            outXY[0] = (scratchA[0] - scratchB[0]) / 0.002f;
            outXY[1] = (scratchA[1] - scratchB[1]) / 0.002f;
        }
    }

    // Exact Telegram-iOS / Cherrygram 3-ring tilted 3D planetary halo (graceful arc above avatar & across name)
    private static final OrbitRing[] RINGS = new OrbitRing[]{
            new OrbitRing(88.0f,  29.0,  13.0, 16.2f),
            new OrbitRing(122.0f, 25.5,  -9.5, 14.4f),
            new OrbitRing(152.0f, 22.0,   6.0, 12.6f)
    };
    private static final int[] RING_FOR_GIFT = new int[]{1, 0, 2};

    // Exact Telegram-iOS crowd scaling: 1.0 (<=3), 0.92 (4), 0.86 (5), 0.80 (6) -> petite, airy spacing
    private static float crowdScale(int count) {
        if (count <= 3) return 1.0f;
        return Math.max(0.58f, 0.92f - 0.06f * (count - 4));
    }

    private static String formatSlugLabel(String slug) {
        if (TextUtils.isEmpty(slug)) return "";
        int dash = slug.lastIndexOf('-');
        String rawName = dash > 0 ? slug.substring(0, dash) : slug;
        String numPart = (dash > 0 && dash + 1 < slug.length()) ? slug.substring(dash + 1) : "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rawName.length(); i++) {
            char ch = rawName.charAt(i);
            if (i > 0 && Character.isUpperCase(ch) && Character.isLowerCase(rawName.charAt(i - 1))) {
                sb.append(' ');
            }
            sb.append(ch);
        }
        if (!numPart.isEmpty()) {
            sb.append(" #").append(numPart);
        }
        return sb.toString().trim();
    }

    /**
     * Lifts dark/muddy NFT backdrop colors into luminous pastel crystal soap-bubble tints
     * so every bubble glows cleanly over both dark and light profile headers.
     */
    private static int brightenGlassTint(int rgb, float minSat, float minVal) {
        float[] hsv = new float[3];
        Color.colorToHSV(rgb | 0xFF000000, hsv);
        hsv[1] = Utilities.clamp(Math.max(hsv[1] * 1.12f, minSat), 0.35f, 0.84f);
        hsv[2] = Utilities.clamp(Math.max(hsv[2] * 1.35f, minVal), minVal, 1.0f);
        return Color.HSVToColor(0xFF, hsv);
    }

    private static double wrapAngle(double a) {
        double x = a % TWO_PI;
        if (x > Math.PI) x -= TWO_PI;
        if (x <= -Math.PI) x += TWO_PI;
        return x;
    }

    private static void tether(float vx, float vy, float[] out) {
        double len = Math.hypot(vx, vy);
        if (len <= 0.01) {
            out[0] = 0f;
            out[1] = 0f;
            return;
        }
        double k = (len - 46.0 * Math.tanh(len / 95.0)) / len;
        out[0] = (float) (vx * k);
        out[1] = (float) (vy * k);
    }

    private static float softenAxis(float v, float lo, float hi) {
        if (v < lo) return (float) (lo - 16.0 * Math.tanh((lo - v) / 16.0));
        if (v > hi) return (float) (hi + 16.0 * Math.tanh((v - hi) / 16.0));
        return v;
    }

    private static final int TOUCH_NONE = 0;
    private static final int TOUCH_POSSIBLE = 1;
    private static final int TOUCH_HOLD = 2;
    private static final int TOUCH_SPIN = 3;

    private final int currentAccount;
    private final long dialogId;
    private final View avatarContainer;
    private final ProfileActivity.AvatarImageView avatarImage;
    private final Theme.ResourcesProvider resourcesProvider;
    private final int[] locationOnScreen = new int[2];
    private final RectF carouselZone = new RectF();
    private final ArrayList<Gift> drawOrder = new ArrayList<>();
    private final Comparator<Gift> depthComparator = (a, b) -> Float.compare(a.drawZ, b.drawZ);
    private final ArrayList<Gift> formationOrder = new ArrayList<>();
    private final HashMap<Gift, Double> formationLag = new HashMap<>();
    private final HashMap<Gift, float[]> scratchDents = new HashMap<>();
    private final float[] tmpXYZ = new float[3];
    private final float[] tmpXYZ2 = new float[3];
    private final float[] tmpXY = new float[2];
    private final float[] tmpTether = new float[2];

    // Luminous crystal soap-bubble highlight tools
    private final Path dropPath = new Path();
    private final Paint dropRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropBouncePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint avatarRimGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPillTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ovalScratch = new RectF();
    private final RectF pillScratch = new RectF();
    private Shader rimGradient;
    private float cachedHighlightRadius = -1f;

    private View frontOverlayView;
    private double orbitDirection = -1.0;
    private double crowdFactor = 1.0;
    private double clockSeconds = 0.0;
    private long lastFrameTimeNanos = 0L;

    // Last computed orbit geometry in logical dp
    private float lastCenterXdp = 201f;
    private float lastCenterYdp = 136f;
    private float lastAvatarRadiusDp = 50f;
    private float lastRingScale = 1.0f;
    private float lastBoundsMinXdp = 0f;
    private float lastBoundsMaxXdp = 402f;
    private float lastBoundsMinYdp = 0f;
    private float lastBoundsMaxYdp = 360f;
    private float lastAvatarCxPx, lastAvatarCyPx, lastAvatarRadiusPx;

    // Touch state
    private int touchMode = TOUCH_NONE;
    private Gift heldGift = null;
    private double holdStartSec = 0.0;
    private float touchStartXdp, touchStartYdp;
    private float translationXdp, translationYdp;
    private float lastTranslationXdp;
    private boolean touchMovedBeyondTap = false;
    private VelocityTracker velocityTracker;

    private boolean active = true;

    public void setActive(boolean f) {
        this.active = f;
        if (!f) {
            cancelTouch();
        }
    }

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);

        this.currentAccount = currentAccount;
        this.dialogId = dialogId;
        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;
        this.resourcesProvider = resourcesProvider;

        dropRimPaint.setStyle(Paint.Style.STROKE);
        dropSpecularPaint.setStyle(Paint.Style.FILL);
        dropBouncePaint.setStyle(Paint.Style.FILL);
        avatarRimGlowPaint.setStyle(Paint.Style.STROKE);
        avatarRimGlowPaint.setStrokeCap(Paint.Cap.ROUND);

        labelPillBgPaint.setStyle(Paint.Style.FILL);
        labelPillBgPaint.setColor(0x96141418);
        labelPillStrokePaint.setStyle(Paint.Style.STROKE);
        labelPillStrokePaint.setStrokeWidth(dpf2(0.8f));
        labelPillStrokePaint.setColor(0x36FFFFFF);
        labelPillTextPaint.setColor(0xFFFFFFFF);
        labelPillTextPaint.setTextSize(dp(11.5f));
        labelPillTextPaint.setTypeface(AndroidUtilities.bold());
    }

    private void ensureDropHighlightShaders(float r) {
        if (Math.abs(cachedHighlightRadius - r) < 0.75f) {
            return;
        }
        cachedHighlightRadius = r;
        // Delicate top-left lit crystal soap-bubble rim
        rimGradient = new LinearGradient(
                -r * 0.75f, -r * 0.88f, r * 0.75f, r * 0.88f,
                new int[]{0xD8FFFFFF, 0x48E8F7FF, 0x18FFFFFF, 0x64FFFFFF},
                new float[]{0f, 0.35f, 0.72f, 1f},
                Shader.TileMode.CLAMP
        );
        dropRimPaint.setShader(rimGradient);

        dropSpecularPaint.setShader(new RadialGradient(
                0f, 0f, Math.max(1f, r * 0.38f),
                new int[]{0xB8FFFFFF, 0x44FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP
        ));
        dropBouncePaint.setShader(new RadialGradient(
                0f, 0f, Math.max(1f, r * 0.30f),
                new int[]{0x4CFFFFFF, 0x00FFFFFF},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP
        ));
    }

    public View createFrontOverlayView(Context context) {
        frontOverlayView = new View(context) {
            @Override
            protected void onDraw(@NonNull Canvas canvas) {
                drawFrontGifts(canvas);
            }
        };
        frontOverlayView.setAlpha(getAlpha());
        frontOverlayView.setVisibility(getVisibility());
        return frontOverlayView;
    }

    @Override
    public void setAlpha(float alpha) {
        super.setAlpha(alpha);
        if (frontOverlayView != null) {
            frontOverlayView.setAlpha(alpha);
        }
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        if (frontOverlayView != null) {
            frontOverlayView.setVisibility(visibility);
        }
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (frontOverlayView != null) {
            frontOverlayView.invalidate();
        }
    }

    public float expandProgress, collapseProgress;
    public boolean isOpening;

    public void setExpandProgress(float progress) {
        if (this.expandProgress != progress) {
            this.expandProgress = progress;
            invalidate();
        }
    }

    public void setCollapseProgress(float progress, boolean isOpening) {
        this.isOpening = isOpening;
        float newProgress = Utilities.clamp01((progress - 0.3f) / 0.7f);
        if (this.collapseProgress != newProgress) {
            this.collapseProgress = newProgress;
            invalidate();
        }
    }

    private float actionBarProgress;

    public void setActionBarActionMode(float progress) {
        actionBarProgress = progress;
        invalidate();
    }

    private float left, right, cy;
    private float expandY, maxExpandY;
    private final AnimatedFloat rightAnimated = new AnimatedFloat(this, 0, 350, CubicBezierInterpolator.EASE_OUT_QUINT);

    public void setBounds(float left, float right, float cy, boolean animated, int maxExpandY) {
        boolean changed = Math.abs(left - this.left) > 0.1f || Math.abs(right - this.right) > 0.1f || Math.abs(cy - this.cy) > 0.1f;
        this.left = left;
        this.right = right;
        if (!animated) {
            this.rightAnimated.set(this.right, true);
        }
        this.cy = cy;
        this.maxExpandY = maxExpandY + cy;
        if (changed) {
            invalidate();
        }
    }

    public void setExpandCoords(float y) {
        this.expandY = y;
        invalidate();
    }

    private float progressToInsets = 1f;

    public void setProgressToStoriesInsets(float progressToInsets) {
        if (this.progressToInsets == progressToInsets) {
            return;
        }
        this.progressToInsets = progressToInsets;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.addView(this);
            }
        }

        lastFrameTimeNanos = 0L;
        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.removeView(this);
            }
        }
        cancelTouch();
        lastFrameTimeNanos = 0L;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.starUserGiftsLoaded) {
            if ((long) args[0] == dialogId) {
                update();
            }
        }
    }

    public final class Gift {

        public final long id;
        public final TLRPC.Document document;
        public final long documentId;
        public final int color;
        public final int edgeColor;
        public final int glassColor;
        public final int glassRimColor;
        public final String slug;
        public final String label;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        // ---- Orbital physics state (logical dp) ----
        int index;
        int ringIndex;
        OrbitRing ring;
        double angle;
        double speed = CRUISE_SPEED;
        float offsetX, offsetY, offsetZ;
        float offsetVelX, offsetVelY, offsetVelZ;
        double grow = 0.0;
        double growVel = 0.0;
        double popStartSec = -1.0;
        float pullX, pullY;
        float pullVelX, pullVelY;
        float screenVelX, screenVelY;
        float lastPosX, lastPosY;
        boolean hasLastPos = false;
        float squashX, squashY;
        float posX, posY, posZ;
        float radiusDp = 15f;
        boolean held = false;
        boolean launched = false;
        double presence = 0.0;
        double presenceVel = 0.0;
        boolean initializedOrbit = false;
        double flowPhase;

        // ---- Screen-space render snapshot (px) ----
        public float drawX, drawY, drawRadiusPx, drawAlpha, drawZ;
        public float drawPullX, drawPullY, drawSquashX, drawSquashY;
        public float drawGrow;
        public boolean drawVisible;

        public Gift(TL_stars.TL_starGiftUnique gift) {
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop != null ? (backdrop.center_color | 0xFF000000) : 0xFF64B5F6;
            edgeColor = backdrop != null ? (backdrop.edge_color | 0xFF000000) : color;
            glassColor = brightenGlassTint(color, 0.45f, 0.90f);
            glassRimColor = brightenGlassTint(edgeColor, 0.55f, 0.84f);
            slug = gift.slug;
            if (!TextUtils.isEmpty(gift.title)) {
                label = gift.num > 0 ? (gift.title + " #" + gift.num) : gift.title;
            } else {
                label = formatSlugLabel(gift.slug);
            }
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0013;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color != 0 ? (status.edge_color | 0xFF000000) : color;
            glassColor = brightenGlassTint(color, 0.45f, 0.90f);
            glassRimColor = brightenGlassTint(edgeColor, 0.55f, 0.84f);
            slug = status.slug;
            label = formatSlugLabel(status.slug);
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0013;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 5);
            final float gsz = dp(34);
            particles.bounds.set(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f);
        }

        public boolean equals(Gift b) {
            return b != null && b.id == id;
        }

        public RadialGradient gradient;
        public RadialGradient bubbleGradient;
        public final Matrix gradientMatrix = new Matrix();
        public Paint gradientPaint;
        public Paint bubblePaint;
        public AnimatedEmojiDrawable emojiDrawable;
        public AnimatedFloat animatedFloat;

        public final RectF bounds = new RectF();
        public final ButtonBounce bounce = new ButtonBounce(ProfileGiftsView.this);

        public void copy(Gift b) {
            gradient = b.gradient;
            bubbleGradient = b.bubbleGradient;
            emojiDrawable = b.emojiDrawable;
            gradientPaint = b.gradientPaint;
            bubblePaint = b.bubblePaint;
            animatedFloat = b.animatedFloat;
            particles = b.particles;
            position = b.position;

            index = b.index;
            ringIndex = b.ringIndex;
            ring = b.ring;
            angle = b.angle;
            speed = b.speed;
            offsetX = b.offsetX;
            offsetY = b.offsetY;
            offsetZ = b.offsetZ;
            offsetVelX = b.offsetVelX;
            offsetVelY = b.offsetVelY;
            offsetVelZ = b.offsetVelZ;
            grow = b.grow;
            growVel = b.growVel;
            popStartSec = b.popStartSec;
            pullX = b.pullX;
            pullY = b.pullY;
            pullVelX = b.pullVelX;
            pullVelY = b.pullVelY;
            screenVelX = b.screenVelX;
            screenVelY = b.screenVelY;
            lastPosX = b.lastPosX;
            lastPosY = b.lastPosY;
            hasLastPos = b.hasLastPos;
            squashX = b.squashX;
            squashY = b.squashY;
            posX = b.posX;
            posY = b.posY;
            posZ = b.posZ;
            radiusDp = b.radiusDp;
            held = b.held;
            launched = b.launched;
            presence = b.presence;
            presenceVel = b.presenceVel;
            initializedOrbit = b.initializedOrbit;
            flowPhase = b.flowPhase;
        }

        /**
         * Renders a crystal-clear luminous pastel glass soap bubble:
         * - Perfectly circular sphere at rest (zero lumpy edges!)
         * - Smooth 64-step liquid-jelly deformation ONLY during drag/fling/collision
         * - Vivid centered NFT sticker + crisp delicate top-left glass specular crescent.
         */
        public void draw(Canvas canvas) {
            if (!drawVisible || drawAlpha <= 0.005f || drawRadiusPx < 1.5f) return;

            final float r = drawRadiusPx;
            final float alpha = drawAlpha;
            final float t = (float) (clockSeconds + flowPhase);

            final float pullLen = (float) Math.hypot(drawPullX, drawPullY);
            final float stretch = Math.min(pullLen / Math.max(r, 1f), 0.55f);
            final float dentLen = (float) Math.hypot(drawSquashX, drawSquashY);
            final float pullShiftX = drawPullX * 0.36f;
            final float pullShiftY = drawPullY * 0.36f;

            // Use perfectly round anti-aliased sphere at rest; liquid jelly path when pulled/dented
            final boolean useOrganicPath = stretch > 0.025f || dentLen > 0.006f || drawGrow > 0.08f;
            if (useOrganicPath) {
                final float wayX = pullLen > 0.5f ? drawPullX / pullLen : 1f;
                final float wayY = pullLen > 0.5f ? drawPullY / pullLen : 0f;
                final float sideX = -wayY;
                final float sideY = wayX;
                final float alongScale = 1.0f + 0.34f * stretch;
                final float acrossScale = 1.0f / (1.0f + 0.16f * stretch);
                final float dentDirX = dentLen > 0.002f ? drawSquashX / dentLen : 0f;
                final float dentDirY = dentLen > 0.002f ? drawSquashY / dentLen : 0f;
                final float flow = t * 1.05f;
                final float wobble = 0.014f * drawGrow + 0.018f * stretch;

                dropPath.rewind();
                for (int k = 0; k < DROP_PATH_STEPS; k++) {
                    final float a = (float) (k * TWO_PI / DROP_PATH_STEPS);
                    final float ca = (float) Math.cos(a);
                    final float sa = (float) Math.sin(a);

                    final float edgeK = 1.0f + wobble * (
                            (float) Math.sin(2.0f * a + 0.90f * flow)
                          + 0.55f * (float) Math.sin(3.0f * a - 1.25f * flow + 1.0f)
                    );
                    float pr = r * edgeK;

                    if (dentLen > 0.002f) {
                        float dotDent = ca * dentDirX + sa * dentDirY;
                        if (dotDent > 0.2f) {
                            float u = Utilities.clamp01((dotDent - 0.2f) / 0.8f);
                            float smooth = u * u * (3f - 2f * u);
                            pr *= (1.0f - dentLen * 0.42f * smooth);
                        }
                        pr *= (1.0f + dentLen * 0.10f);
                    }

                    float lx = ca * pr;
                    float ly = sa * pr;
                    if (stretch > 0.01f) {
                        float projAlong = lx * wayX + ly * wayY;
                        float projSide = lx * sideX + ly * sideY;
                        float uScaled = projAlong * alongScale;
                        float vScaled = projSide * acrossScale;
                        lx = uScaled * wayX + vScaled * sideX + pullShiftX * 0.30f;
                        ly = uScaled * wayY + vScaled * sideY + pullShiftY * 0.30f;
                    }

                    if (k == 0) {
                        dropPath.moveTo(lx, ly);
                    } else {
                        dropPath.lineTo(lx, ly);
                    }
                }
                dropPath.close();
            }

            canvas.save();
            canvas.translate(drawX, drawY);

            // 1. Whisper-subtle tight contact glow (zero bloated outer fog — crisp Cherrygram soap bubble)
            if (gradientPaint != null && gradient != null) {
                float haloR = r * 1.04f;
                float haloScale = haloR / dp(18f);
                gradientMatrix.setScale(haloScale, haloScale);
                gradient.setLocalMatrix(gradientMatrix);
                gradientPaint.setAlpha((int) (0xFF * alpha * (0.14f + 0.16f * drawGrow)));
                canvas.drawCircle(pullShiftX * 0.14f, pullShiftY * 0.14f, haloR, gradientPaint);
            }

            // 2. Translucent luminous pastel glass body
            canvas.save();
            if (useOrganicPath) {
                canvas.clipPath(dropPath);
            }
            if (bubblePaint != null && bubbleGradient != null) {
                float bodyScale = r / dp(18f);
                gradientMatrix.setScale(bodyScale, bodyScale);
                gradientMatrix.postTranslate(pullShiftX * 0.20f, pullShiftY * 0.20f);
                bubbleGradient.setLocalMatrix(gradientMatrix);
                bubblePaint.setAlpha((int) (0xFF * alpha));
                if (useOrganicPath) {
                    canvas.drawPath(dropPath, bubblePaint);
                } else {
                    canvas.drawCircle(0f, 0f, r, bubblePaint);
                }
            }

            // 3. Delicate twinkling sparkles inside the crystal bubble
            if (particles != null) {
                canvas.save();
                float pScale = r / dp(18f);
                canvas.scale(pScale, pScale);
                particles.process();
                particles.draw(canvas, Color.WHITE, alpha * 0.55f);
                canvas.restore();
            }

            // 4. Crisp vivid NFT collectible floating cleanly inside crystal sphere
            if (emojiDrawable != null) {
                final float shown = r * 1.24f * (1.0f + 0.06f * drawGrow);
                final float swayDeg = 2.6f * (float) Math.sin(t * 0.42f);
                final float driftX = r * 0.025f * (float) Math.sin(t * 0.38f);
                final float driftY = r * 0.025f * (float) Math.sin(t * 0.52f + 1.0f);

                canvas.save();
                canvas.translate(pullShiftX * 0.8f + driftX, pullShiftY * 0.8f + driftY);
                canvas.rotate(swayDeg);
                final int halfSz = Math.max(1, (int) (shown * 0.5f));
                emojiDrawable.setBounds(-halfSz, -halfSz, halfSz, halfSz);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
                emojiDrawable.draw(canvas);
                canvas.restore();
            }

            // 5. Delicate glass specular crescent (top-left) & subtle bottom-right caustic
            ensureDropHighlightShaders(r);

            canvas.save();
            canvas.translate(-r * 0.33f + pullShiftX * 0.16f, -r * 0.39f + pullShiftY * 0.16f);
            canvas.rotate(-36f);
            dropSpecularPaint.setAlpha((int) (0xFF * alpha * (0.95f - 0.20f * drawGrow)));
            ovalScratch.set(-r * 0.34f, -r * 0.15f, r * 0.34f, r * 0.15f);
            canvas.drawOval(ovalScratch, dropSpecularPaint);
            canvas.restore();

            canvas.save();
            canvas.translate(r * 0.34f + pullShiftX * 0.16f, r * 0.38f + pullShiftY * 0.16f);
            canvas.rotate(-36f);
            dropBouncePaint.setAlpha((int) (0xFF * alpha * 0.85f));
            ovalScratch.set(-r * 0.22f, -r * 0.10f, r * 0.22f, r * 0.10f);
            canvas.drawOval(ovalScratch, dropBouncePaint);
            canvas.restore();

            canvas.restore(); // unclip

            // 6. Razor-thin crystal glass rim stroke
            dropRimPaint.setStrokeWidth(Utilities.clamp(r * 0.044f, dpf2(0.85f), dpf2(1.30f)));
            dropRimPaint.setAlpha((int) (0xFF * alpha * 0.78f));
            if (useOrganicPath) {
                canvas.drawPath(dropPath, dropRimPaint);
            } else {
                canvas.drawCircle(0f, 0f, r - dpf2(0.55f), dropRimPaint);
            }

            canvas.restore();
        }
    }

    private StarsController.GiftsList list;

    public final ArrayList<Gift> oldGifts = new ArrayList<>();
    public final ArrayList<Gift> gifts = new ArrayList<>();
    public final HashSet<Long> giftIds = new HashSet<>();
    public int maxCount;

    public void update() {
        if (!MessagesController.getInstance(currentAccount).config.enableGiftsInProfile.get()) {
            return;
        }

        maxCount = MessagesController.getInstance(currentAccount).config.stargiftsPinnedToTopLimit.get();
        oldGifts.clear();
        oldGifts.addAll(gifts);
        gifts.clear();
        giftIds.clear();

        final TLRPC.EmojiStatus emojiStatus;
        if (dialogId >= 0) {
            final TLRPC.User user = MessagesController.getInstance(currentAccount).getUser(dialogId);
            emojiStatus = user != null ? user.emoji_status : null;
        } else {
            final TLRPC.Chat chat = MessagesController.getInstance(currentAccount).getChat(-dialogId);
            emojiStatus = chat != null ? chat.emoji_status : null;
        }
        if (emojiStatus instanceof TLRPC.TL_emojiStatusCollectible) {
            giftIds.add(((TLRPC.TL_emojiStatusCollectible) emojiStatus).collectible_id);
        }
        list = StarsController.getInstance(currentAccount).getProfileGiftsList(dialogId);
        if (list != null) {
            for (int i = 0; i < list.gifts.size(); i++) {
                final TL_stars.SavedStarGift savedGift = list.gifts.get(i);
                if (!savedGift.unsaved && savedGift.pinned_to_top && savedGift.gift instanceof TL_stars.TL_starGiftUnique) {
                    final Gift gift = new Gift((TL_stars.TL_starGiftUnique) savedGift.gift);
                    if (!giftIds.contains(gift.id)) {
                        gifts.add(gift);
                        giftIds.add(gift.id);
                    }
                }
            }
        }

        boolean changed = false;
        if (gifts.size() != oldGifts.size()) {
            changed = true;
        } else {
            for (int i = 0; i < gifts.size(); i++) {
                if (!gifts.get(i).equals(oldGifts.get(i))) {
                    changed = true;
                    break;
                }
            }
        }

        final float baseOrbR = dp(18f);
        for (int i = 0; i < gifts.size(); i++) {
            final Gift g = gifts.get(i);
            Gift oldGift = null;
            for (int j = 0; j < oldGifts.size(); ++j) {
                if (oldGifts.get(j).id == g.id) {
                    oldGift = oldGifts.get(j);
                    break;
                }
            }

            if (oldGift != null) {
                g.copy(oldGift);
                if (heldGift == oldGift) {
                    heldGift = g;
                }
            } else {
                g.gradient = new RadialGradient(
                        0, 0, baseOrbR,
                        new int[]{Theme.multAlpha(g.glassColor, 0.58f), Theme.multAlpha(g.glassColor, 0.0f)},
                        new float[]{0.55f, 1.0f},
                        Shader.TileMode.CLAMP
                );
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);

                // Gossamer-clear crystal soap-bubble glass (exact Cherrygram airiness)
                final int pastelCore = Color.argb(
                        16,
                        Math.min(255, (Color.red(g.glassColor) + 255) / 2),
                        Math.min(255, (Color.green(g.glassColor) + 255) / 2),
                        Math.min(255, (Color.blue(g.glassColor) + 255) / 2)
                );
                g.bubbleGradient = new RadialGradient(
                        -baseOrbR * 0.18f, -baseOrbR * 0.20f, baseOrbR * 1.15f,
                        new int[]{
                                pastelCore,
                                Theme.multAlpha(g.glassColor, 0.14f),
                                Theme.multAlpha(g.glassRimColor, 0.36f),
                                Theme.multAlpha(g.glassColor, 0.54f)
                        },
                        new float[]{0.0f, 0.58f, 0.86f, 1.0f},
                        Shader.TileMode.CLAMP
                );
                g.bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.bubblePaint.setShader(g.bubbleGradient);

                if (g.document != null) {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.document);
                } else {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.documentId);
                }
                g.animatedFloat = new AnimatedFloat(this, 0, 320, null);
                g.animatedFloat.force(0.0f);
                if (isAttachedToWindow()) {
                    g.emojiDrawable.addView(this);
                }
            }
        }

        // Seat newly added gifts cleanly on 3 tilted rings ([1, 0, 2], 120° apart, partners opposite +PI)
        double baseAngle = 0.6;
        for (int i = 0; i < gifts.size(); i++) {
            Gift g = gifts.get(i);
            if (g.initializedOrbit) {
                baseAngle = g.angle;
                break;
            }
        }
        for (int i = 0; i < gifts.size(); i++) {
            final Gift g = gifts.get(i);
            g.index = i;
            if (!g.initializedOrbit) {
                g.ringIndex = RING_FOR_GIFT[i % 3];
                g.ring = RINGS[g.ringIndex];
                if (i >= 3 && gifts.get(i - 3).initializedOrbit) {
                    g.angle = gifts.get(i - 3).angle + Math.PI;
                } else {
                    g.angle = baseAngle + (TWO_PI / 3.0) * (i % 3);
                }
                g.speed = CRUISE_SPEED * orbitDirection;
                g.presence = 0.0;
                g.presenceVel = 0.0;
                g.initializedOrbit = true;
            }
        }
        crowdFactor = crowdScale(Math.max(1, gifts.size()));

        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < maxCount; ++i) {
            positions.add(i);
        }
        for (int i = 0; i < oldGifts.size(); i++) {
            final Gift g = oldGifts.get(i);
            Gift newGift = null;
            for (int j = 0; j < gifts.size(); ++j) {
                if (gifts.get(j).id == g.id) {
                    newGift = gifts.get(j);
                    break;
                }
            }
            if (newGift == null) {
                if (heldGift == g) {
                    cancelTouch();
                }
                if (g.emojiDrawable != null) {
                    g.emojiDrawable.removeView(this);
                    g.emojiDrawable = null;
                }
                g.gradient = null;
                g.bubbleGradient = null;
            } else {
                positions.remove((Object) g.position);
            }
        }
        if (!positions.isEmpty()) {
            BagRandomizer<Integer> bagRandomizer = new BagRandomizer<>(positions);
            for (int i = 0; i < gifts.size(); ++i) {
                final Gift g = gifts.get(i);
                if (g.position == -1) {
                    g.position = bagRandomizer.next();
                }
            }
        }

        if (changed) {
            invalidate();
        }
    }

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    private void computeFormationLag() {
        formationLag.clear();
        final int n = gifts.size();
        if (n <= 1) return;

        formationOrder.clear();
        formationOrder.addAll(gifts);
        Collections.sort(formationOrder, (a, b) -> Double.compare(wrapAngle(a.angle), wrapAngle(b.angle)));

        final double share = TWO_PI / n;
        double sx = 0.0, sy = 0.0;
        for (int k = 0; k < n; k++) {
            double a = formationOrder.get(k).angle - share * k;
            sx += Math.cos(a);
            sy += Math.sin(a);
        }
        final double phase = Math.atan2(sy, sx);
        for (int k = 0; k < n; k++) {
            Gift s = formationOrder.get(k);
            formationLag.put(s, wrapAngle(s.angle - phase - share * k) * orbitDirection);
        }
    }

    private void pushGift(Gift s, float fx, float fy, double dt) {
        s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
        float len = (float) Math.max(Math.hypot(tmpXY[0], tmpXY[1]), 1.0);
        float tx = tmpXY[0] / len;
        float ty = tmpXY[1] / len;
        float along = fx * tx + fy * ty;
        s.speed += (along / len * 0.25) * dt;
        float acrossX = fx - tx * along * 0.25f;
        float acrossY = fy - ty * along * 0.25f;
        s.offsetVelX += (float) (acrossX * dt);
        s.offsetVelY += (float) (acrossY * dt);
    }

    private void strikeCollisions(double dt) {
        if (dt <= 0.0) return;
        scratchDents.clear();
        final int n = gifts.size();
        for (int i = 0; i < n; i++) {
            Gift a = gifts.get(i);
            if (!a.launched || a.held) continue;

            for (int j = 0; j < n; j++) {
                if (i == j) continue;
                Gift b = gifts.get(j);
                if (b.held) continue;

                float gap = a.radiusDp + b.radiusDp + 4.0f;
                float depth = 1.0f - Math.min(Math.abs(a.posZ - b.posZ) / (gap * 1.5f), 1.0f);
                if (depth <= 0f) continue;

                float dx = b.posX - a.posX;
                float dy = b.posY - a.posY;
                float dist = (float) Math.hypot(dx, dy);
                if (dist < 0.01f) {
                    dx = 1f;
                    dy = 0f;
                    dist = 0.01f;
                }
                float overlap = gap - dist;
                if (overlap <= 0f) continue;

                float nx = dx / dist;
                float ny = dy / dist;
                float relX = b.offsetVelX - a.offsetVelX;
                float relY = b.offsetVelY - a.offsetVelY;
                float closing = relX * nx + relY * ny;
                float force = (120.0f * overlap - 24.0f * Math.min(closing, 0f)) * depth;

                pushGift(a, nx * -force * 0.5f, ny * -force * 0.5f, dt);
                pushGift(b, nx * force * 0.5f, ny * force * 0.5f, dt);

                float dent = Math.min(overlap / Math.max(Math.min(a.radiusDp, b.radiusDp), 1f), 0.28f);
                float[] da = scratchDents.get(a);
                if (da == null) {
                    da = new float[2];
                    scratchDents.put(a, da);
                }
                da[0] += nx * dent;
                da[1] += ny * dent;

                float[] db = scratchDents.get(b);
                if (db == null) {
                    db = new float[2];
                    scratchDents.put(b, db);
                }
                db[0] -= nx * dent;
                db[1] -= ny * dent;
            }

            if (Math.abs(a.posZ) < lastAvatarRadiusDp) {
                float dx = a.posX - lastCenterXdp;
                float dy = a.posY - lastCenterYdp;
                float dist = Math.max((float) Math.hypot(dx, dy), 0.01f);
                float overlap = lastAvatarRadiusDp + a.radiusDp * 0.65f - dist;
                if (overlap > 0f) {
                    float nx = dx / dist;
                    float ny = dy / dist;
                    float closing = a.offsetVelX * nx + a.offsetVelY * ny;
                    float force = 135.0f * overlap - 26.0f * Math.min(closing, 0f);
                    pushGift(a, nx * force, ny * force, dt);
                }
            }
        }

        float k = (float) (1.0 - Math.exp(-dt / 0.08));
        for (int i = 0; i < n; i++) {
            Gift s = gifts.get(i);
            float[] target = scratchDents.get(s);
            float tx = target != null ? target[0] : 0f;
            float ty = target != null ? target[1] : 0f;
            s.squashX += (tx - s.squashX) * k;
            s.squashY += (ty - s.squashY) * k;
        }
    }

    private void stepAndUpdateLayout() {
        final long nowNanos = System.nanoTime();
        double dt = 0.0;
        if (lastFrameTimeNanos != 0L) {
            dt = (nowNanos - lastFrameTimeNanos) * 1e-9;
            dt = Math.min(Math.max(dt, 0.0), 1.0 / 30.0);
        }
        lastFrameTimeNanos = nowNanos;
        clockSeconds += dt;

        final float density = Math.max(1f, AndroidUtilities.density);
        final float expandProgress = Utilities.clamp01(this.expandProgress / 0.5f);
        final float ax = avatarContainer.getX();
        final float ay = avatarContainer.getY();
        final float aw = avatarContainer.getWidth() * avatarContainer.getScaleX();
        final float ah = avatarContainer.getHeight() * avatarContainer.getScaleY();

        final float realX = avatarContainer.getX() + avatarImage.getX() * avatarContainer.getScaleX();
        final float realY = avatarContainer.getY() + avatarImage.getY() * avatarContainer.getScaleY();
        final float realW = avatarImage.getWidth() * avatarContainer.getScaleX();
        final float realH = avatarImage.getHeight() * avatarContainer.getScaleY();

        final float acx = ax + aw * 0.5f;
        final float acy = ay + ah * 0.5f;
        final float realCX = realX + realW * 0.5f;
        final float realCY = realY + realH * 0.5f;

        lastAvatarCxPx = acx;
        lastAvatarCyPx = acy;
        lastAvatarRadiusPx = aw * 0.5f;

        final float expandScale = maxExpandY > 0f ? Utilities.clamp(expandY / maxExpandY, 0.45f, 1.0f) : 1f;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        final float widthDp = getWidth() / density;
        final float heightDp = Math.max(expandY, getHeight()) / density;
        final float widthFit = Utilities.clamp(widthDp / 396.0f, 0.82f, 1.04f);
        lastRingScale = widthFit * expandScale;
        lastCenterXdp = acx / density;
        lastCenterYdp = acy / density;
        lastAvatarRadiusDp = Math.max(36f, (aw * 0.5f) / density);
        lastBoundsMinXdp = 10f;
        lastBoundsMaxXdp = Math.max(100f, widthDp - 10f);
        lastBoundsMinYdp = (AndroidUtilities.statusBarHeight / density) + 8f;
        lastBoundsMaxYdp = Math.max(lastBoundsMinYdp + 140f, Math.min(heightDp - 14f, lastCenterYdp + 145f));

        final float maxOrbitPx = 150f * lastRingScale * density + dp(22);
        carouselZone.set(
                acx - maxOrbitPx,
                acy - dp(72),
                acx + maxOrbitPx,
                acy + dp(80)
        );

        final int count = gifts.size();
        if (count == 0) {
            drawOrder.clear();
            return;
        }

        double targetCrowd = crowdScale(count);
        crowdFactor += (targetCrowd - crowdFactor) * (1.0 - Math.exp(-dt / 0.4));
        computeFormationLag();

        final boolean isSpinning = (touchMode == TOUCH_SPIN);
        final float cdt = (float) dt;

        for (int i = 0; i < count; i++) {
            final Gift s = gifts.get(i);
            s.held = (touchMode == TOUCH_HOLD && s == heldGift);

            // 1. Serene orbital angle & self-correcting equal spacing
            if (!s.held) {
                if (!isSpinning) {
                    Double lagObj = formationLag.get(s);
                    double lag = lagObj != null ? lagObj : 0.0;
                    double correction = Utilities.clamp(-0.24 * lag, -0.18, 0.18);
                    double targetSpeed = CRUISE_SPEED * orbitDirection * (1.0 + correction);
                    double decayTau = Math.abs(s.speed) > CRUISE_SPEED * 1.5 ? 0.38 : 0.75;
                    s.speed += (targetSpeed - s.speed) * (1.0 - Math.exp(-dt / decayTau));
                }
                s.speed = Utilities.clamp(s.speed, -MAX_SPEED, MAX_SPEED);
                s.angle += s.speed * dt;
            }

            // 2. Smooth grow spring (held -> 1.0, rest -> 0.0) & arrival spring
            s.growVel += (190.0 * ((s.held ? 1.0 : 0.0) - s.grow) - 16.5 * s.growVel) * dt;
            s.grow += s.growVel * dt;

            s.presenceVel += (PRESENCE_STIFFNESS * (1.0 - s.presence) - PRESENCE_DAMPING * s.presenceVel) * dt;
            s.presence += s.presenceVel * dt;

            final float lift = (float) Utilities.clamp(s.grow, 0.0, 1.0);

            // 3. Home 3D ring position & direct under-finger tether when held
            s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
            final float homeX = tmpXYZ[0];
            final float homeY = tmpXYZ[1];
            final float homeZ = tmpXYZ[2];

            float targetOffX = 0f, targetOffY = 0f, targetOffZ = 0f;
            if (s.held) {
                tether(translationXdp, translationYdp, tmpTether);
                float rawX = homeX + tmpTether[0];
                float rawY = homeY + tmpTether[1];
                float margin = s.radiusDp * 0.45f;
                float clampedX = softenAxis(rawX, lastBoundsMinXdp + margin, lastBoundsMaxXdp - margin);
                float clampedY = softenAxis(rawY, lastBoundsMinYdp + margin, lastBoundsMaxYdp - margin);
                targetOffX = clampedX - homeX;
                targetOffY = clampedY - homeY;
                targetOffZ = Math.max(0f, 40.0f - homeZ);
            }

            final float kOff = s.held ? 240.0f : 85.0f;
            final float cOff = s.held ? 26.0f : 10.5f;
            s.offsetVelX += ((targetOffX - s.offsetX) * kOff - s.offsetVelX * cOff) * cdt;
            s.offsetVelY += ((targetOffY - s.offsetY) * kOff - s.offsetVelY * cOff) * cdt;
            s.offsetVelZ += ((targetOffZ - s.offsetZ) * kOff - s.offsetVelZ * cOff) * cdt;
            s.offsetX += s.offsetVelX * cdt;
            s.offsetY += s.offsetVelY * cdt;
            s.offsetZ += s.offsetVelZ * cdt;

            s.posX = homeX + s.offsetX;
            s.posY = homeY + s.offsetY;
            s.posZ = homeZ + s.offsetZ;

            if (s.launched) {
                float offLen = (float) Math.sqrt(s.offsetX * s.offsetX + s.offsetY * s.offsetY + s.offsetZ * s.offsetZ);
                float velLen = (float) Math.sqrt(s.offsetVelX * s.offsetVelX + s.offsetVelY * s.offsetVelY + s.offsetVelZ * s.offsetVelZ);
                if (offLen < 3.0f && velLen < 25.0f) {
                    s.launched = false;
                }
            }

            // 4. True Telegram-iOS / Cherrygram 3D depth scaling (back ~0.70x, front ~1.30x, held ~68dp bloom)
            float ringRad = Math.max(1f, s.ring.radiusDp * lastRingScale);
            float depthNorm = Utilities.clamp(homeZ / ringRad, -1.0f, 1.0f);
            float perspective = 1.0f + 0.30f * depthNorm * (1.0f - lift);
            float baseSize = s.ring.sizeDp * lastRingScale * (float) crowdFactor;
            s.radiusDp = baseSize * (1.0f + 1.65f * lift) * perspective * (float) Math.max(s.presence, 0.0);
        }

        strikeCollisions(dt);

        drawOrder.clear();
        for (int i = 0; i < count; i++) {
            final Gift s = gifts.get(i);

            if (s.hasLastPos && dt > 0.0) {
                float rawVx = (s.posX - s.lastPosX) / cdt;
                float rawVy = (s.posY - s.lastPosY) / cdt;
                float kv = (float) (1.0 - Math.exp(-dt / 0.05));
                s.screenVelX += (rawVx - s.screenVelX) * kv;
                s.screenVelY += (rawVy - s.screenVelY) * kv;
            }
            s.lastPosX = s.posX;
            s.lastPosY = s.posY;
            s.hasLastPos = true;

            float lagX = -s.screenVelX * 0.024f;
            float lagY = -s.screenVelY * 0.024f;
            if (s.held) {
                float away = (float) Math.hypot(s.offsetX, s.offsetY);
                if (away > 1.0f) {
                    float tension = Math.min(away / 220.0f, 1.0f) * s.radiusDp * 0.34f;
                    lagX -= (s.offsetX / away) * tension;
                    lagY -= (s.offsetY / away) * tension;
                }
            }
            s.pullVelX += (165.0f * (lagX - s.pullX) - 11.0f * s.pullVelX) * cdt;
            s.pullVelY += (165.0f * (lagY - s.pullY) - 11.0f * s.pullVelY) * cdt;
            s.pullX += s.pullVelX * cdt;
            s.pullY += s.pullVelY * cdt;

            double popBounce = 0.0;
            if (s.popStartSec >= 0.0) {
                double pt = clockSeconds - s.popStartSec;
                if (pt > 1.5) {
                    s.popStartSec = -1.0;
                } else {
                    popBounce = Math.exp(-6.0 * pt) * Math.sin(16.0 * pt);
                }
            }

            final float enter = s.animatedFloat != null ? s.animatedFloat.set(1.0f) : 1.0f;
            final float baseAlpha = enter * (1.0f - expandProgress) * (1.0f - actionBarProgress) * closedAlpha;

            final float delayValue = (i % 3) * 0.55f;
            final float collapseWithEnter = (isOpening || enter >= 1f) ? collapseProgress : Math.min(enter, collapseProgress);
            final float delayFrac = 0.2f;
            final float maxDelayFrac = 1.6f * delayFrac;
            final float intervalFrac = 1f - maxDelayFrac;
            final float delay = delayValue * delayFrac;
            final float collapse = collapseWithEnter >= 1f - delay
                    ? 1f
                    : Utilities.clamp01((collapseWithEnter - maxDelayFrac + delay) / intervalFrac);

            float gx = s.posX * density;
            float gy = s.posY * density;
            float gr = (float) (s.radiusDp * (1.0 + 0.09 * popBounce)) * density;

            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                gr = AndroidUtilities.lerp(gr * 0.42f, gr, collapse);
            }

            final float effectiveZ = s.posZ + (s.held ? 500.0f : 0.0f);
            final float depthFade = effectiveZ < 0f ? Utilities.clamp(0.86f + effectiveZ / 420f, 0.56f, 0.88f) : 1.0f;

            s.drawX = gx;
            s.drawY = gy;
            s.drawRadiusPx = gr;
            s.drawPullX = s.pullX * density;
            s.drawPullY = s.pullY * density;
            s.drawSquashX = s.squashX;
            s.drawSquashY = s.squashY;
            s.drawGrow = (float) Utilities.clamp(s.grow, 0.0, 1.1);
            s.drawZ = effectiveZ;
            s.drawAlpha = baseAlpha * depthFade;
            s.drawVisible = s.drawAlpha > 0.005f && gr > 1.5f;

            final float hitR = Math.max(gr * GRAB_REACH, dp(19));
            s.bounds.set(gx - hitR, gy - hitR, gx + hitR, gy + hitR);

            drawOrder.add(s);
        }

        Collections.sort(drawOrder, depthComparator);
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (gifts.isEmpty() || expandProgress >= 1.0f || actionBarProgress >= 1.0f) return;

        stepAndUpdateLayout();

        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);

        // Pass 1 (behind avatar): far half of rings (z < 0)
        for (int i = 0; i < drawOrder.size(); i++) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ < 0f) {
                gift.draw(canvas);
            }
        }

        canvas.restore();

        if (frontOverlayView != null) {
            frontOverlayView.invalidate();
        }
        if (active && getVisibility() == VISIBLE && expandProgress < 0.99f && actionBarProgress < 0.99f) {
            postInvalidateOnAnimation();
        }
    }

    public void drawFrontGifts(@NonNull Canvas canvas) {
        if (gifts.isEmpty() || expandProgress >= 1.0f || actionBarProgress >= 1.0f) return;

        canvas.save();
        canvas.clipRect(0, 0, getWidth(), Math.max(expandY, getHeight()));

        // Subtle luminous rim glow on avatar edge when front drops glide nearby
        if (lastAvatarRadiusPx > dp(20)) {
            final float avR = lastAvatarRadiusPx;
            ovalScratch.set(lastAvatarCxPx - avR, lastAvatarCyPx - avR, lastAvatarCxPx + avR, lastAvatarCyPx + avR);
            avatarRimGlowPaint.setStrokeWidth(dpf2(2.2f));
            for (int i = 0; i < drawOrder.size(); i++) {
                final Gift g = drawOrder.get(i);
                if (!g.drawVisible || g.drawZ < 0f) continue;
                float dx = g.drawX - lastAvatarCxPx;
                float dy = g.drawY - lastAvatarCyPx;
                float dist = (float) Math.hypot(dx, dy);
                float gap = Math.max(0f, dist - avR - g.drawRadiusPx);
                float near = (float) Math.exp(-gap / dp(24f)) * g.drawAlpha * 0.45f;
                if (near > 0.04f) {
                    float deg = (float) Math.toDegrees(Math.atan2(dy, dx));
                    avatarRimGlowPaint.setColor(Theme.multAlpha(g.glassColor, near));
                    canvas.drawArc(ovalScratch, deg - 24f, 48f, false, avatarRimGlowPaint);
                }
            }
        }

        // Pass 2 (above avatar & header): near half (z >= 0) & held crystal orb
        Gift labelGift = null;
        for (int i = 0; i < drawOrder.size(); i++) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ >= 0f) {
                gift.draw(canvas);
                if (gift.drawGrow > 0.12f && !TextUtils.isEmpty(gift.label)) {
                    labelGift = gift;
                }
            }
        }

        // Cherrygram-style translucent floating gift name pill while holding/inspecting a gift
        if (labelGift != null) {
            final float pillAlpha = Utilities.clamp01((labelGift.drawGrow - 0.12f) / 0.45f) * labelGift.drawAlpha;
            if (pillAlpha > 0.02f) {
                final String text = labelGift.label;
                final float textW = labelPillTextPaint.measureText(text);
                final float padH = dp(10);
                final float pillH = dp(22);
                final float pillW = textW + padH * 2f;
                float cx = Utilities.clamp(labelGift.drawX, pillW * 0.5f + dp(12), Math.max(pillW * 0.5f + dp(12), getWidth() - pillW * 0.5f - dp(12)));
                float topY = labelGift.drawY + labelGift.drawRadiusPx + dp(7);
                if (topY + pillH > Math.max(expandY, getHeight()) - dp(8)) {
                    topY = labelGift.drawY - labelGift.drawRadiusPx - pillH - dp(7);
                }
                pillScratch.set(cx - pillW * 0.5f, topY, cx + pillW * 0.5f, topY + pillH);
                labelPillBgPaint.setAlpha((int) (0x96 * pillAlpha));
                labelPillStrokePaint.setAlpha((int) (0x36 * pillAlpha));
                labelPillTextPaint.setAlpha((int) (0xFF * pillAlpha));
                final float cr = pillH * 0.5f;
                canvas.drawRoundRect(pillScratch, cr, cr, labelPillBgPaint);
                canvas.drawRoundRect(pillScratch, cr, cr, labelPillStrokePaint);
                Paint.FontMetrics fm = labelPillTextPaint.getFontMetrics();
                float baseline = pillScratch.centerY() - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(text, cx - textW * 0.5f, baseline, labelPillTextPaint);
            }
        }

        canvas.restore();
    }

    public boolean isInCarouselZone(float x, float y) {
        return !gifts.isEmpty() && expandProgress < 0.5f && actionBarProgress < 0.5f && carouselZone.contains(x, y);
    }

    public boolean isInCarouselZoneOnScreen(float rawX, float rawY) {
        if (gifts.isEmpty() || expandProgress >= 0.5f || actionBarProgress >= 0.5f) return false;
        getLocationOnScreen(locationOnScreen);
        final float lx = rawX - locationOnScreen[0];
        final float ly = rawY - locationOnScreen[1];
        if (lx < dpf2(EDGE_SWIPE_BACK_DP)) return false;
        return carouselZone.contains(lx, ly);
    }

    public Gift getGiftUnder(float x, float y) {
        if (gifts.isEmpty()) return null;
        final float avDist = (float) Math.hypot(x - lastAvatarCxPx, y - lastAvatarCyPx);
        final boolean onAvatar = avDist < lastAvatarRadiusPx;
        Gift best = null;
        float bestZ = -Float.MAX_VALUE;
        for (int i = 0; i < drawOrder.size(); i++) {
            final Gift g = drawOrder.get(i);
            if (!g.drawVisible || g.presence <= 0.5) continue;
            if (onAvatar && g.drawZ < 0f) continue;
            float d = (float) Math.hypot(x - g.drawX, y - g.drawY);
            if (d <= Math.max(g.drawRadiusPx * GRAB_REACH, dp(19)) && g.drawZ > bestZ) {
                bestZ = g.drawZ;
                best = g;
            }
        }
        return best;
    }

    public Gift getFrontGiftUnder(float x, float y) {
        Gift g = getGiftUnder(x, y);
        return (g != null && g.drawZ >= 0f) ? g : null;
    }

    private void cancelTouch() {
        if (touchMode == TOUCH_HOLD && heldGift != null) {
            Gift s = heldGift;
            s.angle = s.ring.nearestFront(s.posX, s.posY, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
            s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
            s.offsetX = s.posX - tmpXYZ[0];
            s.offsetY = s.posY - tmpXYZ[1];
            s.offsetZ = s.posZ - tmpXYZ[2];
            s.offsetVelX = s.offsetVelY = s.offsetVelZ = 0f;
            s.speed = 0.0;
            s.held = false;
        }
        touchMode = TOUCH_NONE;
        heldGift = null;
        translationXdp = translationYdp = lastTranslationXdp = 0f;
        touchMovedBeyondTap = false;
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    public boolean shouldParentInterceptTouch(MotionEvent ev) {
        if (!active || gifts.isEmpty() || expandProgress >= 0.5f || actionBarProgress >= 0.5f) {
            return false;
        }
        final float density = Math.max(1f, AndroidUtilities.density);
        final int action = ev.getActionMasked();
        final float x = ev.getX();
        final float y = ev.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            cancelTouch();
            if (x < dpf2(EDGE_SWIPE_BACK_DP)) {
                return false;
            }
            Gift hit = getGiftUnder(x, y);
            if (hit != null) {
                startHold(hit, x / density, y / density, ev);
                return true;
            }
            if (carouselZone.contains(x, y)) {
                touchMode = TOUCH_POSSIBLE;
                touchStartXdp = x / density;
                touchStartYdp = y / density;
                translationXdp = translationYdp = lastTranslationXdp = 0f;
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
            }
            return false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (touchMode == TOUCH_HOLD || touchMode == TOUCH_SPIN) {
                return true;
            }
            if (touchMode == TOUCH_POSSIBLE) {
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dx = x / density - touchStartXdp;
                float dy = y / density - touchStartYdp;
                if (Math.hypot(dx, dy) >= SPIN_DECISION_DP) {
                    if (Math.abs(dx) > Math.abs(dy)) {
                        startSpin(dx);
                        return true;
                    } else {
                        cancelTouch();
                        return false;
                    }
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (touchMode == TOUCH_POSSIBLE) {
                cancelTouch();
            }
        }
        return false;
    }

    private void startHold(Gift hit, float xDp, float yDp, MotionEvent ev) {
        touchMode = TOUCH_HOLD;
        heldGift = hit;
        holdStartSec = clockSeconds;
        touchStartXdp = xDp;
        touchStartYdp = yDp;
        translationXdp = translationYdp = lastTranslationXdp = 0f;
        touchMovedBeyondTap = false;

        hit.speed = 0.0;
        hit.launched = false;
        hit.held = true;

        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);

        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(true);
        }
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {}
        invalidate();
    }

    private void startSpin(float initialDxDp) {
        touchMode = TOUCH_SPIN;
        heldGift = null;
        translationXdp = initialDxDp;
        lastTranslationXdp = initialDxDp;
        for (int i = 0; i < gifts.size(); i++) {
            gifts.get(i).speed = 0.0;
        }
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(true);
        }
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {}
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!active || gifts.isEmpty() || expandProgress >= 0.5f || actionBarProgress >= 0.5f) {
            return false;
        }
        final float density = Math.max(1f, AndroidUtilities.density);
        final int action = event.getActionMasked();
        final float x = event.getX();
        final float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            if (touchMode == TOUCH_HOLD || touchMode == TOUCH_SPIN) {
                return true;
            }
            if (x < dpf2(EDGE_SWIPE_BACK_DP)) {
                return false;
            }
            Gift hit = getGiftUnder(x, y);
            if (hit != null) {
                startHold(hit, x / density, y / density, event);
                return true;
            }
            if (carouselZone.contains(x, y)) {
                touchMode = TOUCH_POSSIBLE;
                touchStartXdp = x / density;
                touchStartYdp = y / density;
                translationXdp = translationYdp = lastTranslationXdp = 0f;
                if (velocityTracker != null) velocityTracker.recycle();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(event);
                return true;
            }
            return false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (touchMode == TOUCH_NONE) return false;
            if (velocityTracker != null) velocityTracker.addMovement(event);
            float dx = x / density - touchStartXdp;
            float dy = y / density - touchStartYdp;

            if (touchMode == TOUCH_POSSIBLE) {
                if (Math.hypot(dx, dy) >= SPIN_DECISION_DP) {
                    if (Math.abs(dx) > Math.abs(dy)) {
                        startSpin(dx);
                    } else {
                        cancelTouch();
                        return false;
                    }
                }
                return true;
            }

            translationXdp = dx;
            translationYdp = dy;
            if (Math.hypot(dx, dy) >= TAP_MAX_DIST_DP) {
                touchMovedBeyondTap = true;
            }

            if (touchMode == TOUCH_SPIN) {
                double ref = Math.max(60.0, REFERENCE_RADIUS_DP * lastRingScale);
                double turn = (translationXdp - lastTranslationXdp) / (ref * 1.65);
                for (int i = 0; i < gifts.size(); i++) {
                    gifts.get(i).angle -= turn;
                }
            }
            lastTranslationXdp = translationXdp;
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (touchMode == TOUCH_NONE) return false;
            float vxDp = 0f, vyDp = 0f;
            if (velocityTracker != null) {
                velocityTracker.addMovement(event);
                velocityTracker.computeCurrentVelocity(1000);
                vxDp = velocityTracker.getXVelocity() / density;
                vyDp = velocityTracker.getYVelocity() / density;
            }

            if (action == MotionEvent.ACTION_CANCEL) {
                cancelTouch();
                invalidate();
                return true;
            }

            if (touchMode == TOUCH_HOLD && heldGift != null) {
                Gift s = heldGift;
                s.held = false;
                boolean tapSized = Math.hypot(translationXdp, translationYdp) < TAP_MAX_DIST_DP && !touchMovedBeyondTap;

                s.angle = s.ring.nearestFront(s.posX, s.posY, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.offsetX = s.posX - tmpXYZ[0];
                s.offsetY = s.posY - tmpXYZ[1];
                s.offsetZ = s.posZ - tmpXYZ[2];

                s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
                float tanLenSq = Math.max(tmpXY[0] * tmpXY[0] + tmpXY[1] * tmpXY[1], 1.0f);
                float along = ((vxDp * tmpXY[0] + vyDp * tmpXY[1]) / tanLenSq) * 0.18f;
                s.speed = Utilities.clamp((double) along, -MAX_SPEED, MAX_SPEED);

                float restX = (vxDp - tmpXY[0] * along) * 0.42f;
                float restY = (vyDp - tmpXY[1] * along) * 0.42f;
                float restSpeed = (float) Math.hypot(restX, restY);
                if (restSpeed > 950.0f) {
                    float scale = 950.0f / restSpeed;
                    restX *= scale;
                    restY *= scale;
                }
                s.offsetVelX = restX;
                s.offsetVelY = restY;
                s.offsetVelZ = 0f;
                s.launched = true;

                boolean isTap = (clockSeconds - holdStartSec) < TAP_DURATION_SEC && tapSized;
                Gift tappedGift = isTap ? s : null;
                if (isTap) {
                    s.popStartSec = clockSeconds;
                }

                touchMode = TOUCH_NONE;
                heldGift = null;
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
                invalidate();

                if (tappedGift != null) {
                    onGiftClick(tappedGift);
                }
                return true;
            } else if (touchMode == TOUCH_SPIN) {
                double ref = Math.max(60.0, REFERENCE_RADIUS_DP * lastRingScale);
                double spinSpeed = Utilities.clamp((-vxDp / (ref * 4.2)), -MAX_SPEED, MAX_SPEED);
                for (int i = 0; i < gifts.size(); i++) {
                    gifts.get(i).speed = spinSpeed;
                }
                if (Math.abs(spinSpeed) > 0.20) {
                    orbitDirection = spinSpeed > 0.0 ? 1.0 : -1.0;
                }
                touchMode = TOUCH_NONE;
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
                invalidate();
                return true;
            }

            cancelTouch();
            return true;
        }
        return false;
    }

    public void onGiftClick(Gift gift) {
        Browser.openUrl(getContext(), "https://t.me/nft/" + gift.slug);
    }
}
