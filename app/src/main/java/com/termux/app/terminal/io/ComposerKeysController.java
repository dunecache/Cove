package com.termux.app.terminal.io;

import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.SpecialButton;

/**
 * Quiet Terminal keys row, ported from `terminal (2).html`: fixed 8x2
 * always-visible row where every key shows an up variant (small, on top)
 * and a down variant (small, below) around its base label.
 *
 * Tap = base key. Hold (~280ms) or slide >18dp up/down opens the single
 * `#pop` popup above the key (up / base / down rows, leaf-selected);
 * release on a variant performs it, release back on the centre (or a
 * sideways cancel in the prototype's model) does nothing, and a tap that
 * never opened the popup fires the base key. There is no separate
 * composer input: base and variant keys always dispatch to the terminal
 * session through the existing extra-keys handling.
 *
 * Variants follow the prototype's `perform()`: `^X` is Ctrl+X, `new`
 * creates a session, `theme` toggles night mode, anything else is
 * inserted/dispatched literally. Every variant perform clears any
 * active ctrl/alt/shift latch, as does a base tap.
 */
public class ComposerKeysController {

    private enum KeyType {SPECIAL, PRINTABLE, LATCH_CTRL, LATCH_ALT, LATCH_SHIFT, MENU}

    private static class KeyDef {
        final String mLabel;
        final KeyType mType;
        final String mDispatchKey;
        final String mUpVariant;
        final String mDownVariant;

        KeyDef(String label, KeyType type, String dispatchKey, String upVariant, String downVariant) {
            mLabel = label;
            mType = type;
            mDispatchKey = dispatchKey;
            mUpVariant = upVariant;
            mDownVariant = downVariant;
        }
    }

    // Order and variants mirror the prototype's keys markup + MORE map.
    private static final KeyDef[][] ROWS = new KeyDef[][]{
        {
            new KeyDef("esc", KeyType.SPECIAL, "ESC", "~", "`"),
            new KeyDef("/", KeyType.PRINTABLE, null, "|", "\\"),
            new KeyDef("-", KeyType.PRINTABLE, null, "_", "="),
            new KeyDef("home", KeyType.SPECIAL, "HOME", "\"", "'"),
            new KeyDef("↑", KeyType.SPECIAL, "UP", "^R", "!!"),
            new KeyDef("end", KeyType.SPECIAL, "END", "&", ";"),
            new KeyDef("pgup", KeyType.SPECIAL, "PGUP", ">", "<"),
            new KeyDef("≡", KeyType.MENU, null, "new", "theme"),
        },
        {
            new KeyDef("tab", KeyType.SPECIAL, "TAB", "*", "!"),
            new KeyDef("ctrl", KeyType.LATCH_CTRL, null, "^C", "^L"),
            new KeyDef("alt", KeyType.LATCH_ALT, null, "$", "#"),
            new KeyDef("shift", KeyType.LATCH_SHIFT, null, "(", ")"),
            new KeyDef("←", KeyType.SPECIAL, "LEFT", "{", "}"),
            new KeyDef("↓", KeyType.SPECIAL, "DOWN", "[", "]"),
            new KeyDef("→", KeyType.SPECIAL, "RIGHT", "&&", "~/"),
            new KeyDef("pgdn", KeyType.SPECIAL, "PGDN", "..", "./"),
        }
    };

    private static final long FAN_HOLD_MS = 280;
    private static final int FAN_SLIDE_DP = 18;

    private final TermuxActivity mActivity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private boolean mCtrlLatched;
    private boolean mAltLatched;
    private boolean mShiftLatched;

    private Button mCtrlButton;
    private Button mAltButton;
    private Button mShiftButton;

    // Flick-fan / #pop state (single active touch at a time).
    private PopupWindow mPopPopup;
    private TextView[] mPopRows;
    private KeyDef mFanDef;
    private Button mFanButton;
    private boolean mFanOpen;
    private int mFanChoice = 1; // 0 = up, 1 = centre/base, 2 = down (popup row indexes)
    private float mFanStartY;
    private int mFanPointerId = -1;
    private boolean mFanTouchActive;

