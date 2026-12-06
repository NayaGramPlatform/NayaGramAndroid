package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.ui.Stars.StarsController.findAttribute;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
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
import java.util.HashSet;
import java.util.List;

public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    private static final float IDLE_ANGULAR_SPEED = 0.28f;
    private static final float MAX_ANGULAR_SPEED = 14.0f;
    private static final float TWO_PI = (float) (Math.PI * 2.0);

    private final int currentAccount;
    private final long dialogId;
    private final View avatarContainer;
    private final ProfileActivity.AvatarImageView avatarImage;
    private final Theme.ResourcesProvider resourcesProvider;
    private final int touchSlop;
    private final int[] locationOnScreen = new int[2];
    private final RectF carouselZone = new RectF();
    private final ArrayList<Gift> drawOrder = new ArrayList<>();
    private final Comparator<Gift> depthComparator = (a, b) -> Float.compare(a.drawZ, b.drawZ);

    private View frontOverlayView;
    private float carouselAngle = 0f;
    private float angularVelocity = IDLE_ANGULAR_SPEED;
    private float idleDirection = 1f;
    private float dragOffsetY = 0f;
    private float dragOffsetYVel = 0f;
    private float animTime = 0f;
    private long lastFrameTimeNanos = 0L;
    private float lastRadiusX = 1f;
    private boolean isCarouselDragging = false;
    private boolean trackingTouch = false;
    private float downX, downY, lastX, lastY;
    private int lastFrontIndex = -1;
    private VelocityTracker velocityTracker;

    private boolean active = true;
    public void setActive(boolean f) {
        this.active = f;
        if (!f) {
            resetTouchState();
        }
    }

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);

        this.currentAccount = currentAccount;
        this.dialogId = dialogId;

        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;

        this.resourcesProvider = resourcesProvider;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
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
            gift.emojiDrawable.addView(this);
        }

        lastFrameTimeNanos = 0L;
        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            gift.emojiDrawable.removeView(this);
        }
        resetTouchState();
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
        public final String slug;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        public float drawX, drawY, drawScale, drawRotate, drawAlpha, drawGradAlpha, drawZ;
        public boolean drawVisible;

        public Gift(TL_stars.TL_starGiftUnique gift) {
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop.center_color | 0xFF000000;
            slug = gift.slug;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            slug = status.slug;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 6);
            final float gsz = dp(36);
            particles.bounds.set(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f);
        }

        public boolean equals(Gift b) {
            return b != null && b.id == id;
        }

        public RadialGradient gradient;
        public final Matrix gradientMatrix = new Matrix();
        public Paint gradientPaint;
        public AnimatedEmojiDrawable emojiDrawable;
        public AnimatedFloat animatedFloat;

        public final RectF bounds = new RectF();
        public final ButtonBounce bounce = new ButtonBounce(ProfileGiftsView.this);

        public void copy(Gift b) {
            gradient = b.gradient;
            emojiDrawable = b.emojiDrawable;
            gradientPaint = b.gradientPaint;
            animatedFloat = b.animatedFloat;
            particles = b.particles;
            position = b.position;
        }

        public void draw(
                Canvas canvas,
                float cx, float cy,
                float ascale, float rotate,
                float alpha,
                float gradientAlpha
        ) {
            if (alpha <= 0.0f) return;
            final float gsz = dp(45);
            bounds.set(cx - gsz / 2, cy - gsz / 2, cx + gsz / 2, cy + gsz / 2);
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(rotate);
            final float scale = ascale * bounce.getScale(0.1f);
            canvas.scale(scale, scale);
            particles.process();
            particles.draw(canvas, color, alpha);
            if (gradientPaint != null) {
                gradientPaint.setAlpha((int) (0xFF * alpha * gradientAlpha));
                canvas.drawRect(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f, gradientPaint);
            }
            if (emojiDrawable != null) {
                final int sz = dp(24);
                emojiDrawable.setBounds(-sz / 2, -sz / 2, sz / 2, sz / 2);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
                emojiDrawable.draw(canvas);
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
        } else for (int i = 0; i < gifts.size(); i++) {
            if (!gifts.get(i).equals(oldGifts.get(i))) {
                changed = true;
                break;
            }
        }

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
            } else {
                g.gradient = new RadialGradient(0, 0, dp(22.5f), new int[] { g.color, Theme.multAlpha(g.color, 0.0f) }, new float[] { 0, 1 }, Shader.TileMode.CLAMP);
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);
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
                g.emojiDrawable.removeView(this);
                g.emojiDrawable = null;
                g.gradient = null;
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

        if (changed)
            invalidate();
    }

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    private void computeCarouselFrame() {
        final long now = System.nanoTime();
        final float dt;
        if (lastFrameTimeNanos == 0L) {
            dt = 0.016f;
        } else {
            dt = Utilities.clamp((now - lastFrameTimeNanos) / 1_000_000_000f, 0.001f, 0.05f);
        }
        lastFrameTimeNanos = now;
        animTime += dt;

        if (!isCarouselDragging) {
            carouselAngle += angularVelocity * dt;
            final float targetSpeed = idleDirection * IDLE_ANGULAR_SPEED;
            final float decay = (float) Math.exp(-dt * 2.6f);
            angularVelocity = targetSpeed + (angularVelocity - targetSpeed) * decay;

            // Damped harmonic spring back for vertical balloon tug
            final float accelY = -140f * dragOffsetY - 14f * dragOffsetYVel;
            dragOffsetYVel += accelY * dt;
            dragOffsetY += dragOffsetYVel * dt;
            if (Math.abs(dragOffsetY) < 0.05f && Math.abs(dragOffsetYVel) < 0.05f) {
                dragOffsetY = 0f;
                dragOffsetYVel = 0f;
            }
        }

        if (carouselAngle > TWO_PI || carouselAngle < -TWO_PI) {
            carouselAngle %= TWO_PI;
        }

        final float realX = avatarContainer.getX();
        final float realY = avatarContainer.getY();
        final float realW = (avatarContainer.getWidth()) * avatarContainer.getScaleX();
        final float realH = (avatarContainer.getHeight()) * avatarContainer.getScaleY();

        final float sz = dpf2(96);
        final float ax = Math.min(realX, (getWidth() - sz) / 2f);
        final float ay = Math.max(realY, (maxExpandY - sz) / 2f);
        final float aw = Math.max(realW, sz);
        final float ah = Math.max(realH, sz);

        final float acx = ax + aw / 2.0f;
        final float acy = ay + ah / 2.0f;

        final float realCX = realX + realW / 2.0f;
        final float realCY = realY + realH / 2.0f;

        final float expandScale = maxExpandY > 0f ? (expandY / maxExpandY) : 1f;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        final float avatarRadius = aw * 0.5f;
        final float radiusX = Math.max(dp(74), Math.min(getWidth() * 0.40f, avatarRadius + dp(78))) * Utilities.clamp(expandScale, 0.45f, 1.15f);
        final float radiusY = dp(24) * Utilities.clamp(expandScale, 0.45f, 1.15f);
        lastRadiusX = radiusX;

        carouselZone.set(
                acx - radiusX - dp(32),
                acy - radiusY - dp(44),
                acx + radiusX + dp(32),
                acy + radiusY + dp(44)
        );

        drawOrder.clear();
        final int count = gifts.size();
        final float gsz = dp(45);
        int frontCandidate = -1;
        float bestFrontZ = -2f;

        for (int i = 0; i < count; ++i) {
            final Gift gift = gifts.get(i);
            final float enter = gift.animatedFloat.set(1.0f);
            final float alpha = enter * (1.0f - expandProgress) * (1.0f - actionBarProgress) * closedAlpha;

            final float phase = i * (TWO_PI / Math.max(1, count));
            final float angle = carouselAngle + phase;
            final float cosA = (float) Math.cos(angle);
            final float sinA = (float) Math.sin(angle); // -1 = back behind avatar, +1 = front of avatar
            final float depthT = (sinA + 1f) * 0.5f;

            if (sinA > bestFrontZ) {
                bestFrontZ = sinA;
                frontCandidate = i;
            }

            final float delayValue = (i % 3) * 0.6f;
            final float collapseProgressWithEnter;
            if (isOpening || enter >= 1f) {
                collapseProgressWithEnter = collapseProgress;
            } else {
                collapseProgressWithEnter = Math.min(enter, collapseProgress);
            }

            final float delayFraction = 0.2f;
            final float maxDelayFraction = 1.6f * delayFraction;
            final float intervalFraction = 1f - maxDelayFraction;

            final float delay = delayValue * delayFraction;
            final float collapse = collapseProgressWithEnter >= 1f - delay ? 1f
                    : Utilities.clamp01((collapseProgressWithEnter - maxDelayFraction + delay) / intervalFraction);

            final float bobY = (float) Math.sin(animTime * 2.1f + i * 1.37f) * dp(4.5f) * collapse;
            final float elasticY = dragOffsetY * lerp(0.55f, 1.15f, depthT) * collapse;

            float gx = acx + cosA * radiusX;
            float gy = acy + sinA * radiusY + bobY + elasticY;
            float scale = lerp(0.5f, 1.0f, enter) * lerp(0.66f, 1.16f, depthT);

            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                scale = AndroidUtilities.lerp(scale / 2f, scale, collapse);
            }

            final float balloonSway = (float) Math.sin(animTime * 1.55f + i * 1.37f) * 5.0f
                    + Utilities.clamp(-angularVelocity * 3.6f, -18f, 18f);

            gift.drawX = gx;
            gift.drawY = gy;
            gift.drawScale = scale;
            gift.drawRotate = balloonSway * collapse;
            gift.drawAlpha = alpha * lerp(0.56f, 1.0f, depthT);
            gift.drawGradAlpha = lerp(0.65f, 1.0f, depthT);
            gift.drawZ = sinA;
            gift.drawVisible = gift.drawAlpha > 0.005f;
            gift.bounds.set(gx - gsz / 2f, gy - gsz / 2f, gx + gsz / 2f, gy + gsz / 2f);

            drawOrder.add(gift);
        }

        if (isCarouselDragging && frontCandidate != -1 && lastFrontIndex != -1 && frontCandidate != lastFrontIndex && count > 1) {
            try {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
            } catch (Exception ignore) {}
        }
        lastFrontIndex = frontCandidate;

        Collections.sort(drawOrder, depthComparator);
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (gifts.isEmpty() || expandProgress >= 1.0f || collapseProgress <= 0f) {
            carouselZone.setEmpty();
            drawOrder.clear();
            lastFrameTimeNanos = 0L;
            return;
        }

        computeCarouselFrame();

        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);

        for (int i = 0; i < drawOrder.size(); ++i) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ <= 0f) {
                gift.draw(canvas, gift.drawX, gift.drawY, gift.drawScale, gift.drawRotate, gift.drawAlpha, gift.drawGradAlpha);
            }
        }

        canvas.restore();

        if (isAttachedToWindow()) {
            postInvalidateOnAnimation();
            if (frontOverlayView != null) {
                frontOverlayView.postInvalidateOnAnimation();
            }
        }
    }

    public void drawFrontGifts(@NonNull Canvas canvas) {
        if (gifts.isEmpty() || expandProgress >= 1.0f || collapseProgress <= 0f || drawOrder.isEmpty()) {
            return;
        }

        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);

        for (int i = 0; i < drawOrder.size(); ++i) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ > 0f) {
                gift.draw(canvas, gift.drawX, gift.drawY, gift.drawScale, gift.drawRotate, gift.drawAlpha, gift.drawGradAlpha);
            }
        }

        canvas.restore();
    }

    private boolean isCarouselInteractive() {
        return active && !gifts.isEmpty() && expandProgress < 0.85f && collapseProgress > 0.25f && !carouselZone.isEmpty();
    }

    public boolean isInCarouselZone(float x, float y) {
        return isCarouselInteractive() && carouselZone.contains(x, y);
    }

    public boolean isInCarouselZoneOnScreen(float rawX, float rawY) {
        if (!isCarouselInteractive()) {
            return false;
        }
        getLocationOnScreen(locationOnScreen);
        return carouselZone.contains(rawX - locationOnScreen[0], rawY - locationOnScreen[1]);
    }

    public Gift getGiftUnder(float x, float y) {
        final float pad = dp(6);
        for (int i = drawOrder.size() - 1; i >= 0; --i) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible
                    && x >= gift.bounds.left - pad && x <= gift.bounds.right + pad
                    && y >= gift.bounds.top - pad && y <= gift.bounds.bottom + pad) {
                return gift;
            }
        }
        return null;
    }

    public Gift getFrontGiftUnder(float x, float y) {
        final float pad = dp(6);
        for (int i = drawOrder.size() - 1; i >= 0; --i) {
            final Gift gift = drawOrder.get(i);
            if (gift.drawVisible && gift.drawZ > 0f
                    && x >= gift.bounds.left - pad && x <= gift.bounds.right + pad
                    && y >= gift.bounds.top - pad && y <= gift.bounds.bottom + pad) {
                return gift;
            }
        }
        return null;
    }

    public boolean shouldParentInterceptTouch(MotionEvent ev) {
        if (!isCarouselInteractive() || ev == null) {
            return false;
        }
        final int action = ev.getActionMasked();
        final float x = ev.getX();
        final float y = ev.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            if (getFrontGiftUnder(x, y) != null) {
                return true;
            }
            if (isInCarouselZone(x, y)) {
                downX = lastX = x;
                downY = lastY = y;
                trackingTouch = true;
                isCarouselDragging = false;
                initVelocityTracker(ev);
            } else {
                trackingTouch = false;
            }
            return false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (trackingTouch) {
                if (velocityTracker != null) {
                    velocityTracker.addMovement(ev);
                }
                final float dx = x - downX;
                final float dy = y - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                    isCarouselDragging = true;
                    lastX = x;
                    lastY = y;
                    if (pressedGift != null) {
                        pressedGift.bounce.setPressed(false);
                        pressedGift = null;
                    }
                    final ViewParent p = getParent();
                    if (p != null) {
                        p.requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                } else if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                    trackingTouch = false;
                    recycleVelocityTracker();
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            trackingTouch = false;
            recycleVelocityTracker();
        }
        return false;
    }

    private void initVelocityTracker(MotionEvent ev) {
        if (velocityTracker != null) {
            velocityTracker.clear();
        } else {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(ev);
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private void resetTouchState() {
        if (pressedGift != null) {
            pressedGift.bounce.setPressed(false);
            pressedGift = null;
        }
        isCarouselDragging = false;
        trackingTouch = false;
        recycleVelocityTracker();
    }

    private Gift pressedGift;

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isCarouselInteractive()) return false;
        final int action = event.getActionMasked();
        final float x = event.getX();
        final float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            final Gift hit = getGiftUnder(x, y);
            if (hit == null && !isInCarouselZone(x, y)) {
                return false;
            }
            downX = lastX = x;
            downY = lastY = y;
            trackingTouch = true;
            isCarouselDragging = false;
            initVelocityTracker(event);
            pressedGift = hit;
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(true);
            }
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!trackingTouch) return false;
            if (velocityTracker != null) {
                velocityTracker.addMovement(event);
            }
            final float totalDx = x - downX;
            final float totalDy = y - downY;

            if (!isCarouselDragging) {
                if (Math.abs(totalDx) > touchSlop && Math.abs(totalDx) >= Math.abs(totalDy) * 0.9f) {
                    isCarouselDragging = true;
                    lastX = x;
                    lastY = y;
                    if (pressedGift != null) {
                        pressedGift.bounce.setPressed(false);
                        pressedGift = null;
                    }
                    final ViewParent p = getParent();
                    if (p != null) {
                        p.requestDisallowInterceptTouchEvent(true);
                    }
                } else if (Math.abs(totalDy) > touchSlop && Math.abs(totalDy) > Math.abs(totalDx) * 1.15f) {
                    resetTouchState();
                    return false;
                } else if (pressedGift != null && getGiftUnder(x, y) != pressedGift) {
                    pressedGift.bounce.setPressed(false);
                    pressedGift = null;
                }
            }

            if (isCarouselDragging) {
                final float stepDx = x - lastX;
                final float stepDy = y - lastY;
                lastX = x;
                lastY = y;

                final float denom = Math.max(dp(48), lastRadiusX);
                final float deltaAngle = (stepDx / denom) * 1.45f;
                carouselAngle += deltaAngle;
                angularVelocity = Utilities.clamp(deltaAngle * 60f, -MAX_ANGULAR_SPEED, MAX_ANGULAR_SPEED);
                if (Math.abs(stepDx) > 0.5f) {
                    idleDirection = stepDx > 0f ? 1f : -1f;
                }
                final float maxPull = dp(22);
                dragOffsetY = (float) Math.tanh((dragOffsetY + stepDy * 0.35f) / maxPull) * maxPull;
                dragOffsetYVel = 0f;
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!trackingTouch && !isCarouselDragging && pressedGift == null) {
                return false;
            }
            if (isCarouselDragging) {
                if (velocityTracker != null) {
                    velocityTracker.addMovement(event);
                    velocityTracker.computeCurrentVelocity(1000);
                    final float vx = velocityTracker.getXVelocity();
                    final float denom = Math.max(dp(48), lastRadiusX);
                    angularVelocity = Utilities.clamp((vx / denom) * 1.35f, -MAX_ANGULAR_SPEED, MAX_ANGULAR_SPEED);
                    if (Math.abs(vx) > dp(40)) {
                        idleDirection = vx > 0f ? 1f : -1f;
                    }
                }
            } else if (action == MotionEvent.ACTION_UP && pressedGift != null) {
                onGiftClick(pressedGift);
            }
            resetTouchState();
            invalidate();
            return true;
        }
        return trackingTouch || pressedGift != null;
    }

    public void onGiftClick(Gift gift) {
        Browser.openUrl(getContext(), "https://t.me/nft/" + gift.slug);
    }
}
