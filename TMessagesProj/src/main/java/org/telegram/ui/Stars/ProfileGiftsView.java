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
import android.graphics.SweepGradient;
import android.os.SystemClock;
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
 * Interactive 3D orbital liquid-crystal NFT gifts around the profile avatar.
 * Physics, 3-ring tilted orbits, tether grab/throw, elastic knock collisions,
 * and liquid drop wobble/pull/squash shading ported directly from official
 * Telegram-iOS (ProfileOrbit.swift, ProfileGiftOrbitsGestureRecognizer.swift,
 * ProfileGiftDrop.metal).
 */
public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    // ---- Official Telegram-iOS ProfileOrbit constants (in logical dp == iOS pt) ----
    private static final double TWO_PI = Math.PI * 2.0;
    private static final double CRUISE_SPEED = 0.21;          // rad/s (~30s calm orbit like Telegram-iOS/Cherrygram)
    private static final double MAX_SPEED = 2.8;              // rad/s (controlled smooth fling, never chaotic)
    private static final float REFERENCE_RADIUS_DP = 138.0f;  // spin reference ring
    private static final float GRAB_REACH = 1.15f;            // radii hit reach
    private static final double TAP_DURATION_SEC = 0.50;
    private static final float TAP_MAX_DIST_DP = 8.0f;
    private static final float EDGE_SWIPE_BACK_DP = 16.0f;
    private static final float SPIN_DECISION_DP = 8.0f;
    private static final double PRESENCE_STIFFNESS = 160.0;
    private static final double PRESENCE_DAMPING = 9.5;
    private static final int DROP_PATH_STEPS = 32;

    /**
     * Exact 3 tilted 3D orbital rings from Telegram-iOS ProfileOrbitRing.all:
     * Inner (96pt, tilt 30°, roll +14°, size 30pt),
     * Middle (138pt, tilt 26°, roll -10°, size 26pt),
     * Outer (176pt, tilt 22°, roll +6°, size 22pt).
     */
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

    private static final OrbitRing[] RINGS = new OrbitRing[]{
            new OrbitRing(84.0f, 24.0, 12.0, 20.5f),
            new OrbitRing(116.0f, 21.0, -9.0, 17.5f),
            new OrbitRing(146.0f, 18.0, 6.0, 15.0f)
    };
    private static final int[] RING_FOR_GIFT = new int[]{1, 0, 2};

    private static float crowdScale(int count) {
        if (count <= 3) return 1.0f;
        return Math.max(0.74f, 0.94f - 0.04f * (count - 4));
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
        double k = (len - 55.0 * Math.tanh(len / 110.0)) / len;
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

    // Liquid crystal drop rendering tools (ProfileGiftDrop.metal ported to Android Canvas)
    private final Path dropPath = new Path();
    private final Paint dropRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropBouncePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropShadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropDimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint avatarRimGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ovalScratch = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private Shader rimGradient;
    private float cachedHighlightRadius = -1f;

    private View frontOverlayView;
    private double orbitDirection = 1.0;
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

    // Touch state (ProfileGiftOrbitsGestureRecognizer + ProfileOrbit.Touch)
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
        dropShadePaint.setStyle(Paint.Style.FILL);
        dropDimPaint.setStyle(Paint.Style.FILL);
        avatarRimGlowPaint.setStyle(Paint.Style.STROKE);
        avatarRimGlowPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void ensureDropHighlightShaders(float r) {
        if (Math.abs(cachedHighlightRadius - r) < 0.75f) {
            return;
        }
        cachedHighlightRadius = r;
        // Top-left lit glass rim (-0.55, -0.83) with soft iridescent pearl sheen
        rimGradient = new LinearGradient(
                -r * 0.72f, -r * 0.90f, r * 0.72f, r * 0.90f,
                new int[]{0xF2FFFFFF, 0x62D8F3FF, 0x1EFFFFFF, 0x7AFFFFFF},
                new float[]{0f, 0.34f, 0.70f, 1f},
                Shader.TileMode.CLAMP
        );
        dropRimPaint.setShader(rimGradient);

        dropSpecularPaint.setShader(new RadialGradient(
                0f, 0f, Math.max(1f, r * 0.42f),
                new int[]{0xCCFFFFFF, 0x52FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP
        ));
        dropBouncePaint.setShader(new RadialGradient(
                0f, 0f, Math.max(1f, r * 0.34f),
                new int[]{0x66FFFFFF, 0x00FFFFFF},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP
        ));
        dropShadePaint.setShader(new LinearGradient(
                -r * 0.35f, -r * 0.55f, r * 0.45f, r * 0.95f,
                new int[]{0x00000000, 0x00000000, 0x24000000},
                new float[]{0f, 0.58f, 1f},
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

    /**
     * One orbiting liquid-crystal gift drop (combines Telegram Android Gift data
     * with official Telegram-iOS ProfileOrbitSatellite physics state).
     */
    public final class Gift {

        public final long id;
        public final TLRPC.Document document;
        public final long documentId;
        public final int color;
        public final int edgeColor;
        public final String slug;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        // ---- Official Telegram-iOS ProfileOrbitSatellite state (logical dp) ----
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
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop != null ? (backdrop.center_color | 0xFF000000) : 0xFF64B5F6;
            edgeColor = backdrop != null ? (backdrop.edge_color | 0xFF000000) : color;
            slug = gift.slug;
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0013;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color != 0 ? (status.edge_color | 0xFF000000) : color;
            slug = status.slug;
            flowPhase = ((id ^ (id >>> 17)) & 0xFFFF) * 0.0013;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 6);
            final float gsz = dp(44);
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

            // Preserve live orbit physics across list updates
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
         * Renders the liquid crystal drop using Telegram-iOS ProfileGiftDrop.metal geometry:
         * organic breathing wobble + liquid pull stretch + neighbor knock dent +
         * tinted liquid smoke + floating swaying NFT + top-left specular glass front.
         */
        public void draw(Canvas canvas) {
            if (!drawVisible || drawAlpha <= 0.005f || drawRadiusPx < 1.5f) return;

            final float r = drawRadiusPx;
            final float alpha = drawAlpha;
            final float t = (float) (clockSeconds + flowPhase);
            final float flow = t * 0.85f;
            final float wobble = 0.58f + 0.34f * drawGrow;

            // 1. Build organic liquid drop outline (ProfileGiftDrop.metal: edge + pull + squash)
            final float pullLen = (float) Math.hypot(drawPullX, drawPullY);
            final float wayX = pullLen > 0.5f ? drawPullX / pullLen : 1f;
            final float wayY = pullLen > 0.5f ? drawPullY / pullLen : 0f;
            final float sideX = -wayY;
            final float sideY = wayX;
            final float stretch = Math.min(pullLen / Math.max(r, 1f), 0.75f);
            final float alongScale = 1.0f + 0.44f * stretch;
            final float acrossScale = 1.0f / (1.0f + 0.20f * stretch);
            final float pullShiftX = drawPullX * 0.45f;
            final float pullShiftY = drawPullY * 0.45f;

            final float dentLen = (float) Math.hypot(drawSquashX, drawSquashY);
            final float dentDirX = dentLen > 0.002f ? drawSquashX / dentLen : 0f;
            final float dentDirY = dentLen > 0.002f ? drawSquashY / dentLen : 0f;

            dropPath.rewind();
            for (int k = 0; k < DROP_PATH_STEPS; k++) {
                final float a = (float) (k * TWO_PI / DROP_PATH_STEPS);
                final float ca = (float) Math.cos(a);
                final float sa = (float) Math.sin(a);

                // Breathing liquid edge (exact ProfileGiftDrop.metal harmonics)
                final float edgeK = 1.0f + wobble * (
                        0.048f * (float) Math.sin(2.0f * a + 0.90f * flow)
                      + 0.030f * (float) Math.sin(3.0f * a - 1.30f * flow + 1.0f)
                      + 0.008f * (float) Math.sin(4.0f * a + 1.70f * flow + 2.0f)
                );
                float pr = r * edgeK;

                // Neighbor collision dent (squash)
                if (dentLen > 0.002f) {
                    float dotDent = ca * dentDirX + sa * dentDirY;
                    if (dotDent > 0.2f) {
                        float u = Utilities.clamp01((dotDent - 0.2f) / 0.8f);
                        float smooth = u * u * (3f - 2f * u);
                        pr *= (1.0f - dentLen * 0.48f * smooth);
                    }
                    pr *= (1.0f + dentLen * 0.14f);
                }

                // Liquid pull stretch along motion vector
                float lx = ca * pr;
                float ly = sa * pr;
                if (stretch > 0.005f) {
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

            // 2. Crisp subtle colored outer halo (ProfileGiftDrop.metal: haloWidth ~18% of r)
            if (gradientPaint != null && gradient != null) {
                float haloScale = (r * 1.20f) / dp(26f);
                gradientMatrix.setScale(haloScale, haloScale);
                gradient.setLocalMatrix(gradientMatrix);
                gradientPaint.setAlpha((int) (0xFF * alpha * (0.38f + 0.22f * drawGrow)));
                canvas.drawCircle(pullShiftX * 0.22f, pullShiftY * 0.22f, r * 1.20f, gradientPaint);
            }

            // 3. Translucent tinted liquid crystal body (clipped to organic drop path)
            canvas.save();
            canvas.clipPath(dropPath);

            if (bubblePaint != null && bubbleGradient != null) {
                float bodyScale = r / dp(26f);
                gradientMatrix.setScale(bodyScale, bodyScale);
                gradientMatrix.postTranslate(pullShiftX * 0.25f, pullShiftY * 0.25f);
                bubbleGradient.setLocalMatrix(gradientMatrix);
                bubblePaint.setAlpha((int) (0xFF * alpha));
                canvas.drawPath(dropPath, bubblePaint);
            }

            // Subtle depth shade when behind the avatar
            if (drawDim > 0.01f) {
                dropDimPaint.setColor(Theme.multAlpha(0xFF000000, drawDim * alpha));
                canvas.drawPath(dropPath, dropDimPaint);
            }

            // 4. Snow-globe sparkles behind the gift
            if (particles != null) {
                canvas.save();
                float pScale = r / dp(26f);
                canvas.scale(pScale, pScale);
                particles.process();
                particles.draw(canvas, Color.WHITE, alpha * 0.65f);
                canvas.restore();
            }

            // 5. Floating NFT sticker inside the liquid (ProfileGiftDropView.swift:243-249)
            if (emojiDrawable != null) {
                final float shown = r * 1.24f * (1.0f + 0.12f * drawGrow);
                final float swayDeg = 5.0f * (float) Math.sin(t * 0.50f);
                final float driftX = r * 0.06f * (float) Math.sin(t * 0.43f);
                final float driftY = r * (0.05f * (float) Math.sin(t * 0.61f + 1.0f) + 0.025f * (float) Math.sin(t * 1.1f));

                canvas.save();
                canvas.translate(pullShiftX + driftX, pullShiftY + driftY);
                canvas.rotate(swayDeg);
                final int halfSz = Math.max(1, (int) (shown * 0.5f));
                emojiDrawable.setBounds(-halfSz, -halfSz, halfSz, halfSz);
                emojiDrawable.setAlpha((int) (0xFF * alpha * (1.0f - drawDim * 0.45f)));
                emojiDrawable.draw(canvas);
                canvas.restore();
            }

            // 6. Glass front reflections over the gift (ProfileGiftDrop.metal:288-310)
            ensureDropHighlightShaders(r);

            // Lower sphere inner shade
            dropShadePaint.setAlpha((int) (0xFF * alpha));
            canvas.drawPath(dropPath, dropShadePaint);

            // Top-left glossy oval specular highlight (-0.42, -0.52) rotated -36°
            canvas.save();
            canvas.translate(-r * 0.36f + pullShiftX * 0.2f, -r * 0.44f + pullShiftY * 0.2f);
            canvas.rotate(-36f);
            dropSpecularPaint.setAlpha((int) (0xFF * alpha * (1.0f - 0.28f * drawGrow)));
            ovalScratch.set(-r * 0.40f, -r * 0.19f, r * 0.40f, r * 0.19f);
            canvas.drawOval(ovalScratch, dropSpecularPaint);
            canvas.restore();

            // Bottom-right soft bounce caustic (+0.40, +0.48)
            canvas.save();
            canvas.translate(r * 0.36f + pullShiftX * 0.2f, r * 0.42f + pullShiftY * 0.2f);
            canvas.rotate(-36f);
            dropBouncePaint.setAlpha((int) (0xFF * alpha));
            ovalScratch.set(-r * 0.25f, -r * 0.12f, r * 0.25f, r * 0.12f);
            canvas.drawOval(ovalScratch, dropBouncePaint);
            canvas.restore();

            canvas.restore(); // unclip dropPath

            // 7. Crisp thin glass rim stroke lit from top-left
            dropRimPaint.setStrokeWidth(Utilities.clamp(r * 0.055f, dpf2(1.2f), dpf2(2.1f)));
            dropRimPaint.setAlpha((int) (0xFF * alpha * (1.0f - 0.25f * drawGrow)));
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
                        new int[]{Theme.multAlpha(g.color, 0.56f), Theme.multAlpha(g.color, 0.0f)},
                        new float[]{0.35f, 1.0f},
                        Shader.TileMode.CLAMP
                );
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);

                // Crystal-clear liquid glass haze: transparent center -> luminous pastel rim
                final int lightCenter = Color.argb(
                        34,
                        Math.min(255, (Color.red(g.color) + 255) / 2),
                        Math.min(255, (Color.green(g.color) + 255) / 2),
                        Math.min(255, (Color.blue(g.color) + 255) / 2)
                );
                g.bubbleGradient = new RadialGradient(
                        -baseOrbR * 0.16f, -baseOrbR * 0.18f, baseOrbR * 1.12f,
                        new int[]{
                                lightCenter,
                                Theme.multAlpha(g.color, 0.24f),
                                Theme.multAlpha(g.edgeColor, 0.58f),
                                Theme.multAlpha(g.color, 0.78f)
                        },
                        new float[]{0.0f, 0.54f, 0.85f, 1.0f},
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

        // Seat newly added gifts on official Telegram-iOS rings ([1, 0, 2], 120° apart, partners opposite +PI)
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

    /**
     * Computes equal-spacing angular lag for every gift (exact ProfileOrbit.formation()).
     */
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

    /**
     * Exact ProfileOrbit.push(): half of tangential knock goes into ring speed, rest into offset velocity.
     */
    private void pushGift(Gift s, float fx, float fy, double dt) {
        s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
        float len = (float) Math.max(Math.hypot(tmpXY[0], tmpXY[1]), 1.0);
        float tx = tmpXY[0] / len;
        float ty = tmpXY[1] / len;
        float along = fx * tx + fy * ty;
        s.speed += (along / len * 0.5) * dt;
        float acrossX = fx - tx * along * 0.5f;
        float acrossY = fy - ty * along * 0.5f;
        s.offsetVelX += (float) (acrossX * dt);
        s.offsetVelY += (float) (acrossY * dt);
    }

    /**
     * Exact ProfileOrbit.strike(dt): thrown drops knock neighbors at similar depth
     * with damped spring + dent squash, and deflect around the avatar body.
     */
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
                float force = (135.0f * overlap - 26.0f * Math.min(closing, 0f)) * depth;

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

            // Deflect thrown drops around the avatar circle
            if (Math.abs(a.posZ) < lastAvatarRadiusDp) {
                float dx = a.posX - lastCenterXdp;
                float dy = a.posY - lastCenterYdp;
                float dist = Math.max((float) Math.hypot(dx, dy), 0.01f);
                float overlap = lastAvatarRadiusDp + a.radiusDp * 0.7f - dist;
                if (overlap > 0f) {
                    float nx = dx / dist;
                    float ny = dy / dist;
                    float closing = a.offsetVelX * nx + a.offsetVelY * ny;
                    float force = 150.0f * overlap - 28.0f * Math.min(closing, 0f);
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

        final float expandScale = maxExpandY > 0f ? Utilities.clamp(expandY / maxExpandY, 0.45f, 1.08f) : 1f;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        // Scale the 3 official rings smoothly to current screen width (402pt iOS baseline) & expand
        final float widthDp = getWidth() / density;
        final float heightDp = Math.max(expandY, getHeight()) / density;
        final float widthFit = Utilities.clamp(widthDp / 402.0f, 0.80f, 1.08f);
        lastRingScale = widthFit * expandScale;
        lastCenterXdp = acx / density;
        lastCenterYdp = acy / density;
        lastAvatarRadiusDp = Math.max(36f, (aw * 0.5f) / density);
        lastBoundsMinXdp = 10f;
        lastBoundsMaxXdp = Math.max(100f, widthDp - 10f);
        lastBoundsMinYdp = (AndroidUtilities.statusBarHeight / density) + 8f;
        lastBoundsMaxYdp = Math.max(lastBoundsMinYdp + 140f, Math.min(heightDp - 14f, lastCenterYdp + 145f));

        final float maxOrbitPx = 148f * lastRingScale * density + dp(24);
        carouselZone.set(
                acx - maxOrbitPx,
                acy - dp(74),
                acx + maxOrbitPx,
                acy + dp(84)
        );

        final int count = gifts.size();
        if (count == 0) {
            drawOrder.clear();
            return;
        }

        // Smooth crowd scale (ProfileOrbit.step)
        double targetCrowd = crowdScale(count);
        crowdFactor += (targetCrowd - crowdFactor) * (1.0 - Math.exp(-dt / 0.4));
        computeFormationLag();

        final boolean isSpinning = (touchMode == TOUCH_SPIN);
        final float cdt = (float) dt;

        for (int i = 0; i < count; i++) {
            final Gift s = gifts.get(i);
            s.held = (touchMode == TOUCH_HOLD && s == heldGift);

            // 1. Orbital angle & formation speed
            if (!s.held) {
                if (!isSpinning) {
                    Double lagObj = formationLag.get(s);
                    double lag = lagObj != null ? lagObj : 0.0;
                    double correction = Utilities.clamp(-0.6 * lag, -0.55, 0.55);
                    double targetSpeed = CRUISE_SPEED * orbitDirection * (1.0 + correction);
                    s.speed += (targetSpeed - s.speed) * (1.0 - Math.exp(-dt / 0.75));
                }
                s.speed = Utilities.clamp(s.speed, -MAX_SPEED, MAX_SPEED);
                s.angle += s.speed * dt;
            }

            // 2. Jelly grow spring (held -> 1.0, rest -> 0.0) & arrival presence spring
            s.growVel += (200.0 * ((s.held ? 1.0 : 0.0) - s.grow) - 15.0 * s.growVel) * dt;
            s.grow += s.growVel * dt;

            s.presenceVel += (PRESENCE_STIFFNESS * (1.0 - s.presence) - PRESENCE_DAMPING * s.presenceVel) * dt;
            s.presence += s.presenceVel * dt;

            final float lift = (float) Utilities.clamp(s.grow, 0.0, 1.0);

            // 3. Home orbital position & held tether / spring-back offset
            s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
            final float homeX = tmpXYZ[0];
            final float homeY = tmpXYZ[1];
            final float homeZ = tmpXYZ[2];

            float targetOffX = 0f, targetOffY = 0f, targetOffZ = 0f;
            if (s.held) {
                tether(translationXdp, translationYdp, tmpTether);
                float rawX = homeX + tmpTether[0] - 24.0f * lift;
                float rawY = homeY + tmpTether[1] - 36.0f * lift;
                float margin = s.radiusDp * 0.45f;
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

            // 4. Perspective radius (ProfileOrbit.swift:580-583)
            float ringRad = Math.max(1f, s.ring.radiusDp * lastRingScale);
            float depthNorm = Utilities.clamp(homeZ / ringRad, -1.0f, 1.0f);
            float perspective = 1.0f + 0.24f * depthNorm * (1.0f - lift);
            float baseSize = s.ring.sizeDp * lastRingScale * (float) crowdFactor;
            s.radiusDp = baseSize * (1.0f + 1.35f * lift) * perspective * (float) Math.max(s.presence, 0.0);
        }

        // 5. Elastic knock collisions between launched drops & avatar
        strikeCollisions(dt);

        // 6. Compute liquid lag pull, tap pop bounce & final screen coordinates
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

            // Liquid lag behind velocity + elastic tension toward home ring when held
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

            // Tap pop bounce: exp(-6t) * sin(16t)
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
            float gr = (float) (s.radiusDp * (1.0 + 0.10 * popBounce)) * density;

            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                gr = AndroidUtilities.lerp(gr * 0.42f, gr, collapse);
            }

            final float effectiveZ = s.posZ + (s.held ? 500.0f : 0.0f);
            final float backFade = effectiveZ < 0f ? Utilities.clamp01(1.0f + effectiveZ / 260f) : 1.0f;

            s.drawX = gx;
            s.drawY = gy;
            s.drawRadiusPx = gr;
            s.drawPullX = s.pullX * density;
            s.drawPullY = s.pullY * density;
            s.drawSquashX = s.squashX;
            s.drawSquashY = s.squashY;
            s.drawGrow = (float) Utilities.clamp(s.grow, 0.0, 1.2);
            s.drawZ = effectiveZ;
            s.drawDim = effectiveZ < 0f ? 0.20f : 0.0f;
            s.drawAlpha = baseAlpha * lerp(0.76f, 1.0f, backFade);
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

        // Pass 1 (behind avatar): gifts on far half of their tilted rings (z < 0)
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

    /**
     * Pass 2 (above avatar, name & header via frontOverlayView):
     * draws colored avatar rim glints + gifts gliding in front of the avatar (z >= 0) & held gift.
     */
    public void drawFrontGifts(@NonNull Canvas canvas) {
        if (gifts.isEmpty() || expandProgress >= 1.0f || actionBarProgress >= 1.0f) return;

        canvas.save();
        canvas.clipRect(0, 0, getWidth(), Math.max(expandY, getHeight()));

        // Subtle colored rim light cast onto avatar circle by nearby front drops (ProfileGiftDrop.metal avatarRim)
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
                float near = (float) Math.exp(-gap / dp(26f)) * g.drawAlpha * 0.52f;
                if (near > 0.04f) {
                    float deg = (float) Math.toDegrees(Math.atan2(dy, dx));
                    avatarRimGlowPaint.setColor(Theme.multAlpha(g.color, near));
                    canvas.drawArc(ovalScratch, deg - 26f, 52f, false, avatarRimGlowPaint);
                }
            }
        }

        // Front-half drops (z >= 0) & grabbed held drop (z >= 500)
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
        // Yield left edge (16dp) to Android / Telegram swipe-back gesture
        if (lx < dpf2(EDGE_SWIPE_BACK_DP)) return false;
        return carouselZone.contains(lx, ly);
    }

    /**
     * Exact ProfileOrbit.hit(): nearest by depth within reach radii;
     * avatar covers drops behind it (never grabs z < 0 when touching inside avatar).
     */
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

    /**
     * Official Telegram-iOS ProfileGiftOrbitsGestureRecognizer interception rules:
     * - Left edge (<16dp): never intercept (swipe-back).
     * - Touch directly on a gift drop: take IMMEDIATELY on ACTION_DOWN (cancels avatar tap!).
     * - Touch elsewhere in orbit zone: wait for 8dp move; horizontal -> spin, vertical -> scroll.
     */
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
                        // Vertical drag -> immediately yield to profile scroll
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
                // Near side follows finger 1:1 (exact ProfileOrbit.drag spin)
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

                // Return to nearest point on near half of ring without jumping (ProfileOrbit.release)
                s.angle = s.ring.nearestFront(s.posX, s.posY, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.ring.point(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXYZ);
                s.offsetX = s.posX - tmpXYZ[0];
                s.offsetY = s.posY - tmpXYZ[1];
                s.offsetZ = s.posZ - tmpXYZ[2];

                // Project finger velocity onto ring tangent -> ring speed; rest -> launch flight back
                s.ring.tangent(s.angle, lastCenterXdp, lastCenterYdp, lastRingScale, tmpXY, tmpXYZ, tmpXYZ2);
                float tanLenSq = Math.max(tmpXY[0] * tmpXY[0] + tmpXY[1] * tmpXY[1], 1.0f);
                float along = ((vxDp * tmpXY[0] + vyDp * tmpXY[1]) / tanLenSq) * 0.55f;
                s.speed = Utilities.clamp((double) along, -MAX_SPEED, MAX_SPEED);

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
                invalidate();

                if (tappedGift != null) {
                    onGiftClick(tappedGift);
                }
                return true;
            } else if (touchMode == TOUCH_SPIN) {
                double ref = Math.max(60.0, REFERENCE_RADIUS_DP * lastRingScale);
                double spinSpeed = Utilities.clamp((-vxDp / (ref * 2.1)), -MAX_SPEED, MAX_SPEED);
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
