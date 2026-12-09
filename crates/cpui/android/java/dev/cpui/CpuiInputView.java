package dev.cpui;

import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import java.util.concurrent.atomic.AtomicLong;

/** 不可见的输入视图：CPUI 的输入框有焦点时由它取得焦点，向输入法提供连接。 */
final class CpuiInputView extends View {
    final InputMethodManager imm;
    final AtomicLong mutationSeq = new AtomicLong(0);

    /** CPUI 的输入框有焦点。 */
    boolean active;
    boolean hasState;
    String stateText = "";
    int stateSelStart;
    int stateSelEnd;
    boolean multiline;
    boolean password;

    private CpuiInputConnection connection;

    CpuiInputView(Context context) {
        super(context);
        imm = context.getSystemService(InputMethodManager.class);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return active;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo info) {
        if (!active) {
            return null;
        }
        int inputType = InputType.TYPE_CLASS_TEXT;
        if (password) {
            inputType |= InputType.TYPE_TEXT_VARIATION_PASSWORD;
        } else if (multiline) {
            inputType |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        }
        info.inputType = inputType;
        info.imeOptions = EditorInfo.IME_ACTION_DONE
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        if (hasState) {
            String safe = stateText != null ? stateText : "";
            int len = safe.length();
            int start = Math.max(0, Math.min(stateSelStart, len));
            int end = Math.max(0, Math.min(stateSelEnd, len));
            info.initialSelStart = start;
            info.initialSelEnd = end;
            if (Build.VERSION.SDK_INT >= 30) {
                info.setInitialSurroundingText(safe);
            }
        } else {
            info.initialSelStart = 0;
            info.initialSelEnd = 0;
        }
        connection = new CpuiInputConnection(this);
        return connection;
    }

    /** 输入中换到另一个输入框：按最新状态重置缓冲区，让输入法重新开始。 */
    void restart() {
        if (!active) {
            return;
        }
        if (connection != null) {
            if (hasState) {
                connection.initFromState(stateText, stateSelStart, stateSelEnd);
            } else {
                connection.reset();
            }
        }
        imm.restartInput(this);
    }

    /** 同步 Rust 侧输入框文本与光标状态，按需开启或重启输入法。 */
    void syncState(
            boolean on,
            long seq,
            boolean restart,
            boolean hasState,
            String text,
            int selStart,
            int selEnd,
            boolean multiline,
            boolean password) {
        if (!on) {
            setActive(false);
            return;
        }
        if (!active || restart) {
            this.hasState = hasState;
            this.stateText = text != null ? text : "";
            this.stateSelStart = selStart;
            this.stateSelEnd = selEnd;
            this.multiline = multiline;
            this.password = password;
            if (!active) {
                setActive(true);
            } else {
                restart();
            }
            return;
        }
        if (seq < mutationSeq.get()) {
            return;
        }
        boolean flagsChanged = this.multiline != multiline || this.password != password
                || this.hasState != hasState;
        this.hasState = hasState;
        this.stateText = text != null ? text : "";
        this.stateSelStart = selStart;
        this.stateSelEnd = selEnd;
        this.multiline = multiline;
        this.password = password;
        if (flagsChanged) {
            restart();
        } else if (connection != null && hasState) {
            connection.applyNativeState(this.stateText, selStart, selEnd);
        }
    }

    /** 开始文字输入并弹出键盘，或结束输入并收起键盘。 */
    void setActive(boolean on) {
        if (on) {
            if (!active) {
                active = true;
                requestFocus();
                imm.restartInput(this);
            }
            imm.showSoftInput(this, 0);
        } else if (active) {
            active = false;
            hasState = false;
            stateText = "";
            stateSelStart = 0;
            stateSelEnd = 0;
            if (connection != null) {
                connection.reset();
            }
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
            imm.restartInput(this);
        }
    }
}
