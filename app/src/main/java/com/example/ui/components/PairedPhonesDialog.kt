package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.remote.PairedPhone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatTime(ms: Long): String =
    if (ms <= 0L) "chưa rõ" else SimpleDateFormat("HH:mm dd/MM/yyyy", Locale("vi", "VN")).format(Date(ms))

/** Nhập đúng PIN của bố mẹ rồi mới xem và xóa được các điện thoại đã ghép nối. */
@Composable
fun PairedPhonesDialog(
    onCheckPin: (pin: String, onResult: (String?) -> Unit) -> Unit,
    onLoad: (onResult: (List<PairedPhone>, String?) -> Unit) -> Unit,
    onRemove: (List<PairedPhone>, onResult: (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var unlocked by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var phones by remember { mutableStateOf<List<PairedPhone>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<PairedPhone>?>(null) }

    fun reload(previousError: String? = null) {
        phones = null
        onLoad { list, loadError ->
            phones = list
            error = previousError ?: loadError
        }
    }

    val confirming = pending
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (confirming != null) "Xóa kết nối?" else "Điện thoại đã kết nối") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val list = phones
                when {
                    !unlocked -> {
                        Text("Nhập mã PIN 4 số của bố mẹ.")
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { pin = it.filter(Char::isDigit).take(4) },
                            label = { Text("Mã PIN") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword,
                                showKeyboardOnFocus = false
                            ),
                            modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth(),
                            visualTransformation = PasswordVisualTransformation()
                        )
                    }
                    confirming != null -> Text(
                        (if (confirming.size == 1) "Xóa kết nối của ${confirming[0].senderName}?"
                        else "Xóa toàn bộ ${confirming.size} kết nối?") +
                            " Thiết bị bị xóa phải ghép nối lại mới dùng được."
                    )
                    list == null -> Text("Đang tải...")
                    list.isEmpty() -> Text("Chưa có điện thoại nào kết nối.")
                    else -> list.forEach { phone ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val kind = phone.clientLabel.ifBlank { "Thiết bị cũ" }
                                Text("${phone.senderName} • $kind${if (phone.isLocal) " • Wi-Fi" else ""}")
                                Text(
                                    "Ghép: ${formatTime(phone.createdAtMs)}\nDùng gần nhất: ${formatTime(phone.lastSeenMs)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(modifier = Modifier.tvFocusRing(), onClick = { pending = listOf(phone) }) { Text("Xóa") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                !unlocked -> Button(
                    modifier = Modifier.tvFocusRing(),onClick = {
                    onCheckPin(pin) { pinError ->
                        pin = ""
                        error = pinError
                        if (pinError == null) {
                            unlocked = true
                            reload()
                        }
                    }
                }) { Text("Mở") }
                confirming != null -> Button(
                    modifier = Modifier.tvFocusRing(),onClick = {
                    pending = null
                    phones = null
                    onRemove(confirming) { removeError -> reload(removeError) }
                }) { Text("Xóa") }
                (phones?.size ?: 0) > 1 -> Button(modifier = Modifier.tvFocusRing(), onClick = { pending = phones }) { Text("Xóa tất cả") }
            }
        },
        dismissButton = {
            TextButton(modifier = Modifier.tvFocusRing(), onClick = { if (confirming != null) pending = null else onDismiss() }) {
                Text(if (confirming != null) "Hủy" else "Đóng")
            }
        }
    )
}
