package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

enum class ConnectionTab(val key: String, val label: String) {
    WIFI("wifi", "Wi-Fi"),
    TELEGRAM("telegram", "Telegram"),
    SERVER("server", "Server")
}

/** Thanh 3 tab: tab đang mở tô xanh, tab đang được remote trỏ tới có viền đỏ. */
@Composable
fun ConnectionTabs(
    selected: ConnectionTab,
    onSelect: (ConnectionTab) -> Unit,
    testTagFor: (ConnectionTab) -> String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ConnectionTab.entries.forEach { tab ->
                val isSelected = tab == selected
                Button(
                    onClick = { onSelect(tab) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .tvFocusRing(14.dp)
                        .heightIn(min = 52.dp)
                        .semantics { this.selected = isSelected }
                        .testTag(testTagFor(tab))
                ) {
                    Text(tab.label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                }
            }
        }
    }
}
