package com.termux.app.terminal.io;

import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.SpecialButton;

import java.util.ArrayList;
import java.util.List;

/**
 * Populates and handles the Quiet Termux composer keys row.
 * Named keys are dispatched through the existing extra-keys handling so
 * they produce exactly the same session input as the stock extra keys.
 * Ctrl/Alt latch for the next character-producing key or composer send.
 */
public class ComposerKeysController {

    private enum KeyType {SPECIAL, PRINTABLE, LATCH_CTRL, LATCH_ALT, MORE}

    private static class KeyDef {
        final String mLabel;
        final KeyType mType;
        final String mDispatchKey;

        KeyDef(String label, KeyType type, String dispatchKey) {
            mLabel = label;
            mType = type;
            mDispatchKey = dispatchKey;
        }
    }

    private static final KeyDef[][] ROWS = new KeyDef[][]{
        {
            new KeyDef("esc", KeyType.SPECIAL, "ESC"),
            new KeyDef("tab", KeyType.SPECIAL, "TAB"),
            new KeyDef("ctrl", KeyType.LATCH_CTRL, null),
            new KeyDef("/", KeyType.PRINTABLE, null),
            new KeyDef("↑", KeyType.SPECIAL, "UP"),
            new KeyDef("↓", KeyType.SPECIAL, "DOWN"),
            new KeyDef("•••", KeyType.MORE, null),
        },
        {
            new KeyDef("alt", KeyType.LATCH_ALT, null),
            new KeyDef("-", KeyType.PRINTABLE, null),
            new KeyDef("|", KeyType.PRINTABLE, null),
            new KeyDef("~", KeyType.PRINTABLE, null),
            new KeyDef("←", KeyType.SPECIAL, "LEFT"),
            new KeyDef("→", KeyType.SPECIAL, "RIGHT"),
            new KeyDef("$", KeyType.PRINTABLE, null),
        },
        {
            new KeyDef("home", KeyType.SPECIAL, "HOME"),
            new KeyDef("end", KeyType.SPECIAL, "END"),
            new KeyDef("pgup", KeyType.SPECIAL, "PGUP"),
            new KeyDef("pgdn", KeyType.SPECIAL, "PGDN"),
            new KeyDef(">", KeyType.PRINTABLE, null),
            new KeyDef("&", KeyType.PRINTABLE, null),
            new KeyDef("\"", KeyType.PRINTABLE, null),
        }
    };

    private final TermuxActivity mActivity;
    private final EditText mComposerInput;

    private boolean mCtrlLatched;
    private boolean mAltLatched;
    private boolean mExpanded;

    private Button mCtrlButton;
    private Button mAltButton;
    private Button mMoreButton;
    private final List<View> mExpandedRowViews = new ArrayList<>();

    public ComposerKeysController(TermuxActivity activity, EditText composerInput) {
        mActivity = activity;
        mComposerInput = composerInput;

        LinearLayout collapsedRow = activity.findViewById(R.id.composer_keys_row);
        LinearLayout expandedRow1 = activity.findViewById(R.id.composer_keys_row_expanded_1);
        LinearLayout expandedRow2 = activity.findViewById(R.id.composer_keys_row_expanded_2);
        if (collapsedRow == null || expandedRow1 == null || expandedRow2 == null) return;

        mExpandedRowViews.add(expandedRow1);
        mExpandedRowViews.add(expandedRow2);

        populateRow(collapsedRow, ROWS[0]);
        populateRow(expandedRow1, ROWS[1]);
        populateRow(expandedRow2, ROWS[2]);
    }

