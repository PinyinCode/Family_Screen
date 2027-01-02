package com.example.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.FocusRed

/**
 * Viền đỏ quanh nút/ô đang được chọn. Nút Material3 tự dùng ripple nên không nhận
 * LocalIndication, vì vậy phải gắn trực tiếp. Chỉ vẽ, không đổi điều hướng hay thao tác.
 */
fun Modifier.tvFocusRing(cornerRadius: Dp = 28.dp): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.hasFocus }
        .drawWithContent {
            drawContent()
            if (focused) {
                val stroke = 4.dp.toPx()
                val radius = minOf(cornerRadius.toPx(), size.minDimension / 2f)
                drawRoundRect(
                    color = FocusRed,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(radius),
                    style = Stroke(width = stroke)
                )
            }
        }
}
