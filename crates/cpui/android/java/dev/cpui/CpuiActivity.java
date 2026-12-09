package dev.cpui;

import android.app.NativeActivity;
import android.os.Bundle;
import android.view.ViewGroup;

/**
 * A {@link NativeActivity} that lets input methods compose text, such as pinyin, into CPUI text
 * inputs.
 *
 * <p>Declare it in the manifest in place of {@code android.app.NativeActivity}.
 */
public class CpuiActivity extends NativeActivity {
    private CpuiInputView input;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        input = new CpuiInputView(this);
        addContentView(input, new ViewGroup.LayoutParams(1, 1));
    }

    /** Starts text input and shows the keyboard, or stops it; called from native code. */
    public void setTextInput(boolean on) {
        runOnUiThread(() -> input.setActive(on));
    }

    /** Restarts text input when focus moves to another text input; called from native code. */
    public void restartTextInput() {
        runOnUiThread(() -> input.restart());
    }

    /**
     * Updates the focused input's text and selection state and (re)starts input when needed;
     * called from native code.
     */
    public void syncTextState(
            boolean active,
            long seq,
            boolean restart,
            boolean hasState,
            String text,
            int selStart,
            int selEnd,
            boolean multiline,
            boolean password) {
        runOnUiThread(() -> input.syncState(
                active, seq, restart, hasState, text, selStart, selEnd, multiline, password));
    }
}
