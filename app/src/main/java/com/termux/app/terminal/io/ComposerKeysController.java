package com.termux.app.terminal.io;

import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.SpecialButton;

/**
 * Quiet Terminal keys row: fixed 8x2 always-visible row from the
 * terminal prototype, with a hold-and-slide flick fan on the symbol
 * keys that carry variants, auto-repeat on held navigation keys, and
 * tap/hold actions on the sessions key. Named keys dispatch through
 * the existing extra-keys handling; printable keys insert into the
 * composer when it is focused and otherwise go to the session.
 * Ctrl/Alt/Shift latch for the next key, flick, or composer send.
 */
public class ComposerKeysController {

    private enum KeyType {SPECIAL, PRINTABLE, LATCH_CTRL, LATCH_ALT, LATCH_SHIFT, MENU}

    private static class KeyDef {
        final String mLabel;
        final KeyType mType;
        final String mDispatchKey;
        final char mUpVariant;
        final char mDownVariant;
        final boolean mRepeat;

        KeyDef(String label, KeyType type, String dispatchKey) {
            this(label, type, dispatchKey, (char) 0, (char) 0, false);
        }

        KeyDef(String label, KeyType type, String dispatchKey, char upVariant, char downVariant) {
            this(label, type, dispatchKey, upVariant, downVariant, false);
        }

        KeyDef(String label, KeyType type, String dispatchKey, boolean repeat) {
            this(label, type, dispatchKey, (char) 0, (char) 0, repeat);
        }

        private KeyDef(String label, KeyType type, String dispatchKey,
                       char upVariant, char downVariant, boolean repeat) {
            mLabel = label;
            mType = type;
            mDispatchKey = dispatchKey;
            mUpVariant = upVariant;
            mDownVariant = downVariant;
            mRepeat = repeat;
        }

        boolean hasVariants() {
            return mUpVariant != 0 || mDownVariant != 0;
        }
    }

    private static final KeyDef[][] ROWS = new KeyDef[][]{
        {
            new KeyDef("esc", KeyType.SPECIAL, "ESC", '`', '~'),
            new KeyDef("/", KeyType.PRINTABLE, null, '|', '\\'),
            new KeyDef("-", KeyType.PRINTABLE, null, '^', '_'),
            new KeyDef("home", KeyType.SPECIAL, "HOME"),
            new KeyDef("end", KeyType.SPECIAL, "END"),
            new KeyDef("↑", KeyType.SPECIAL, "UP", true),
            new KeyDef("pgup", KeyType.SPECIAL, "PGUP", true),
            new KeyDef("≡", KeyType.MENU, null),
        },
        {
            new KeyDef("tab", KeyType.SPECIAL, "TAB"),
            new KeyDef("ctrl", KeyType.LATCH_CTRL, null),
            new KeyDef("alt", KeyType.LATCH_ALT, null),
            new KeyDef("shift", KeyType.LATCH_SHIFT, null),
            new KeyDef("←", KeyType.SPECIAL, "LEFT", true),
            new KeyDef("↓", KeyType.SPECIAL, "DOWN", true),
            new KeyDef("→", KeyType.SPECIAL, "RIGHT", true),
            new KeyDef("pgdn", KeyType.SPECIAL, "PGDN", true),
        }
    };

    private static final long FAN_HOLD_MS = 300;
    private static final long REPEAT_INITIAL_MS = 300;
    private static final long REPEAT_MS = 80;

    private final TermuxActivity mActivity;
    private final EditText mComposerInput;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private boolean mCtrlLatched;
    private boolean mAltLatched;
    private boolean mShiftLatched;

    private Button mCtrlButton;
    private Button mAltButton;
    private Button mShiftButton;

