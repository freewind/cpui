package dev.cpui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.Editable;
import android.text.Selection;
import android.text.SpannableStringBuilder;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;

/**
 * 输入法的连接：对于 CPUI 的 TextInput，双向同步完整文本、选区与预编辑区间，使输入法能通过
 * {@link #getTextBeforeCursor} / {@link #getExtractedText} / {@link #getSurroundingText}
 * 等读接口获取当前上下文（如上滑清空、滑动删除、移动光标等）；对于无文本快照的目标（如 Canvas），
 * 退回仅上报增量提交与退格。
 */
final class CpuiInputConnection extends BaseInputConnection {
    private static final int COMMIT = 0;
    private static final int PREEDIT = 1;
    private static final int BACKSPACE = 2;
    private static final int ENTER = 3;
    /** 文字是 CPUI 的键名，例如 `left`。 */
    private static final int KEY = 4;
    private static final int REPLACE_U16 = 5;
    private static final int SELECT_U16 = 6;

    private final CpuiInputView view;
    private int batch;
    private String preedit = "";
    private int lastPreeditSelStart;
    private int lastPreeditSelEnd;
    private String lastCommitted = "";
    private int lastSelStart;
    private int lastSelEnd;
    private ExtractedTextRequest extractedTextRequest;

    /** 把一个文字输入事件交给 CPUI；由 CPUI 在加载时注册。 */
    private static native void textEvent(
            int kind, String text, int a, int b, int c, int d, long seq);

    CpuiInputConnection(CpuiInputView view) {
        super(view, true);
        this.view = view;
        if (view.hasState) {
            initFromState(view.stateText, view.stateSelStart, view.stateSelEnd);
        }
    }

    /** 用 Rust 侧的初始文本与选区填充缓冲区，不回传事件。 */
    void initFromState(String text, int selStart, int selEnd) {
        String safe = text != null ? text : "";
        int start = clampToCharBoundary(safe, selStart);
        int end = clampToCharBoundary(safe, selEnd);
        replaceEditable(safe, start, end);
        clearPreeditState();
        batch = 0;
    }

    /** Rust 侧因非输入法原因改变文本或选区时（如清空、发送、点击移动光标），同步到缓冲区。 */
    void applyNativeState(String text, int selStart, int selEnd) {
        if (batch > 0) {
            return;
        }
        String safe = text != null ? text : "";
        int start = clampToCharBoundary(safe, selStart);
        int end = clampToCharBoundary(safe, selEnd);
        if (safe.equals(lastCommitted) && start == lastSelStart && end == lastSelEnd) {
            return;
        }
        Editable editable = getEditable();
        boolean hadComposing = getComposingSpanStart(editable) >= 0;
        replaceEditable(safe, start, end);
        if (!preedit.isEmpty()) {
            clearPreeditState();
            send(PREEDIT, "", -1, -1, 0, 0);
        }
        view.imm.updateSelection(view, start, end, -1, -1);
        notifyExtractedText(editable);
        if (hadComposing) {
            view.imm.restartInput(view);
        }
    }

    private void replaceEditable(String safe, int start, int end) {
        Editable editable = getEditable();
        editable.replace(0, editable.length(), safe);
        removeComposingSpans(editable);
        Selection.setSelection(editable, start, end);
        lastCommitted = safe;
        lastSelStart = start;
        lastSelEnd = end;
    }

    private void clearPreeditState() {
        preedit = "";
        lastPreeditSelStart = 0;
        lastPreeditSelEnd = 0;
    }

    /** 清空缓冲区和组字状态，不通知 CPUI。 */
    void reset() {
        getEditable().clear();
        clearPreeditState();
        lastCommitted = "";
        lastSelStart = 0;
        lastSelEnd = 0;
        extractedTextRequest = null;
        batch = 0;
    }

    @Override
    public ExtractedText getExtractedText(ExtractedTextRequest request, int flags) {
        if (request == null) {
            return null;
        }
        extractedTextRequest = (flags & GET_EXTRACTED_TEXT_MONITOR) != 0 ? request : null;
        return buildExtractedText(request, getEditable());
    }

    private ExtractedText buildExtractedText(ExtractedTextRequest request, Editable text) {
        ExtractedText et = new ExtractedText();
        et.text = (request.flags & GET_TEXT_WITH_STYLES) != 0
                ? new SpannableStringBuilder(text)
                : text.toString();
        et.startOffset = 0;
        et.partialStartOffset = -1;
        et.partialEndOffset = -1;
        et.selectionStart = Math.max(Selection.getSelectionStart(text), 0);
        et.selectionEnd = Math.max(Selection.getSelectionEnd(text), 0);
        et.flags = view.multiline ? 0 : ExtractedText.FLAG_SINGLE_LINE;
        return et;
    }

