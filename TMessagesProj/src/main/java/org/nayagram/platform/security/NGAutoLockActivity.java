package org.nayagram.platform.security;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.nayagram.platform.ui.NGAdaptiveLayout;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings screen for Auto-lock NayaGram (Settings → NG Safety → Auto-lock).
 * Offers presets: 15m, 45m, 1h, 3h, 5h, 12h, Custom (Hours/Minutes), and Never.
 * Styled with rounded white cards and NayaGram Blue (#2D7FF9) checkmarks.
 */
public class NGAutoLockActivity extends BaseFragment {

    private static final int COLOR_NG_BLUE = 0xFF2D7FF9;
    private int cardBackgroundColor() { return Theme.getColor(Theme.key_windowBackgroundWhite); }
    private int unselectedBorderColor() { return Theme.getColor(Theme.key_divider); }
    private static final int COLOR_BORDER_SELECTED = 0xFF2D7FF9;

    private static class OptionItem {
        final String label;
        final int minutes;
        final boolean isCustom;

        OptionItem(String label, int minutes, boolean isCustom) {
            this.label = label;
            this.minutes = minutes;
            this.isCustom = isCustom;
        }
    }

    private final List<OptionItem> options = new ArrayList<>();
    private int selectedMinutes;
    private boolean isCustomSelected;
    private int customHours = 1;
    private int customMinutesVal = 30;

    private LinearLayout optionsContainer;
    private LinearLayout optionsPanel;
    private TextView optionsToggle;
    private boolean optionsExpanded;
    private final List<View> cardViews = new ArrayList<>();
    private final List<ImageView> checkViews = new ArrayList<>();
    private LinearLayout customInputsCard;
    private EditText hoursInput;
    private EditText minutesInput;

    public NGAutoLockActivity() {
        options.add(new OptionItem("5 minutes (Default)", 5, false));
        options.add(new OptionItem("15 minutes", 15, false));
        options.add(new OptionItem("30 minutes", 30, false));
        options.add(new OptionItem("1 hour", 60, false));
        options.add(new OptionItem("3 hours", 180, false));
        options.add(new OptionItem("5 hours", 300, false));
        options.add(new OptionItem("12 hours", 720, false));
        options.add(new OptionItem("Custom (Hours/Minutes picker)", -1, true));
        options.add(new OptionItem("Never", 0, false));
    }

    @Override
    public View createView(Context context) {
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("Auto-lock NayaGram");
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });

        int saved = NGSafety.getAutoLockMinutes(context);
        selectedMinutes = saved;
        isCustomSelected = isCustomPreset(saved);
        if (isCustomSelected) {
            customHours = saved / 60;
            customMinutesVal = saved % 60;
        }

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(
                NGAdaptiveLayout.createCenteredPageWrapper(context, root, 580, 18, 16, 28),
                new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        );
        fragmentView = scroll;

        TextView title = new TextView(context);
        title.setText("Auto-lock NayaGram");
        title.setTextSize(22);
        title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(0, 0, 0, AndroidUtilities.dp(4));
        root.addView(title);

        TextView description = new TextView(context);
        description.setText("Choose when auto-lock should activate after NayaGram goes to the background. NG Authenticator must be enabled for this lock to require verification.");
        description.setTextSize(13);
        description.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        description.setLineSpacing(AndroidUtilities.dp(2), 1.05f);
        description.setPadding(0, 0, 0, AndroidUtilities.dp(14));
        root.addView(description);

        optionsToggle = new TextView(context);
        optionsToggle.setTextSize(15);
        optionsToggle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        optionsToggle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        optionsToggle.setGravity(Gravity.CENTER_VERTICAL);
        optionsToggle.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(15), AndroidUtilities.dp(16), AndroidUtilities.dp(15));
        optionsToggle.setBackground(roundCard(cardBackgroundColor(), unselectedBorderColor(), 14, 1));
        optionsToggle.setText("Auto-lock duration · " + NGSafety.getAutoLockDisplayString(saved) + "   ▾");
        root.addView(optionsToggle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        optionsPanel = new LinearLayout(context);
        optionsPanel.setOrientation(LinearLayout.VERTICAL);
        // Show duration choices immediately so the settings page never appears empty.
        optionsExpanded = true;
        optionsPanel.setVisibility(View.VISIBLE);
        optionsPanel.setAlpha(1f);
        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        panelParams.topMargin = AndroidUtilities.dp(10);
        root.addView(optionsPanel, panelParams);

        optionsContainer = new LinearLayout(context);
        optionsContainer.setOrientation(LinearLayout.VERTICAL);
        optionsPanel.addView(optionsContainer);
        buildOptions(context);
        buildCustomPickerCard(context, optionsPanel);
        optionsToggle.setText("Auto-lock duration · " + NGSafety.getAutoLockDisplayString(saved) + "   ▴");
        optionsToggle.setOnClickListener(v -> toggleOptionsPanel());

        Button saveButton = new Button(context);
        saveButton.setText("Save");
        saveButton.setTextColor(Color.WHITE);
        saveButton.setTextSize(16);
        saveButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        saveButton.setAllCaps(false);
        saveButton.setBackground(roundCard(COLOR_NG_BLUE, COLOR_NG_BLUE, 14, 0));
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(50));
        btnParams.topMargin = AndroidUtilities.dp(16);
        btnParams.bottomMargin = AndroidUtilities.dp(10);
        root.addView(saveButton, btnParams);

        saveButton.setOnClickListener(v -> saveSetting(context));

        TextView footer = new TextView(context);
        footer.setText("Built with ❤️ in Bangladesh");
        footer.setTextSize(13);
        footer.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(8));
        root.addView(footer);

        return fragmentView;
    }

    private boolean isCustomPreset(int minutes) {
        if (minutes == 0 || minutes == 15 || minutes == 45 || minutes == 60 ||
            minutes == 180 || minutes == 300 || minutes == 720) {
            return false;
        }
        return true;
    }

    private void buildOptions(Context context) {
        optionsContainer.removeAllViews();
        cardViews.clear();
        checkViews.clear();

        for (int i = 0; i < options.size(); i++) {
            final OptionItem item = options.get(i);
            final int index = i;

            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));

            boolean selected = isSelected(item);
            card.setBackground(roundCard(cardBackgroundColor(), selected ? COLOR_BORDER_SELECTED : unselectedBorderColor(), 14, selected ? 2 : 1));

            TextView label = new TextView(context);
            label.setText(item.label);
            label.setTextSize(15);
            label.setTextColor(Theme.isCurrentThemeDark() ? Theme.getColor(Theme.key_windowBackgroundWhiteBlackText) : (selected ? 0xFF0284C7 : 0xFF7C3AED));
            label.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            card.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView check = new ImageView(context);
            check.setImageResource(R.drawable.check_round);
            check.setColorFilter(COLOR_NG_BLUE);
            check.setVisibility(selected ? View.VISIBLE : View.GONE);
            card.addView(check, new LinearLayout.LayoutParams(AndroidUtilities.dp(22), AndroidUtilities.dp(22)));

            cardViews.add(card);
            checkViews.add(check);

            card.setOnClickListener(v -> selectOption(index));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = AndroidUtilities.dp(8);
            optionsContainer.addView(card, lp);
        }
    }

    private void buildCustomPickerCard(Context context, LinearLayout root) {
        customInputsCard = new LinearLayout(context);
        customInputsCard.setOrientation(LinearLayout.VERTICAL);
        customInputsCard.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));
        customInputsCard.setBackground(roundCard(Theme.getColor(Theme.key_windowBackgroundWhite), Theme.getColor(Theme.key_divider), 14, 1));
        customInputsCard.setVisibility(isCustomSelected ? View.VISIBLE : View.GONE);

        TextView pickerTitle = new TextView(context);
        pickerTitle.setText("Custom Duration");
        pickerTitle.setTextSize(14);
        pickerTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        pickerTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pickerTitle.setPadding(0, 0, 0, AndroidUtilities.dp(8));
        customInputsCard.addView(pickerTitle);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        customInputsCard.addView(row);

        // Hours input
        LinearLayout hoursCol = new LinearLayout(context);
        hoursCol.setOrientation(LinearLayout.VERTICAL);
        row.addView(hoursCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView hoursLabel = new TextView(context);
        hoursLabel.setText("Hours (0–24)");
        hoursLabel.setTextSize(12);
        hoursLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        hoursCol.addView(hoursLabel);

        hoursInput = new EditText(context);
        hoursInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        hoursInput.setSingleLine(true);
        hoursInput.setText(String.valueOf(customHours));
        hoursInput.setTextSize(16);
        hoursInput.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        hoursInput.setBackground(roundCard(cardBackgroundColor(), Theme.getColor(Theme.key_divider), 8, 1));
        hoursInput.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        hoursInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        hoursCol.addView(hoursInput);

        View gap = new View(context);
        row.addView(gap, new LinearLayout.LayoutParams(AndroidUtilities.dp(12), 1));

        // Minutes input
        LinearLayout minsCol = new LinearLayout(context);
        minsCol.setOrientation(LinearLayout.VERTICAL);
        row.addView(minsCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView minsLabel = new TextView(context);
        minsLabel.setText("Minutes (0–59)");
        minsLabel.setTextSize(12);
        minsLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        minsCol.addView(minsLabel);

        minutesInput = new EditText(context);
        minutesInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        minutesInput.setSingleLine(true);
        minutesInput.setText(String.valueOf(customMinutesVal));
        minutesInput.setTextSize(16);
        minutesInput.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        minutesInput.setBackground(roundCard(cardBackgroundColor(), Theme.getColor(Theme.key_divider), 8, 1));
        minutesInput.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        minutesInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        minsCol.addView(minutesInput);

        LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pickerParams.bottomMargin = AndroidUtilities.dp(12);
        root.addView(customInputsCard, pickerParams);
    }

    private boolean isSelected(OptionItem item) {
        if (item.isCustom) return isCustomSelected;
        if (isCustomSelected) return false;
        return selectedMinutes == item.minutes;
    }

    private void selectOption(int index) {
        OptionItem chosen = options.get(index);
        isCustomSelected = chosen.isCustom;
        if (!isCustomSelected) {
            selectedMinutes = chosen.minutes;
        }

        for (int i = 0; i < options.size(); i++) {
            boolean sel = isSelected(options.get(i));
            View card = cardViews.get(i);
            ImageView check = checkViews.get(i);

            card.setBackground(roundCard(cardBackgroundColor(), sel ? COLOR_BORDER_SELECTED : unselectedBorderColor(), 14, sel ? 2 : 1));
            check.setVisibility(sel ? View.VISIBLE : View.GONE);
            if (card instanceof LinearLayout) {
                View first = ((LinearLayout) card).getChildAt(0);
                if (first instanceof TextView) {
                    ((TextView) first).setTypeface(Typeface.DEFAULT, sel ? Typeface.BOLD : Typeface.NORMAL);
                }
            }
        }

        if (customInputsCard != null) {
            customInputsCard.setVisibility(isCustomSelected ? View.VISIBLE : View.GONE);
        }
        updateOptionsToggle();
    }

    private void toggleOptionsPanel() {
        if (optionsPanel == null) return;
        if (optionsExpanded) {
            optionsExpanded = false;
            updateOptionsToggle();
            optionsPanel.animate().alpha(0f).translationY(-AndroidUtilities.dp(8)).setDuration(180).withEndAction(() -> {
                if (!optionsExpanded) optionsPanel.setVisibility(View.GONE);
            }).start();
        } else {
            optionsExpanded = true;
            updateOptionsToggle();
            optionsPanel.setVisibility(View.VISIBLE);
            optionsPanel.setTranslationY(-AndroidUtilities.dp(8));
            optionsPanel.setAlpha(0f);
            optionsPanel.animate().alpha(1f).translationY(0).setDuration(220).start();
        }
    }

    private String getSelectedDisplayTime() {
        if (isCustomSelected && hoursInput != null && minutesInput != null) {
            try {
                int minutes = Integer.parseInt(hoursInput.getText().toString().trim()) * 60
                        + Integer.parseInt(minutesInput.getText().toString().trim());
                if (minutes > 0) return NGSafety.getAutoLockDisplayString(minutes);
            } catch (NumberFormatException ignored) {
            }
        }
        return NGSafety.getAutoLockDisplayString(selectedMinutes);
    }

    private void updateOptionsToggle() {
        if (optionsToggle != null) {
            optionsToggle.setText("Auto-lock duration · " + getSelectedDisplayTime() + (optionsExpanded ? "   ▴" : "   ▾"));
        }
    }

    private void saveSetting(Context context) {
        int finalMinutes;
        if (isCustomSelected) {
            final int h;
            final int m;
            try {
                String hoursText = hoursInput == null ? "" : hoursInput.getText().toString().trim();
                String minutesText = minutesInput == null ? "" : minutesInput.getText().toString().trim();
                if (hoursText.isEmpty() || minutesText.isEmpty()) {
                    Toast.makeText(context, "Enter both hours and minutes.", Toast.LENGTH_SHORT).show();
                    return;
                }
                h = Integer.parseInt(hoursText);
                m = Integer.parseInt(minutesText);
            } catch (NumberFormatException e) {
                Toast.makeText(context, "Enter valid whole numbers for hours and minutes.", Toast.LENGTH_SHORT).show();
                return;
            }

            if (h < 0 || h > 24 || m < 0 || m > 59 || (h == 24 && m != 0)) {
                Toast.makeText(context, "Hours must be 0–24 and minutes 0–59 (24 hours maximum).", Toast.LENGTH_SHORT).show();
                return;
            }
            finalMinutes = h * 60 + m;
            if (finalMinutes <= 0) {
                Toast.makeText(context, "Enter at least 1 minute or select Never.", Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            finalMinutes = selectedMinutes;
        }

        // Do not claim success unless encrypted preferences confirm the saved value.
        if (!NGSafety.setAutoLockMinutes(context, finalMinutes)) {
            Toast.makeText(context, "Could not save auto-lock settings. Please try again.", Toast.LENGTH_LONG).show();
            return;
        }

        if (NGSafety.isEnabled(context)) {
            Toast.makeText(context, "Auto-lock duration saved: " + NGSafety.getAutoLockDisplayString(finalMinutes), Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(context, "Duration saved, but Auto-lock is inactive. Enable NG Authenticator in NG Safety to activate it.", Toast.LENGTH_LONG).show();
        }
        finishFragment();
    }

    private GradientDrawable roundCard(int fillColor, int strokeColor, int cornerDp, int strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fillColor);
        drawable.setCornerRadius(AndroidUtilities.dp(cornerDp));
        if (strokeDp > 0) {
            drawable.setStroke(AndroidUtilities.dp(strokeDp), strokeColor);
        }
        return drawable;
    }
}
