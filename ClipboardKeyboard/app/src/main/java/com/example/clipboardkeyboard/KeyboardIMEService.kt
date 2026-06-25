package com.example.clipboardkeyboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.*

class KeyboardIMEService : InputMethodService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: ClipboardRepository
    private lateinit var keyboardView: KeyboardView
    private var clipboardManager: ClipboardManager? = null
    private var vibrator: Vibrator? = null

    // Track text we just copied to system clipboard so we don't re-add it
    private var pendingSystemCopyText: String? = null

    override fun onCreate() {
        super.onCreate()
        val db = ClipboardDatabase.getDatabase(applicationContext)
        repository = ClipboardRepository(db.clipboardDao())
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        setupClipboardListener()
    }

    private fun setupClipboardListener() {
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener {
            val text = clipboardManager?.primaryClip?.getItemAt(0)?.text?.toString()
            if (!text.isNullOrBlank() && text != pendingSystemCopyText) {
                serviceScope.launch {
                    repository.addItem(text)
                }
            }
            pendingSystemCopyText = null
        }
    }

    override fun onCreateInputView(): View {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_ClipboardKeyboard)
        keyboardView = KeyboardView(themedContext, repository, serviceScope)
        keyboardView.onKeyPress = { key -> handleKey(key) }
        keyboardView.onPasteFromClipboard = { pasteNextFromQueue() }
        keyboardView.onItemPaste = { item -> pasteAndConsumeItem(item) }
        return keyboardView.rootView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        keyboardView.reset()
    }

    // Called when user taps an item in the clipboard panel
    private fun pasteAndConsumeItem(item: ClipboardItem) {
        serviceScope.launch {
            val ic = currentInputConnection ?: return@launch
            // 1. Paste the text into the active text field
            ic.commitText(item.text, 1)
            vibrate()
            // 2. Delete from history, get next item
            val nextItem = repository.consumeItem(item)
            // 3. Auto-copy next item to system clipboard
            if (nextItem != null) {
                copyToSystemClipboard(nextItem.text)
            }
        }
    }

    // Called when user taps "Paste Next" button
    private fun pasteNextFromQueue() {
        serviceScope.launch {
            val item = repository.getNextQueueItem() ?: return@launch
            val ic = currentInputConnection ?: return@launch
            // 1. Paste the text
            ic.commitText(item.text, 1)
            vibrate()
            // 2. Delete from history, get next item
            val nextItem = repository.consumeItem(item)
            // 3. Auto-copy next item to system clipboard
            if (nextItem != null) {
                copyToSystemClipboard(nextItem.text)
            }
        }
    }

    // Copy text to system clipboard without triggering the listener to re-add it
    private fun copyToSystemClipboard(text: String) {
        pendingSystemCopyText = text
        val clip = ClipData.newPlainText("next_clipboard_item", text)
        clipboardManager?.setPrimaryClip(clip)
    }

    private fun handleKey(key: KeyAction) {
        vibrate()
        val ic = currentInputConnection ?: return
        when (key) {
            is KeyAction.Character -> ic.commitText(key.char, 1)
            is KeyAction.Delete -> {
                val selected = ic.getSelectedText(0)
                if (selected.isNullOrEmpty()) {
                    ic.deleteSurroundingText(1, 0)
                } else {
                    ic.commitText("", 1)
                }
            }
            is KeyAction.Enter -> {
                val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
                    ?: EditorInfo.IME_ACTION_NONE
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.performEditorAction(action)
                } else {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
            }
            is KeyAction.Space -> ic.commitText(" ", 1)
            is KeyAction.Paste -> pasteNextFromQueue()
        }
    }

    private fun vibrate() {
        vibrator?.vibrate(VibrationEffect.createOneShot(15, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}

sealed class KeyAction {
    data class Character(val char: String) : KeyAction()
    object Delete : KeyAction()
    object Enter : KeyAction()
    object Space : KeyAction()
    object Paste : KeyAction()
}
