package com.example.ui.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import com.example.ui.components.ConnectionTabs
import com.example.ui.components.ConnectionTab
import com.example.ui.components.tvFocusRing
import android.app.Activity
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.ui.components.tvRemoteTextFieldKeyboard
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.QrCodeGenerator
import com.example.data.model.AppSettings
import com.example.data.model.ConnectionMode
import com.example.data.model.ConnectionState
import com.example.data.model.OverlayPosition
import com.example.data.remote.PairCreateResult
import com.example.data.remote.PairedPhone
import com.example.ui.components.PairedPhonesDialog
import com.example.localserver.LocalServerStatus
import com.example.service.PermissionHelper
import com.example.service.UpdateManager
import kotlinx.coroutines.delay
import com.example.ui.SystemStatusUi
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    systemStatus: SystemStatusUi,
    connectionState: ConnectionState,
    localServerStatus: LocalServerStatus = LocalServerStatus(),
    lastWsError: String?,
    qrPayload: String,
    activePair: PairCreateResult?,
    pairLoading: Boolean,
    pairError: String?,
    onSaveDeviceName: (String) -> Unit,
    onSaveServerUrl: (String) -> Unit,
    onRequestPairCode: (String) -> Unit,
    onConnectWs: (String) -> Unit,
    onDisconnectWs: () -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleAutoHideOnBoot: (Boolean) -> Unit,
    onChangeDuration: (Int) -> Unit,
    onChangePosition: (OverlayPosition) -> Unit,
    onToggleFocusImportant: (Boolean) -> Unit,
    onSaveTelegramDirectAuthorization: (groupId: String, allowedUserIds: String, onResult: (String?) -> Unit) -> Unit = { _, _, result -> result(null) },
    onSaveTelegramDirectApiCredentials: (apiId: String, apiHash: String, onResult: (String?) -> Unit) -> Unit = { _, _, result -> result(null) },
    onSaveTelegramGatewayBotToken: (token: String, onResult: (String?) -> Unit) -> Unit = { _, result -> result(null) },
    onClearTelegramGatewayBotToken: () -> Unit = {},
    telegramDirectState: com.example.telegramdirect.TelegramDirectClient.State = com.example.telegramdirect.TelegramDirectClient.State.Stopped,
    onStartTelegramDirect: () -> Unit = {},
    onDisconnectTelegramDirect: () -> Unit = {},
    onLogoutTelegramDirect: () -> Unit = {},
    onSubmitTelegramPhone: (String) -> Unit = {},
    onSubmitTelegramCode: (String) -> Unit = {},
    onSubmitTelegramPassword: (String) -> Unit = {},
    onSubmitTelegramEmail: (String) -> Unit = {},
    onSubmitTelegramEmailCode: (String) -> Unit = {},
    onSaveLockPin: (currentPin: String, newPin: String, onResult: (ok: Boolean, errorMsg: String?) -> Unit) -> Unit = { _, _, _ -> },
    onTestLockScreen: () -> Unit = {},
    onCheckParentPin: (pin: String, onResult: (String?) -> Unit) -> Unit = { _, _ -> },
    onCheckForUpdates: () -> Unit = {},
    onLoadPairedPhones: (onResult: (List<PairedPhone>, String?) -> Unit) -> Unit = {},
    onRemovePairedPhones: (List<PairedPhone>, onResult: (String?) -> Unit) -> Unit = { _, _ -> },
    initialConnectionTab: String = "wifi",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var nameInput by remember(settings.deviceName) { mutableStateOf(settings.deviceName) }
    var serverInput by remember(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var showAdvanced by remember { mutableStateOf(true) }
    var selectedConnectionTab by remember { mutableStateOf(initialConnectionTab) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showPhonesDialog by remember { mutableStateOf(false) }
    var telegramGroupInput by remember(settings.telegramDirectGroupId) { mutableStateOf(settings.telegramDirectGroupId) }
    var telegramUsersInput by remember(settings.telegramDirectAllowedUserIds) { mutableStateOf(settings.telegramDirectAllowedUserIds) }
    var telegramConfigError by remember { mutableStateOf<String?>(null) }
    var telegramConfigSaved by remember { mutableStateOf(false) }
    var telegramApiIdInput by remember { mutableStateOf("") }
    var telegramApiHashInput by remember { mutableStateOf("") }
    var telegramApiError by remember { mutableStateOf<String?>(null) }
    var telegramApiSaved by remember { mutableStateOf(false) }
    var showTelegramApiHash by remember { mutableStateOf(true) }
    var telegramGatewayTokenInput by remember { mutableStateOf("") }
    var telegramGatewayTokenError by remember { mutableStateOf<String?>(null) }
    var telegramGatewayTokenSaved by remember { mutableStateOf(false) }
    var telegramPhoneInput by remember { mutableStateOf("") }
    var telegramCodeInput by remember { mutableStateOf("") }
    var telegramPasswordInput by remember { mutableStateOf("") }
    var telegramEmailInput by remember { mutableStateOf("") }
    var telegramEmailCodeInput by remember { mutableStateOf("") }

    val updateStatus by produceState(initialValue = UpdateManager.status) {
        while (true) {
            value = UpdateManager.status
            delay(750)
        }
    }

    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrPayload, showAdvanced) {
        value = if (showAdvanced && qrPayload.isNotBlank()) {
            withContext(Dispatchers.Default) { QrCodeGenerator.generate(qrPayload, sizePx = 420) }
        } else {
            null
        }
    }

    // Mở từ tab Telegram ở màn hình chính thì cuộn sẵn tới phần kết nối.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = if (initialConnectionTab == "wifi") 0 else 5
    )

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Cài đặt",
                    style = MaterialTheme.typography.headlineMedium
                )
                Text(
                    text = "Chỉnh cách tin nhắn xuất hiện trên màn hình tivi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            SectionCard(
                title = "Cách hiện thông báo",
                icon = Icons.Outlined.Layers
            ) {
                Text(
                    text = "Chọn góc màn hình:",
                    style = MaterialTheme.typography.titleMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlayPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = settings.overlayPosition == pos,
                            onClick = { onChangePosition(pos) },
                            label = { Text(pos.labelVi) },
                            modifier = Modifier.tvFocusRing(10.dp).testTag("settings_pos_${pos.name.lowercase()}")
                        )
                    }
                }

                Column {
                    Text(
                        text = "Tự tắt sau ${settings.overlayDurationSeconds} giây",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Slider(
                        value = settings.overlayDurationSeconds.toFloat(),
                        onValueChange = { onChangeDuration(it.roundToInt()) },
                        valueRange = 5f..60f,
                        steps = 10,
                        modifier = Modifier
                            .focusProperties { canFocus = false }
                            .testTag("settings_duration_slider")
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Điều chỉnh bằng remote:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                onChangeDuration((settings.overlayDurationSeconds - 5).coerceAtLeast(5))
                            },
                            modifier = Modifier.tvFocusRing()
                                .heightIn(min = 44.dp)
                                .testTag("settings_duration_decrease_button")
                        ) {
                            Text("−5 giây")
                        }
                        OutlinedButton(
                            onClick = {
                                onChangeDuration((settings.overlayDurationSeconds + 5).coerceAtMost(60))
                            },
                            modifier = Modifier.tvFocusRing()
                                .heightIn(min = 44.dp)
                                .testTag("settings_duration_increase_button")
                        ) {
                            Text("+5 giây")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tự chạy khi bật tivi", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Không cần tự mở lại ứng dụng mỗi lần bật tivi.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoStartOnBoot,
                        onCheckedChange = onToggleAutoStart,
                        modifier = Modifier.tvFocusRing().testTag("settings_autostart_switch")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tự ẩn về màn hình chính khi mới bật TV", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Tự chạy nền rồi quay về Home khi mới bật điện hoặc mở lại từ chế độ chờ; bấm 'Mở cài đặt' hoặc mở lại lần nữa để chỉnh.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoHideOnBootLaunch,
                        onCheckedChange = onToggleAutoHideOnBoot,
                        modifier = Modifier.tvFocusRing().testTag("settings_autohide_boot_switch")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (systemStatus.accessibilityEnabled) {
                            "Quyền tắt tivi tự động (Trợ năng): Đã bật"
                        } else {
                            "Quyền tắt tivi tự động (Trợ năng): Chưa bật"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (systemStatus.accessibilityEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    Text(
                        text = "Chỉ dùng khi bố mẹ tích chọn Tự động tắt tivi hoặc Khóa trẻ em (chặn phím Home, Cài đặt, Menu và tắt/màn đen TV).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (PermissionHelper.hasWriteSecureSettings(context)) {
                        Text(
                            text = "Tự khôi phục Trợ năng khi TV Xiaomi reset: Đã cấp quyền (ADB).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val opened = PermissionHelper.openAccessibilitySettings(context)
                            if (!opened) {
                                Toast.makeText(
                                    context,
                                    "TV không mở được mục Trợ năng — xem lệnh Bugjaeger ở phần Hỗ trợ kỹ thuật bên dưới.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        modifier = Modifier.tvFocusRing()
                            .heightIn(min = 48.dp)
                            .testTag("settings_accessibility_button")
                    ) {
                        Text(
                            if (systemStatus.accessibilityEnabled) {
                                "Xem lại mục Trợ năng"
                            } else {
                                "Mở cài đặt Trợ năng"
                            }
                        )
                    }
                }
            }
        }

        item {
            SectionCard(
                title = "Khóa trẻ em & Mã PIN 4 số",
                icon = Icons.Outlined.Lock
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Trạng thái màn hình", style = MaterialTheme.typography.bodyLarge)
                    StatusPill(
                        label = if (settings.tvLocked) "Đang khóa" else "Đang mở",
                        isOk = !settings.tvLocked
                    )
                }
                Text(
                    text = if (settings.hasLockPin) {
                        "Đã cài mã PIN 4 số. Bố mẹ có thể đổi mã bất cứ lúc nào nếu nghi bị con nhìn thấy."
                    } else {
                        "Chưa cài mã PIN 4 số. Hãy đặt mã PIN để mở khóa ngay bằng điều khiển TV khi mất Wi-Fi (hoặc đặt từ điện thoại)."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { showPinDialog = true },
                        modifier = Modifier.tvFocusRing()
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("settings_set_pin_button")
                    ) {
                        Text(if (settings.hasLockPin) "Đổi mã PIN 4 số" else "Đặt mã PIN 4 số")
                    }
                    if (settings.hasLockPin) {
                        OutlinedButton(
                            onClick = onTestLockScreen,
                            modifier = Modifier.tvFocusRing()
                                .heightIn(min = 48.dp)
                                .testTag("settings_test_lock_button")
                        ) {
                            Text("Thử khóa")
                        }
                    }
                }
                OutlinedButton(
                    // Chưa có PIN thì phải đặt trước, nếu không ai cầm điều khiển cũng xóa được.
                    onClick = { if (settings.hasLockPin) showPhonesDialog = true else showPinDialog = true },
                    modifier = Modifier.tvFocusRing()
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_phones_button")
                ) {
                    Text(if (settings.hasLockPin) "Điện thoại đã kết nối (cần PIN)" else "Đặt PIN để quản lý điện thoại đã kết nối")
                }
            }
        }

        item {
            SectionCard(
                title = "Tên tivi",
                icon = Icons.Outlined.Settings
            ) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Ví dụ: Tivi Phòng Khách") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp)
                        .fillMaxWidth()
                        .testTag("settings_device_name_input")
                )
                Button(
                    onClick = {
                        onSaveDeviceName(nameInput)
                        Toast.makeText(context, "Đã lưu tên tivi", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.tvFocusRing()
                        .heightIn(min = 48.dp)
                        .testTag("settings_save_button")
                ) {
                    Text("Lưu tên")
                }
            }
        }

        item {
            SectionCard(
                title = "Cập nhật ứng dụng TV",
                subtitle = "Kiểm tra phiên bản mới trực tiếp từ TV, không cần gửi lệnh từ điện thoại."
            ) {
                Text(
                    text = updateStatus.ifBlank { "Phiên bản hiện tại: ${com.example.BuildConfig.VERSION_NAME}" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onCheckForUpdates,
                    modifier = Modifier.tvFocusRing().fillMaxWidth().heightIn(min = 50.dp).testTag("settings_check_updates_button")
                ) { Text("Kiểm tra bản cập nhật") }
            }
        }

        // Advanced / technical section tucked away calmly so beginners aren't overwhelmed
        item {
            OutlinedButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.tvFocusRing()
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("settings_toggle_advanced_button")
            ) {
                Icon(Icons.Outlined.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Kết nối điện thoại bố mẹ",
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null
                )
            }
        }

        item {
            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    ConnectionTabs(
                        selected = ConnectionTab.entries.first { it.key == selectedConnectionTab },
                        onSelect = { selectedConnectionTab = it.key },
                        testTagFor = { "settings_connection_tab_${it.key}" }
                    )

                    if (selectedConnectionTab == "wifi") {
                    SectionCard(
                        title = "Wi-Fi tại nhà",
                        subtitle = "Thông tin mạng nội bộ và trạng thái máy chủ Wi-Fi trên TV."
                    ) {
                        val isLocalMode = settings.connectionMode == ConnectionMode.LOCAL_WIFI
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Wi-Fi đang kết nối", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    when {
                                        !systemStatus.hasLocationPermission -> "Cần cấp quyền vị trí để Android cho phép đọc tên Wi-Fi."
                                        !systemStatus.locationEnabled -> "Hãy bật Dịch vụ vị trí trên TV để xem tên mạng."
                                        systemStatus.connectedWifiSsid.isNotBlank() -> systemStatus.connectedWifiSsid
                                        else -> "Chưa đọc được tên Wi-Fi; kiểm tra TV có đang kết nối Wi-Fi không."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (systemStatus.connectedWifiSsid.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!systemStatus.hasLocationPermission) {
                                OutlinedButton(
                                    modifier = Modifier.tvFocusRing(),onClick = {
                                    (context as? Activity)?.let { activity ->
                                        ActivityCompat.requestPermissions(
                                            activity,
                                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                                            7301
                                        )
                                    }
                                }) { Text("Cấp quyền") }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Trạng thái kết nối", style = MaterialTheme.typography.bodyLarge)
                            if (isLocalMode) {
                                StatusPill(
                                    label = if (localServerStatus.running) "Đang bật (${localServerStatus.pairedPhones} máy)" else "Chưa bật",
                                    isOk = localServerStatus.running
                                )
                            } else {
                                StatusPill(
                                    label = connectionState.labelVi,
                                    isOk = when (connectionState) {
                                        ConnectionState.CONNECTED -> true
                                        ConnectionState.ERROR -> false
                                        else -> null
                                    }
                                )
                            }
                        }
                        if (isLocalMode && localServerStatus.baseUrl.isNotBlank()) {
                            Text(
                                text = "Địa chỉ Wi-Fi: ${localServerStatus.baseUrl} • Mã 6 số: ${settings.localPairCode}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (!isLocalMode && !lastWsError.isNullOrBlank()) {
                            Text(
                                text = "Ghi chú lỗi: $lastWsError",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }


                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cho phép bấm Đóng bằng remote", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Mặc định tắt để remote vẫn điều khiển YouTube bình thường.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.allowFocusForImportant,
                                onCheckedChange = onToggleFocusImportant,
                                modifier = Modifier.tvFocusRing().testTag("settings_focus_important_switch")
                            )
                        }


                    }
                    }

                    if (selectedConnectionTab == "server") {
                        SectionCard(
                            title = "Kết nối Server",
                            subtitle = "Dùng khi bố mẹ điều khiển TV từ mạng di động hoặc mạng khác."
                        ) {
                            PhoneInputHint(localServerStatus)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Trạng thái Server", style = MaterialTheme.typography.bodyLarge)
                                StatusPill(
                                    label = connectionState.labelVi,
                                    isOk = when (connectionState) {
                                        ConnectionState.CONNECTED -> true
                                        ConnectionState.ERROR -> false
                                        else -> null
                                    }
                                )
                            }
                            if (!lastWsError.isNullOrBlank()) {
                                Text(
                                    text = "Ghi chú lỗi: $lastWsError",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            OutlinedTextField(
                                value = serverInput,
                                onValueChange = { serverInput = it },
                                label = { Text("Địa chỉ máy chủ (ví dụ: https://ten-app.onrender.com)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
    modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp)
                                    .fillMaxWidth()
                                    .testTag("settings_server_url_input")
                            )
                            Button(
                                onClick = { onRequestPairCode(serverInput) },
                                enabled = !pairLoading,
                                modifier = Modifier.tvFocusRing()
                                    .fillMaxWidth()
                                    .heightIn(min = 50.dp)
                                    .testTag("settings_get_pair_code_button")
                            ) {
                                Text(if (pairLoading) "Đang lấy mã..." else "Lấy mã 6 số để kết nối điện thoại")
                            }
                            if (!pairError.isNullOrBlank()) {
                                Text(
                                    text = pairError,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            if (activePair != null) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Nhập 6 số này trên điện thoại của bạn:",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        Text(
                                            text = activePair.pairCode,
                                            style = MaterialTheme.typography.displaySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "Hoặc quét mã QR bên dưới (hiệu lực 5 phút).",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        onSaveServerUrl(serverInput)
                                        onConnectWs(serverInput)
                                    },
                                    modifier = Modifier.tvFocusRing()
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_ws_connect_button")
                                ) {
                                    Text("Kết nối lại")
                                }
                                OutlinedButton(
                                    onClick = onDisconnectWs,
                                    modifier = Modifier.tvFocusRing()
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_ws_disconnect_button")
                                ) {
                                    Text("Ngắt")
                                }
                            }
                            val bmp = qrBitmap
                            if (bmp != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(136.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.White)
                                            .padding(8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = "Mã QR định danh tivi",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Fit
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Mã tivi: ${settings.deviceId}", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "${systemStatus.manufacturer} ${systemStatus.deviceModel} • Android ${systemStatus.androidVersion}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (selectedConnectionTab == "telegram") {
                    SectionCard(
                        title = "Telegram Direct (kết nối độc lập)",
                        subtitle = "Đăng nhập tài khoản Telegram gia đình trực tiếp trên TV; không cần Render cho lệnh Telegram."
                    ) {
                        PhoneInputHint(localServerStatus)
                        Text(
                            "TV sẽ dùng cùng tài khoản Telegram gia đình nhưng tạo phiên đăng nhập riêng. API ID và API Hash lấy từ cấu hình Smart Học Tập; mã xác minh và mật khẩu 2FA chỉ nhập ở bước đăng nhập Telegram.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("Thông tin ứng dụng Telegram", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = telegramApiIdInput,
                            onValueChange = { telegramApiIdInput = it; telegramApiError = null; telegramApiSaved = false },
                            label = { Text("API ID") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.Number),
                            modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth().testTag("settings_telegram_api_id")
                        )
                        OutlinedTextField(
                            value = telegramApiHashInput,
                            onValueChange = {
                                telegramApiHashInput = it.filterNot(Char::isWhitespace)
                                telegramApiError = null
                                telegramApiSaved = false
                            },
                            label = { Text("API Hash (32 ký tự hex)") },
                            singleLine = true,
                            visualTransformation = if (showTelegramApiHash) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showTelegramApiHash = !showTelegramApiHash },
                                    modifier = Modifier.testTag("settings_telegram_api_hash_visibility")
                                ) {
                                    Icon(
                                        imageVector = if (showTelegramApiHash) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showTelegramApiHash) "Ẩn API Hash" else "Hiện API Hash"
                                    )
                                }
                            },
                            supportingText = {
                                val validHash = telegramApiHashInput.matches(Regex("[a-fA-F0-9]{32}"))
                                Text(
                                    when {
                                        telegramApiHashInput.isBlank() -> "Nhập đủ 32 ký tự hexadecimal. Bấm biểu tượng con mắt để kiểm tra."
                                        validHash -> "Đúng định dạng: 32/32 ký tự hexadecimal."
                                        else -> "Chưa đúng định dạng: ${telegramApiHashInput.length}/32 ký tự hexadecimal."
                                    },
                                    color = if (telegramApiHashInput.isBlank() || validHash) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                )
                            },
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth().testTag("settings_telegram_api_hash")
                        )
                        Button(
                            onClick = {
                                if (!telegramApiHashInput.matches(Regex("[a-fA-F0-9]{32}"))) {
                                    telegramApiError = "API Hash phải có đúng 32 ký tự hexadecimal (0–9, a–f)."
                                    telegramApiSaved = false
                                } else {
                                    onSaveTelegramDirectApiCredentials(telegramApiIdInput, telegramApiHashInput) { error ->
                                    telegramApiError = error
                                    telegramApiSaved = error == null
                                        if (error == null) {
                                            telegramApiIdInput = ""
                                            telegramApiHashInput = ""
                                            showTelegramApiHash = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.tvFocusRing().fillMaxWidth().heightIn(min = 48.dp).testTag("settings_telegram_save_api_credentials")
                        ) { Text("Lưu API credentials") }
                        if (!telegramApiError.isNullOrBlank()) Text(telegramApiError!!, color = MaterialTheme.colorScheme.error)
                        else if (telegramApiSaved) Text("Đã lưu API credentials an toàn.", color = MaterialTheme.colorScheme.primary)
                        Text(
                            if (settings.telegramDirectApiConfigured) "API credentials: Đã cấu hình (Hash được lưu mã hóa)." else "API credentials: Chưa cấu hình.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = telegramGroupInput,
                            onValueChange = { telegramGroupInput = it; telegramConfigError = null; telegramConfigSaved = false },
                            label = { Text("Telegram Group ID (ví dụ: -1001234567890)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.Number),
                            modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth().testTag("settings_telegram_group_id")
                        )
                        Text(
                            "Khi dùng Redirect qua Bot, Gateway sẽ gửi Bot ID vào nhóm. Hãy thêm Bot ID đó vào danh sách User ID được phép trên các TV đích (ngăn cách bằng dấu phẩy), rồi lưu cấu hình. Gateway tự thêm Bot ID vào danh sách của chính nó.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Gateway tự thêm Bot ID vào danh sách quyền trên TV này và gửi ID vào nhóm Telegram. Hãy thêm Bot ID vào danh sách User ID được phép trên tất cả TV đích và TV dự phòng, rồi lưu cấu hình quyền Telegram.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = telegramUsersInput,
                            onValueChange = { telegramUsersInput = it; telegramConfigError = null; telegramConfigSaved = false },
                            label = { Text("Telegram User ID được phép (phân cách bằng dấu phẩy)") },
                            minLines = 2,
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth().testTag("settings_telegram_allowed_users")
                        )
                        Button(
                            onClick = {
                                onSaveTelegramDirectAuthorization(telegramGroupInput, telegramUsersInput) { error ->
                                    telegramConfigError = error
                                    telegramConfigSaved = error == null
                                }
                            },
                            modifier = Modifier.tvFocusRing().fillMaxWidth().heightIn(min = 48.dp).testTag("settings_telegram_save_authorization")
                        ) { Text("Lưu cấu hình quyền Telegram") }
                        if (!telegramConfigError.isNullOrBlank()) {
                            Text(telegramConfigError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        } else if (telegramConfigSaved) {
                            Text("Đã lưu Group ID và danh sách User ID.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("Bot API Token cho các TV Gateway", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Nhập cùng Bot Token trên tất cả TV được phép làm Gateway dự phòng. Mỗi TV cần đăng nhập Telegram Direct và có cùng Group ID, danh sách User ID. Hệ thống tự bầu TV ưu tiên đang online; chỉ một TV polling Bot API tại một thời điểm. Token được mã hóa bằng Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = telegramGatewayTokenInput,
                            onValueChange = { telegramGatewayTokenInput = it.trim(); telegramGatewayTokenError = null; telegramGatewayTokenSaved = false },
                            label = { Text("TELEGRAM_BOT_TOKEN") },
                            singleLine = true,
                            visualTransformation = VisualTransformation.None,
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
                            modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth().testTag("settings_telegram_gateway_bot_token")
                        )
                        Button(
                            onClick = {
                                onSaveTelegramGatewayBotToken(telegramGatewayTokenInput) { result ->
                                    telegramGatewayTokenError = result?.takeIf { !it.startsWith("Đã xác thực") }
                                    telegramGatewayTokenSaved = result?.startsWith("Đã xác thực") == true
                                    if (telegramGatewayTokenSaved) telegramGatewayTokenInput = ""
                                    if (result != null && !telegramGatewayTokenSaved) telegramGatewayTokenError = result
                                }
                            },
                            enabled = telegramGatewayTokenInput.isNotBlank(),
                            modifier = Modifier.tvFocusRing().fillMaxWidth().heightIn(min = 48.dp).testTag("settings_telegram_gateway_bot_token_save")
                        ) { Text("Xác thực và lưu token Gateway trên TV này") }
                        OutlinedButton(
                            onClick = { onClearTelegramGatewayBotToken(); telegramGatewayTokenInput = ""; telegramGatewayTokenSaved = false; telegramGatewayTokenError = null },
                            modifier = Modifier.tvFocusRing().fillMaxWidth()
                        ) { Text("Xóa token đã lưu trên TV này") }
                        if (!telegramGatewayTokenError.isNullOrBlank()) {
                            Text(telegramGatewayTokenError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        } else if (telegramGatewayTokenSaved) {
                            Text("Đã lưu token Gateway an toàn.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("Đăng nhập Telegram trên TV", style = MaterialTheme.typography.titleMedium)
                        Text(
                            when (telegramDirectState) {
                                com.example.telegramdirect.TelegramDirectClient.State.Stopped -> "Chưa kết nối"
                                com.example.telegramdirect.TelegramDirectClient.State.NeedsApiCredentials -> "Cần cấu hình API ID và API Hash"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForPhone -> "Đang chờ số điện thoại"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForCode -> "Đang chờ mã xác minh Telegram"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForPassword -> "Đang chờ mật khẩu xác minh hai bước"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForEmail -> "Đang chờ email xác minh"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForEmailCode -> "Đang chờ mã xác minh email"
                                com.example.telegramdirect.TelegramDirectClient.State.WaitingForRegistration -> "Tài khoản chưa đăng ký; dừng để tránh tạo tài khoản mới ngoài ý muốn"
                                com.example.telegramdirect.TelegramDirectClient.State.Connected -> "Đã kết nối Telegram trực tiếp"
                                is com.example.telegramdirect.TelegramDirectClient.State.WaitingForOtherDevice -> "Cần xác nhận đăng nhập trên thiết bị khác: ${telegramDirectState.link}"
                                is com.example.telegramdirect.TelegramDirectClient.State.Error -> telegramDirectState.message
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (telegramDirectState is com.example.telegramdirect.TelegramDirectClient.State.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        when (telegramDirectState) {
                            com.example.telegramdirect.TelegramDirectClient.State.Stopped,
                            com.example.telegramdirect.TelegramDirectClient.State.NeedsApiCredentials,
                            is com.example.telegramdirect.TelegramDirectClient.State.Error -> {
                                Button(onClick = onStartTelegramDirect, modifier = Modifier.tvFocusRing().fillMaxWidth().heightIn(min = 48.dp)) {
                                    Text("Kết nối Telegram Direct")
                                }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.WaitingForPhone -> {
                                OutlinedTextField(value = telegramPhoneInput, onValueChange = { telegramPhoneInput = it }, label = { Text("Số điện thoại có mã quốc gia (+84...)") }, singleLine = true, keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth())
                                Button(onClick = { onSubmitTelegramPhone(telegramPhoneInput); telegramPhoneInput = "" }, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Gửi mã xác minh") }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.WaitingForCode -> {
                                OutlinedTextField(value = telegramCodeInput, onValueChange = { telegramCodeInput = it }, label = { Text("Mã xác minh Telegram") }, singleLine = true, keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.Number), modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth())
                                Button(onClick = { onSubmitTelegramCode(telegramCodeInput); telegramCodeInput = "" }, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Xác nhận mã") }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.WaitingForPassword -> {
                                OutlinedTextField(value = telegramPasswordInput, onValueChange = { telegramPasswordInput = it }, label = { Text("Mật khẩu xác minh hai bước") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth())
                                Button(onClick = { onSubmitTelegramPassword(telegramPasswordInput); telegramPasswordInput = "" }, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Xác nhận mật khẩu") }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.WaitingForEmail -> {
                                OutlinedTextField(value = telegramEmailInput, onValueChange = { telegramEmailInput = it }, label = { Text("Email xác minh") }, singleLine = true, keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth())
                                Button(onClick = { onSubmitTelegramEmail(telegramEmailInput); telegramEmailInput = "" }, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Gửi mã email") }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.WaitingForEmailCode -> {
                                OutlinedTextField(value = telegramEmailCodeInput, onValueChange = { telegramEmailCodeInput = it }, label = { Text("Mã xác minh email") }, singleLine = true, keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp).fillMaxWidth())
                                Button(onClick = { onSubmitTelegramEmailCode(telegramEmailCodeInput); telegramEmailCodeInput = "" }, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Xác nhận mã email") }
                            }
                            com.example.telegramdirect.TelegramDirectClient.State.Connected -> {
                                OutlinedButton(onClick = onDisconnectTelegramDirect, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Ngắt kết nối tạm thời") }
                                OutlinedButton(onClick = onLogoutTelegramDirect, modifier = Modifier.tvFocusRing().fillMaxWidth()) { Text("Đăng xuất tài khoản Telegram khỏi TV") }
                            }
                            else -> Unit
                        }
                        if (telegramDirectState != com.example.telegramdirect.TelegramDirectClient.State.Stopped &&
                            telegramDirectState != com.example.telegramdirect.TelegramDirectClient.State.Connected
                        ) {
                            OutlinedButton(onClick = onDisconnectTelegramDirect, modifier = Modifier.tvFocusRing().fillMaxWidth()) {
                                Text("Hủy / dừng đăng nhập Telegram")
                            }
                        }
                        Text(
                            "Telegram Direct nhận lệnh từ nhóm gia đình khi TV đã đăng nhập. Kết nối này độc lập; Wi-Fi và Render vẫn được giữ nguyên.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }

                    SectionCard(
                        title = "Hỗ trợ nếu tivi không cho bật quyền",
                        subtitle = "Gửi 4 dòng này cho người biết cài đặt qua máy tính nếu tivi Xiaomi ẩn nút bật."
                    ) {
                        PermissionHelper.adbCommandsForPackage(systemStatus.packageName).forEach { (label, cmd) ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = cmd,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(modifier = Modifier.tvFocusRing(), onClick = { copyToClipboard(context, label, cmd) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "Sao chép lệnh $label",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPhonesDialog) {
        PairedPhonesDialog(
            onCheckPin = onCheckParentPin,
            onLoad = onLoadPairedPhones,
            onRemove = onRemovePairedPhones,
            onDismiss = { showPhonesDialog = false }
        )
    }

    if (showPinDialog) {
        PinSetupDialog(
            hasExistingPin = settings.hasLockPin,
            onDismiss = { showPinDialog = false },
            onSave = { currentPin, newPin, setError ->
                onSaveLockPin(currentPin, newPin) { ok, err ->
                    if (ok) {
                        showPinDialog = false
                        Toast.makeText(context, "Đã lưu mã PIN 4 số của bố mẹ", Toast.LENGTH_SHORT).show()
                    } else {
                        setError(err ?: "Không lưu được mã PIN.")
                    }
                }
            }
        )
    }
}

@Composable
private fun PhoneInputHint(status: LocalServerStatus) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = if (status.running && status.baseUrl.isNotBlank()) {
                "Nhập nhanh trên điện thoại: dùng chung Wi-Fi, mở ${status.baseUrl} → Cài đặt → Cấu hình TV (cần PIN bố mẹ)."
            } else {
                "Muốn nhập trên điện thoại: chuyển TV sang tab Wi-Fi ở màn hình Thử ngay."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun PinSetupDialog(
    hasExistingPin: Boolean,
    onDismiss: () -> Unit,
    onSave: (currentPin: String, newPin: String, setError: (String) -> Unit) -> Unit
) {
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (hasExistingPin) "Đổi mã PIN 4 số" else "Đặt mã PIN 4 số")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (hasExistingPin) {
                        "Nhập mã PIN hiện tại và mã PIN mới (quên mã có thể đặt lại từ điện thoại đã ghép nối)."
                    } else {
                        "Chọn 4 chữ số dễ nhớ với bố mẹ để mở khóa TV khi cần."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (hasExistingPin) {
                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = { currentPin = it.filter(Char::isDigit).take(4) },
                        label = { Text("Mã PIN hiện tại") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp)
                            .fillMaxWidth()
                            .testTag("pin_dialog_current_input")
                    )
                }
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { newPin = it.filter(Char::isDigit).take(4) },
                    label = { Text("Mã PIN mới (4 số)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp)
                        .fillMaxWidth()
                        .testTag("pin_dialog_new_input")
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { confirmPin = it.filter(Char::isDigit).take(4) },
                    label = { Text("Nhập lại mã PIN mới") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false, keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.tvRemoteTextFieldKeyboard().tvFocusRing(8.dp)
                        .fillMaxWidth()
                        .testTag("pin_dialog_confirm_input")
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        hasExistingPin && currentPin.length != 4 -> errorText = "Vui lòng nhập đủ 4 số mã PIN hiện tại."
                        newPin.length != 4 -> errorText = "Mã PIN mới phải gồm đúng 4 chữ số."
                        newPin != confirmPin -> errorText = "Hai lần nhập mã PIN mới chưa khớp."
                        else -> {
                            errorText = null
                            onSave(currentPin, newPin) { err -> errorText = err }
                        }
                    }
                },
                modifier = Modifier.tvFocusRing()
                    .heightIn(min = 48.dp)
                    .testTag("pin_dialog_save_button")
            ) {
                Text("Lưu mã PIN")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.tvFocusRing().heightIn(min = 48.dp)
            ) {
                Text("Hủy")
            }
        }
    )
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Đã sao chép", Toast.LENGTH_SHORT).show()
}
