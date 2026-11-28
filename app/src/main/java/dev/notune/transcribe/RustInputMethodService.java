package dev.notune.transcribe;

import dev.notune.transcribe.KeyboardReturnPolicy.EditorSnapshot;
import android.inputmethodservice.InputMethodService;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ProgressBar;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.AtomicFile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.content.res.ColorStateList;
import android.view.ContextThemeWrapper;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.text.BreakIterator;
import java.util.Locale;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;

public class RustInputMethodService extends InputMethodService {
    
    private static final String TAG = "OfflineVoiceInput";

    static {
        try {
            System.loadLibrary("c++_shared");
            System.loadLibrary("android_transcribe_app");
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to load native libraries", e);
        }
    }

    private TextView statusView;
    private TextView hintView;
    private View recordContainer;
    private View recordArea;
    private android.widget.ImageView micIcon;
    private ProgressBar progressBar;
    private View backspaceButton;
    private View backspaceNavButton;
    private View spaceButton;
    private View enterButton;
    private View switchKeyboardButton;
    private View inputView;
    private MicLevelView micLevelView;
    private View recordCircle;
    // Optional text-editing keys (see the settings on the main screen).
    private View shiftButton;
    private View wordLeftButton;
    private View charLeftButton;
    private View charRightButton;
    private View wordRightButton;
    private View selectButton;
    private View commaButton;
    private View periodButton;
    // Night flag the current input view was inflated with, so it can be rebuilt
    // if the theme preference changes while this process stays alive.
    private boolean viewIsNight = false;
    // Same idea for the two optional-key settings: they change the layout, and
    // this process outlives the app screen where they are toggled.
    private boolean viewKbKeyTop = false;
    private boolean viewEditRow = false;
    private Handler mainHandler;
    private boolean isRecording = false;
    private boolean pendingSwitchBack = false;
    private boolean pendingAutomaticSwitchBack = false;
    private String lastStatus = "Initializing...";
    // Key repeat settings
    private static final long REPEAT_INITIAL_DELAY = 400; // ms before repeat starts
    private static final long REPEAT_INTERVAL = 50; // ms between repeats
    private Runnable backspaceRepeatRunnable;
    private Runnable spaceRepeatRunnable;
    // One per direction: sharing a single field would let a second finger
    // overwrite the first key's runnable, orphaning it to repeat forever.
    private Runnable charLeftRepeatRunnable;
    private Runnable charRightRepeatRunnable;
    // How much text either side of the cursor to inspect for word and paragraph
    // jumps. Editors only share a window of their content with the IME, so this
    // is a bound on the search, not on the field.
    private static final int EDIT_TEXT_WINDOW = 4096;
    // Cursor position, kept current by onUpdateSelection.
    private int selStart = 0;
    private int selEnd = 0;
    // The range this service last asked for. onUpdateSelection compares against
    // it to tell its own moves from the user tapping into the text, which has to
    // cancel the cycles below — they are anchored to the previous selection.
    private int expectedSelStart = -1;
    private int expectedSelEnd = -1;
    // Set when we asked for a selection whose result only the editor knows
    // (select-all), so the one update it produces isn't mistaken for the user's.
    private boolean selectionChangePending = false;
    // While on, the cursor keys extend the selection from selectionAnchor
    // instead of moving the caret.
    private boolean selectionMode = false;
    private int selectionAnchor = 0;
    // Select key: 1 = last dictation, 2 = whole field, 0 = nothing (restoring
    // the caret to where it was when the cycle started).
    private int selectCycleStep = 0;
    private int selectCycleCaret = 0;
    // Range of the last committed transcription, or -1 once any edit has made
    // the offsets meaningless.
    private int lastDictationStart = -1;
    private int lastDictationEnd = -1;
    // Case key: 1 = capitalized, 2 = upper, 3 = lower. Each step is computed
    // from the text as it was before the cycle started, so capitalizing an
    // already-uppercase word still works.
    private int caseCycleStep = 0;
    private String caseCycleOriginal = null;
    private final AudioFocusPauser audioPauser = new AudioFocusPauser();
    private boolean pauseAudioActive = false;
    // Whether an editor is currently focused/started for input. Tracked via
    // onStartInput/onFinishInput because getCurrentInputConnection() returns a
    // non-null no-op connection when nothing is focused, so commitText would be
    // silently dropped.
    private boolean inputActive = false;
    // Whether the keyboard window is currently on screen. Some frameworks
    // (notably OEM builds) call onWindowShown again for events that don't
    // follow an onWindowHidden, e.g. tapping the text area to move the
    // cursor while the keyboard stays visible. Auto-record must only fire on
    // a genuine hidden -> shown transition, or a cursor tap starts a
    // recording the user never asked for.
    private boolean windowVisible = false;
    private PendingDictationDraft pendingDraft;
    private AtomicFile pendingDraftFile;
    private String recoveryReadError;
    private String recoveryMessage;
    private View recoveryPanel;
    private Button insertButton;
    private Button copyButton;
    private Button discardButton;
    private volatile long activeSessionId = 0;
    private volatile boolean sessionTerminal = true;
    private boolean retryAttempted = false;
    private final DictationBuffer dictationBuffer = new DictationBuffer();
    private volatile float sentencePauseSeconds = PieceJoiner.DEFAULT_SENTENCE_PAUSE_SECONDS;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        pendingDraftFile = new AtomicFile(new File(getNoBackupFilesDir(), "pending-dictation"));
        pendingDraft = readPendingDraft();
        Log.d(TAG, "Service onCreate");
        try {
            initNative(this);
        } catch (Throwable t) {
            // Native may be unavailable (e.g. wrong-ABI emulator); don't crash the IME.
            Log.e(TAG, "Error in initNative", t);
        }
    }

    @Override
    public View onCreateInputView() {
        Log.d(TAG, "onCreateInputView");
        try {
            // The IME is a non-AppCompat Service, so AppCompat's delegate can't
            // theme it. Build a context that is night-aware (per the saved
            // preference), wears the Material 3 theme, and picks up Material
            // You dynamic color — matching the app.
            Context night = ThemePrefs.wrapForNight(this, ThemePrefs.getMode(this));
            viewIsNight = ThemePrefs.isNight(night);
            Context themed = DynamicColors.wrapContextIfAvailable(
                    new ContextThemeWrapper(night, R.style.AppTheme));
            View view = LayoutInflater.from(themed).inflate(R.layout.ime_layout, null);
            inputView = view;

            // Keep the keys above the navigation bar: pad the bottom by its
            // height. When the keyboard starts cold, Android 16 can size the
            // window from a layout pass that ran before these insets arrived and
            // keep that size, cutting off the bottom row; lay out again once the
            // padding changes so the window grows to fit it.
            view.setOnApplyWindowInsetsListener((v, insets) -> {
                int paddingBottom = v.getPaddingTop() + insets.getSystemWindowInsetBottom();
                if (v.getPaddingBottom() != paddingBottom) {
                    v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), paddingBottom);
                    v.post(v::requestLayout);
                }
                return insets;
            });

            // Which optional keys to show. Captured here so onStartInputView can
            // tell when the user has changed them behind this view's back.
            viewKbKeyTop = isKbKeyTopEnabled();
            viewEditRow = isEditRowEnabled();

            statusView = view.findViewById(R.id.ime_status_text);
            progressBar = view.findViewById(R.id.ime_progress);
            recordContainer = view.findViewById(R.id.ime_record_container);
            micIcon = view.findViewById(R.id.ime_mic_icon);
            micLevelView = view.findViewById(R.id.ime_mic_level);
            recordCircle = view.findViewById(R.id.ime_record_circle);
            hintView = view.findViewById(R.id.ime_hint);
            backspaceButton = view.findViewById(R.id.ime_backspace);
            backspaceNavButton = view.findViewById(R.id.ime_backspace_nav);
            spaceButton = view.findViewById(R.id.ime_space);
            enterButton = view.findViewById(R.id.ime_enter);
            switchKeyboardButton = view.findViewById(R.id.ime_switch_keyboard);
            recoveryPanel = view.findViewById(R.id.ime_recovery_panel);
            insertButton = view.findViewById(R.id.ime_recovery_insert);
            copyButton = view.findViewById(R.id.ime_recovery_copy);
            discardButton = view.findViewById(R.id.ime_recovery_discard);

            insertButton.setOnClickListener(v -> insertPendingDraft());
            copyButton.setOnClickListener(v -> copyPendingDraft());
            discardButton.setOnClickListener(v -> discardPendingDraft());
            shiftButton = view.findViewById(R.id.ime_shift);
            wordLeftButton = view.findViewById(R.id.ime_word_left);
            charLeftButton = view.findViewById(R.id.ime_char_left);
            charRightButton = view.findViewById(R.id.ime_char_right);
            wordRightButton = view.findViewById(R.id.ime_word_right);
            selectButton = view.findViewById(R.id.ime_select);
            commaButton = view.findViewById(R.id.ime_comma);
            periodButton = view.findViewById(R.id.ime_period);
            recordArea = view.findViewById(R.id.ime_record_area);

            applyKeyLayout(view);

            // Same action from either position, depending on the setting.
            View.OnClickListener switchKeyboard = v -> {
                if (isRecording) {
                    pendingSwitchBack = true;
                    finishCapture();
                } else {
                    switchAwayFromVoiceKeyboard();
                }
            };
            switchKeyboardButton.setOnClickListener(switchKeyboard);
            view.findViewById(R.id.ime_switch_keyboard_top).setOnClickListener(switchKeyboard);

            // Every key is wired whether or not it is currently shown, so that
            // toggling a setting is a visibility change on the live view rather
            // than a rebuild.
            wireEditingKeys();

            // Key repeat runnable for backspace
            backspaceRepeatRunnable = new Runnable() {
                @Override
                public void run() {
                    deleteBackward();
                    mainHandler.postDelayed(this, REPEAT_INTERVAL);
                }
            };

            // Key repeat runnable for space
            spaceRepeatRunnable = new Runnable() {
                @Override
                public void run() {
                    insertSpace();
                    mainHandler.postDelayed(this, REPEAT_INTERVAL);
                }
            };

            // Touch drives the key repeat; the click listeners serve
            // activation without touch (TalkBack, Switch Access, Voice Access),
            // which calls performClick and never sends touch events.
            // Backspace exists in both rows; only one of them is ever visible.
            View.OnTouchListener backspaceTouch = (v, event) -> {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        deleteBackward();
                        mainHandler.postDelayed(backspaceRepeatRunnable, REPEAT_INITIAL_DELAY);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mainHandler.removeCallbacks(backspaceRepeatRunnable);
                        return true;
                }
                return false;
            };
            backspaceButton.setOnTouchListener(backspaceTouch);
            backspaceNavButton.setOnTouchListener(backspaceTouch);
            backspaceButton.setOnClickListener(v -> deleteBackward());
            backspaceNavButton.setOnClickListener(v -> deleteBackward());

            spaceButton.setOnTouchListener((v, event) -> {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
            });
            backspaceButton.setOnClickListener(v -> deleteBackward());
                        mainHandler.postDelayed(spaceRepeatRunnable, REPEAT_INITIAL_DELAY);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mainHandler.removeCallbacks(spaceRepeatRunnable);
                        return true;
                }
                return false;
            });
            spaceButton.setOnClickListener(v -> insertSpace());

            enterButton.setOnClickListener(v -> {
                onTextEdited();
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) {
                    android.view.inputmethod.EditorInfo editorInfo = getCurrentInputEditorInfo();
                    if (editorInfo == null) {
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER));
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER));
                        return;
                    }
                    int imeOptions = editorInfo.imeOptions;
                    int action = imeOptions & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
                    boolean noEnterAction = (imeOptions & android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;

                    // If the editor flags IME_FLAG_NO_ENTER_ACTION (e.g. multi-line fields in
                    // messaging apps like Signal), or if there's no meaningful action, insert a
                    // newline. Otherwise perform the editor action (Go, Search, Send, etc.).
                    if (!noEnterAction && (
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)) {
                        ic.performEditorAction(action);
                    } else {
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER));
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER));
                    }
                }
            });

            recordContainer.setOnClickListener(v -> {
                if (!recordContainer.isEnabled()) return;

                // Check microphone permission
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    if (statusView != null) statusView.setText(R.string.ime_need_mic);
                    if (hintView != null) hintView.setText(R.string.ime_need_mic_hint);
                    return;
                }

                if (!isRecording && !ModelStore.hasAnyModel(this)) {
                    updateUiState();
                    return;
                }

                if (isRecording) {
                    finishCapture();
                } else {
                    if (isPauseAudioEnabled()) {
                        audioPauser.request(this);
                        pauseAudioActive = true;
                    }
                    startDictation();
                }
            });

            tintRecordButton(false);
            updateUiState();
            return view;
        } catch (Exception e) {
            Log.e(TAG, "Error in onCreateInputView", e);
            TextView errorView = new TextView(this);
            errorView.setText("Error loading keyboard: " + e.getMessage());
            return errorView;
        }
    }

    private void deleteBackward() {
        onTextEdited();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL));
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DEL));
        }
    }

    private void insertSpace() {
        onTextEdited();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(" ", 1);
        }
    }

    /**
     * Stops capture and hands the audio to transcription. Audio focus is
     * released right away, so paused media can resume while the (possibly
     * long) transcription runs.
     */
    private void finishCapture() {
        stopDictation();
        releaseAudioFocus();
        updateRecordButtonUI(false);
    }

    private void releaseAudioFocus() {
        if (pauseAudioActive) {
            audioPauser.abandon(this);
            pauseAudioActive = false;
        }
    }

    /**
     * Leaves the voice keyboard. There is no previous keyboard when ours was
     * picked in the system settings (common on Android TV) or after the input
     * method history was reset; then fall back to the next enabled keyboard,
     * and finally to the system picker, so the button never does nothing.
     */
    private void switchAwayFromVoiceKeyboard() {
        if (switchToLastKeyboard() || switchToNextKeyboard()) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showInputMethodPicker();
    }

    // InputMethodService#switchToPreviousInputMethod / #switchToNextInputMethod
    // only exist since API 28; older versions take the window token.
    @SuppressWarnings("deprecation")
    private boolean switchToLastKeyboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return switchToPreviousInputMethod();
            }
            IBinder token = imeWindowToken();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            return token != null && imm != null && imm.switchToLastInputMethod(token);
        } catch (RuntimeException e) {
            Log.w(TAG, "switching to the previous keyboard failed", e);
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private boolean switchToNextKeyboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return switchToNextInputMethod(false);
            }
            IBinder token = imeWindowToken();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            return token != null && imm != null && imm.switchToNextInputMethod(token, false);
        } catch (RuntimeException e) {
            Log.w(TAG, "switching to the next keyboard failed", e);
            return false;
        }
    }

    private IBinder imeWindowToken() {
        android.app.Dialog window = getWindow();
        if (window == null || window.getWindow() == null) return null;
        return window.getWindow().getAttributes().token;
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        boolean wasVisible = windowVisible;
        windowVisible = true;
        if (isRecording) {
            // A background recording is still running (record-in-background
            // setting): restore the recording UI.
            updateRecordButtonUI(true);
            return;
        }
        if (wasVisible) {
            // Not a real hidden -> shown transition (e.g. a cursor tap in the
            // text area); never auto-start a recording from here.
            return;
        }
        if (new File(getFilesDir(), "auto_record").exists()) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                if (isPauseAudioEnabled()) {
                    audioPauser.request(this);
                    pauseAudioActive = true;
                }
                startDictation();
            }
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        windowVisible = false;
        if (isRecording) {
            if (isStopOnHideEnabled()) {
                // Opt-in behavior: discard the recording when the keyboard hides.
                try {
                    cancelRecording(activeSessionId);
                } catch (Throwable t) {
                    Log.w(TAG, "cancelRecording failed, falling back to stopRecording", t);
                    try { stopRecording(activeSessionId); } catch (Throwable ignored) { }
                }
                updateRecordButtonUI(false);
            } else {
                // Default: keep recording in the background. If the target is
                // unavailable at completion, the result becomes a saved draft.
                return;
            }
        }
        releaseAudioFocus();
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        inputActive = isTextEditor(attribute);
        // A different field means the remembered offsets point at nothing, and a
        // selection mode left on from the last field would surprise the user.
        resetEditingState(attribute);
    }

    /**
     * Since Android 11 the keyboard also gets onStartInput for windows without
     * any text field (e.g. the launcher after pressing Home, or a browser
     * between page focus changes), with a placeholder EditorInfo. Text
     * committed there is silently lost, so it doesn't count as an editor.
     * Terminal-style views that really use TYPE_NULL still have a view id.
     */
    private static boolean isTextEditor(EditorInfo info) {
        return info != null && !(info.inputType == android.text.InputType.TYPE_NULL
                && info.initialSelStart < 0 && info.fieldId == 0);
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputActive = true;
        // Both the theme and the optional-key settings can change while this
        // (long-lived) keyboard service stays alive, so check them every time the
        // keyboard is about to be shown.
        boolean night = ThemePrefs.isNight(ThemePrefs.wrapForNight(this, ThemePrefs.getMode(this)));
        if (inputView != null && night != viewIsNight) {
            // A theme change needs a fresh inflate to re-resolve every attribute.
            cancelKeyRepeats();
            View rebuilt = onCreateInputView();
            setInputView(rebuilt);
            // The window already dispatched its insets to the old view; ask
            // for a new pass so the replacement gets its navigation-bar
            // padding (otherwise the bottom key row is cut off).
            rebuilt.requestApplyInsets();
        } else if (inputView != null
                && (isKbKeyTopEnabled() != viewKbKeyTop || isEditRowEnabled() != viewEditRow)) {
            // The keys are all inflated already, so this is only a visibility
            // change. Swapping in a whole new view here would leave the added row
            // undrawn, because the input window has already been sized.
            viewKbKeyTop = isKbKeyTopEnabled();
            viewEditRow = isEditRowEnabled();
            cancelKeyRepeats();
            applyKeyLayout(inputView);
        }
        renderRecovery();
    }

    @Override
    public void onFinishInput() {
        super.onFinishInput();
        inputActive = false;
    }

    private void startDictation() {
        // Keep the current result and retry identity until processing finishes.
        if (!sessionTerminal) return;
        activeSessionId = Math.max(activeSessionId + 1,
                Math.max(1, android.os.SystemClock.elapsedRealtimeNanos()));
        sessionTerminal = false;
        retryAttempted = false;
        dictationBuffer.reset(activeSessionId);
        sentencePauseSeconds = readSentencePauseSeconds();
        boolean started = false;
        try { started = startRecording(activeSessionId); }
        catch (Throwable t) { Log.e(TAG, "startRecording failed", t); }
        if (started) {
            updateRecordButtonUI(true);
        } else {
            sessionTerminal = true;
            updateRecordButtonUI(false);
        }
    }

    private void stopDictation() {
        if (activeSessionId > 0) stopRecording(activeSessionId);
        updateRecordButtonUI(false);
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
                candidatesStart, candidatesEnd);
        selStart = newSelStart;
        selEnd = newSelEnd;
        // Someone other than us moved the caret — the user tapped into the text,
        // or the app edited it. Both cycles remember a range and a snapshot of
        // the text that was in it, so continuing them would apply the old text
        // to the new selection.
        if (selectionChangePending) {
            selectionChangePending = false;
            expectedSelStart = newSelStart;
            expectedSelEnd = newSelEnd;
        } else if (newSelStart != expectedSelStart || newSelEnd != expectedSelEnd) {
            selectCycleStep = 0;
            caseCycleStep = 0;
        }
    }

    /**
     * Moves the selection and records where we put it, so the mirror above stays
     * in step and onUpdateSelection can recognise the change as ours.
     */
    private void setSelectionTracked(InputConnection ic, int start, int end) {
        ic.setSelection(start, end);
        selStart = expectedSelStart = start;
        selEnd = expectedSelEnd = end;
    }

    private void updateRecordButtonUI(boolean recording) {
        isRecording = recording;
        // Keep the screen awake while recording so it never sleeps mid-capture
        // and cuts the recording short. Cleared automatically once we stop.
        if (inputView != null) {
            inputView.setKeepScreenOn(recording);
        }
        tintRecordButton(recording);
        if (recording) {
            // With the editing keys on there is no room for the hint under the
            // mic, so the status line carries the instruction instead.
            statusView.setText(viewEditRow ? R.string.voice_listening
                    : R.string.ime_listening);
            hintView.setText(R.string.ime_tap_to_stop);
        } else {
            statusView.setText(R.string.voice_processing);
            hintView.setText(R.string.ime_tap_to_record);
            if (micLevelView != null) micLevelView.setLevel(0f);
        }
    }

    /** Tints the round record button + mic: idle = primary, recording = error. */
    private void tintRecordButton(boolean recording) {
        int circleAttr = recording
                ? com.google.android.material.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorPrimaryContainer;
        int iconAttr = recording
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorOnPrimaryContainer;
        if (recordCircle != null) {
            recordCircle.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(recordCircle, circleAttr)));
        }
        if (micIcon != null) {
            micIcon.setColorFilter(MaterialColors.getColor(micIcon, iconAttr));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        cleanupNative(this);
        releaseAudioFocus();
    }

    // Native methods
    private native void initNative(RustInputMethodService service);
    private native void cleanupNative(RustInputMethodService self);
    private native boolean startRecording(long sessionId);
    private native boolean stopRecording(long sessionId);
    private native boolean cancelRecording(long sessionId);
    private native boolean retryRecording(long sessionId);

    public void onDictationStatus(long sessionId, String status) {
        if (sessionId != activeSessionId) return;
        onStatusUpdate(status);
    }

    public void onAutoStop(long sessionId) {
        if (sessionId != activeSessionId || sessionTerminal) return;
        mainHandler.post(() -> {
            if (sessionId == activeSessionId && isRecording) stopDictation();
        });
    }

    public synchronized boolean onTranscriptPiece(long sessionId, long pieceSequence,
                                                   String text, float pauseBeforeSeconds) {
        return !sessionTerminal && dictationBuffer.accept(sessionId, pieceSequence, text,
                pauseBeforeSeconds, sentencePauseSeconds);
    }

    public void onDictationComplete(long sessionId, int outcome, String text, String error) {
        mainHandler.post(() -> finishDictation(sessionId, outcome, error));
    }

    private void finishDictation(long sessionId, int outcome, String error) {
        if (sessionId != activeSessionId || sessionTerminal) return;
        if (outcome == 1 && !retryAttempted) {
            retryAttempted = true;
            if (retryRecording(sessionId)) return;
        }
        sessionTerminal = true;
        if (outcome != 0) {
            dictationBuffer.discard();
            updateRecordButtonUI(false);
            releaseAudioFocus();
            if (pendingSwitchBack) finishSwitchBack(false);
            if (outcome == 1) cancelRecording(sessionId);
            if (outcome != 2 && statusView != null) {
                statusView.setText(error == null || error.isEmpty()
                        ? "Dictation could not be completed" : "Error: " + error);
            }
            return;
        }
        String completed = dictationBuffer.finish(sessionId);
        onTextTranscribed(completed);
    }

    public void onDictationLevel(long sessionId, float level) {
        if (sessionId == activeSessionId) onAudioLevel(level);
    }

    // Called from Rust
    public void onStatusUpdate(String status) {
        mainHandler.post(() -> {
            Log.d(TAG, "Status: " + status);
            lastStatus = status;
            updateUiState();
            if (pendingSwitchBack && status.startsWith("Error")) {
                finishSwitchBack(false);
            }
            if (status != null && status.startsWith("Error")) {
                releaseAudioFocus();
            }
        });
    }

    private void updateUiState() {
        boolean isLoading = lastStatus.contains("Loading") || lastStatus.contains("Initializing");
        boolean isWaiting = lastStatus.contains("Waiting");
        boolean isTranscribing = lastStatus.contains("Transcribing") || lastStatus.contains("Processing");
        boolean isError = lastStatus.startsWith("Error");
        boolean isReady = lastStatus.equals("Ready");
        boolean noModel = !isRecording && !ModelStore.hasAnyModel(this);

        // Don't show internal loading states to the user
        if (statusView != null && !isRecording) {
            if (isError && !lastStatus.equals(ModelStore.NO_MODEL_STATUS)) {
                statusView.setText(lastStatus);
            } else if (isTranscribing || isWaiting) {
                statusView.setText(R.string.voice_processing);
            } else if (noModel) {
                statusView.setText(R.string.no_model_title);
            } else {
                statusView.setText(R.string.ime_tap_to_record);
            }
        }

        // Hide progress bar - don't expose model loading to user
        if (progressBar != null) {
            progressBar.setVisibility(View.GONE);
        }

        // Disable the button only while busy. After an error it stays usable:
        // most errors are transient (no audio, storage was full while
        // extracting the model, mic busy), and the next attempt retries.
        if (recordContainer != null) {
            boolean disable = isTranscribing || isWaiting;
            recordContainer.setEnabled(!disable);
            recordContainer.setAlpha(disable ? 0.5f : 1.0f);
        }

        if (hintView != null && !isRecording) {
            hintView.setText(noModel ? R.string.ime_no_model_hint : R.string.ime_tap_to_record);
        }
        renderRecovery();
    }

    // Called from Rust
    public void onTextTranscribed(String text) {
        mainHandler.post(() -> {
            if (text == null || text.trim().isEmpty()) {
                // Nothing recognized — don't insert a stray space.
                updateRecordButtonUI(false);
                if (statusView != null) statusView.setText(R.string.voice_no_speech);
                releaseAudioFocus();
                if (pendingSwitchBack) {
                    finishSwitchBack(false);
                }
                return;
            }
            String committed = text + " ";
            pendingAutomaticSwitchBack = isSwitchBackEnabled();
            pendingDraft = pendingDraft == null
                    ? new PendingDictationDraft(PendingDictationDraft.PENDING, committed)
                    : pendingDraft.stageCurrent(committed);
            boolean staged = writePendingDraft(pendingDraft);
            boolean accepted = false;
            if (!staged) {
                recoveryMessage = "Could not save the latest dictation";
            } else if (inputActive && getCurrentInputConnection() != null) {
                recoveryMessage = pendingDraft.savedText.isEmpty()
                        ? null : "Older dictation stays saved";
                accepted = commitPendingDraft(false);
            }
            releaseAudioFocus();
            updateRecordButtonUI(false);
            if (statusView != null) statusView.setText(R.string.ime_tap_to_record);
            updateUiState();
            finishSwitchBack(accepted);
            pendingAutomaticSwitchBack = false;
        });
    }

    /** Fits dictated text to the field kind and the text around the cursor. */
    private String fitToEditor(InputConnection ic, String text) {
        EditorInfo editor = getCurrentInputEditorInfo();
        TextFitter.FieldKind kind = FieldKinds.of(editor);
        CharSequence before = null;
        CharSequence after = null;
        int caps = 0;
        if (kind == TextFitter.FieldKind.PROSE || kind == TextFitter.FieldKind.SEARCH) {
            // Editor context is optional. Unreadable context must not block insertion.
            try { before = ic.getTextBeforeCursor(64, 0); } catch (RuntimeException ignored) { }
            try { after = ic.getTextAfterCursor(16, 0); } catch (RuntimeException ignored) { }
            // Request only the field's modes. Requesting CHARACTERS unconditionally
            // makes Android report capitals even in the middle of ordinary prose.
            int requestedCaps = editor == null ? 0 : editor.inputType
                    & (TextFitter.CAP_MODE_CHARACTERS | TextFitter.CAP_MODE_WORDS
                    | TextFitter.CAP_MODE_SENTENCES);
            try { caps = ic.getCursorCapsMode(requestedCaps); }
            catch (RuntimeException ignored) { }
        }
        return TextFitter.fit(text, before, after, kind, caps).inserted();
    }

    /**
     * Inserts the retained dictation. Returns true only when the editor
     * confirmed the insertion; otherwise the text stays saved for recovery.
     */
    private boolean commitPendingDraft(boolean includeSaved) {
        if (pendingDraft == null) return false;
        if (!includeSaved && (!pendingDraft.hasCurrent() || pendingDraft.text.isEmpty())) return false;
        String textToCommit = includeSaved ? pendingDraft.recoveryText() : pendingDraft.text;
        if (textToCommit.isEmpty()) return false;
        InputConnection ic = getCurrentInputConnection();
        if (!inputActive || ic == null) {
            recoveryMessage = "No text field is available";
            renderRecovery();
            return false;
        }

        // Dictating over a selection replaces it, so any selection mode or
        // remembered range has served its purpose by now.
        onTextEdited();

        PendingDictationDraft original = pendingDraft;
        PendingDictationDraft attempted = includeSaved
                ? original.asSingleAttempt()
                : original.withState(PendingDictationDraft.ATTEMPTED);
        pendingDraft = attempted;
        if (!writePendingDraft(attempted)) {
            pendingDraft = original;
            recoveryMessage = "Could not save the insertion attempt. Text was not sent.";
            renderRecovery();
            return false;
        }

        String inserted = fitToEditor(ic, attempted.text);
        EditorSnapshot before = readEditorSnapshot(ic);
        boolean accepted;
        try {
            accepted = ic.commitText(inserted, 1);
        } catch (Throwable t) {
            Log.w(TAG, "editor commit failed", t);
            recoveryMessage = "Editor write failed; text may already be inserted";
            renderRecovery();
            return false;
        }
        if (!accepted) {
            pendingDraft = original;
            writePendingDraft(original);
            recoveryMessage = "Editor rejected dictated text";
            renderRecovery();
            return false;
        }

        EditorSnapshot after = readEditorSnapshot(ic);
        if (!EditorSnapshot.isConfirmedCommit(before, after, inserted)) {
            recoveryMessage = "Editor did not confirm the write; text may already be inserted";
            renderRecovery();
            return false;
        }

        rememberDictation(after, inserted);
        selectTranscriptionIfEnabled(ic, inserted, after);
        if (includeSaved) {
            if (clearPendingDraft()) recoveryMessage = null;
            return true;
        }

        PendingDictationDraft remaining = attempted.withoutCurrent();
        if (remaining.isEmpty()) {
            if (clearPendingDraft()) recoveryMessage = null;
        } else {
            pendingDraft = remaining;
            if (writePendingDraft(remaining)) {
                recoveryMessage = "Older dictation stays saved";
                renderRecovery();
            } else {
                pendingDraft = attempted;
                recoveryMessage = "Could not clear the delivered copy; it may be shown again";
                renderRecovery();
            }
        }
        return true;
    }

    // Remembered so the select key can offer "just what I dictated" before
    // falling back to the whole field.
    private void rememberDictation(EditorSnapshot after, String inserted) {
        if (!viewEditRow || after == null || !after.hasValidSelection()) return;
        int end = after.globalSelectionStart();
        int start = end - inserted.length();
        lastDictationStart = start >= 0 ? start : -1;
        lastDictationEnd = start >= 0 ? end : -1;
    }

    // Highlights the inserted text so one backspace removes it
    // (select_transcription setting).
    private void selectTranscriptionIfEnabled(
            InputConnection ic, String committed, EditorSnapshot snapshot) {
        if (pendingSwitchBack || pendingAutomaticSwitchBack
                || !new File(getFilesDir(), "select_transcription").exists()) return;
        if (snapshot == null || !snapshot.hasValidSelection()) return;
        int end = snapshot.globalSelectionStart();
        int start = end - committed.length();
        if (start < 0) return;
        try {
            ic.setSelection(start, end);
        } catch (Throwable t) {
            Log.w(TAG, "Could not select transcribed text", t);
        }
    }

    private EditorSnapshot readEditorSnapshot(InputConnection ic) {
        try {
            android.view.inputmethod.ExtractedTextRequest request =
                    new android.view.inputmethod.ExtractedTextRequest();
            request.hintMaxChars = 1024 * 1024;
            android.view.inputmethod.ExtractedText extracted = ic.getExtractedText(request, 0);
            if (extracted == null || extracted.text == null) return null;
            return new EditorSnapshot(extracted.text.toString(), extracted.startOffset,
                    extracted.selectionStart, extracted.selectionEnd);
        } catch (Throwable t) {
            return null;
        }
    }

    private PendingDictationDraft readPendingDraft() {
        try {
            PendingDictationDraft restored = PendingDictationDraft.decode(pendingDraftFile.readFully());
            if (restored == null) {
                recoveryReadError = "Saved dictation is damaged. Discard it to remove it.";
                Log.e(TAG, "pending dictation record is malformed");
            }
            return restored;
        } catch (FileNotFoundException e) {
            if (!pendingDraftArtifactsExist()) return null;
            recoveryReadError = "Saved dictation could not be read. Discard it to remove it.";
            Log.e(TAG, "pending dictation artifacts cannot be opened", e);
            return null;
        } catch (Throwable t) {
            recoveryReadError = "Saved dictation could not be read. Discard it to remove it.";
            Log.e(TAG, "could not read pending dictation", t);
            return null;
        }
    }

    private boolean writePendingDraft(PendingDictationDraft draft) {
        FileOutputStream output = null;
        try {
            output = pendingDraftFile.startWrite();
            output.write(draft.encode());
            pendingDraftFile.finishWrite(output);
            output = null;
            PendingDictationDraft check = PendingDictationDraft.decode(pendingDraftFile.readFully());
            boolean matches = draft.sameAs(check);
            if (matches) recoveryReadError = null;
            return matches;
        } catch (Throwable t) {
            if (output != null) pendingDraftFile.failWrite(output);
            Log.e(TAG, "could not persist pending dictation", t);
            return false;
        }
    }

    private boolean clearPendingDraft() {
        try {
            pendingDraftFile.delete();
        } catch (Throwable t) {
            Log.e(TAG, "could not delete pending dictation", t);
        }
        if (pendingDraftArtifactsExist()) {
            recoveryMessage = "Could not clear saved dictation. It may already be inserted.";
            renderRecovery();
            return false;
        }
        pendingDraft = null;
        recoveryReadError = null;
        renderRecovery();
        return true;
    }

    private boolean pendingDraftArtifactsExist() {
        File base = pendingDraftFile.getBaseFile();
        return base.exists() || new File(base.getPath() + ".bak").exists()
                || new File(base.getPath() + ".new").exists();
    }

    private boolean hasUnresolvedDraft() {
        return pendingDraft != null || recoveryReadError != null;
    }

    private void renderRecovery() {
        if (recoveryPanel == null) return;
        if (!hasUnresolvedDraft()) {
            recoveryPanel.setVisibility(View.GONE);
            return;
        }
        recoveryPanel.setVisibility(View.VISIBLE);
        if (pendingDraft == null) {
            if (!isRecording && statusView != null) statusView.setText(recoveryReadError);
            insertButton.setVisibility(View.GONE);
            copyButton.setVisibility(View.GONE);
            discardButton.setVisibility(View.VISIBLE);
            return;
        }
        String label = recoveryMessage != null ? recoveryMessage
                : pendingDraft.mayAlreadyBeDelivered()
                ? "Delivery is uncertain; this text may already be in the field"
                : "Saved dictation";
        if (!isRecording && statusView != null) statusView.setText(label);
        insertButton.setText(pendingDraft.mayAlreadyBeDelivered()
                ? R.string.dictation_insert_again : R.string.dictation_insert);
        insertButton.setVisibility(isInsertButtonEnabled() ? View.VISIBLE : View.GONE);
        copyButton.setVisibility(View.VISIBLE);
        discardButton.setVisibility(View.VISIBLE);
    }

    private void insertPendingDraft() {
        commitPendingDraft(true);
        updateUiState();
    }

    private void copyPendingDraft() {
        if (pendingDraft == null) return;
        try {
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) throw new IllegalStateException("clipboard unavailable");
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                    "dictation", pendingDraft.recoveryText()));
            recoveryMessage = "Dictation copied. Discard it when safe.";
        } catch (Throwable t) {
            recoveryMessage = "Could not copy dictation";
            Log.w(TAG, "clipboard write failed", t);
        }
        renderRecovery();
    }

    private void discardPendingDraft() {
        if (clearPendingDraft()) recoveryMessage = null;
        updateUiState();
    }

    private void finishSwitchBack(boolean insertionAccepted) {
        if (!KeyboardReturnPolicy.shouldSwitch(
                pendingSwitchBack, pendingAutomaticSwitchBack, insertionAccepted)) return;
        pendingSwitchBack = false;
        pendingAutomaticSwitchBack = false;
        switchAwayFromVoiceKeyboard();
    }

    public void onAudioLevel(float level) {
        if (micLevelView != null) {
            mainHandler.post(() -> micLevelView.setLevel(level));
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Shows the keys the user has opted into. Every key is inflated either way
     * (see ime_layout.xml), so this only flips visibility — no findViewById can
     * come back null for an arrangement that isn't in use.
     */
    private void applyKeyLayout(View view) {
        view.findViewById(R.id.ime_switch_keyboard_top)
                .setVisibility(viewKbKeyTop ? View.VISIBLE : View.GONE);
        switchKeyboardButton.setVisibility(viewKbKeyTop ? View.GONE : View.VISIBLE);

        view.findViewById(R.id.ime_nav_row).setVisibility(viewEditRow ? View.VISIBLE : View.GONE);
        selectButton.setVisibility(viewEditRow ? View.VISIBLE : View.GONE);
        commaButton.setVisibility(viewEditRow ? View.VISIBLE : View.GONE);
        periodButton.setVisibility(viewEditRow ? View.VISIBLE : View.GONE);
        // Backspace moved up to the cursor row; the status line takes over the
        // hint's "tap to stop" duty.
        view.findViewById(R.id.ime_backspace)
                .setVisibility(viewEditRow ? View.GONE : View.VISIBLE);
        hintView.setVisibility(viewEditRow ? View.GONE : View.VISIBLE);

        // Enter ends the bottom row once backspace leaves it, so drop the
        // trailing gap that would otherwise sit against the edge.
        LinearLayout.LayoutParams enterParams =
                (LinearLayout.LayoutParams) enterButton.getLayoutParams();
        enterParams.width = dp(viewEditRow ? 52 : 64);
        enterParams.setMarginEnd(viewEditRow ? 0 : dp(8));
        enterButton.setLayoutParams(enterParams);

        // The optional rows take their height out of the record area rather than
        // adding to it, so the keyboard never grows and shoves the host app's
        // layout upward.
        android.view.ViewGroup.LayoutParams recordParams = recordArea.getLayoutParams();
        recordParams.height = dp(viewEditRow ? 124 : (viewKbKeyTop ? 176 : 200));
        recordArea.setLayoutParams(recordParams);
    }

    /** Click handlers for the optional cursor, selection and punctuation keys. */
    private void wireEditingKeys() {
        charLeftButton.setOnTouchListener(cursorRepeatListener(-1));
        charRightButton.setOnTouchListener(cursorRepeatListener(1));

        wordLeftButton.setOnClickListener(v -> moveCaret(-1, BY_WORD));
        wordRightButton.setOnClickListener(v -> moveCaret(1, BY_WORD));
        // Holding a word key overshoots to the paragraph edge. This is why the
        // word keys don't repeat on hold the way the character keys do.
        wordLeftButton.setOnLongClickListener(v -> {
            moveCaret(-1, BY_PARAGRAPH);
            return true;
        });
        wordRightButton.setOnLongClickListener(v -> {
            moveCaret(1, BY_PARAGRAPH);
            return true;
        });

        selectButton.setOnClickListener(v -> onSelectKey());
        // Returning true both consumes the click that would otherwise follow on
        // release and gets the long-press haptic for free.
        selectButton.setOnLongClickListener(v -> {
            toggleSelectionMode();
            return true;
        });

        shiftButton.setOnClickListener(v -> onCaseKey());

        commaButton.setOnClickListener(v -> commitCharacter(","));
        periodButton.setOnClickListener(v -> commitCharacter("."));
        commaButton.setOnLongClickListener(v -> {
            commitCharacter("?");
            return true;
        });
        periodButton.setOnLongClickListener(v -> {
            commitCharacter("!");
            return true;
        });
    }

    /**
     * Hold-to-repeat for one cursor key. The runnable is created once and owned
     * by that key, mirroring the backspace and space keys: a runnable created
     * per touch and stored in a field shared with the opposite key is orphaned
     * when the other key is pressed, and then repeats until the process dies.
     */
    private View.OnTouchListener cursorRepeatListener(int direction) {
        Runnable repeat = new Runnable() {
            @Override
            public void run() {
                moveCaret(direction, BY_CHAR);
                mainHandler.postDelayed(this, REPEAT_INTERVAL);
            }
        };
        if (direction < 0) {
            charLeftRepeatRunnable = repeat;
        } else {
            charRightRepeatRunnable = repeat;
        }
        return (v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    moveCaret(direction, BY_CHAR);
                    mainHandler.postDelayed(repeat, REPEAT_INITIAL_DELAY);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mainHandler.removeCallbacks(repeat);
                    return true;
            }
            return false;
        };
    }

    private void cancelKeyRepeats() {
        if (backspaceRepeatRunnable != null) mainHandler.removeCallbacks(backspaceRepeatRunnable);
        if (spaceRepeatRunnable != null) mainHandler.removeCallbacks(spaceRepeatRunnable);
        if (charLeftRepeatRunnable != null) mainHandler.removeCallbacks(charLeftRepeatRunnable);
        if (charRightRepeatRunnable != null) mainHandler.removeCallbacks(charRightRepeatRunnable);
    }

    private static final int BY_CHAR = 0;
    private static final int BY_WORD = 1;
    private static final int BY_PARAGRAPH = 2;

    /**
     * Moves the caret, or extends the selection while selection mode is on.
     * With a selection but no selection mode the keys collapse it to the edge
     * they point at, which is what every text editor does.
     */
    private void moveCaret(int direction, int granularity) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        selectCycleStep = 0;
        caseCycleStep = 0;

        if (!selectionMode && selStart != selEnd) {
            int edge = direction > 0 ? Math.max(selStart, selEnd) : Math.min(selStart, selEnd);
            setSelectionTracked(ic, edge, edge);
            updateEditingKeyTints();
            return;
        }

        // A plain character step is best left to the editor: it knows where the
        // text ends and needs no round trip to read it.
        if (granularity == BY_CHAR && !selectionMode) {
            sendDownUpKeyEvents(direction > 0
                    ? android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                    : android.view.KeyEvent.KEYCODE_DPAD_LEFT);
            return;
        }

        int caret = selectionMode && selStart != selectionAnchor ? selStart : selEnd;
        int target;
        if (granularity == BY_CHAR) {
            // Extending past the last character: setSelection would be ignored
            // out of range and no correction would arrive, so the mirrored end
            // would drift past the text and the opposite key would look dead.
            if (direction > 0 && caret >= selEnd) {
                CharSequence after = ic.getTextAfterCursor(1, 0);
                if (after == null || after.length() == 0) return;
            }
            target = Math.max(0, caret + direction);
        } else {
            android.view.inputmethod.ExtractedTextRequest req =
                    new android.view.inputmethod.ExtractedTextRequest();
            // Bound what the editor has to marshal; startOffset below puts the
            // window back into whole-field coordinates.
            req.hintMaxChars = EDIT_TEXT_WINDOW;
            android.view.inputmethod.ExtractedText et = ic.getExtractedText(req, 0);
            if (et == null || et.text == null) {
                // Password fields and editors with their own text handling don't
                // extract; fall back to a character step rather than doing nothing.
                target = Math.max(0, caret + direction);
            } else {
                int offset = Math.max(0, et.startOffset);
                String text = et.text.toString();
                int local = Math.max(0, Math.min(text.length(), caret - offset));
                target = offset + (granularity == BY_WORD
                        ? wordBoundary(text, local, direction)
                        : paragraphEdge(text, local, direction));
            }
        }

        if (selectionMode) {
            setSelectionTracked(ic, Math.min(selectionAnchor, target),
                    Math.max(selectionAnchor, target));
        } else {
            setSelectionTracked(ic, target, target);
        }
    }

    /**
     * Next word boundary in {@code text} from {@code from}. Separator runs are
     * skipped so that a jump always lands on a word rather than on the space
     * before it. BreakIterator does the locale-specific part.
     */
    private int wordBoundary(String text, int from, int direction) {
        BreakIterator it = BreakIterator.getWordInstance(Locale.getDefault());
        it.setText(text);
        int pos = from;
        while (true) {
            int next = direction < 0 ? it.preceding(pos) : it.following(pos);
            if (next == BreakIterator.DONE) return direction < 0 ? 0 : text.length();
            if (hasLetterOrDigit(text, Math.min(pos, next), Math.max(pos, next))) return next;
            pos = next;
        }
    }

    private boolean hasLetterOrDigit(String text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) return true;
        }
        return false;
    }

    /** Start or end of the current paragraph; the whole field if it has no newlines. */
    private int paragraphEdge(String text, int from, int direction) {
        if (direction < 0) {
            int nl = text.lastIndexOf('\n', Math.max(0, from - 1));
            return nl < 0 ? 0 : nl + 1;
        }
        int nl = text.indexOf('\n', from);
        return nl < 0 ? text.length() : nl;
    }

    /**
     * Select key: successive taps widen the selection from the last dictation to
     * the whole field, then put the caret back where the cycle started.
     */
    private void onSelectKey() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        caseCycleStep = 0;
        if (selectionMode) {
            // Also the way out of selection mode, so the key is never a dead end.
            selectionMode = false;
            updateEditingKeyTints();
            return;
        }

        if (selectCycleStep == 0) selectCycleCaret = selStart;
        selectCycleStep++;

        if (selectCycleStep == 1) {
            if (lastDictationStart >= 0 && lastDictationEnd > lastDictationStart) {
                setSelectionTracked(ic, lastDictationStart, lastDictationEnd);
                return;
            }
            // Nothing dictated into this field yet, so there is no first step.
            selectCycleStep = 2;
        }
        if (selectCycleStep == 2) {
            ic.performContextMenuAction(android.R.id.selectAll);
            selectionChangePending = true;
            return;
        }
        selectCycleStep = 0;
        setSelectionTracked(ic, selectCycleCaret, selectCycleCaret);
    }

    /** Long-press on the select key: the cursor keys start selecting instead of moving. */
    private void toggleSelectionMode() {
        InputConnection ic = getCurrentInputConnection();
        selectionMode = !selectionMode;
        selectCycleStep = 0;
        caseCycleStep = 0;
        if (selectionMode) {
            selectionAnchor = selStart;
            if (ic != null && selStart != selEnd) {
                setSelectionTracked(ic, selStart, selStart);
            }
        }
        updateEditingKeyTints();
    }

    /**
     * Case key: capitalized, then upper, then lower. Each step is derived from
     * the text as it was before the cycle started — capitalizing text that is
     * already uppercase would otherwise be a no-op. Does nothing without a
     * selection.
     */
    private void onCaseKey() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || selStart == selEnd) return;
        CharSequence selected = ic.getSelectedText(0);
        if (selected == null || selected.length() == 0) return;

        if (caseCycleStep == 0) caseCycleOriginal = selected.toString();
        caseCycleStep++;
        String out;
        if (caseCycleStep == 1) {
            out = capitalizeWords(caseCycleOriginal);
        } else if (caseCycleStep == 2) {
            out = caseCycleOriginal.toUpperCase(Locale.getDefault());
        } else {
            out = caseCycleOriginal.toLowerCase(Locale.getDefault());
            caseCycleStep = 0;
        }

        int start = Math.min(selStart, selEnd);
        // commitText replaces the selection and leaves the caret after it, so the
        // selection has to be restored for the next step of the cycle. Batched so
        // the field doesn't flicker in between.
        ic.beginBatchEdit();
        ic.commitText(out, 1);
        setSelectionTracked(ic, start, start + out.length());
        ic.endBatchEdit();
        updateEditingKeyTints();
    }

    private String capitalizeWords(String text) {
        StringBuilder out = new StringBuilder(text.toLowerCase(Locale.getDefault()));
        boolean atWordStart = true;
        for (int i = 0; i < out.length(); i++) {
            char c = out.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                if (atWordStart) out.setCharAt(i, Character.toUpperCase(c));
                atWordStart = false;
            } else {
                atWordStart = true;
            }
        }
        return out.toString();
    }

    private void commitCharacter(String character) {
        onTextEdited();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(character, 1);
    }

    /**
     * Any edit leaves the remembered offsets pointing at text that has moved, and
     * ends the modes anchored to it — including selection mode, so a stray
     * cursor key can't start selecting long after the user forgot it was on.
     */
    private void onTextEdited() {
        lastDictationStart = -1;
        lastDictationEnd = -1;
        selectCycleStep = 0;
        caseCycleStep = 0;
        if (selectionMode) {
            selectionMode = false;
            updateEditingKeyTints();
        }
    }

    /**
     * Starts the editing keys over for a newly focused field: the cycles forget
     * what they were doing, and the caret mirror adopts the offsets the editor
     * reports for itself. Seeding it matters because onUpdateSelection is not
     * guaranteed to arrive before the first key press — a WebView or a custom
     * editor may never send one — and a key acting on the previous field's
     * offsets would move the caret somewhere the user never was.
     */
    private void resetEditingState(EditorInfo attribute) {
        selectionMode = false;
        selectCycleStep = 0;
        caseCycleStep = 0;
        caseCycleOriginal = null;
        lastDictationStart = -1;
        lastDictationEnd = -1;
        // EditorInfo reports -1 when it does not know where the caret is; the
        // start of the field is the one offset that is valid in every field.
        int start = attribute == null ? -1 : attribute.initialSelStart;
        int end = attribute == null ? -1 : attribute.initialSelEnd;
        if (start < 0 || end < 0) {
            start = 0;
            end = 0;
        }
        selStart = expectedSelStart = start;
        selEnd = expectedSelEnd = end;
        selectionChangePending = false;
        updateEditingKeyTints();
    }

    /** Accents the keys whose behaviour is currently modified. */
    private void updateEditingKeyTints() {
        if (!viewEditRow) return;
        tintKey(selectButton, selectionMode, true);
        tintKey(wordLeftButton, selectionMode, false);
        tintKey(charLeftButton, selectionMode, false);
        tintKey(charRightButton, selectionMode, false);
        tintKey(wordRightButton, selectionMode, false);
        tintKey(shiftButton, caseCycleStep > 0, false);
        // The bar under the arrow is the caps-lock convention, so it belongs to
        // the all-uppercase step alone.
        if (shiftButton instanceof android.widget.ImageView) {
            ((android.widget.ImageView) shiftButton).setImageResource(
                    caseCycleStep == 2 ? R.drawable.ic_shift_lock : R.drawable.ic_shift);
        }
    }

    /** Tonal key state: {@code strong} is the primary pair the record button uses. */
    private void tintKey(View key, boolean active, boolean strong) {
        if (key == null) return;
        int background;
        int foreground;
        if (!active) {
            background = com.google.android.material.R.attr.colorSurfaceContainerHighest;
            foreground = com.google.android.material.R.attr.colorOnSurfaceVariant;
        } else if (strong) {
            background = com.google.android.material.R.attr.colorPrimaryContainer;
            foreground = com.google.android.material.R.attr.colorOnPrimaryContainer;
        } else {
            background = com.google.android.material.R.attr.colorSecondaryContainer;
            foreground = com.google.android.material.R.attr.colorOnSecondaryContainer;
        }
        key.setBackgroundTintList(
                ColorStateList.valueOf(MaterialColors.getColor(key, background)));
        if (key instanceof android.widget.ImageView) {
            ((android.widget.ImageView) key)
                    .setColorFilter(MaterialColors.getColor(key, foreground));
        }
    }

    private boolean isPauseAudioEnabled() {
        return new File(getFilesDir(), "pause_audio").exists();
    }

    /** Automatic return is default ON; the marker file is the opt-out. */
    private boolean isSwitchBackEnabled() {
        return !new File(getFilesDir(), "no_switch_back").exists();
    }

    /**
     * The status-row keyboard key. Implied by the editing keys, which need the
     * bottom row for punctuation — so a marker pair left out of sync by an older
     * install still produces a usable keyboard.
     */
    private boolean isKbKeyTopEnabled() {
        return new File(getFilesDir(), "ime_kb_key_top").exists() || isEditRowEnabled();
    }

    private boolean isEditRowEnabled() {
        return new File(getFilesDir(), "ime_edit_row").exists();
    }

    /** "Record in background" is default ON; the marker file is the opt-out. */
    private boolean isStopOnHideEnabled() {
        return new File(getFilesDir(), "stop_on_hide").exists();
    }

    /** The recovery panel remains useful with Insert hidden: Copy and Discard stay available. */
    private boolean isInsertButtonEnabled() {
        return !new File(getFilesDir(), "no_insert_button").exists();
    }

    private float readSentencePauseSeconds() {
        File file = new File(getFilesDir(), "pause_sentence_seconds");
        if (!file.exists()) return PieceJoiner.DEFAULT_SENTENCE_PAUSE_SECONDS;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.FileReader(file))) {
            float value = Float.parseFloat(reader.readLine());
            return Float.isFinite(value) && value >= 1.5f && value <= 8.0f
                    ? value : PieceJoiner.DEFAULT_SENTENCE_PAUSE_SECONDS;
        } catch (Throwable t) {
            return PieceJoiner.DEFAULT_SENTENCE_PAUSE_SECONDS;
        }
    }
}
