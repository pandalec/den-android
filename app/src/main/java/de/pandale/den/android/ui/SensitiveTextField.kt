package de.pandale.den.android.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged

@Composable
internal fun SensitiveTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    inputId: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: @Composable (() -> Unit)? = null,
    multiline: Boolean = false,
) {
    val currentOnValueChange = rememberUpdatedState(onValueChange)
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) colors.error else colors.onSurfaceVariant,
        )
        AndroidView(
            factory = { context ->
                SecureEditText(context, multiline).apply {
                    id = inputId
                    // View restoration must not push stale secure text into a fresh ViewModel.
                    isSaveEnabled = false
                    contentDescription = label
                    doAfterTextChanged { editable ->
                        if (!updatingFromState) {
                            currentOnValueChange.value.invoke(editable?.toString().orEmpty())
                        }
                    }
                }
            },
            update = { view ->
                view.isEnabled = enabled
                view.contentDescription = label
                view.setSecureColors(
                    textColor = colors.onSurface.toArgb(),
                    outlineColor = colors.outline.toArgb(),
                    focusedOutlineColor = colors.primary.toArgb(),
                    errorOutlineColor = colors.error.toArgb(),
                    error = isError,
                )
                view.setExternalText(value)
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .heightIn(min = if (multiline) 112.dp else 56.dp)
                .testTag(label),
        )
        if (supportingText != null) {
            Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                supportingText()
            }
        }
    }
}

private class SecureEditText(
    context: Context,
    private val multilineInput: Boolean,
) : EditText(context) {
    private val outline = GradientDrawable()
    private var outlineColor = Color.GRAY
    private var focusedOutlineColor = Color.BLACK
    private var errorOutlineColor = Color.RED
    private var error = false
    var updatingFromState = false
        private set

    init {
        background = outline
        outline.cornerRadius = dp(4).toFloat()
        outline.setColor(Color.TRANSPARENT)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        gravity = if (multilineInput) {
            Gravity.TOP or Gravity.START
        } else {
            Gravity.CENTER_VERTICAL or Gravity.START
        }
        typeface = if (multilineInput) Typeface.MONOSPACE else Typeface.DEFAULT
        setTextSize(if (multilineInput) 12f else 16f)
        setSingleLine(!multilineInput)
        minLines = if (multilineInput) 4 else 1
        maxLines = if (multilineInput) Int.MAX_VALUE else 1
        setHorizontallyScrolling(!multilineInput)
        inputType = secureInputType(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        transformationMethod = PasswordTransformationMethod.getInstance()
        imeOptions = secureImeOptions(
            if (multilineInput) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_DONE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        updateOutline()
    }

    fun setExternalText(value: String) {
        if (text.toString() == value) return
        updatingFromState = true
        try {
            setText(value)
            setSelection(value.length)
        } finally {
            updatingFromState = false
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        outAttrs.inputType = secureInputType(outAttrs.inputType)
        outAttrs.imeOptions = secureImeOptions(outAttrs.imeOptions)
        outAttrs.initialCapsMode = 0
        return connection
    }

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: Rect?,
    ) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        updateOutline()
    }

    fun setSecureColors(
        textColor: Int,
        outlineColor: Int,
        focusedOutlineColor: Int,
        errorOutlineColor: Int,
        error: Boolean,
    ) {
        setTextColor(textColor)
        setHintTextColor(outlineColor)
        this.outlineColor = outlineColor
        this.focusedOutlineColor = focusedOutlineColor
        this.errorOutlineColor = errorOutlineColor
        this.error = error
        updateOutline()
    }

    private fun secureInputType(base: Int): Int {
        var result = (base and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (multilineInput) {
            result = result or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        return result
    }

    private fun secureImeOptions(base: Int): Int {
        var result = base or EditorInfo.IME_FLAG_NO_FULLSCREEN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            result = result or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        return result
    }

    private fun updateOutline() {
        val color = if (error) {
            errorOutlineColor
        } else if (isFocused) {
            focusedOutlineColor
        } else {
            outlineColor
        }
        outline.setStroke(if (isFocused) dp(2) else dp(1), color)
        invalidate()
    }

    private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)
}
