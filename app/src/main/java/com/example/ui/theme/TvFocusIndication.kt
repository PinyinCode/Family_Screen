package com.example.ui.theme

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationInstance
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * Shared focus ring for clickable controls across Home, History and Settings.
 * It changes presentation only; navigation and click behavior remain untouched.
 */
@Suppress("DEPRECATION")
internal object TvFocusIndication : Indication {
    @Composable
    override fun rememberUpdatedInstance(interactionSource: InteractionSource): IndicationInstance {
        val focused by interactionSource.collectIsFocusedAsState()
        val focusColor = MaterialTheme.colorScheme.primary
        return remember(focused, focusColor) {
            object : IndicationInstance {
                override fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.drawIndication() {
                    drawContent()
                    if (focused) {
                        drawRoundRect(
                            color = focusColor,
                            cornerRadius = CornerRadius(12.dp.toPx()),
                            style = Stroke(width = 4.dp.toPx())
                        )
                    }
                }
            }
        }
    }
}