    private void notifyExtractedText(Editable text) {
        if (extractedTextRequest != null) {
            view.imm.updateExtractedText(
                    view,
                    extractedTextRequest.token,
                    buildExtractedText(extractedTextRequest, text));
        }
    }

    @Override
    public boolean beginBatchEdit() {
        batch++;
        return true;
    }

    @Override
    public boolean endBatchEdit() {
        if (batch > 0 && --batch == 0) {
            sync();
        }
        return batch > 0;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        return changed(super.setComposingText(text, newCursorPosition));
    }

    @Override
    public boolean setComposingRegion(int start, int end) {
        return changed(super.setComposingRegion(start, end));
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        return changed(super.commitText(text, newCursorPosition));
    }

    @Override
    public boolean finishComposingText() {
        return changed(super.finishComposingText());
    }

    @Override
    public boolean setSelection(int start, int end) {
        return changed(super.setSelection(start, end));
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        Editable text = getEditable();
        if (view.hasState) {
            int selStart = Math.max(Selection.getSelectionStart(text), 0);
            int selEnd = Math.max(Selection.getSelectionEnd(text), 0);
            int minSel = Math.min(selStart, selEnd);
            int maxSel = Math.max(selStart, selEnd);
            int adjBefore = beforeLength;
            if (adjBefore > 0 && adjBefore < minSel) {
                int cut = minSel - adjBefore;
                if (cut > 0 && Character.isLowSurrogate(text.charAt(cut))
                        && Character.isHighSurrogate(text.charAt(cut - 1))) {
                    adjBefore++;
                }
            }
            int adjAfter = afterLength;
            if (adjAfter > 0 && maxSel + adjAfter < text.length()) {
                int cut = maxSel + adjAfter;
                if (cut > 0 && Character.isLowSurrogate(text.charAt(cut))
                        && Character.isHighSurrogate(text.charAt(cut - 1))) {
                    adjAfter++;
                }
            }
            return changed(super.deleteSurroundingText(adjBefore, adjAfter));
        }
        int missing = beforeLength - Math.max(Selection.getSelectionStart(text), 0);
        boolean done = changed(super.deleteSurroundingText(beforeLength, afterLength));
        backspace(missing);
        return done;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        Editable text = getEditable();
        if (view.hasState) {
            return changed(super.deleteSurroundingTextInCodePoints(beforeLength, afterLength));
        }
        int end = Math.max(Selection.getSelectionStart(text), 0);
        int missing = beforeLength - Character.codePointCount(text, 0, end);
        boolean done = changed(super.deleteSurroundingTextInCodePoints(beforeLength, afterLength));
        backspace(missing);
        return done;
    }

    @Override
    public boolean performContextMenuAction(int id) {
        if (!view.hasState) {
            return super.performContextMenuAction(id);
        }
        Editable text = getEditable();
        int a = Math.max(Selection.getSelectionStart(text), 0);
        int b = Math.max(Selection.getSelectionEnd(text), 0);
        int min = Math.min(a, b);
        int max = Math.max(a, b);
        if (id == android.R.id.selectAll) {
            Selection.setSelection(text, 0, text.length());
            sync();
            return true;
        }
        if (id == android.R.id.copy && !view.password) {
            if (min < max) {
                setClipboardText(text.subSequence(min, max).toString());
            }
            return true;
        }
        if (id == android.R.id.cut && !view.password) {
            if (min < max) {
                setClipboardText(text.subSequence(min, max).toString());
                beginBatchEdit();
                text.delete(min, max);
                endBatchEdit();
            }
            return true;
        }
        if (id == android.R.id.paste) {
            CharSequence clip = getClipboardText();
            if (clip != null && clip.length() > 0) {
                commitText(clip, 1);
            }
            return true;
        }
        return super.performContextMenuAction(id);
    }

