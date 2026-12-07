package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.ui.ActionBar.Theme.multAlpha;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;

public class ProfileMusicView extends View {

    private final Theme.ResourcesProvider resourcesProvider;

    private Text author, title;
    private ProfileMusicView trailingView;
    private ProfileMusicView leadingView;

    // The two pills share a centered row and the same profile/blur animation state.
    public void setTrailingView(ProfileMusicView view) {
        trailingView = view;
        view.leadingView = this;
        invalidate();
        view.invalidate();
    }

    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconBadgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint equalizerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint auroraFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gradientOverlayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();
    private final Drawable icon;

    private final RectF rect = new RectF();
    private final RectF eqBarRect = new RectF();
    private final Matrix auroraMatrix = new Matrix();
    private final Matrix rimMatrix = new Matrix();
    private LinearGradient auroraShader;
    private LinearGradient rimShader;
    private float cachedShaderWidth = -1f;

    public void getButtonBoundsOnScreen(RectF bounds) {
        int[] location = new int[2];
        getLocationOnScreen(location);
        bounds.set(rect);
        bounds.offset(location[0], location[1]);
    }

    private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();

    private final ButtonBounce bounce = new ButtonBounce(this);

    public ProfileMusicView(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;

        icon = context.getResources().getDrawable(R.drawable.files_music).mutate();
        icon.setColorFilter(new PorterDuffColorFilter(0xFF00D4FF, PorterDuff.Mode.SRC_IN));

        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        arrowPath.moveTo(0, -dpf2(3.4f));
        arrowPath.lineTo(dpf2(3.2f), 0);
        arrowPath.lineTo(0, dpf2(3.4f));

        equalizerPaint.setStyle(Paint.Style.FILL);
        iconBadgePaint.setStyle(Paint.Style.FILL);
        iconBadgePaint.setColor(0x38FFFFFF);

        setColor(null);
        setText("Author", " - Title");
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(
                MeasureSpec.getSize(widthMeasureSpec),
                MeasureSpec.EXACTLY
            ),
            MeasureSpec.makeMeasureSpec(
                dp(37),
                MeasureSpec.EXACTLY
            )
        );
    }

    protected int textColor = Color.WHITE;
    private int subtitleColor = 0xF5FFFFFF;
    protected boolean hasProfileColor;
    private float parentExpanded;
    private int buttonColor;
    private boolean hasColorById;
    private RadialGradient radialGradient;
    private float radialGradientWidth;
    private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();

    public void setColor(MessagesController.PeerColor peerColor) {
        hasProfileColor = peerColor != null;
        if (trailingView != null) trailingView.setColor(peerColor);
        invalidate();
    }

    // Same color as ProfileActionsView buttons.
    public void setButtonColor(int color, boolean hasColorById) {
        if (trailingView != null) trailingView.setButtonColor(color, hasColorById);
        if (buttonColor == color && this.hasColorById == hasColorById) return;
        buttonColor = color;
        this.hasColorById = hasColorById;
        radialGradient = null;
        backgroundPaint.setColor(color);
        checkTextColor();
    }

    private void checkTextColor() {
        // Luminous animated aurora pills pair with crisp bold white typography across all themes
        textColor = Color.WHITE;
        subtitleColor = 0xF5FFFFFF;
        icon.setColorFilter(new PorterDuffColorFilter(0xFF00D4FF, PorterDuff.Mode.SRC_IN));
        iconPaint.setColor(textColor);
        iconBadgePaint.setColor(0x38FFFFFF);
        arrowPaint.setColor(multAlpha(textColor, 0.94f));
        invalidate();
    }

    public void setParentExpanded(float expanded) {
        if (trailingView != null) trailingView.setParentExpanded(expanded);
        if (parentExpanded != expanded) {
            parentExpanded = expanded;
            checkTextColor();
            invalidate();
        }
    }

    public void setMusicDocument(TLRPC.Document document) {
        CharSequence author = getAuthor(document);
        CharSequence title = getTitle(document);
        if (TextUtils.isEmpty(author)) {
            if (TextUtils.isEmpty(title)) {
                author = getString(R.string.AudioUnknownArtist);
                title = " - " + getString(R.string.AudioUnknownTitle);
            } else {
                author = "";
            }
        } else if (!TextUtils.isEmpty(title)) {
            title = " - " + title;
        } else {
            title = "";
        }
        setText(author, title);
    }

    public static CharSequence getTitle(TLRPC.Document document) {
        if (document == null) {
            return null;
        }
        for (int a = 0; a < document.attributes.size(); a++) {
            TLRPC.DocumentAttribute attribute = document.attributes.get(a);
            if (attribute instanceof TLRPC.TL_documentAttributeAudio) {
                String title = attribute.title;
                if (title == null || title.length() == 0) {
                    title = org.telegram.messenger.FileLoader.getDocumentFileName(document);
                }
                return title;
            }
        }
        return null;
    }

    public static CharSequence getAuthor(TLRPC.Document document) {
        if (document == null) {
            return null;
        }
        for (int a = 0; a < document.attributes.size(); a++) {
            TLRPC.DocumentAttribute attribute = document.attributes.get(a);
            if (attribute instanceof TLRPC.TL_documentAttributeAudio) {
                if (!attribute.voice) {
                    return attribute.performer;
                }
            }
        }
        return null;
    }

    private static TextPaint makeBoldMusicPaint(float sizeDp) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(dp(sizeDp));
        paint.setTypeface(Typeface.create(AndroidUtilities.bold(), Typeface.BOLD));
        paint.setFakeBoldText(true);
        paint.setShadowLayer(dpf2(1.4f), 0f, dpf2(0.5f), 0x4D000000);
        return paint;
    }

    public void setText(CharSequence author, CharSequence title) {
        this.author = new Text(author, makeBoldMusicPaint(12.2f));
        this.title = new Text(title, makeBoldMusicPaint(12.2f));

        setContentDescription(getString(R.string.AccDescrProfileMusic) + " " + author + " — " + title);
    }

    public void setSideBySide(boolean sideBySide, boolean left) {
        invalidate();
    }

    /** The pill's glass, like the action buttons'; without it the pill is filled with their color. */
    @Nullable
    private BlurredBackgroundDrawable glass;
    private float glassRadius;

    /** The pill on glass, see {@link ProfileButtonsGlass#actionsFactory}. */
    public void setGlassFactory(@Nullable BlurredBackgroundDrawableViewFactory factory) {
        if (trailingView != null) trailingView.setGlassFactory(factory);
        glass = factory != null ? factory.create(this, ProfileButtonsGlass.NO_COLORS) : null;
        glassRadius = 0;
        invalidate();
    }

    private float currentHeight;

    @Override
    public void setAlpha(float alpha) {
        super.setAlpha(alpha);
        if (trailingView != null) trailingView.setAlpha(alpha);
    }

    protected boolean isOnProfilePhoto() {
        return parentExpanded >= 0.8f;
    }

    public void updatePosition(float y, float newHeight) {
        if (trailingView != null) trailingView.updatePosition(y, newHeight);
        currentHeight = newHeight;
        setTranslationY(y - dp(12));
        invalidate();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        final float alpha = Utilities.clamp01((currentHeight) / dp(21));
        if (alpha <= 0) return false;
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            bounce.setPressed(rect.contains(event.getX(), event.getY()));
        } else if (event.getAction() == MotionEvent.ACTION_MOVE && bounce.isPressed()) {
            if (!rect.contains(event.getX(), event.getY())) {
                bounce.setPressed(false);
            }
        } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
            bounce.setPressed(false);
        } else if (event.getAction() == MotionEvent.ACTION_UP) {
            if (bounce.isPressed()) {
                performClick();
            }
            bounce.setPressed(false);
        }
        return bounce.isPressed();
    }

    private void ensureAuroraShaders(float width) {
        final float span = Math.max(dp(96), width * 1.45f);
        if (auroraShader != null && Math.abs(cachedShaderWidth - span) < dp(6)) {
            return;
        }
        cachedShaderWidth = span;
        final boolean isBalance = this instanceof ProfileBalanceView;
        final int[] fillColors = isBalance
            ? new int[]{
                multAlpha(0xFF0EA5E9, 0.85f),
                multAlpha(0xFF7C3AED, 0.85f),
                multAlpha(0xFF10B981, 0.85f),
                multAlpha(0xFF00D4FF, 0.85f)
            }
            : new int[]{
                multAlpha(0xFF7C3AED, 0.86f),
                multAlpha(0xFF0284C7, 0.86f),
                multAlpha(0xFF00D4FF, 0.86f),
                multAlpha(0xFF10B981, 0.86f),
                multAlpha(0xFFEC4899, 0.86f)
            };
        auroraShader = new LinearGradient(
            0f, 0f, span, 0f,
            fillColors,
            null,
            Shader.TileMode.MIRROR
        );
        auroraFillPaint.setShader(auroraShader);

        final int[] rimColors = new int[]{
            0x8000D4FF,
            0xDCFFFFFF,
            multAlpha(0xFF7C3AED, 0.78f),
            multAlpha(0xFF10B981, 0.78f),
            0x8000D4FF
        };
        rimShader = new LinearGradient(
            0f, 0f, span, 0f,
            rimColors,
            null,
            Shader.TileMode.MIRROR
        );
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dpf2(1.2f));
        strokePaint.setShader(rimShader);
    }

    protected float getContentWidth(float maxWidth) {
        // Icon badge (18dp) + text + animated 3-bar equalizer (14dp) + chevron (9dp)
        final float fixedWidth = dp(20) + dp(18f) + dp(14f) + dp(9f);
        final float textWidth = Math.max(0, maxWidth - fixedWidth);
        this.author.ellipsize(textWidth * 0.52f);
        this.title.ellipsize(Math.max(0, textWidth - this.author.getWidth()));
        return dp(18f) + this.author.getWidth() + this.title.getWidth() + dp(14f) + dp(9f);
    }

    protected void drawContent(Canvas canvas, float alpha) {
        final float cy = getHeight() / 2f;
        final float t = SystemClock.elapsedRealtime() * 0.0055f;

        // Luminous circular icon badge + bright cyan music note
        final float badgeR = dpf2(7.5f);
        iconBadgePaint.setColor(multAlpha(0x38FFFFFF, alpha));
        canvas.drawCircle(badgeR, cy, badgeR, iconBadgePaint);

        final int iconSz = dp(10.5f);
        icon.setBounds(
            (int) (badgeR - iconSz / 2f),
            (int) (cy - iconSz / 2f),
            (int) (badgeR + iconSz / 2f),
            (int) (cy + iconSz / 2f)
        );
        icon.setAlpha((int) (255 * alpha));
        icon.draw(canvas);

        canvas.translate(dp(18f), 0);
        this.author.draw(canvas, 0, cy, textColor, alpha);
        canvas.translate(this.author.getWidth(), 0);
        this.title.draw(canvas, 0, cy, subtitleColor, 0.96f * alpha);
        canvas.translate(this.title.getWidth() + dp(5f), 0);

        // Smoothly animated 3-bar colorful music equalizer
        final int[] eqColors = {0xFF00D4FF, 0xFFFFFFFF, 0xFF10B981};
        final float barW = dpf2(2.0f);
        final float barGap = dpf2(1.6f);
        for (int i = 0; i < 3; i++) {
            final float wave = 0.5f + 0.5f * (float) Math.sin(t + i * 1.45f);
            final float barH = dpf2(3.6f) + dpf2(6.4f) * wave;
            final float bx = i * (barW + barGap);
            eqBarRect.set(bx, cy - barH / 2f, bx + barW, cy + barH / 2f);
            equalizerPaint.setColor(multAlpha(eqColors[i], 0.96f * alpha));
            canvas.drawRoundRect(eqBarRect, barW / 2f, barW / 2f, equalizerPaint);
        }

        canvas.translate(dp(13.5f), cy);
        arrowPaint.setStrokeWidth(dpf2(1.45f));
        arrowPaint.setColor(multAlpha(textColor, 0.94f * alpha));
        canvas.drawPath(arrowPath, arrowPaint);
    }

    private boolean hasVisibleCompanion() {
        ProfileMusicView companion = trailingView != null ? trailingView : leadingView;
        return companion != null && companion.getVisibility() == VISIBLE;
    }

    private float getPillWidth(float maxWidth) {
        return dp(20) + getContentWidth(maxWidth);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (this.author == null || this.title == null) return;

        final float alpha = Utilities.clamp01((currentHeight) / dp(21));
        final float scale = bounce.getScale(0.025f);
        if (alpha <= 0) {
            if (glass != null) {
                glass.setAlpha(0);
            }
            return;
        }

        final int padding = dp(12);
        final int maxWidth = getWidth() - padding * 2;

        float containerWidth;
        float left;
        if (hasVisibleCompanion()) {
            ProfileMusicView leading = leadingView != null ? leadingView : this;
            ProfileMusicView trailing = trailingView != null ? trailingView : this;
            // Reserve the balance first so long song titles cannot push it offscreen.
            float trailingWidth = trailing.getPillWidth(maxWidth / 2f);
            float leadingWidth = leading.getPillWidth(Math.max(0, maxWidth - trailingWidth - dp(8)));
            left = (getWidth() - leadingWidth - dp(8) - trailingWidth) / 2f;
            containerWidth = leadingView != null ? trailingWidth : leadingWidth;
            if (leadingView != null) left += leadingWidth + dp(8);
        } else {
            containerWidth = getPillWidth(maxWidth);
            left = (getWidth() - containerWidth) / 2f;
        }

        final float pillH = dp(24) * alpha;
        final float pillTop = (getHeight() - pillH) / 2f;
        rect.set(left, pillTop, left + containerWidth, pillTop + pillH);
        final float radius = rect.height() / 2f;

        canvas.save();
        canvas.scale(scale, scale, rect.centerX(), getHeight() / 2f);

        if (glass != null) {
            if (glassRadius != radius) {
                glassRadius = radius;
                glass.setRadius(radius);
            }
            glass.setBounds((int) rect.left, (int) rect.top, (int) Math.ceil(rect.right), (int) Math.ceil(rect.bottom));
            glass.setAlpha((int) (0xFF * alpha));
            glass.draw(canvas);
        } else {
            final float bgAlpha = hasColorById ? 0.14f : 0.65f;
            backgroundPaint.setShadowLayer(0, 0, 0, 0);
            int wasAlpha = backgroundPaint.getAlpha();
            backgroundPaint.setAlpha((int) (wasAlpha * alpha * bgAlpha));
            canvas.drawRoundRect(rect, radius, radius, backgroundPaint);
            backgroundPaint.setAlpha(wasAlpha);
            if (hasColorById && buttonColor != 0) {
                if (radialGradient == null || radialGradientWidth != rect.width()) {
                    radialGradientWidth = rect.width();
                    radialGradient = new RadialGradient(
                        rect.width() / 2f, dp(24) / 2f, rect.width() * 0.65f,
                        Theme.multAlpha(buttonColor, 0.72f), buttonColor,
                        Shader.TileMode.CLAMP
                    );
                    shaderPaint.setShader(radialGradient);
                }
                matrix.setTranslate(rect.left, rect.top);
                radialGradient.setLocalMatrix(matrix);
                shaderPaint.setAlpha((int) (0xFF * alpha));
                canvas.drawRoundRect(rect, radius, radius, shaderPaint);
            }
        }

        // Luminous smoothly animated colorful aurora glass fill (never dark!)
        ensureAuroraShaders(rect.width());
        final long nowMs = SystemClock.elapsedRealtime();
        final float span = Math.max(dp(96), cachedShaderWidth);
        final float phaseShift = ((nowMs % 5200L) / 5200f) * (span * 2f);
        auroraMatrix.setTranslate(rect.left - phaseShift, rect.top);
        auroraShader.setLocalMatrix(auroraMatrix);
        auroraFillPaint.setAlpha((int) (0xFF * alpha));
        canvas.drawRoundRect(rect, radius, radius, auroraFillPaint);

        // Pearlescent top-glass glossy highlight
        gradientOverlayPaint.setShader(new LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            new int[]{multAlpha(0x46FFFFFF, alpha), multAlpha(0x00FFFFFF, alpha)},
            null,
            Shader.TileMode.CLAMP
        ));
        canvas.drawRoundRect(rect, radius, radius, gradientOverlayPaint);

        // Animated shimmering iridescent glass rim stroke
        final float rimShift = ((nowMs % 4200L) / 4200f) * (span * 2f);
        rimMatrix.setTranslate(rect.left + rimShift, rect.top);
        rimShader.setLocalMatrix(rimMatrix);
        strokePaint.setAlpha((int) (0xFF * alpha));
        canvas.drawRoundRect(rect, radius, radius, strokePaint);

        clipPath.rewind();
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(clipPath);
        canvas.translate(rect.left + dp(10), 0);
        drawContent(canvas, alpha);

        canvas.restore();
        canvas.restore();

        // Keep the colorful aurora gradient & music equalizer smoothly animated while visible
        if (alpha > 0.02f && getVisibility() == VISIBLE && isAttachedToWindow()) {
            postInvalidateOnAnimation();
        }
    }
}