    private void populateRow(LinearLayout row, KeyDef[] defs) {
        float density = row.getResources().getDisplayMetrics().density;
        int marginEnd = Math.round(4 * density);

        for (int i = 0; i < defs.length; i++) {
            KeyDef def = defs[i];
            Button button = createKeyButton(def);

            if (def.mType == KeyType.LATCH_CTRL) mCtrlButton = button;
            else if (def.mType == KeyType.LATCH_ALT) mAltButton = button;
            else if (def.mType == KeyType.MORE) mMoreButton = button;

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i < defs.length - 1) params.setMargins(0, 0, marginEnd, 0);
            row.addView(button, params);
        }
    }

    private Button createKeyButton(KeyDef def) {
        Button button = new Button(mActivity);
        button.setText(def.mLabel);
        button.setContentDescription(def.mType == KeyType.MORE ?
            mActivity.getString(R.string.action_more_keys) : def.mLabel);
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.qt_keys_background);
        button.setTextColor(ContextCompat.getColor(mActivity, R.color.qt_mute));
        button.setTypeface(ResourcesCompat.getFont(mActivity, R.font.qt_jetbrains_mono));
        button.setTextSize(12);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setFocusable(false);
        button.setOnClickListener(v -> onKeyPressed(def, button));
        return button;
    }

    private void onKeyPressed(KeyDef def, Button button) {
        switch (def.mType) {
            case LATCH_CTRL:
                mCtrlLatched = !mCtrlLatched;
                updateLatchButton(mCtrlButton, mCtrlLatched);
                return;
            case LATCH_ALT:
                mAltLatched = !mAltLatched;
                updateLatchButton(mAltButton, mAltLatched);
                return;
            case MORE:
                mExpanded = !mExpanded;
                for (View row : mExpandedRowViews)
                    row.setVisibility(mExpanded ? View.VISIBLE : View.GONE);
                button.setActivated(mExpanded);
                button.setContentDescription(mActivity.getString(
                    mExpanded ? R.string.action_hide_keys : R.string.action_more_keys));
                return;
            case PRINTABLE:
                String key = String.valueOf(def.mLabel.charAt(0));
                if (hasLatch()) {
                    dispatchKey(key, consumeLatch());
                    return;
                }
                if (mComposerInput != null && mComposerInput.hasFocus()) {
                    int start = Math.max(0, mComposerInput.getSelectionStart());
                    int end = Math.max(start, mComposerInput.getSelectionEnd());
                    mComposerInput.getText().replace(start, end, key);
                    return;
                }
                dispatchKey(key, false, false);
                return;
            case SPECIAL:
            default:
                dispatchKey(def.mDispatchKey, consumeLatch());
        }
    }

    public boolean hasLatch() {
        return mCtrlLatched || mAltLatched;
    }

    /**
     * Read a special-button latch for virtual-key handling in the terminal
     * view client, replacing the old extra-keys view state. Only CTRL and
     * ALT exist on this row; SHIFT/FN always read inactive.
     * If {@code autoSetInactive} is true, an active latch is cleared
     * (one-shot), matching the old extra-keys read semantics.
     */
    public boolean readSpecialButton(SpecialButton specialButton, boolean autoSetInactive) {
        boolean active;
        switch (specialButton) {
            case CTRL:
                active = mCtrlLatched;
                if (active && autoSetInactive) {
                    mCtrlLatched = false;
                    updateLatchButton(mCtrlButton, false);
                }
                return active;
            case ALT:
                active = mAltLatched;
                if (active && autoSetInactive) {
                    mAltLatched = false;
                    updateLatchButton(mAltButton, false);
                }
                return active;
            default:
                return false;
        }
    }

    /** Returns {ctrl, alt} latch state and clears it, restyling the latch buttons. */
    public boolean[] consumeLatch() {
        boolean[] latch = new boolean[]{mCtrlLatched, mAltLatched};
        if (mCtrlLatched || mAltLatched) {
            mCtrlLatched = false;
            mAltLatched = false;
            updateLatchButton(mCtrlButton, false);
            updateLatchButton(mAltButton, false);
        }
        return latch;
    }

    public void dispatchKey(String key, boolean ctrlDown, boolean altDown) {
        if (mActivity.getTermuxTerminalExtraKeys() == null) return;
        mActivity.getTermuxTerminalExtraKeys()
            .onTerminalExtraKeyButtonClick(null, key, ctrlDown, altDown, false, false);
    }

    public void dispatchKey(String key, boolean[] latch) {
        dispatchKey(key, latch != null && latch.length > 0 && latch[0],
            latch != null && latch.length > 1 && latch[1]);
    }

    private void updateLatchButton(Button button, boolean active) {
        if (button == null) return;
        button.setBackgroundResource(active ?
            R.drawable.qt_keys_background_active : R.drawable.qt_keys_background);
        button.setTextColor(ContextCompat.getColor(mActivity,
            active ? R.color.qt_on_leaf : R.color.qt_mute));
        // Non-colour cue so the latched state does not rely on colour alone.
        button.getPaint().setUnderlineText(active);
        button.invalidate();
    }
}