    private void setClipboardText(String text) {
        ClipboardManager cm = view.getContext().getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("", text));
        }
    }

    private CharSequence getClipboardText() {
        ClipboardManager cm = view.getContext().getSystemService(ClipboardManager.class);
        if (cm == null) {
            return null;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return null;
        }
        return clip.getItemAt(0).coerceToText(view.getContext());
    }

    @Override
    public boolean performEditorAction(int action) {
        sync();
        send(ENTER, "", 0, 0, 0, 0);
        return true;
    }

    /**
     * 输入法用按键事件发来的键：回车和退格同 {@link #performEditorAction} 和
     * {@link #deleteSurroundingText}；方向键等编辑键和带字符的键（如数字）先结束组字，再分别交给
     * CPUI、作为文字提交，就像在文本框里按下它们。处理了的键连同它的抬起一起消费，其余照旧，
     * 包括按住 Ctrl 或 Meta 的组合键。
     */
    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        String name = keyName(code);
        int c = event.getUnicodeChar(event.getMetaState());
        boolean command = event.isCtrlPressed() || event.isMetaPressed();
        boolean character = c != 0 && (c & KeyCharacterMap.COMBINING_ACCENT) == 0 && !command;
        boolean enter = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (!enter && code != KeyEvent.KEYCODE_DEL && name == null && !character) {
            return super.sendKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return true;
        }
        if (enter) {
            sync();
            send(ENTER, "", 0, 0, 0, 0);
        } else if (code == KeyEvent.KEYCODE_DEL) {
            if (view.hasState) {
                Editable text = getEditable();
                int a = Math.max(Selection.getSelectionStart(text), 0);
                int b = Math.max(Selection.getSelectionEnd(text), 0);
                if (a != b) {
                    beginBatchEdit();
                    text.delete(Math.min(a, b), Math.max(a, b));
                    endBatchEdit();
                } else {
                    deleteSurroundingTextInCodePoints(1, 0);
                }
            } else {
                deleteSurroundingText(1, 0);
            }
        } else if (name != null) {
            finishComposingText();
            send(KEY, name, 0, 0, 0, 0);
        } else {
            finishComposingText();
            commitText(new String(Character.toChars(c)), 1);
        }
        return true;
    }

    /** CPUI 的键名，不是编辑键时为 null。 */
    private static String keyName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return "right";
            case KeyEvent.KEYCODE_DPAD_UP:
                return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return "down";
            case KeyEvent.KEYCODE_MOVE_HOME:
                return "home";
            case KeyEvent.KEYCODE_MOVE_END:
                return "end";
            case KeyEvent.KEYCODE_PAGE_UP:
                return "pageup";
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return "pagedown";
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return "delete";
            case KeyEvent.KEYCODE_TAB:
                return "tab";
            default:
                return null;
        }
    }

    @Override
    public void closeConnection() {
        super.closeConnection();
        sync();
    }

    /** 不在批量编辑中时同步缓冲区，并原样返回 `result`。 */
    private boolean changed(boolean result) {
        if (batch == 0) {
            sync();
        }
        return result;
    }

    /** 缓冲区光标前缺少的 `count` 个字符转为退格。 */
    private void backspace(int count) {
        for (int i = 0; i < count; i++) {
            send(BACKSPACE, "", 0, 0, 0, 0);
        }
    }

    private static int clampToCharBoundary(CharSequence text, int pos) {
        int clamped = Math.max(0, Math.min(pos, text.length()));
        if (clamped > 0 && clamped < text.length()
                && Character.isLowSurrogate(text.charAt(clamped))
                && Character.isHighSurrogate(text.charAt(clamped - 1))) {
            return clamped - 1;
        }
        return clamped;
    }

    private static int mapOutsideComposing(int pos, int compStart, int compEnd) {
        if (pos <= compStart) {
            return pos;
        }
        if (pos >= compEnd) {
            return pos - (compEnd - compStart);
        }
        return compStart;
    }

    /** 同步缓冲区与选区到 CPUI，并把最新选区、组字区间和 ExtractedText 通知输入法。 */
    private void sync() {
        Editable text = getEditable();
        if (!view.hasState) {
            syncStateless(text);
            return;
        }
        int len = text.length();
        int rawSelStart = Math.max(0, Math.min(Selection.getSelectionStart(text), len));
        int rawSelEnd = Math.max(0, Math.min(Selection.getSelectionEnd(text), len));
        int compStart = getComposingSpanStart(text);
        int compEnd = getComposingSpanEnd(text);
        if (compStart < 0 || compEnd <= compStart || compEnd > len) {
            compStart = -1;
            compEnd = -1;
        }

        String composing;
        String committed;
        int committedSelStart;
        int committedSelEnd;
        int preeditSelStart;
        int preeditSelEnd;
        if (compStart >= 0) {
            composing = text.subSequence(compStart, compEnd).toString();
            committed = text.subSequence(0, compStart).toString()
                    + text.subSequence(compEnd, len).toString();
            if (rawSelStart >= compStart && rawSelStart <= compEnd
                    && rawSelEnd >= compStart && rawSelEnd <= compEnd) {
                committedSelStart = compStart;
                committedSelEnd = compStart;
                preeditSelStart = rawSelStart - compStart;
                preeditSelEnd = rawSelEnd - compStart;
            } else {
                committedSelStart = mapOutsideComposing(rawSelStart, compStart, compEnd);
                committedSelEnd = mapOutsideComposing(rawSelEnd, compStart, compEnd);
                preeditSelStart = composing.length();
                preeditSelEnd = composing.length();
            }
        } else {
            composing = "";
            committed = text.toString();
            committedSelStart = rawSelStart;
            committedSelEnd = rawSelEnd;
            preeditSelStart = 0;
            preeditSelEnd = 0;
        }

        if (!committed.equals(lastCommitted)) {
            syncCommittedDiff(committed, committedSelStart, committedSelEnd);
        } else if (committedSelStart != lastSelStart || committedSelEnd != lastSelEnd) {
            send(SELECT_U16, "", committedSelStart, committedSelEnd, 0, 0);
            lastSelStart = committedSelStart;
            lastSelEnd = committedSelEnd;
        }

        if (!composing.equals(preedit)
                || (!composing.isEmpty()
                    && (preeditSelStart != lastPreeditSelStart || preeditSelEnd != lastPreeditSelEnd))) {
            preedit = composing;
            lastPreeditSelStart = preeditSelStart;
            lastPreeditSelEnd = preeditSelEnd;
            send(PREEDIT, composing, preeditSelStart, preeditSelEnd, 0, 0);
        }

        view.stateText = committed;
        view.stateSelStart = committedSelStart;
        view.stateSelEnd = committedSelEnd;

        view.imm.updateSelection(view, rawSelStart, rawSelEnd, compStart, compEnd);
        notifyExtractedText(text);
    }

    private void syncCommittedDiff(String committed, int committedSelStart, int committedSelEnd) {
        int oldLen = lastCommitted.length();
        int newLen = committed.length();
        int minLen = Math.min(oldLen, newLen);
        int prefix = 0;
        while (prefix < minLen && lastCommitted.charAt(prefix) == committed.charAt(prefix)) {
            prefix++;
        }
        if (prefix > 0 && prefix < minLen
                && Character.isHighSurrogate(lastCommitted.charAt(prefix - 1))
                && Character.isLowSurrogate(lastCommitted.charAt(prefix))) {
            prefix--;
        }
        int suffix = 0;
        int maxSuffix = minLen - prefix;
        while (suffix < maxSuffix
                && lastCommitted.charAt(oldLen - 1 - suffix)
                == committed.charAt(newLen - 1 - suffix)) {
            suffix++;
        }
        if (suffix > 0 && suffix < maxSuffix
                && Character.isLowSurrogate(lastCommitted.charAt(oldLen - suffix))
                && Character.isHighSurrogate(lastCommitted.charAt(oldLen - 1 - suffix))) {
            suffix--;
        }
        int replaceStart = prefix;
        int replaceEnd = oldLen - suffix;
        String replacement = committed.substring(prefix, newLen - suffix);

        boolean pureInsert = replaceStart == replaceEnd
                && lastSelStart == lastSelEnd
                && replaceStart == lastSelStart
                && committedSelStart == committedSelEnd
                && committedSelStart == replaceStart + replacement.length()
                && !replacement.isEmpty();
        if (pureInsert) {
            send(COMMIT, replacement, 0, 0, 0, 0);
        } else {
            send(REPLACE_U16, replacement, replaceStart, replaceEnd,
                    committedSelStart, committedSelEnd);
        }
        lastCommitted = committed;
        lastSelStart = committedSelStart;
        lastSelEnd = committedSelEnd;
    }

    /** 无文本快照时的旧路径：提交组字区间以外的文字并从缓冲区删去。 */
    private void syncStateless(Editable text) {
        int start = getComposingSpanStart(text);
        int end = getComposingSpanEnd(text);
        String composing = "";
        if (start >= 0 && end > start) {
            composing = text.subSequence(start, end).toString();
            if (start > 0) {
                send(COMMIT, text.subSequence(0, start).toString(), 0, 0, 0, 0);
                text.delete(0, start);
            }
        } else if (text.length() > 0) {
            send(COMMIT, text.toString(), 0, 0, 0, 0);
            text.clear();
            Selection.setSelection(text, 0);
        }
        if (!composing.equals(preedit)) {
            preedit = composing;
            send(PREEDIT, composing, -1, -1, 0, 0);
        }
        view.imm.updateSelection(
                view,
                Selection.getSelectionStart(text),
                Selection.getSelectionEnd(text),
                getComposingSpanStart(text),
                getComposingSpanEnd(text));
    }

    private void send(int kind, String text, int a, int b, int c, int d) {
        if (view.active) {
            long seq = view.mutationSeq.incrementAndGet();
            textEvent(kind, text, a, b, c, d, seq);
        }
    }
}