    // Flick-fan state (single active touch at a time).
    private PopupWindow mFanPopup;
    private TextView mTopGhost;
    private TextView mBottomGhost;
    private KeyDef mFanDef;
    private Button mFanButton;
    private boolean mFanOpen;
    private boolean mFanPersistent;
    private boolean mFanCancelled;
    private boolean mFanPendingCancelled;
    private int mFanSelection; // 1 = up, -1 = down, 0 = centre/base
    private float mAnchorCenterX;
    private float mAnchorCenterY;
    private int mFanGhostWidthPx;
    private int mFanPointerId = -1;
    private boolean mFanTouchActive;

    private final Runnable mPendingFanRunnable = () -> {
        if (mFanButton != null && mFanDef != null && !mFanPendingCancelled)
            openFan(mFanButton, mFanDef);
    };

    // Auto-repeat state.
    private KeyDef mRepeatDef;
    private Button mRepeatButton;
    private boolean mRepeatFired;
    private int mRepeatPointerId = -1;
    private final Runnable mRepeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (mRepeatDef == null) return;
            dispatchKey(mRepeatDef.mDispatchKey, consumeLatch());
            mRepeatFired = true;
            mHandler.postDelayed(this, REPEAT_MS);
        }
    };

    public ComposerKeysController(TermuxActivity activity, EditText composerInput) {
        mActivity = activity;
        mComposerInput = composerInput;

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
        button.setText(def.mLabel);
        button.setContentDescription(def.mType == KeyType.MENU ?
            mActivity.getString(R.string.action_open_sessions) : def.mLabel);
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.qt_keys_background_selector);
        button.setTextColor(ContextCompat.getColor(mActivity, R.color.qt_mute));
        button.setTypeface(ResourcesCompat.getFont(mActivity, R.font.qt_jetbrains_mono));
        button.setTextSize(11.5f);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setFocusable(false);

        if (def.hasVariants()) {
            android.graphics.drawable.Drawable indicator =
                ContextCompat.getDrawable(mActivity, R.drawable.qt_variant_indicator);
            if (indicator != null) {
                button.setCompoundDrawablesRelative(null, null, indicator, null);
                button.setCompoundDrawablePadding(Math.round(2 * button.getResources()
                    .getDisplayMetrics().density));
            }
            // Click fallback for accessibility (TalkBack/switch/D-pad activation);
            // the touch listener consumes real touches so this never double-fires.
            button.setOnClickListener(v -> performKeyAction(def, null));
            button.setOnTouchListener((v, event) -> onFanTouch(def, button, event));
        } else if (def.mRepeat) {
            button.setOnClickListener(v -> performKeyAction(def, null));
            button.setOnTouchListener((v, event) -> onRepeatTouch(def, button, event));
        } else if (def.mType == KeyType.MENU) {
            button.setOnClickListener(v -> mActivity.getDrawer().openDrawer(Gravity.LEFT));
            button.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                mActivity.getTermuxTerminalSessionActivityClient().addNewSession(false, null);
                return true;
            });
        } else {
            button.setOnClickListener(v -> performKeyAction(def, null));
        }
        return button;
    }

    private int dp(float value) {
        return Math.round(value * mActivity.getResources().getDisplayMetrics().density);
    }

    // ---- key actions -------------------------------------------------

    private void performKeyAction(KeyDef def, Character variant) {
        if (variant != null) {
            handlePrintable(variant.charValue());
            return;
        }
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

    private void handlePrintable(char c) {
        if (mCtrlLatched || mAltLatched) {
            dispatchKey(String.valueOf(c), consumeLatch());
            return;
        }
        if (mShiftLatched) {
            consumeLatch();
            insertOrDispatch(applyShiftTransform(c));
            return;
        }
        insertOrDispatch(c);
    }

    private void insertOrDispatch(char c) {
        if (mComposerInput != null && mComposerInput.hasFocus()) {
            int start = Math.max(0, mComposerInput.getSelectionStart());
            int end = Math.max(start, mComposerInput.getSelectionEnd());
            mComposerInput.getText().replace(start, end, String.valueOf(c));
        } else {
            dispatchKey(String.valueOf(c), false, false, false);
        }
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
        button.setBackgroundResource(active ?
            R.drawable.qt_keys_background_active : R.drawable.qt_keys_background_selector);
        button.setTextColor(ContextCompat.getColor(mActivity,
            active ? R.color.qt_on_leaf : R.color.qt_mute));
        // Non-colour cue so the latched state does not rely on colour alone.
        button.getPaint().setUnderlineText(active);
        button.invalidate();
    }

    // ---- flick fan ---------------------------------------------------

    private boolean onFanTouch(KeyDef def, Button button, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mFanTouchActive) return true;
                if (mFanOpen && mFanPersistent) {
                    // Tapping the anchor again closes a persistent fan.
                    cancelActiveTouches();
                    return true;
                }
                mHandler.removeCallbacks(mPendingFanRunnable);
                mFanDef = def;
                mFanButton = button;
                mFanTouchActive = true;
                mFanPointerId = event.getPointerId(0);
                int[] downLoc = new int[2];
                button.getLocationOnScreen(downLoc);
                mAnchorCenterX = downLoc[0] + button.getWidth() / 2f;
                mAnchorCenterY = downLoc[1] + button.getHeight() / 2f;
                mFanOpen = false;
                mFanSelection = 0;
                mFanCancelled = false;
                mFanPendingCancelled = false;
                button.setBackgroundResource(R.drawable.qt_keys_background_pressed);
                mHandler.postDelayed(mPendingFanRunnable, FAN_HOLD_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!mFanTouchActive) return true;
                if (!mFanOpen) {
                    if (Math.abs(event.getRawY() - mAnchorCenterY) > dp(48) ||
                        Math.abs(event.getRawX() - mAnchorCenterX) > dp(48)) {
                        mFanPendingCancelled = true;
                        mHandler.removeCallbacks(mPendingFanRunnable);
                    }
                    return true;
                }
                if (mFanPersistent) return true;
                if (Math.abs(event.getRawX() - mAnchorCenterX) > dp(72)) {
                    mFanCancelled = true;
                    updateFanSelection(0);
                    return true;
                }
                mFanCancelled = false;
                float dy = event.getRawY() - mAnchorCenterY;
                int threshold = dp(28);
                updateFanSelection(dy < -threshold ? 1 : dy > threshold ? -1 : 0);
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
        mHandler.removeCallbacks(mPendingFanRunnable);
        restoreFanButtonBackground();
        mFanTouchActive = false;
        mFanPointerId = -1;
        if (systemCancel) {
            dismissFan();
        } else if (mFanOpen) {
            if (!mFanPersistent) {
                if (!mFanCancelled) {
                    if (mFanSelection == 1 && def.mUpVariant != 0) {
                        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        performKeyAction(def, def.mUpVariant);
                    } else if (mFanSelection == -1 && def.mDownVariant != 0) {
                        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        performKeyAction(def, def.mDownVariant);
                    } else {
                        performKeyAction(def, null);
                    }
                }
                dismissFan();
            } else {
                // Persistent fan stays open for ghost taps; def/button retained
                // until a ghost is tapped or the fan is cancelled.
                return;
            }
        } else if (!mFanPendingCancelled) {
            performKeyAction(def, null);
        }
        if (!mFanOpen) {
            mFanDef = null;
            mFanButton = null;
        }
    }

    private void restoreFanButtonBackground() {
        // Fan buttons are never latch buttons, so the selector is always right here.
        if (mFanButton != null)
            mFanButton.setBackgroundResource(R.drawable.qt_keys_background_selector);
    }

    private void openFan(Button button, KeyDef def) {
        dismissFan();

        int[] loc = new int[2];
        button.getLocationOnScreen(loc);
        mAnchorCenterX = loc[0] + button.getWidth() / 2f;
        mAnchorCenterY = loc[1] + button.getHeight() / 2f;
        mFanGhostWidthPx = Math.max(button.getWidth(), dp(56));
        mFanPersistent = isReducedMotionActive();

        LinearLayout root = new LinearLayout(mActivity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        mTopGhost = createGhost(def.mUpVariant);
        mBottomGhost = createGhost(def.mDownVariant);

        root.addView(mTopGhost);
        root.addView(createStem());
        root.addView(new View(mActivity), centeredParams(dp(42)));
        root.addView(createStem());
        root.addView(mBottomGhost);

        root.measure(View.MeasureSpec.makeMeasureSpec(mFanGhostWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int popupHeight = root.getMeasuredHeight();

        mFanPopup = new PopupWindow(root, mFanGhostWidthPx, popupHeight, false);
        mFanPopup.setBackgroundDrawable(new ColorDrawable(0));
        mFanPopup.setOutsideTouchable(false);
        mFanPopup.setFocusable(false);

        View decor = mActivity.getWindow().getDecorView();
        int[] decorLoc = new int[2];
        decor.getLocationOnScreen(decorLoc);
        int x = Math.round(mAnchorCenterX - mFanGhostWidthPx / 2f) - decorLoc[0];
        int y = Math.round(mAnchorCenterY - popupHeight / 2f) - decorLoc[1];
        mFanPopup.showAtLocation(decor, Gravity.NO_GRAVITY, x, y);

        mFanOpen = true;
        mFanSelection = 0;
        updateFanSelection(0);
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);

        if (mFanPersistent) {
            if (def.mUpVariant != 0)
                mTopGhost.setOnClickListener(v -> {
                    restoreFanButtonBackground();
                    mFanPendingCancelled = true;
                    performKeyAction(def, def.mUpVariant);
                    dismissFan();
                    mFanDef = null;
                    mFanButton = null;
                });
            if (def.mDownVariant != 0)
                mBottomGhost.setOnClickListener(v -> {
                    restoreFanButtonBackground();
                    mFanPendingCancelled = true;
                    performKeyAction(def, def.mDownVariant);
                    dismissFan();
                    mFanDef = null;
                    mFanButton = null;
                });
        }
    }

    private LinearLayout.LayoutParams centeredParams(int heightPx) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, heightPx);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        return params;
    }

    private View createStem() {
        View stem = new View(mActivity);
        stem.setBackgroundColor(ContextCompat.getColor(mActivity, R.color.qt_line));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(2), dp(12));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        stem.setLayoutParams(params);
        return stem;
    }

    private TextView createGhost(char variant) {
        TextView ghost = new TextView(mActivity);
        ghost.setText(String.valueOf(variant));
        ghost.setGravity(Gravity.CENTER);
        ghost.setTextSize(16);
        ghost.setTypeface(ResourcesCompat.getFont(mActivity, R.font.qt_jetbrains_mono));
        ghost.setBackgroundResource(R.drawable.qt_keys_background);
        ghost.setTextColor(ContextCompat.getColor(mActivity, R.color.qt_ink));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            mFanGhostWidthPx, dp(48));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        ghost.setLayoutParams(params);
        return ghost;
    }

    private void updateFanSelection(int selection) {
        if (selection == mFanSelection && mFanOpen) return;
        mFanSelection = selection;
        if (mTopGhost != null) styleGhost(mTopGhost, selection == 1 && !mFanCancelled);
        if (mBottomGhost != null) styleGhost(mBottomGhost, selection == -1 && !mFanCancelled);
        if (mFanButton != null)
            mFanButton.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void styleGhost(TextView ghost, boolean selected) {
        ghost.setBackgroundResource(selected ?
            R.drawable.qt_keys_background_active : R.drawable.qt_keys_background);
        ghost.setTextColor(ContextCompat.getColor(mActivity,
            selected ? R.color.qt_on_leaf : R.color.qt_ink));
    }

    private void dismissFan() {
        if (mFanPopup != null) {
            mFanPopup.dismiss();
            mFanPopup = null;
        }
        mFanOpen = false;
        mFanPersistent = false;
        mFanCancelled = false;
        mFanSelection = 0;
        mTopGhost = null;
        mBottomGhost = null;
    }

    private boolean isReducedMotionActive() {
        try {
            float scale = Settings.Global.getFloat(mActivity.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale == 0f;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- auto-repeat ---------------------------------------------------

    private boolean onRepeatTouch(KeyDef def, Button button, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mRepeatPointerId != -1) return true;
                mHandler.removeCallbacks(mRepeatRunnable);
                mRepeatDef = def;
                mRepeatButton = button;
                mRepeatFired = false;
                mRepeatPointerId = event.getPointerId(0);
                button.setBackgroundResource(R.drawable.qt_keys_background_pressed);
                mHandler.postDelayed(mRepeatRunnable, REPEAT_INITIAL_MS);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerId(event.getActionIndex()) != mRepeatPointerId)
                    return true;
                finishRepeatTouch(def, button, true);
                return true;
            case MotionEvent.ACTION_MOVE:
                // Keep repeating through finger jitter while held.
                return true;
            case MotionEvent.ACTION_CANCEL:
            default:
                finishRepeatTouch(def, button, false);
                return true;
        }
    }

    private void finishRepeatTouch(KeyDef def, Button button, boolean commitTap) {
        mHandler.removeCallbacks(mRepeatRunnable);
        button.setBackgroundResource(R.drawable.qt_keys_background_selector);
        mRepeatPointerId = -1;
        mRepeatDef = null;
        mRepeatButton = null;
        if (commitTap && !mRepeatFired) performKeyAction(def, null);
        mRepeatFired = false;
    }

    // ---- lifecycle -----------------------------------------------------

    public boolean isFanOpen() {
        return mFanOpen;
    }

    /** Cancel any pending fan/repeat and dismiss the fan popup. Safe to call anytime. */
    public void cancelActiveTouches() {
        mHandler.removeCallbacks(mPendingFanRunnable);
        mHandler.removeCallbacks(mRepeatRunnable);
        restoreFanButtonBackground();
        dismissFan();
        mFanDef = null;
        mFanButton = null;
        mFanTouchActive = false;
        mFanPointerId = -1;
        mFanPendingCancelled = false;
        if (mRepeatButton != null)
            mRepeatButton.setBackgroundResource(R.drawable.qt_keys_background_selector);
        mRepeatDef = null;
        mRepeatButton = null;
        mRepeatPointerId = -1;
        mRepeatFired = false;
    }

    /**
     * For a persistent fan, dismiss it when a touch lands outside both
     * ghost pills. Returns true if the fan was dismissed by this event.
     * Ghost taps go to the popup window and never reach the activity.
     */
    public boolean dismissFanIfOutsideTouch(MotionEvent event) {
        if (!mFanOpen || !mFanPersistent) return false;
        // Only a fresh touch can dismiss: the anchor finger's own MOVE/UP
        // (still held at the anchor between the ghosts) must never cancel
        // the fan before ghost taps can happen.
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
        if (event.getPointerId(0) == mFanPointerId) return false;

        float x = event.getRawX();
        float y = event.getRawY();

        // Touches on the anchor button toggle the fan closed in its listener.
        if (mFanButton != null) {
            int[] loc = new int[2];
            mFanButton.getLocationOnScreen(loc);
            if (x >= loc[0] && x <= loc[0] + mFanButton.getWidth() &&
                y >= loc[1] && y <= loc[1] + mFanButton.getHeight())
                return false;
        }

        TextView[] ghosts = new TextView[]{mTopGhost, mBottomGhost};
        for (TextView ghost : ghosts) {
            if (ghost == null) continue;
            int[] loc = new int[2];
            ghost.getLocationOnScreen(loc);
            if (x >= loc[0] && x <= loc[0] + ghost.getWidth() &&
                y >= loc[1] && y <= loc[1] + ghost.getHeight())
                return false;
        }
        cancelActiveTouches();
        return true;
    }
}
