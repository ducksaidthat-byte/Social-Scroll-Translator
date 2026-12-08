package com.livetrans.social.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.TranslationStyle
import java.util.Locale
import kotlin.math.roundToInt

private const val DEFAULT_GEMINI_URL = "https://generativelanguage.googleapis.com"
private const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
private const val DEFAULT_OPENAI_URL = "https://api.openai.com"
private const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    isBubbleShowing: Boolean,
    isLiveActive: Boolean,
    isOcrCapturing: Boolean,
    onToggleBubble: () -> Unit,
    onToggleLive: () -> Unit,
    onOpenSetupChecklist: () -> Unit,
    onOcrToggleRequested: (Boolean) -> Unit,
    onDownloadLanguageModel: (String) -> Unit,
    onDeleteLanguageModel: (String) -> Unit,
    onToggleAllowedPackage: (String) -> Unit,
    onAddAllowedPackage: (String) -> Boolean,
    onSaveAiConfig: (AiProvider, String, String, TranslationStyle, String) -> Unit,
    onTestAiConnection: () -> Unit,
    onUpdateOverlayAppearance: (OverlayAppearance) -> Unit,
    onUpdateScrollDebounceMs: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var aiProvider by rememberSaveable { mutableStateOf(uiState.config.aiProvider) }
    var aiBaseUrl by rememberSaveable { mutableStateOf(uiState.config.aiBaseUrl) }
    var aiModel by rememberSaveable { mutableStateOf(uiState.config.aiModel) }
    var translationStyle by rememberSaveable { mutableStateOf(uiState.config.translationStyle) }
    var apiKeyText by rememberSaveable { mutableStateOf(uiState.apiKeyInput) }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var customPackageInput by rememberSaveable { mutableStateOf("") }
    var customPackageError by remember { mutableStateOf<String?>(null) }
    var appliedInitialConfig by rememberSaveable { mutableStateOf(false) }

    var isDraggingAlpha by remember { mutableStateOf(false) }
    var alphaDraft by remember {
        mutableFloatStateOf(uiState.config.overlayAppearance.backgroundAlpha.coerceIn(0.4f, 1.0f))
    }
    var isDraggingFontScale by remember { mutableStateOf(false) }
    var fontScaleDraft by remember {
        mutableFloatStateOf(uiState.config.overlayAppearance.fontScale.coerceIn(0.8f, 1.4f))
    }
    var isDraggingDebounce by remember { mutableStateOf(false) }
    var debounceDraftMs by remember {
        mutableLongStateOf(uiState.config.scrollDebounceMs.coerceIn(150L, 600L))
    }

    LaunchedEffect(uiState.hasLoadedInitialConfig) {
        if (uiState.hasLoadedInitialConfig && !appliedInitialConfig) {
            appliedInitialConfig = true
            aiProvider = uiState.config.aiProvider
            aiBaseUrl = uiState.config.aiBaseUrl
            aiModel = uiState.config.aiModel
            translationStyle = uiState.config.translationStyle
            apiKeyText = uiState.apiKeyInput
        }
    }

    LaunchedEffect(uiState.config.overlayAppearance.backgroundAlpha) {
        if (!isDraggingAlpha) {
            alphaDraft = uiState.config.overlayAppearance.backgroundAlpha.coerceIn(0.4f, 1.0f)
        }
    }
    LaunchedEffect(uiState.config.overlayAppearance.fontScale) {
        if (!isDraggingFontScale) {
            fontScaleDraft = uiState.config.overlayAppearance.fontScale.coerceIn(0.8f, 1.4f)
        }
    }
    LaunchedEffect(uiState.config.scrollDebounceMs) {
        if (!isDraggingDebounce) {
            debounceDraftMs = uiState.config.scrollDebounceMs.coerceIn(150L, 600L)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Live Social Translator",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSetupChecklist) {
                        Icon(
                            imageVector = Icons.Rounded.Checklist,
                            contentDescription = "Kiểm tra quyền hệ thống"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!uiState.permissions.readyForTextMode) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chưa đủ quyền để dịch live",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Cần bật Accessibility Service và quyền Vẽ đè ứng dụng khác.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        TextButton(onClick = onOpenSetupChecklist) {
                            Text("Cấp quyền")
                        }
                    }
                }
            }

            // Primary Floating Bubble & Live Control Card
            SectionCard(title = "Điều khiển nhanh") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isBubbleShowing) "Bong bóng nổi đang bật" else "Bong bóng nổi đang tắt",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isLiveActive) {
                                "Dịch live đang hoạt động trên các app đã chọn"
                            } else {
                                "Chạm bong bóng hoặc ô Quick Settings để bật/tắt dịch live"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isLiveActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Text(
                            text = if (isLiveActive) "LIVE" else "TẮT",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (isLiveActive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Button(
                    onClick = onToggleBubble,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BubbleChart,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (isBubbleShowing) "Ẩn bong bóng nổi" else "Bật bong bóng nổi")
                }

                if (uiState.permissions.readyForTextMode) {
                    FilledTonalButton(
                        onClick = onToggleLive,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isLiveActive) "Tạm dừng dịch live" else "Bật dịch live ngay")
                    }
                }
            }

            // Opt-in Image OCR Section
            SectionCard(title = "Dịch chữ trong ảnh (OCR)") {
                val ocrChecked = uiState.config.imageOcrEnabled || isOcrCapturing
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ImageSearch,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Dịch chữ trong ảnh (OCR)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Mặc định tắt. Khi bật sẽ xin quyền quay màn hình để đọc chữ Trung/Latin trong ảnh & meme.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = ocrChecked,
                        onCheckedChange = onOcrToggleRequested
                    )
                }
            }

            // Offline ML Kit Models Section
            SectionCard(title = "Gói ngôn ngữ Offline (ML Kit → Việt)") {
                Text(
                    text = "Dịch hoàn toàn trên máy, không tốn phí API. Tải trước các ngôn ngữ bạn hay đọc.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!uiState.modelStatusMessage.isNullOrBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = uiState.modelStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                uiState.modelStates.forEachIndexed { index, modelState ->
                    if (index > 0) HorizontalDivider()
                    LanguageModelRow(
                        state = modelState,
                        onDownload = { onDownloadLanguageModel(modelState.langCode) },
                        onDelete = { onDeleteLanguageModel(modelState.langCode) }
                    )
                }
            }

            // App Allowlist Section
            SectionCard(title = "Ứng dụng cho phép dịch (Allowlist)") {
                Text(
                    text = "Dịch live chỉ hoạt động khi bạn mở các ứng dụng được chọn bên dưới.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val presetPackages = remember {
                    SettingsViewModel.PRESET_SOCIAL_APPS.map { it.packageName }.toSet()
                }
                val customPackages = remember(uiState.config.allowedPackages) {
                    uiState.config.allowedPackages.filter { it !in presetPackages }.sorted()
                }

                SettingsViewModel.PRESET_SOCIAL_APPS.forEach { preset ->
                    AllowlistCheckboxRow(
                        label = preset.displayName,
                        packageName = preset.packageName,
                        checked = preset.packageName in uiState.config.allowedPackages,
                        onToggle = { onToggleAllowedPackage(preset.packageName) }
                    )
                }

                customPackages.forEach { customPkg ->
                    AllowlistCheckboxRow(
                        label = "Ứng dụng tùy chỉnh",
                        packageName = customPkg,
                        checked = true,
                        onToggle = { onToggleAllowedPackage(customPkg) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    OutlinedTextField(
                        value = customPackageInput,
                        onValueChange = {
                            customPackageInput = it
                            customPackageError = null
                        },
                        label = { Text("Thêm package khác") },
                        placeholder = { Text("vd: com.zhiliaoapp.musically") },
                        singleLine = true,
                        isError = customPackageError != null,
                        supportingText = customPackageError?.let { err -> { Text(err) } },
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            if (onAddAllowedPackage(customPackageInput)) {
                                customPackageInput = ""
                                customPackageError = null
                            } else {
                                customPackageError = "Tên package không hợp lệ"
                            }
                        },
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Thêm")
                    }
                }
            }

            // AI API Configuration Section
            SectionCard(title = "Cấu hình AI API (Dịch tự nhiên theo yêu cầu)") {
                Text(
                    text = "AI chỉ chạy khi bạn bấm nút AI trên bài đăng hoặc chọn Dịch màn hình 1 lần — không tự gọi khi cuộn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Nhà cung cấp",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = aiProvider == AiProvider.GEMINI,
                        onClick = {
                            aiProvider = AiProvider.GEMINI
                            if (aiBaseUrl.isBlank() || aiBaseUrl == DEFAULT_OPENAI_URL) {
                                aiBaseUrl = DEFAULT_GEMINI_URL
                            }
                            if (aiModel.isBlank() || aiModel == DEFAULT_OPENAI_MODEL) {
                                aiModel = DEFAULT_GEMINI_MODEL
                            }
                        },
                        label = { Text("Gemini API") }
                    )
                    FilterChip(
                        selected = aiProvider == AiProvider.OPENAI_COMPATIBLE,
                        onClick = {
                            aiProvider = AiProvider.OPENAI_COMPATIBLE
                            if (aiBaseUrl.isBlank() || aiBaseUrl == DEFAULT_GEMINI_URL) {
                                aiBaseUrl = DEFAULT_OPENAI_URL
                            }
                            if (aiModel.isBlank() || aiModel == DEFAULT_GEMINI_MODEL) {
                                aiModel = DEFAULT_OPENAI_MODEL
                            }
                        },
                        label = { Text("OpenAI-compatible") }
                    )
                }

                OutlinedTextField(
                    value = aiBaseUrl,
                    onValueChange = { aiBaseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = aiModel,
                    onValueChange = { aiModel = it },
                    label = { Text("Tên model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = { apiKeyText = it },
                    label = { Text("API Key (mã hóa bằng Android Keystore)") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (showApiKey) "Ẩn API key" else "Hiện API key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Phong cách dịch AI",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = translationStyle == TranslationStyle.SOCIAL_NATURAL,
                        onClick = { translationStyle = TranslationStyle.SOCIAL_NATURAL },
                        label = { Text("Tự nhiên (MXH)") }
                    )
                    FilterChip(
                        selected = translationStyle == TranslationStyle.LITERAL,
                        onClick = { translationStyle = TranslationStyle.LITERAL },
                        label = { Text("Sát nghĩa") }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onSaveAiConfig(
                                aiProvider,
                                aiBaseUrl,
                                aiModel,
                                translationStyle,
                                apiKeyText
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Lưu cấu hình")
                    }
                    Button(
                        enabled = !uiState.aiTestInProgress,
                        onClick = {
                            onSaveAiConfig(
                                aiProvider,
                                aiBaseUrl,
                                aiModel,
                                translationStyle,
                                apiKeyText
                            )
                            onTestAiConnection()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        if (uiState.aiTestInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Đang thử...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Test kết nối")
                        }
                    }
                }

                if (!uiState.aiTestStatus.isNullOrBlank()) {
                    val isOk = uiState.aiTestSucceeded == true
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isOk) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                    ) {
                        Text(
                            text = uiState.aiTestStatus,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (isOk) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else if (!uiState.aiConfigSavedMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.aiConfigSavedMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Overlay Appearance Section
            SectionCard(title = "Hiển thị thẻ dịch (Overlay)") {
                val appearance = uiState.config.overlayAppearance

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Độ mờ nền thẻ",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text(
                        text = "${(alphaDraft * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Slider(
                    value = alphaDraft,
                    onValueChange = { alpha ->
                        isDraggingAlpha = true
                        alphaDraft = alpha.coerceIn(0.4f, 1.0f)
                    },
                    onValueChangeFinished = {
                        isDraggingAlpha = false
                        onUpdateOverlayAppearance(
                            uiState.config.overlayAppearance.copy(backgroundAlpha = alphaDraft)
                        )
                    },
                    valueRange = 0.4f..1.0f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Tỉ lệ cỡ chữ",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = String.format(Locale.US, "%.2fx", fontScaleDraft),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Slider(
                    value = fontScaleDraft,
                    onValueChange = { scale ->
                        isDraggingFontScale = true
                        fontScaleDraft = scale.coerceIn(0.8f, 1.4f)
                    },
                    onValueChangeFinished = {
                        isDraggingFontScale = false
                        onUpdateOverlayAppearance(
                            uiState.config.overlayAppearance.copy(fontScale = fontScaleDraft)
                        )
                    },
                    valueRange = 0.8f..1.4f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Tự thích ứng Sáng/Tối",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Theo giao diện hệ thống (tắt để luôn dùng nền tối)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = appearance.adaptiveTheme,
                        onCheckedChange = { adaptive ->
                            onUpdateOverlayAppearance(appearance.copy(adaptiveTheme = adaptive))
                        }
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Độ trễ khi dừng cuộn",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "$debounceDraftMs ms",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Slider(
                    value = debounceDraftMs.toFloat(),
                    onValueChange = { value ->
                        isDraggingDebounce = true
                        debounceDraftMs = ((value / 50f).roundToInt() * 50L).coerceIn(150L, 600L)
                    },
                    onValueChangeFinished = {
                        isDraggingDebounce = false
                        onUpdateScrollDebounceMs(debounceDraftMs)
                    },
                    valueRange = 150f..600f
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                content()
            }
        )
    }
}

@Composable
private fun LanguageModelRow(
    state: ModelDownloadState,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${SettingsViewModel.languageLabelVi(state.langCode)} → Tiếng Việt",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = when {
                    state.isDownloading -> "Đang xử lý..."
                    state.downloaded -> "Đã tải về máy"
                    else -> "Chưa tải"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.downloaded) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        if (state.isDownloading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp
            )
        } else if (state.downloaded) {
            OutlinedButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Xóa")
            }
        } else {
            FilledTonalButton(onClick = onDownload) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Tải về")
            }
        }
    }
}

@Composable
private fun AllowlistCheckboxRow(
    label: String,
    packageName: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() }
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
