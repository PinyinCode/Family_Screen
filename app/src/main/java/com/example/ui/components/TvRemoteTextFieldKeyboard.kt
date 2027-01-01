package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/**
 * On TV, focus navigation alone must not summon the software keyboard.
 * The user explicitly presses OK/Enter to begin editing the focused field.
 */
@Composable
fun Modifier.tvRemoteTextFieldKeyboard(): Modifier {
    val keyboardController = LocalSoftwareKeyboardController.current
    return onPreviewKeyEvent { event ->
        val activate = event.type == KeyEventType.KeyDown &&
            (event.key == Key.DirectionCenter ||
                event.key == Key.Enter ||
                event.key == Key.NumPadEnter)
        if (activate) {
            keyboardController?.show()
            true
        } else {
            false
        }
    }
}