    private final Runnable mShowPopRunnable = () -> {
        if (mFanTouchActive && mFanButton != null && mFanDef != null)
            showPop();
    };

    public ComposerKeysController(TermuxActivity activity) {
        mActivity = activity;

        LinearLayout row1 = activity.findViewById(R.id.composer_keys_row);
        LinearLayout row2 = activity.findViewById(R.id.composer_keys_row_2);
        if (row1 == null || row2 == null) return;

        populateRow(row1, ROWS[0]);
        populateRow(row2, ROWS[1]);
    }

    private void populateRow(LinearLayout row, KeyDef[] defs) {
        float density = row.getResources().getDisplayMetrics().density;
        int marginEnd = Math.round(2 * density);

        for (int i = 0; i < defs.length; i++) {
            KeyDef def = defs[i];
            Button button = createKeyButton(def);

            if (def.mType == KeyType.LATCH_CTRL) mCtrlButton = button;
            else if (def.mType == KeyType.LATCH_ALT) mAltButton = button;
            else if (def.mType == KeyType.LATCH_SHIFT) mShiftButton = button;

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i < defs.length - 1) params.setMargins(0, 0, marginEnd, 0);
            row.addView(button, params);
        }
    }

    private Button createKeyButton(KeyDef def) {
        Button button = new Button(mActivity);
        button.setTag(def);
        button.setText(buildKeyLabel(def, false));
        button.setContentDescription(buildDescription(def));
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.qt_keys_background_selector);
        button.setTextColor(ContextCompat.getColor(mActivity, R.color.qt_mute));
        button.setTypeface(ResourcesCompat.getFont(mActivity, R.font.qt_jetbrains_mono));
        button.setTextSize(11.5f);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setLineSpacingMultiplier(1.15f);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setFocusable(false);

        // Every key carries variants, so every key gets the flick-fan touch
        // handling (it subsumes the old auto-repeat/menu-long-press keys).
        // The touch listener consumes real touches, so this click handler
        // only fires for accessibility / hardware-keyboard activation.
        button.setOnClickListener(v -> performKeyAction(def));
        button.setOnTouchListener((v, event) -> onFanTouch(def, button, event));
        return button;
    }

    private String buildDescription(KeyDef def) {
        String base = def.mType == KeyType.MENU
            ? mActivity.getString(R.string.action_open_sessions) : def.mLabel;
        return base + ", hold and slide up for " + def.mUpVariant
            + ", down for " + def.mDownVariant;
    }

    /** Three-line label from the prototype: small up, base, small down. */
    private CharSequence buildKeyLabel(KeyDef def, boolean latched) {
        SpannableStringBuilder label = new SpannableStringBuilder(
            def.mUpVariant + "\n" + def.mLabel + "\n" + def.mDownVariant);

        int upEnd = def.mUpVariant.length();
        int baseStart = upEnd + 1;
        int baseEnd = baseStart + def.mLabel.length();
        int downStart = baseEnd + 1;

        int baseColor = ContextCompat.getColor(mActivity,
            latched ? R.color.qt_on_leaf : R.color.qt_mute);
        int smallColor = withAlpha(baseColor, latched ? 0.8f : 0.55f);

        label.setSpan(new RelativeSizeSpan(0.78f), 0, upEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new RelativeSizeSpan(0.78f), downStart, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new ForegroundColorSpan(smallColor), 0, upEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new ForegroundColorSpan(smallColor), downStart, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new ForegroundColorSpan(baseColor), baseStart, baseEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (latched)
            // Non-colour cue so the latched state does not rely on colour alone.
            label.setSpan(new UnderlineSpan(), baseStart, baseEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private static int withAlpha(int color, float alpha) {
        int a = Math.round(alpha * 255);
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private int dp(float value) {
        return Math.round(value * mActivity.getResources().getDisplayMetrics().density);
    }

    // ---- key actions -------------------------------------------------

    /** Base-key tap (prototype `tap()` minus the input-insertion paths). */
    private void performKeyAction(KeyDef def) {
        switch (def.mType) {
            case LATCH_CTRL:
                mCtrlLatched = !mCtrlLatched;
                updateLatchButton(mCtrlButton, mCtrlLatched);
                return;
            case LATCH_ALT:
                mAltLatched = !mAltLatched;
                updateLatchButton(mAltButton, mAltLatched);
                return;
            case LATCH_SHIFT:
                mShiftLatched = !mShiftLatched;
                updateLatchButton(mShiftButton, mShiftLatched);
                return;
            case MENU:
                mActivity.getDrawer().openDrawer(Gravity.LEFT);
                return;
            case PRINTABLE:
                handlePrintable(def.mLabel.charAt(0));
                return;
            case SPECIAL:
            default:
                dispatchKey(def.mDispatchKey, consumeLatch());
        }
    }

    /** Prototype `perform(x)`: ^X = Ctrl+X, new/theme actions, else literal. Always unlatches. */
    private void performVariant(String variant) {
        if (variant.length() == 2 && variant.charAt(0) == '^') {
            dispatchKey(String.valueOf(Character.toLowerCase(variant.charAt(1))),
                true, false, false);
        } else if ("new".equals(variant)) {
            mActivity.getTermuxTerminalSessionClient().addNewSession(false, null);
        } else if ("theme".equals(variant)) {
            mActivity.toggleNightMode();
        } else {
            dispatchKey(variant, false, false, false);
        }
        consumeLatch();
    }

    private void handlePrintable(char c) {
        if (mCtrlLatched || mAltLatched) {
            dispatchKey(String.valueOf(c), consumeLatch());
            return;
        }
        if (mShiftLatched) {
            consumeLatch();
            dispatchKey(String.valueOf(applyShiftTransform(c)), false, false, false);
            return;
        }
        dispatchKey(String.valueOf(c), false, false, false);
    }

    /** Prototype shift transform for symbol keys, uppercase fallback for letters. */
    public char applyShiftTransform(char c) {
        if (c == '/') return '|';
        if (c == '-') return '_';
        return Character.toUpperCase(c);
    }

    public boolean hasLatch() {
        return mCtrlLatched || mAltLatched || mShiftLatched;
    }

    /** Returns {ctrl, alt, shift} latch state and clears it, restyling latch buttons. */
    public boolean[] consumeLatch() {
        boolean[] latch = new boolean[]{mCtrlLatched, mAltLatched, mShiftLatched};
        if (hasLatch()) {
            mCtrlLatched = false;
            mAltLatched = false;
            mShiftLatched = false;
            updateLatchButton(mCtrlButton, false);
            updateLatchButton(mAltButton, false);
            updateLatchButton(mShiftButton, false);
        }
        return latch;
    }

    /**
     * Read a special-button latch for virtual-key handling in the terminal
     * view client. If {@code autoSetInactive} is true, an active latch is
     * cleared (one-shot), matching the old extra-keys read semantics.
     */
    public boolean readSpecialButton(SpecialButton specialButton, boolean autoSetInactive) {
        // SpecialButton is a class with singleton instances, not an enum.
        if (specialButton == SpecialButton.CTRL) {
            boolean active = mCtrlLatched;
            if (active && autoSetInactive) {
                mCtrlLatched = false;
                updateLatchButton(mCtrlButton, false);
            }
            return active;
        }
        if (specialButton == SpecialButton.ALT) {
            boolean active = mAltLatched;
            if (active && autoSetInactive) {
                mAltLatched = false;
                updateLatchButton(mAltButton, false);
            }
            return active;
        }
        if (specialButton == SpecialButton.SHIFT) {
            boolean active = mShiftLatched;
            if (active && autoSetInactive) {
                mShiftLatched = false;
                updateLatchButton(mShiftButton, false);
            }
            return active;
        }
        return false;
    }

    public void dispatchKey(String key, boolean ctrlDown, boolean altDown, boolean shiftDown) {
        if (mActivity.getTermuxTerminalExtraKeys() == null) return;
        mActivity.getTermuxTerminalExtraKeys()
            .onTerminalExtraKeyButtonClick(null, key, ctrlDown, altDown, shiftDown, false);
    }

    public void dispatchKey(String key, boolean[] latch) {
        dispatchKey(key, latch != null && latch.length > 0 && latch[0],
            latch != null && latch.length > 1 && latch[1],
            latch != null && latch.length > 2 && latch[2]);
    }

    private void updateLatchButton(Button button, boolean active) {
        if (button == null) return;
        button.setBackgroundResource(active
            ? R.drawable.qt_keys_background_active : R.drawable.qt_keys_background_selector);
        KeyDef def = button.getTag() instanceof KeyDef ? (KeyDef) button.getTag() : null;
        if (def != null) button.setText(buildKeyLabel(def, active));
        else button.setTextColor(ContextCompat.getColor(mActivity,
            active ? R.color.qt_on_leaf : R.color.qt_mute));
        button.invalidate();
    }

    private void restoreButtonBackground(KeyDef def, Button button) {
        if (button == null) return;
        boolean latched = def != null
            && ((def.mType == KeyType.LATCH_CTRL && mCtrlLatched)
            || (def.mType == KeyType.LATCH_ALT && mAltLatched)
            || (def.mType == KeyType.LATCH_SHIFT && mShiftLatched));
        button.setBackgroundResource(latched
            ? R.drawable.qt_keys_background_active : R.drawable.qt_keys_background_selector);
    }

    // ---- flick fan / #pop ---------------------------------------------

    private boolean onFanTouch(KeyDef def, Button button, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mFanTouchActive) return true;
                mHandler.removeCallbacks(mShowPopRunnable);
                mFanDef = def;
                mFanButton = button;
                mFanTouchActive = true;
                mFanPointerId = event.getPointerId(0);
                mFanStartY = event.getRawY();
                mFanOpen = false;
                mFanChoice = 1;
                button.setBackgroundResource(R.drawable.qt_keys_background_pressed);
                mHandler.postDelayed(mShowPopRunnable, FAN_HOLD_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!mFanTouchActive) return true;
                float dy = event.getRawY() - mFanStartY;
                int threshold = dp(FAN_SLIDE_DP);
                int choice = dy < -threshold ? 0 : dy > threshold ? 2 : 1;
                if (choice != mFanChoice) {
                    mFanChoice = choice;
                    if (choice != 1) showPop();
                }
                if (mFanOpen) updatePopSelection();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (!mFanTouchActive ||
                    event.getPointerId(event.getActionIndex()) != mFanPointerId)
                    return true;
                finishFanTouch(def, button, false);
                return true;
            case MotionEvent.ACTION_CANCEL:
            default:
                if (mFanTouchActive) finishFanTouch(def, button, true);
                return true;
        }
    }

    private void finishFanTouch(KeyDef def, Button button, boolean systemCancel) {
        mHandler.removeCallbacks(mShowPopRunnable);
        boolean wasOpen = mFanOpen;
        int choice = mFanChoice;
        restoreButtonBackground(def, button);
        mFanTouchActive = false;
        mFanPointerId = -1;
        dismissPop();
        mFanDef = null;
        mFanButton = null;
        if (systemCancel) return;

        if (choice == 0) performVariant(def.mUpVariant);
        else if (choice == 2) performVariant(def.mDownVariant);
        else if (!wasOpen) performKeyAction(def);
        // Opened and released back on the centre: prototype does nothing.
    }

    private void showPop() {
        if (mFanOpen || mFanButton == null || mFanDef == null) return;
        ensurePop();

        mPopRows[0].setText(mFanDef.mUpVariant);
        mPopRows[1].setText(mFanDef.mLabel);
        mPopRows[2].setText(mFanDef.mDownVariant);

        View root = mPopPopup.getContentView();
        int widthPx = dp(52);
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int popupHeight = root.getMeasuredHeight();

        View decor = mActivity.getWindow().getDecorView();
        int[] buttonLoc = new int[2];
        mFanButton.getLocationOnScreen(buttonLoc);
        int[] decorLoc = new int[2];
        decor.getLocationOnScreen(decorLoc);

        int minX = dp(4);
        int maxX = Math.max(minX, decor.getWidth() - dp(4) - widthPx);
        int x = Math.round(buttonLoc[0] + mFanButton.getWidth() / 2f - widthPx / 2f) - decorLoc[0];
        x = Math.max(minX, Math.min(maxX, x));
        int y = buttonLoc[1] - decorLoc[1] - popupHeight - dp(8);
        y = Math.max(dp(4), y);

        if (mPopPopup.isShowing()) {
            mPopPopup.update(x, y, widthPx, popupHeight);
        } else {
            mPopPopup.setWidth(widthPx);
            mPopPopup.setHeight(popupHeight);
            mPopPopup.showAtLocation(decor, Gravity.NO_GRAVITY, x, y);
        }

        mFanOpen = true;
        updatePopSelection();
        mFanButton.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void ensurePop() {
        if (mPopPopup != null) return;

        LinearLayout root = new LinearLayout(mActivity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.setBackgroundResource(R.drawable.qt_keys_pop_background);

        mPopRows = new TextView[3];
        for (int i = 0; i < mPopRows.length; i++) {
            TextView row = new TextView(mActivity);
            row.setGravity(Gravity.CENTER);
            row.setSingleLine(true);
            row.setTextSize(14f);
            row.setTypeface(ResourcesCompat.getFont(mActivity, R.font.qt_jetbrains_mono));
            row.setTextColor(ContextCompat.getColor(mActivity, R.color.qt_ink));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
            params.gravity = Gravity.CENTER_HORIZONTAL;
            row.setLayoutParams(params);
            mPopRows[i] = row;
            root.addView(row);
        }

        mPopPopup = new PopupWindow(root, dp(52),
            LinearLayout.LayoutParams.WRAP_CONTENT, false);
        mPopPopup.setBackgroundDrawable(new ColorDrawable(0));
        mPopPopup.setTouchable(false);
        mPopPopup.setOutsideTouchable(false);
        mPopPopup.setElevation(dp(6));
    }

    private void updatePopSelection() {
        if (mPopRows == null) return;
        int ink = ContextCompat.getColor(mActivity, R.color.qt_ink);
        int bg = ContextCompat.getColor(mActivity, R.color.qt_bg);
        for (int i = 0; i < mPopRows.length; i++) {
            boolean selected = mFanOpen && i == mFanChoice;
            mPopRows[i].setBackgroundResource(selected
                ? R.drawable.qt_keys_pop_row_background : 0);
            mPopRows[i].setTextColor(selected ? bg : ink);
        }
    }

    private void dismissPop() {
        if (mPopPopup != null && mPopPopup.isShowing())
            mPopPopup.dismiss();
        mFanOpen = false;
        mFanChoice = 1;
    }

    // ---- lifecycle -----------------------------------------------------

    public boolean isPopOpen() {
        return mFanOpen;
    }

    /** Cancel any pending fan and dismiss the popup. Safe to call anytime. */
    public void cancelActiveTouches() {
        mHandler.removeCallbacks(mShowPopRunnable);
        if (mFanButton != null) restoreButtonBackground(mFanDef, mFanButton);
        dismissPop();
        mFanDef = null;
        mFanButton = null;
        mFanTouchActive = false;
        mFanPointerId = -1;
    }
}
