package jp.solutus.skydiveremote.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val QuickTextPanelDark = Color(0xFF141923)
private val QuickTextCardDark = Color(0xFF1C2331)
private val QuickTextAccentBlue = Color(0xFF3B82F6)
private val QuickTextBorderDark = Color(0xFF263042)
private val QuickTextPrimary = Color(0xFFF3F4F6)
private val QuickTextMuted = Color(0xFF9CA3AF)

private data class QuickKeySpec(
    val label: String,
    val keyName: String
)

private val DefaultQuickKeys = listOf(
    QuickKeySpec(label = "Enter", keyName = "enter"),
    QuickKeySpec(label = "⌫", keyName = "backspace"),
    QuickKeySpec(label = "Tab", keyName = "tab"),
    QuickKeySpec(label = "Esc", keyName = "escape")
)

/**
 * Dark-styled Material3 text & special-key input sheet/dialog for sending Japanese/English text
 * and navigation/control keys to the connected Mac host.
 */
@Composable
fun QuickTextBarOrDialog(
    onSendText: (text: String, submitReturn: Boolean) -> Unit,
    onSendKey: (keyName: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    asDialog: Boolean = true,
    initialSubmitReturn: Boolean = true
) {
    if (asDialog) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            QuickTextCardContent(
                onSendText = onSendText,
                onSendKey = onSendKey,
                onDismiss = onDismiss,
                enabled = enabled,
                initialSubmitReturn = initialSubmitReturn,
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
            )
        }
    } else {
        QuickTextCardContent(
            onSendText = onSendText,
            onSendKey = onSendKey,
            onDismiss = onDismiss,
            enabled = enabled,
            initialSubmitReturn = initialSubmitReturn,
            modifier = modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun QuickTextCardContent(
    onSendText: (text: String, submitReturn: Boolean) -> Unit,
    onSendKey: (keyName: String) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean,
    initialSubmitReturn: Boolean,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val focusRequester = remember { FocusRequester() }
    var text by rememberSaveable { mutableStateOf("") }
    var submitWithReturn by rememberSaveable { mutableStateOf(initialSubmitReturn) }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    fun submitCurrentText() {
        if (!enabled || text.isEmpty()) return
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
        onSendText(text, submitWithReturn)
        text = ""
    }

    Surface(
        color = QuickTextPanelDark,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, QuickTextBorderDark),
        tonalElevation = 6.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(QuickTextPanelDark)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Keyboard,
                        contentDescription = null,
                        tint = QuickTextAccentBlue,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "テキスト / キー送信",
                        color = QuickTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "閉じる",
                        tint = QuickTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Text input (Japanese / English / paste-friendly)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                enabled = enabled,
                label = { Text("Macへ入力するテキスト（日本語・英語）", fontSize = 11.sp) },
                placeholder = {
                    Text(
                        text = "入力または貼り付け...",
                        color = QuickTextMuted.copy(alpha = 0.7f),
                        fontSize = 13.sp
                    )
                },
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    imeAction = if (submitWithReturn) ImeAction.Send else ImeAction.Default
                ),
                keyboardActions = KeyboardActions(
                    onSend = { submitCurrentText() }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = QuickTextPrimary,
                    unfocusedTextColor = QuickTextPrimary,
                    disabledTextColor = QuickTextMuted,
                    focusedContainerColor = QuickTextCardDark,
                    unfocusedContainerColor = QuickTextCardDark,
                    disabledContainerColor = Color(0xFF121721),
                    focusedBorderColor = QuickTextAccentBlue,
                    unfocusedBorderColor = QuickTextBorderDark,
                    focusedLabelColor = QuickTextAccentBlue,
                    unfocusedLabelColor = QuickTextMuted,
                    cursorColor = QuickTextAccentBlue
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )

            // Quick special key row (Enter, Backspace, Tab, Esc)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DefaultQuickKeys.forEach { keySpec ->
                    FilledTonalButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onSendKey(keySpec.keyName)
                        },
                        enabled = enabled,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = QuickTextCardDark,
                            contentColor = QuickTextPrimary,
                            disabledContainerColor = Color(0xFF151A24),
                            disabledContentColor = QuickTextMuted
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                    ) {
                        Text(
                            text = keySpec.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            HorizontalDivider(color = QuickTextBorderDark)

            // Bottom bar: submit-with-return toggle + Send button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Switch(
                        checked = submitWithReturn,
                        onCheckedChange = { checked ->
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            submitWithReturn = checked
                        },
                        enabled = enabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = QuickTextAccentBlue,
                            uncheckedThumbColor = QuickTextMuted,
                            uncheckedTrackColor = QuickTextCardDark,
                            uncheckedBorderColor = QuickTextBorderDark
                        )
                    )
                    Text(
                        text = "送信後にEnterを押す",
                        color = QuickTextPrimary,
                        fontSize = 12.sp
                    )
                }

                Button(
                    onClick = { submitCurrentText() },
                    enabled = enabled && text.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QuickTextAccentBlue,
                        contentColor = Color.White,
                        disabledContainerColor = Color(0xFF1F2937),
                        disabledContentColor = QuickTextMuted
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "送信",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
