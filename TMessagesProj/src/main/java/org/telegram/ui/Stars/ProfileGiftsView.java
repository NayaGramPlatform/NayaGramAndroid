package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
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
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.tlgen.*;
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
import java.util.function.IntSupplier;

/**
 * Exact Android port of official Telegram-iOS 3D orbital profile gift drops:
 *   - ProfileOrbit.swift (3 tilted rings: 96/138/176dp, size 30/26/22dp, cruise 0.35 rad/s,
 *     direction +1.0 right-to-left in front, 3x held grow spring, -34/-46dp thumb lift,
 *     55*tanh(len/110) tether, 260/40 elastic drop & avatar collisions, 1:1 horizontal spin)
 *   - ProfileGiftOrbitsGestureRecognizer.swift (instant drop grab, 8dp horizontal spin vs vertical scroll)
 *   - ProfileGiftDrop.metal & ProfileGiftDropView.swift (organic liquid breathing edge,
 *     0.55r rubber-band pull stretch, neighbour dent, translucent luminous tinted glass,
 *     ambient sparkles, +/-5 deg swaying gift sticker, avatar rim glow, outward scatter on expand)
 */
public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    // ---- Exact official Telegram-iOS ProfileOrbit.swift constants (logical dp / seconds) ----
    private static final double TWO_PI = Math.PI * 2.0;
    private static final double CRUISE_SPEED = 0.35;          // rad/s (~18s per turn, ProfileOrbit.swift:312)
    private static final double MAX_SPEED = 8.0;              // rad/s (ProfileOrbit.swift:327)
    private static final float REFERENCE_RADIUS_DP = 138.0f;  // ProfileOrbit.swift:329
    private static final float GRAB_REACH = 1.15f;            // ProfileOrbit.swift:332 (1.1x drop radius)
    private static final double TAP_DURATION_SEC = 0.50;      // ProfileOrbit.swift:335
    private static final float TAP_MAX_DIST_DP = 8.0f;        // ProfileOrbit.swift:808
    private static final float EDGE_SWIPE_BACK_DP = 16.0f;    // ProfileGiftOrbitsGestureRecognizer.swift:20
    private static final float SPIN_DECISION_DP = 8.0f;       // ProfileGiftOrbitsGestureRecognizer.swift:23
    private static final double PRESENCE_STIFFNESS = 160.0;   // ProfileOrbit.swift:354
    private static final double PRESENCE_DAMPING = 9.5;       // ProfileOrbit.swift:355
    private static final float SCATTER_REACH_DP = 280.0f;     // ProfileGiftDropPlacement.swift:66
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

        // ProfileOrbitRing.point(_:around:) — nearest viewer at +PI/2 (below avatar center)
        void point(double angle, float cx, float cy, float scale, float[] outXYZ) {
            double r = radiusDp * scale;
            double x = Math.cos(angle) * r;
            double y = Math.sin(angle) * r * sinTilt;
            double z = Math.sin(angle) * r * cosTilt;
            outXYZ[0] = cx + (float) (x * cosRoll - y * sinRoll);
            outXYZ[1] = cy + (float) (x * sinRoll + y * cosRoll);
            outXYZ[2] = (float) z;
        }

        // ProfileOrbitRing.nearestFront(to:around:)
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

        // ProfileOrbitRing.tangent(_:around:) — dp per radian
        void tangent(double angle, float cx, float cy, float scale, float[] outXY, float[] scratchA, float[] scratchB) {
            point(angle + 0.001, cx, cy, scale, scratchA);
            point(angle - 0.001, cx, cy, scale, scratchB);
            outXY[0] = (scratchA[0] - scratchB[0]) / 0.002f;
            outXY[1] = (scratchA[1] - scratchB[1]) / 0.002f;
        }
    }

    // Exact official Telegram-iOS ProfileOrbitRing.all (ProfileOrbit.swift:56-60)
    private static final OrbitRing[] RINGS = new OrbitRing[]{
            new OrbitRing(96.0f,  30.0,  14.0, 30.0f),
            new OrbitRing(138.0f, 26.0, -10.0, 26.0f),
            new OrbitRing(176.0f, 22.0,   6.0, 22.0f)
    };
    private static final int[] RING_FOR_GIFT = new int[]{1, 0, 2};

    // Exact official Telegram-iOS profileOrbitCrowdScale (ProfileOrbit.swift:196-201)
    private static float crowdScale(int count) {
        if (count <= 3) return 1.0f;
        return Math.max(0.50f, 0.92f - 0.06f * (count - 4));
    }

    // Unambiguous [min, max] clamp (Telegram's Utilities.clamp takes (val, MAX, MIN)!)
    private static float clampRange(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clampRange(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * Ensures NFT backdrop tint stays luminous and vivid as a translucent liquid drop
     * over both dark and light profile headers.
     */
    private static int brightenGlassTint(int rgb, float minSat, float minVal) {
        float[] hsv = new float[3];
        Color.colorToHSV(rgb | 0xFF000000, hsv);
        hsv[1] = clampRange(Math.max(hsv[1] * 1.15f, minSat), 0.36f, 0.92f);
        hsv[2] = clampRange(Math.max(hsv[2] * 1.32f, minVal), minVal, 1.0f);
        return Color.HSVToColor(0xFF, hsv);
    }

    private static double wrapAngle(double a) {
        double x = a % TWO_PI;
        if (x > Math.PI) x -= TWO_PI;
        if (x <= -Math.PI) x += TWO_PI;
        return x;
    }

    // Exact official Telegram-iOS profileOrbitTether (ProfileOrbit.swift:204-211)
    private static void tether(float vx, float vy, float[] out) {
        double len = Math.hypot(vx, vy);
        if (len <= 0.01) {
            out[0] = 0f;
            out[1] = 0f;
            return;
        }
        double k = (len - 55.0 * Math.tanh(len / 110.0)) / len;
        out[0] = (float) (vx * k);
        out[1] = (float) (vy * k);
    }

    // Exact official Telegram-iOS ProfileOrbit.soften (ProfileOrbit.swift:622-637)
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

    // Liquid glass drop rendering tools
    private final Path dropPath = new Path();
    private final Paint dropRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropBouncePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint avatarRimGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path sparklePath = new Path();
    private final Paint sparklePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparkleHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ovalScratch = new RectF();
    private Shader rimGradient;
    private float cachedHighlightRadius = -1f;

    private View frontOverlayView;
    // Exact official Telegram-iOS initial direction = +1.0 (ProfileOrbit.swift:326: front glides right-to-left)
    private double orbitDirection = 1.0;
    private double crowdFactor = 1.0;
    private double clockSeconds = 0.0;
    private long lastFrameTimeNanos = 0L;
    private boolean active = true;

    // Last computed scene metrics (logical dp & screen px)
    private float lastCenterXdp = 180f;
    private float lastCenterYdp = 120f;
    private float lastRingScale = 1.0f;
    private float lastAvatarRadiusDp = 50f;
    private float lastAvatarCxPx = 0f;
    private float lastAvatarCyPx = 0f;
    private float lastAvatarRadiusPx = 0f;
    private float lastBoundsMinXdp = 8f;
    private float lastBoundsMaxXdp = 352f;
    private float lastBoundsMinYdp = 36f;
    private float lastBoundsMaxYdp = 380f;

    // Interactive touch gesture state (driven exclusively by parent NestedFrameLayout!)
    private int touchMode = TOUCH_NONE;
    private Gift heldGift = null;
    private double holdStartSec = 0.0;
    private float touchStartXdp = 0f;
    private float touchStartYdp = 0f;
    private float translationXdp = 0f;
    private float translationYdp = 0f;
    private float lastTranslationXdp = 0f;
    private boolean touchMovedBeyondTap = false;
    private VelocityTracker velocityTracker;

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.currentAccount = currentAccount;
        this.dialogId = dialogId;
        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;
        this.resourcesProvider = resourcesProvider;

        dropRimPaint.setStyle(Paint.Style.STROKE);
        dropRimPaint.setStrokeCap(Paint.Cap.ROUND);
        dropRimPaint.setStrokeJoin(Paint.Join.ROUND);

        avatarRimGlowPaint.setStyle(Paint.Style.STROKE);
        avatarRimGlowPaint.setStrokeCap(Paint.Cap.ROUND);

        sparklePaint.setStyle(Paint.Style.FILL);
        sparklePaint.setColor(Color.WHITE);
        sparkleHaloPaint.setStyle(Paint.Style.FILL);
        sparkleHaloPaint.setColor(Color.WHITE);
    }

    /**
     * Draws a crisp, delicate bright-white 4-point diamond star sparkle (Cherrygram shimmer)
     * with a soft micro halo — subtle and refined, never overcrowded.
     */
    private void drawSparkleStar(Canvas canvas, float cx, float cy, float radius, float alpha) {
        if (alpha <= 0.02f || radius < 0.7f) return;
        sparkleHaloPaint.setAlpha((int) (0xFF * clampRange(alpha * 0.28f, 0f, 1f)));
        canvas.drawCircle(cx, cy, radius * 1.15f, sparkleHaloPaint);

        final float inner = radius * 0.22f;
        sparklePath.rewind();
        sparklePath.moveTo(cx, cy - radius);
        sparklePath.quadTo(cx + inner * 0.55f, cy - inner * 0.55f, cx + radius, cy);
        sparklePath.quadTo(cx + inner * 0.55f, cy + inner * 0.55f, cx, cy + radius);
        sparklePath.quadTo(cx - inner * 0.55f, cy + inner * 0.55f, cx - radius, cy);
        sparklePath.quadTo(cx - inner * 0.55f, cy - inner * 0.55f, cx, cy - radius);
        sparklePath.close();

        sparklePaint.setAlpha((int) (0xFF * clampRange(alpha, 0f, 1f)));
        canvas.drawPath(sparklePath, sparklePaint);
    }

    /**
     * Renders 5 subtle, evenly distributed bright-white twinkling sparkles orbiting gently
     * inside the translucent liquid glass sphere (seeded deterministically per gift id).
     */
    private void drawGiftSparkles(Canvas canvas, long seedId, float r, float t, float alpha, float grow, float pullShiftX, float pullShiftY) {
        final float baseAlpha = alpha * (0.78f + 0.18f * clampRange(grow, 0f, 1f));
        if (baseAlpha <= 0.03f || r < dp(8f)) return;
        final int count = 5;
        long h = seedId ^ 0x9E3779B97F4A7C15L;
        for (int k = 0; k < count; k++) {
            h = h * 6364136223846793005L + 1442695040888963407L;
            final float fracA = ((h >>> 16) & 0x3FF) / 1024.0f;
            final float fracR = ((h >>> 26) & 0x3FF) / 1024.0f;
            final float fracF = ((h >>> 36) & 0x3FF) / 1024.0f;

            // Evenly spaced around the outer ring of the bubble so the central NFT stays crisp
            final float baseAngle = (float) (k * TWO_PI / count + fracA * 0.85f);
            final float driftDir = (k % 2 == 0) ? 1f : -1f;
            final float ang = baseAngle + driftDir * t * (0.20f + 0.14f * fracF);
            final float dist = r * (0.46f + 0.30f * fracR + 0.04f * (float) Math.sin(t * 0.9f + k * 1.7f));
            final float sx = (float) Math.cos(ang) * dist + pullShiftX * 0.25f;
            final float sy = (float) Math.sin(ang) * dist + pullShiftY * 0.25f;

            // Gentle staggered diamond twinkle
            final float wave = 0.5f + 0.5f * (float) Math.sin(t * (1.75f + 0.85f * fracF) + k * 2.13f + fracA * 6.28f);
            final float twinkle = 0.22f + 0.78f * (wave * wave);
            final float starR = r * (0.068f + 0.045f * (k == 0 || k == 2 ? 1f : fracR)) * (0.62f + 0.38f * twinkle);
            drawSparkleStar(canvas, sx, sy, starR, baseAlpha * twinkle);
        }
    }

    // Compatibility hooks for upstream Telegram Android 13.4.6 ProfileActivity
    public void setBubbles(boolean enabled) {
        // 3D liquid orbital bubbles are always active in NayaGram
    }

    public interface LensBackground {
        void draw(Canvas canvas);
    }

    private IntSupplier clubColor;
    private LensBackground lensBackground;

    public void setClubColor(IntSupplier clubColor) {
        this.clubColor = clubColor;
    }

    public void setLensBackground(LensBackground background) {
        this.lensBackground = background;
    }

    public boolean isInSpinArea(float x, float y) {
        return isInCarouselZone(x, y);
    }

    private void ensureDropHighlightShaders(float r) {
        if (Math.abs(r - cachedHighlightRadius) < dp(1.5f) && rimGradient != null) {
            return;
        }
        cachedHighlightRadius = Math.max(r, dp(6f));
        final float hr = cachedHighlightRadius;
        rimGradient = new LinearGradient(
                -hr * 0.72f, -hr * 0.85f,
                hr * 0.72f, hr * 0.85f,
                new int[]{0xC0FFFFFF, 0x38FFFFFF, 0x18FFFFFF, 0x68FFFFFF},
                new float[]{0.0f, 0.34f, 0.68f, 1.0f},
                Shader.TileMode.CLAMP
        );
        dropRimPaint.setShader(rimGradient);
        dropSpecularPaint.setShader(new RadialGradient(
                0f, 0f, Math.max(hr * 0.44f, 1f),
                new int[]{0x96FFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[]{0.0f, 0.52f, 1.0f},
                Shader.TileMode.CLAMP
        ));
        dropBouncePaint.setShader(new RadialGradient(
                0f, 0f, Math.max(hr * 0.28f, 1f),
                new int[]{0x52FFFFFF, 0x18FFFFFF, 0x00FFFFFF},
                new float[]{0.0f, 0.55f, 1.0f},
                Shader.TileMode.CLAMP
        ));
    }

    public void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (active) {
            lastFrameTimeNanos = 0L;
            invalidate();
        } else {
            cancelTouch();
        }
    }

    /**
     * Overlay view placed above avatarContainer inside avatarContainer2 so drops on the
     * near half (z >= 0) and any held drop glide in front of the avatar while far drops
     * (z < 0) pass behind it. Non-clickable so touches route cleanly through parent.
     */
    public View createFrontOverlayView(Context context) {
        if (frontOverlayView != null) {
            return frontOverlayView;
        }
        frontOverlayView = new View(context) {
            @Override
            protected void onDraw(@NonNull Canvas canvas) {
                drawFrontGifts(canvas);
            }
        };
        frontOverlayView.setClickable(false);
        frontOverlayView.setFocusable(false);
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

        private StarsReactionsSheet.Particles particles;
        public int position = -1;

        // ---- Exact ProfileOrbit.swift satellite state (logical dp) ----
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
        float radiusDp = 26f;
        boolean held = false;
        boolean launched = false;
        double presence = 0.0;
        double presenceVel = 0.0;
        boolean initializedOrbit = false;
        double flowPhase;

        // ---- Screen-space render snapshot (px) ----
        public float drawX, drawY, drawRadiusPx, drawAlpha, drawZ;
        public float drawPullX, drawPullY, drawSquashX, drawSquashY;
        public float drawGrow, drawDim;
        public boolean drawVisible;

        public Gift(TL_stars.TL_starGiftUnique gift) {
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TLGen_StarGiftAttribute_starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TLGen_StarGiftAttribute_starGiftAttributeBackdrop.class);
            color = backdrop != null ? (backdrop.center_color | 0xFF000000) : 0xFF64B5F6;
            edgeColor = backdrop != null ? (backdrop.edge_color | 0xFF000000) : color;
            glassColor = brightenGlassTint(color, 0.48f, 0.90f);
            glassRimColor = brightenGlassTint(edgeColor, 0.56f, 0.85f);
            slug = gift.slug;
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0017;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color != 0 ? (status.edge_color | 0xFF000000) : color;
            glassColor = brightenGlassTint(color, 0.48f, 0.90f);
            glassRimColor = brightenGlassTint(edgeColor, 0.56f, 0.85f);
            slug = status.slug;
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0017;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 6);
            final float gsz = dp(48);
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
         * Renders the official Telegram-iOS luminous liquid glass drop:
         * - ProfileGiftDrop.metal edge(a, flow, wobble) gentle organic liquid breathing
         * - ProfileGiftDropSurface.swift 0.55r rubber-band pull stretch & neighbour dent
         * - Translucent frosted colored liquid body with soft neon-pastel outer halo
         * - ProfileGiftDropView.swift swaying +/-5 deg NFT sticker + twinkling sparkles
         */
        public void draw(Canvas canvas) {
            if (!drawVisible || drawAlpha <= 0.005f || drawRadiusPx < 1.5f) return;

            final float r = drawRadiusPx;
            final float alpha = drawAlpha;
            final float t = (float) (clockSeconds + flowPhase);
            final float flow = t * 1.15f;

            // Rubber-band clamp pull to 0.55 * r (ProfileGiftDropSurface.swift:22-32)
            float clampedPullX = drawPullX;
            float clampedPullY = drawPullY;
            final float rawPullLen = (float) Math.hypot(clampedPullX, clampedPullY);
            if (rawPullLen > 0.01f) {
                final float limit = r * 0.55f;
                final float rk = (float) (limit * Math.tanh(rawPullLen / limit) / rawPullLen);
                clampedPullX *= rk;
                clampedPullY *= rk;
            }
            final float pullLen = (float) Math.hypot(clampedPullX, clampedPullY);
            final float stretch = Math.min(pullLen / Math.max(r, 1f), 0.80f);
            final float dentLen = (float) Math.hypot(drawSquashX, drawSquashY);
            final float pullShiftX = clampedPullX * 0.45f;
            final float pullShiftY = clampedPullY * 0.45f;

            // Exact ProfileGiftOrbitsView.swift wobble + ProfileGiftDrop.metal edge() contour
            final float wobble = 1.05f * (1.0f - 0.45f * clampRange(drawGrow, 0f, 1f));
            final float wayX = pullLen > 0.5f ? clampedPullX / pullLen : 1f;
            final float wayY = pullLen > 0.5f ? clampedPullY / pullLen : 0f;
            final float sideX = -wayY;
            final float sideY = wayX;
            final float alongScale = 1.0f + 0.55f * stretch;
            final float acrossScale = 1.0f / (1.0f + 0.26f * stretch);
            final float dentDirX = dentLen > 0.002f ? drawSquashX / dentLen : 0f;
            final float dentDirY = dentLen > 0.002f ? drawSquashY / dentLen : 0f;

            dropPath.rewind();
            for (int k = 0; k < DROP_PATH_STEPS; k++) {
                final float a = (float) (k * TWO_PI / DROP_PATH_STEPS);
                final float ca = (float) Math.cos(a);
                final float sa = (float) Math.sin(a);
                final float edgeK = 1.0f + wobble * (
                        0.050f * (float) Math.sin(2.0f * a + 0.90f * flow)
                      + 0.032f * (float) Math.sin(3.0f * a - 1.30f * flow + 1.0f)
                      + 0.008f * (float) Math.sin(4.0f * a + 1.70f * flow + 2.0f)
                );
                float pr = r * edgeK;
                if (dentLen > 0.002f) {
                    float dotDent = ca * dentDirX + sa * dentDirY;
                    if (dotDent > 0.2f) {
                        float u = Utilities.clamp01((dotDent - 0.2f) / 0.8f);
                        float smooth = u * u * (3f - 2f * u);
                        pr *= (1.0f - dentLen * 0.48f * smooth);
                    }
                    pr *= (1.0f + dentLen * 0.12f);
                }
                float lx = ca * pr;
                float ly = sa * pr;
                if (stretch > 0.008f) {
                    float projAlong = lx * wayX + ly * wayY;
                    float projSide = lx * sideX + ly * sideY;
                    float uScaled = projAlong * alongScale;
                    float vScaled = projSide * acrossScale;
                    lx = uScaled * wayX + vScaled * sideX + pullShiftX * 0.35f;
                    ly = uScaled * wayY + vScaled * sideY + pullShiftY * 0.35f;
                }
                if (k == 0) {
                    dropPath.moveTo(lx, ly);
                } else {
                    dropPath.lineTo(lx, ly);
                }
            }
            dropPath.close();

            canvas.save();
            canvas.translate(drawX, drawY);

            final float shade = 1.0f - drawDim;

            // 1. Soft luminous tinted outer halo (ProfileGiftDrop.metal halo term)
            if (gradientPaint != null && gradient != null) {
                float haloR = r * (1.28f + 0.08f * drawGrow);
                float haloScale = haloR / dp(26f);
                gradientMatrix.setScale(haloScale, haloScale);
                gradient.setLocalMatrix(gradientMatrix);
                gradientPaint.setAlpha((int) (0xFF * alpha * shade * (0.38f + 0.22f * clampRange(drawGrow, 0f, 1f))));
                canvas.drawCircle(pullShiftX * 0.18f, pullShiftY * 0.18f, haloR, gradientPaint);
            }

            // 2. Translucent liquid glass body (clear center, richer glowing rim, fuller when held)
            canvas.save();
            canvas.clipPath(dropPath);
            if (bubblePaint != null && bubbleGradient != null) {
                float bodyScale = r / dp(26f);
                gradientMatrix.setScale(bodyScale, bodyScale);
                gradientMatrix.postTranslate(pullShiftX * 0.22f, pullShiftY * 0.22f);
                bubbleGradient.setLocalMatrix(gradientMatrix);
                float bodyAlpha = clampRange(alpha * shade * (0.86f + 0.14f * clampRange(drawGrow, 0f, 1f)), 0f, 1f);
                bubblePaint.setAlpha((int) (0xFF * bodyAlpha));
                canvas.drawPath(dropPath, bubblePaint);
            }

            // 3. Subtle bright-white twinkling 4-point diamond sparkles inside the liquid sphere
            drawGiftSparkles(canvas, id, r, t, alpha * shade, drawGrow, pullShiftX, pullShiftY);

            // 4. NFT gift sticker floating inside liquid (ProfileGiftDropView.swift:253-260)
            if (emojiDrawable != null) {
                final float shown = r * 1.02f * (1.0f + 0.18f * clampRange(drawGrow, 0f, 1.15f));
                final float swayDeg = 5.0f * (float) Math.sin(t * 0.5f);
                final float driftX = r * 0.07f * (float) Math.sin(t * 0.43f);
                final float driftY = r * (0.06f * (float) Math.sin(t * 0.61f + 1.0f) + 0.03f * (float) Math.sin(t * 1.1f));

                canvas.save();
                canvas.translate(pullShiftX + driftX, pullShiftY + driftY);
                canvas.rotate(swayDeg);
                final int halfSz = Math.max(1, (int) (shown * 0.5f));
                emojiDrawable.setBounds(-halfSz, -halfSz, halfSz, halfSz);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
                emojiDrawable.draw(canvas);
                canvas.restore();
            }

            // 5. Liquid glass specular crescent (top-left) & subtle bottom-right caustic
            ensureDropHighlightShaders(r);
            canvas.save();
            canvas.translate(-r * 0.34f + pullShiftX * 0.18f, -r * 0.40f + pullShiftY * 0.18f);
            canvas.rotate(-36f);
            dropSpecularPaint.setAlpha((int) (0xFF * alpha * (0.92f - 0.18f * clampRange(drawGrow, 0f, 1f))));
            ovalScratch.set(-r * 0.36f, -r * 0.16f, r * 0.36f, r * 0.16f);
            canvas.drawOval(ovalScratch, dropSpecularPaint);
            canvas.restore();

            canvas.save();
            canvas.translate(r * 0.34f + pullShiftX * 0.18f, r * 0.38f + pullShiftY * 0.18f);
            canvas.rotate(-36f);
            dropBouncePaint.setAlpha((int) (0xFF * alpha * 0.80f));
            ovalScratch.set(-r * 0.24f, -r * 0.11f, r * 0.24f, r * 0.11f);
            canvas.drawOval(ovalScratch, dropBouncePaint);
            canvas.restore();

            canvas.restore(); // unclip

            // 6. Crisp bright liquid glass rim contour
            dropRimPaint.setStrokeWidth(clampRange(r * 0.045f, dpf2(1.0f), dpf2(1.75f)));
            dropRimPaint.setAlpha((int) (0xFF * alpha * shade * (0.82f + 0.12f * clampRange(drawGrow, 0f, 1f))));
            canvas.drawPath(dropPath, dropRimPaint);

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
            final TLGen_User user = MessagesController.getInstance(currentAccount).getUser(dialogId);
            emojiStatus = user != null ? user.emoji_status : null;
        } else {
            final TLGen_Chat chat = MessagesController.getInstance(currentAccount).getChat(-dialogId);
            emojiStatus = chat != null ? chat.emoji_status : null;
        }
        if (emojiStatus instanceof TLRPC.TL_emojiStatusCollectible) {
            giftIds.add(((TLRPC.TL_emojiStatusCollectible) emojiStatus).collectible_id);
        }

        list = StarsController.getInstance(currentAccount).getProfileGiftsList(dialogId);
        if (list != null) {
            for (int i = 0; i < list.gifts.size(); i++) {
                final TLGen_SavedStarGift savedGift = list.gifts.get(i);
                if (!savedGift.unsaved && savedGift.pinned_to_top && savedGift.gift instanceof TL_stars.TL_starGiftUnique) {
                    final Gift gift = new Gift((TL_stars.TL_starGiftUnique) savedGift.gift);
                    if (!giftIds.contains(gift.id)) {
                        gifts.add(gift);
                        giftIds.add(gift.id);
                    }
                }
            }
        }

        final float baseOrbR = dp(26f);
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
                        new int[]{Theme.multAlpha(g.glassColor, 0.72f), Theme.multAlpha(g.glassColor, 0.24f), Theme.multAlpha(g.glassColor, 0.0f)},
                        new float[]{0.48f, 0.76f, 1.0f},
                        Shader.TileMode.CLAMP
                );
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);

                // Official Telegram-iOS ProfileGiftDrop.metal liquid haze:
                // translucent glowing center (backdrop shows through), rich luminous colored rim
                final int pastelCore = Color.argb(
                        48,
                        Math.min(255, (Color.red(g.glassColor) * 3 + 255) / 4),
                        Math.min(255, (Color.green(g.glassColor) * 3 + 255) / 4),
                        Math.min(255, (Color.blue(g.glassColor) * 3 + 255) / 4)
                );
                g.bubbleGradient = new RadialGradient(
                        -baseOrbR * 0.16f, -baseOrbR * 0.18f, baseOrbR * 1.12f,
                        new int[]{
                                pastelCore,
                                Theme.multAlpha(g.glassColor, 0.34f),
                                Theme.multAlpha(g.glassRimColor, 0.64f),
                                Theme.multAlpha(g.glassColor, 0.84f)
                        },
                        new float[]{0.0f, 0.50f, 0.82f, 1.0f},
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

        // Seat newly added gifts on 3 tilted rings ([1, 0, 2], 120 deg apart, partners opposite +PI)
        double baseAngle = 0.6;
        for (int i = 0; i < gifts.size(); i++) {
            Gift g = gifts.get(i);
            if (g.initializedOrbit) {
                baseAngle = g.angle;
                break;
            }
        }
        for (int i = 0; i < gifts.size(); i++) {
            Gift g = gifts.get(i);
            g.index = i;
            if (!g.initializedOrbit) {
                g.ringIndex = RING_FOR_GIFT[i % 3];
                g.ring = RINGS[g.ringIndex];
                Gift partner = null;
                for (int j = 0; j < i; j++) {
                    if (gifts.get(j).ringIndex == g.ringIndex) {
                        partner = gifts.get(j);
                        break;
                    }
                }
                g.angle = partner != null ? partner.angle + Math.PI : baseAngle + i * (TWO_PI / 3.0);
                g.speed = CRUISE_SPEED * orbitDirection;
                g.presence = 0.0;
                g.presenceVel = 0.0;
                g.initializedOrbit = true;
            }
        }

        for (int i = 0; i < oldGifts.size(); i++) {
            final Gift g = oldGifts.get(i);
            boolean stillPresent = false;
            for (int j = 0; j < gifts.size(); ++j) {
                if (gifts.get(j).id == g.id) {
                    stillPresent = true;
                    break;
                }
            }
            if (!stillPresent) {
                if (heldGift == g) {
                    cancelTouch();
                }
                if (g.emojiDrawable != null) {
                    g.emojiDrawable.removeView(this);
                    g.emojiDrawable = null;
                }
            }
        }

        if (!gifts.isEmpty()) {
            crowdFactor = crowdScale(gifts.size());
        }
        invalidate();
    }

    // Exact ProfileOrbit.formation() (ProfileOrbit.swift:646-672)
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
            Gift s = formationOrder.get(k);
            sx += Math.cos(s.angle - share * k);
            sy += Math.sin(s.angle - share * k);
        }
        final double phase = Math.atan2(sy, sx);
        for (int k = 0; k < n; k++) {
            Gift s = formationOrder.get(k);
            formationLag.put(s, wrapAngle(s.angle - phase - share * k) * orbitDirection);
        }
    }

    // Exact ProfileOrbit.push(_:_:dt:) (ProfileOrbit.swift:728-736)
    private void pushGift(Gift s, float fx, float fy, double dt) {
        s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
        float len = Math.max((float) Math.hypot(tmpXY[0], tmpXY[1]), 1.0f);
        float tx = tmpXY[0] / len;
        float ty = tmpXY[1] / len;
        float along = fx * tx + fy * ty;
        s.speed += (along / len * 0.5) * dt;
        float acrossX = fx - tx * along * 0.5f;
        float acrossY = fy - ty * along * 0.5f;
        s.offsetVelX += acrossX * (float) dt;
        s.offsetVelY += acrossY * (float) dt;
    }

    // Exact ProfileOrbit.strike(dt:) (ProfileOrbit.swift:675-725)
    private void strikeCollisions(double dt) {
        if (dt <= 0.0) return;
        scratchDents.clear();
        final int n = gifts.size();
        for (int i = 0; i < n; i++) {
            Gift a = gifts.get(i);
            if (!a.launched || a.held) continue;

            for (int j = 0; j < n; j++) {
                if (j == i) continue;
                Gift b = gifts.get(j);
                if (b.held) continue;

                float gap = a.radiusDp + b.radiusDp + 4.0f;
                float depth = 1.0f - Math.min(Math.abs(a.posZ - b.posZ) / (gap * 1.5f), 1.0f);
                if (depth <= 0f) continue;

                float dx = b.posX - a.posX;
                float dy = b.posY - a.posY;
                float dist = (float) Math.hypot(dx, dy);
                if (dist < 0.01f) {
                    dx = 1.0f;
                    dy = 0.0f;
                    dist = 0.01f;
                }
                float overlap = gap - dist;
                if (overlap <= 0f) continue;

                float nx = dx / dist;
                float ny = dy / dist;
                float relX = b.offsetVelX - a.offsetVelX;
                float relY = b.offsetVelY - a.offsetVelY;
                float closing = relX * nx + relY * ny;
                float force = (260.0f * overlap - 40.0f * Math.min(closing, 0f)) * depth;

                pushGift(a, nx * -force * 0.5f, ny * -force * 0.5f, dt);
                pushGift(b, nx * force * 0.5f, ny * force * 0.5f, dt);

                float dent = Math.min(overlap / Math.max(Math.min(a.radiusDp, b.radiusDp), 1f), 0.30f);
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
                float overlap = lastAvatarRadiusDp + a.radiusDp * 0.7f - dist;
                if (overlap > 0f) {
                    float nx = dx / dist;
                    float ny = dy / dist;
                    float closing = a.offsetVelX * nx + a.offsetVelY * ny;
                    float force = 260.0f * overlap - 40.0f * Math.min(closing, 0f);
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
        final float expandNorm = Utilities.clamp01(this.expandProgress);
        final float expandFade = Utilities.clamp01(this.expandProgress / 0.55f);
        final float ax = avatarContainer.getX();
        final float ay = avatarContainer.getY();
        final float aw = avatarContainer.getWidth() * avatarContainer.getScaleX();
        final float ah = avatarContainer.getHeight() * avatarContainer.getScaleY();

        final float realX = avatarContainer.getX() + avatarImage.getX() * avatarContainer.getScaleX();
        final float realY = avatarContainer.getY() + avatarImage.getY() * avatarContainer.getScaleX();
        final float realW = avatarImage.getWidth() * avatarContainer.getScaleX();
        final float realH = avatarImage.getHeight() * avatarContainer.getScaleX();

        final float acx = ax + aw * 0.5f;
        final float acy = ay + ah * 0.5f;
        final float realCX = realX + realW * 0.5f;
        final float realCY = realY + realH * 0.5f;

        lastAvatarCxPx = acx;
        lastAvatarCyPx = acy;
        lastAvatarRadiusPx = aw * 0.5f;

        final float expandScale = maxExpandY > 0f ? clampRange(expandY / maxExpandY, 0.45f, 1.0f) : 1f;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        final float widthDp = getWidth() / density;
        final float viewHeightDp = getHeight() / density;
        // Official Telegram-iOS reference screen width is 402pt (ProfileOrbit.swift:322)
        final float widthFit = clampRange(widthDp / 402.0f, 0.84f, 1.04f);
        lastRingScale = widthFit * expandScale;
        lastCenterXdp = acx / density;
        lastCenterYdp = acy / density;
        lastAvatarRadiusDp = Math.max(40f, (aw * 0.5f) / density);
        lastBoundsMinXdp = 8f;
        lastBoundsMaxXdp = Math.max(100f, widthDp - 8f);
        lastBoundsMinYdp = (AndroidUtilities.statusBarHeight / density) + 8f;
        // Allow held giant bubble to travel cleanly down over the profile header & action buttons like iOS
        lastBoundsMaxYdp = Math.max(lastBoundsMinYdp + 180f, Math.min(viewHeightDp - 24f, Math.max(expandY / density + 96f, lastCenterYdp + 240f)));

        final float maxOrbitPx = 176f * lastRingScale * density + dp(28);
        carouselZone.set(
                Math.max(0f, acx - maxOrbitPx),
                Math.max(0f, acy - dp(86)),
                Math.min(getWidth(), acx + maxOrbitPx),
                acy + dp(104)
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

            // 1. Exact ProfileOrbit.step angle & formation spring (ProfileOrbit.swift:485-495)
            if (!s.held) {
                if (!isSpinning) {
                    Double lagObj = formationLag.get(s);
                    double lag = lagObj != null ? lagObj : 0.0;
                    double correction = clampRange(-0.6 * lag, -0.55, 0.55);
                    double targetSpeed = CRUISE_SPEED * orbitDirection * (1.0 + correction);
                    s.speed += (targetSpeed - s.speed) * (1.0 - Math.exp(-dt / 0.9));
                }
                s.speed = clampRange(s.speed, -MAX_SPEED, MAX_SPEED);
                s.angle += s.speed * dt;
            }

            // 2. Exact ProfileOrbit.step grow & arrival springs (ProfileOrbit.swift:499-504)
            s.growVel += (200.0 * ((s.held ? 1.0 : 0.0) - s.grow) - 15.0 * s.growVel) * dt;
            s.grow += s.growVel * dt;

            s.presenceVel += (PRESENCE_STIFFNESS * (1.0 - s.presence) - PRESENCE_DAMPING * s.presenceVel) * dt;
            s.presence += s.presenceVel * dt;

            final float lift = (float) clampRange(s.grow, 0.0, 1.0);

            // 3. Exact ProfileOrbit.step home position & held thumb-lift tether (ProfileOrbit.swift:511-530)
            s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
            final float homeX = tmpXYZ[0];
            final float homeY = tmpXYZ[1];
            final float homeZ = tmpXYZ[2];

            float targetOffX = 0f, targetOffY = 0f, targetOffZ = 0f;
            if (s.held) {
                tether(translationXdp, translationYdp, tmpTether);
                float margin = s.radiusDp * 0.45f;
                // Lift giant held bubble -34dp left, -46dp up above thumb so finger never covers it (ProfileOrbit.swift:521)
                float rawX = homeX + tmpTether[0] - 34.0f * lift;
                float rawY = homeY + tmpTether[1] - 46.0f * lift;
                float clampedX = softenAxis(rawX, lastBoundsMinXdp + margin, lastBoundsMaxXdp - margin);
                float clampedY = softenAxis(rawY, lastBoundsMinYdp + margin, lastBoundsMaxYdp - margin);
                targetOffX = clampedX - homeX;
                targetOffY = clampedY - homeY;
                targetOffZ = Math.max(0f, 40.0f - homeZ);
            }

            final float kOff = s.held ? 260.0f : 90.0f;
            final float cOff = s.held ? 26.0f : 9.0f;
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
                if (offLen < 3.0f && velLen < 30.0f) {
                    s.launched = false;
                }
            }

            // 4. Exact ProfileOrbit.step perspective & 3x held bloom (ProfileOrbit.swift:546-548)
            float ringRad = Math.max(1f, s.ring.radiusDp * lastRingScale);
            float depthNorm = clampRange(homeZ / ringRad, -1.0f, 1.0f);
            float perspective = 1.0f + 0.32f * depthNorm * (1.0f - lift);
            float baseSize = s.ring.sizeDp * lastRingScale * (float) crowdFactor;
            s.radiusDp = baseSize * (1.0f + 2.0f * lift) * perspective * (float) Math.max(s.presence, 0.0);
        }

        strikeCollisions(dt);

        drawOrder.clear();
        for (int i = 0; i < count; i++) {
            final Gift s = gifts.get(i);

            // Screen velocity & liquid pull spring (ProfileOrbit.swift:562-584)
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

            float lagX = -s.screenVelX * 0.03f;
            float lagY = -s.screenVelY * 0.03f;
            if (s.held) {
                float away = (float) Math.hypot(s.offsetX, s.offsetY);
                if (away > 1.0f) {
                    float tension = Math.min(away / 220.0f, 1.0f) * s.radiusDp * 0.40f;
                    lagX -= (s.offsetX / away) * tension;
                    lagY -= (s.offsetY / away) * tension;
                }
            }
            s.pullVelX += (170.0f * (lagX - s.pullX) - 9.0f * s.pullVelX) * cdt;
            s.pullVelY += (170.0f * (lagY - s.pullY) - 9.0f * s.pullVelY) * cdt;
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
            final float baseAlpha = enter * (1.0f - expandFade) * (1.0f - actionBarProgress) * closedAlpha;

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
            float gr = (float) (s.radiusDp * (1.0 + 0.10 * popBounce)) * density;

            // Outward radial scatter when avatar photo expands (ProfileGiftDropPlacement.swift:92-128)
            if (expandNorm > 0.005f) {
                float dx = gx - acx;
                float dy = gy - acy;
                float dist = Math.max((float) Math.hypot(dx, dy), 1.0f);
                float scatterPush = dp(SCATTER_REACH_DP) * expandNorm * expandNorm;
                gx += (dx / dist) * scatterPush;
                gy += (dy / dist) * scatterPush;
                gr *= (1.0f - 0.20f * expandNorm);
            }

            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                gr = AndroidUtilities.lerp(gr * 0.35f, gr, collapse);
            }

            final float effectiveZ = s.posZ + (s.held ? 500.0f : 0.0f);
            // Exact Telegram-iOS ProfileGiftOrbitsView.swift:967 subtle shading behind avatar
            final float dim = 0.08f * clampRange(-effectiveZ / 100.0f, 0.0f, 1.0f);

            s.drawX = gx;
            s.drawY = gy;
            s.drawRadiusPx = gr;
            s.drawPullX = s.pullX * density;
            s.drawPullY = s.pullY * density;
            s.drawSquashX = s.squashX;
            s.drawSquashY = s.squashY;
            s.drawGrow = (float) clampRange(s.grow, 0.0, 1.2);
            s.drawZ = effectiveZ;
            s.drawDim = dim;
            s.drawAlpha = baseAlpha;
            s.drawVisible = s.drawAlpha > 0.005f && gr > 1.5f;

            final float hitR = Math.max(gr * GRAB_REACH, dp(24));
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
        // Allow held bubble to render smoothly past expandY over action buttons like Telegram-iOS
        canvas.clipRect(0, 0, getWidth(), touchMode == TOUCH_HOLD ? getHeight() : Math.max(expandY, getHeight()));

        // Subtle luminous rim glow on avatar edge when front drops glide nearby (ProfileGiftDrop.metal avatarRim)
        if (lastAvatarRadiusPx > dp(20)) {
            final float avR = lastAvatarRadiusPx;
            ovalScratch.set(lastAvatarCxPx - avR, lastAvatarCyPx - avR, lastAvatarCxPx + avR, lastAvatarCyPx + avR);
            avatarRimGlowPaint.setStrokeWidth(dpf2(2.6f));
            for (int i = 0; i < drawOrder.size(); i++) {
                final Gift g = drawOrder.get(i);
                if (!g.drawVisible || g.drawZ < 0f) continue;
                float dx = g.drawX - lastAvatarCxPx;
                float dy = g.drawY - lastAvatarCyPx;
                float dist = (float) Math.hypot(dx, dy);
                float gap = Math.max(0f, dist - avR - g.drawRadiusPx);
                float near = (float) Math.exp(-gap / dp(24f)) * g.drawAlpha * 0.58f;
                if (near > 0.04f) {
                    float deg = (float) Math.toDegrees(Math.atan2(dy, dx));
                    avatarRimGlowPaint.setColor(Theme.multAlpha(g.glassColor, near));
                    canvas.drawArc(ovalScratch, deg - 28f, 56f, false, avatarRimGlowPaint);
                }
            }
        }

        // Pass 2 (in front of avatar): near half of rings (z >= 0) + held drop (z + 500)
        for (int i = 0; i < drawOrder.size(); i++) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ >= 0f) {
                gift.draw(canvas);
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

    // Exact ProfileOrbit.hit(_:) (ProfileOrbit.swift:744-750)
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
            if (d <= Math.max(g.drawRadiusPx * GRAB_REACH, dp(24)) && g.drawZ > bestZ) {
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

    private boolean isOverActionBarButtons(float x, float y, View actionBar) {
        if (actionBar == null || actionBar.getVisibility() != VISIBLE) return false;
        final float barBottom = actionBar.getY() + actionBar.getHeight();
        if (y >= barBottom) return false;
        // Preserve Back button on left and Edit / More menu buttons on right
        return x < dp(68) || x > getWidth() - dp(124);
    }

    private void disallowAncestorsIntercept(ViewGroup host) {
        if (host != null && host.getParent() != null) {
            host.getParent().requestDisallowInterceptTouchEvent(true);
        }
        ViewParent p = getParent();
        if (p != null) {
            p.requestDisallowInterceptTouchEvent(true);
            if (p.getParent() != null) {
                p.getParent().requestDisallowInterceptTouchEvent(true);
            }
        }
    }

    /**
     * Called from ProfileActivity's root NestedFrameLayout.onInterceptTouchEvent(ev).
     * Mirrors ProfileGiftOrbitsGestureRecognizer.swift:
     *   - Left 16dp edge & ActionBar buttons are left untouched.
     *   - Touch on a gift drop grabs it immediately on ACTION_DOWN (cancelling avatar tap / scroll).
     *   - Touch elsewhere in carouselZone waits up to 8dp: horizontal drag intercepts for 1:1 spin;
     *     vertical drag releases immediately to RecyclerListView scrolling.
     */
    public boolean onParentInterceptTouchEvent(MotionEvent ev, ViewGroup host, View actionBar) {
        if (!active || gifts.isEmpty() || expandProgress >= 0.35f || actionBarProgress >= 0.35f) {
            if (touchMode != TOUCH_NONE) cancelTouch();
            return false;
        }
        final float density = Math.max(1f, AndroidUtilities.density);
        final int action = ev.getActionMasked();
        final float x = ev.getX();
        final float y = ev.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            cancelTouch();
            if (x < dpf2(EDGE_SWIPE_BACK_DP) || isOverActionBarButtons(x, y, actionBar)) {
                return false;
            }
            Gift hit = getGiftUnder(x, y);
            if (hit != null) {
                startHold(hit, x / density, y / density, ev, host);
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
                        startSpin(dx, host);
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

    // Legacy alias kept for compatibility if anything invokes shouldParentInterceptTouch
    public boolean shouldParentInterceptTouch(MotionEvent ev) {
        return onParentInterceptTouchEvent(ev, null, null);
    }

    private void startHold(Gift hit, float xDp, float yDp, MotionEvent ev, ViewGroup host) {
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
        if (hit.emojiDrawable != null) {
            ImageReceiver ir = hit.emojiDrawable.getImageReceiver();
            if (ir != null) {
                ir.startAnimation();
            }
        }
        if (velocityTracker != null) velocityTracker.recycle();
        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);
        disallowAncestorsIntercept(host);
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {}
        invalidate();
    }

    private void startSpin(float initialDxDp, ViewGroup host) {
        touchMode = TOUCH_SPIN;
        heldGift = null;
        translationXdp = initialDxDp;
        lastTranslationXdp = initialDxDp;
        for (int i = 0; i < gifts.size(); i++) {
            gifts.get(i).speed = 0.0;
        }
        disallowAncestorsIntercept(host);
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {}
        invalidate();
    }

    /**
     * Never consume child touches directly on ProfileGiftsView — all touch routing goes through
     * ProfileActivity's root NestedFrameLayout -> onParentInterceptTouchEvent / onParentTouchEvent.
     * This prevents AOSP ViewGroup from synthesizing an ACTION_CANCEL to ProfileGiftsView that
     * would cancel TOUCH_SPIN on the very first move frame.
     */
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return false;
    }

    /**
     * Called from ProfileActivity's root NestedFrameLayout.onTouchEvent(event) once intercepted.
     * Exact official Telegram-iOS ProfileOrbit.drag & ProfileOrbit.release math.
     */
    public boolean onParentTouchEvent(MotionEvent event) {
        if (touchMode != TOUCH_HOLD && touchMode != TOUCH_SPIN) {
            return false;
        }
        final float density = Math.max(1f, AndroidUtilities.density);
        final int action = event.getActionMasked();
        final float x = event.getX();
        final float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (velocityTracker != null) velocityTracker.addMovement(event);
            float dx = x / density - touchStartXdp;
            float dy = y / density - touchStartYdp;
            translationXdp = dx;
            translationYdp = dy;
            if (Math.hypot(dx, dy) >= TAP_MAX_DIST_DP) {
                touchMovedBeyondTap = true;
            }
            if (touchMode == TOUCH_SPIN) {
                // Exact ProfileOrbit.swift:795: near side follows finger 1:1
                double ref = Math.max(60.0, REFERENCE_RADIUS_DP * lastRingScale);
                double turn = (translationXdp - lastTranslationXdp) / ref;
                for (int i = 0; i < gifts.size(); i++) {
                    gifts.get(i).angle -= turn;
                }
            }
            lastTranslationXdp = translationXdp;
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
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

                // Exact ProfileOrbit.release(.hold) (ProfileOrbit.swift:813-832)
                s.angle = s.ring.nearestFront(s.posX, s.posY, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.offsetX = s.posX - tmpXYZ[0];
                s.offsetY = s.posY - tmpXYZ[1];
                s.offsetZ = s.posZ - tmpXYZ[2];

                s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
                float tanLenSq = Math.max(tmpXY[0] * tmpXY[0] + tmpXY[1] * tmpXY[1], 1.0f);
                float along = (vxDp * tmpXY[0] + vyDp * tmpXY[1]) / tanLenSq;
                s.speed = clampRange((double) along, -MAX_SPEED, MAX_SPEED);

                float restX = vxDp - tmpXY[0] * along;
                float restY = vyDp - tmpXY[1] * along;
                float restSpeed = (float) Math.hypot(restX, restY);
                if (restSpeed > 1500.0f) {
                    float scale = 1500.0f / restSpeed;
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
                try {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                } catch (Exception ignore) {}
                invalidate();
                if (tappedGift != null) {
                    onGiftClick(tappedGift);
                }
                return true;
            } else if (touchMode == TOUCH_SPIN) {
                // Exact ProfileOrbit.release(.spin) (ProfileOrbit.swift:841-848)
                double ref = Math.max(60.0, REFERENCE_RADIUS_DP * lastRingScale);
                double spinSpeed = clampRange(-vxDp / ref, -MAX_SPEED, MAX_SPEED);
                for (int i = 0; i < gifts.size(); i++) {
                    gifts.get(i).speed = spinSpeed;
                }
                if (Math.abs(spinSpeed) > 0.25) {
                    orbitDirection = spinSpeed > 0.0 ? 1.0 : -1.0;
                }
                touchMode = TOUCH_NONE;
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
                if (Math.abs(vxDp) > 300.0f) {
                    try {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    } catch (Exception ignore) {}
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
