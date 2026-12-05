package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SubdirectoryArrowLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.MyApplicationTheme
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                TabFaceScreen()
            }
        }
    }
}

@Composable
fun TabFaceScreen(viewModel: TabFaceViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showSettingsDialog by remember { mutableStateOf(false) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    // Sync Chromium viewport aspect ratio to match the actual screen cleanly (no stretching).
    LaunchedEffect(viewportSize, uiState.isConfigured) {
        if (uiState.isConfigured && viewportSize.width > 0 && viewportSize.height > 0 && !uiState.showKeyboardBar) {
            val aspect = viewportSize.height.toFloat() / viewportSize.width.toFloat()
            val targetWidth = if (aspect < 1.25f) 520 else 412
            val targetHeight = (targetWidth * aspect).roundToInt().coerceIn(480, 1280)
            viewModel.syncViewportSize(targetWidth, targetHeight)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(visible = uiState.showKeyboardBar) {
                    DockedKeyboardBar(
                        isPassword = uiState.isPasswordInput,
                        onSendText = { text, pressEnter ->
                            viewModel.sendType(text, pressEnter)
                        },
                        onBackspace = { viewModel.sendKey("Backspace") },
                        onClearAll = { viewModel.sendKey("ClearAll") },
                        onDismiss = { viewModel.setKeyboardBarVisible(false) },
                    )
                }
                TabFaceBottomBar(
                    isKeyboardOpen = uiState.showKeyboardBar,
                    onBack = { viewModel.sendNav("back") },
                    onHome = { viewModel.sendNav("home") },
                    onRefresh = { viewModel.sendNav("reload") },
                    onType = {
                        if (uiState.isConfigured) {
                            viewModel.setKeyboardBarVisible(!uiState.showKeyboardBar)
                        } else {
                            showSettingsDialog = true
                        }
                    },
                    onSettings = { showSettingsDialog = true },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background)
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(
                        uiState.isConfigured,
                        uiState.isLoading,
                        viewportSize,
                        uiState.remoteWidth,
                        uiState.remoteHeight,
                    ) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downPos = down.position
                            var lastPos = downPos
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: break
                                lastPos = change.position
                                if (!change.pressed) {
                                    break
                                }
                            }
                            if (!uiState.isConfigured || uiState.isLoading) {
                                return@awaitEachGesture
                            }
                            val containerW = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val containerH = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val remoteW = uiState.remoteWidth.toFloat().coerceAtLeast(1f)
                            val remoteH = uiState.remoteHeight.toFloat().coerceAtLeast(1f)

                            // Compute exact fitted image rect inside container (matching ContentScale.Fit).
                            val scale = min(containerW / remoteW, containerH / remoteH)
                            val drawnW = remoteW * scale
                            val drawnH = remoteH * scale
                            val offsetX = (containerW - drawnW) / 2f
                            val offsetY = (containerH - drawnH) / 2f

                            val dx = lastPos.x - downPos.x
                            val dy = lastPos.y - downPos.y
                            val distance = hypot(dx.toDouble(), dy.toDouble())

                            if (distance < 20.0) {
                                val normX = ((lastPos.x - offsetX) / drawnW).coerceIn(0f, 1f)
                                val normY = ((lastPos.y - offsetY) / drawnH).coerceIn(0f, 1f)
                                val remoteX = (normX * remoteW).roundToInt().coerceIn(0, uiState.remoteWidth - 1)
                                val remoteY = (normY * remoteH).roundToInt().coerceIn(0, uiState.remoteHeight - 1)
                                viewModel.sendTap(remoteX, remoteY)
                            } else {
                                val deltaY =
                                    (((downPos.y - lastPos.y) / drawnH) * remoteH * 1.35f).roundToInt()
                                val scrollDy =
                                    if (deltaY == 0) {
                                        if (downPos.y >= lastPos.y) 160 else -160
                                    } else {
                                        deltaY
                                    }
                                viewModel.sendScroll(scrollDy)
                            }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = uiState.frameBitmap
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.viewport_description),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().testTag("cloud_viewport_image"),
                )
            } else {
                ConnectingOrErrorCard(
                    isLoading = uiState.isLoading,
                    isConfigured = uiState.isConfigured,
                    errorMessage = uiState.errorMessage,
                    onOpenSettings = { showSettingsDialog = true },
                    onRetry = { viewModel.fetchFrame() },
                )
            }

            if (uiState.isLoading) {
                LinearProgressIndicator(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .align(Alignment.TopCenter)
                            .testTag("loading_indicator"),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }

            if (bitmap != null && uiState.errorMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(16.dp)
                            .widthIn(max = 520.dp),
                ) {
                    Text(
                        text = uiState.errorMessage ?: "",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }

    if (showSettingsDialog) {
        SettingsDialog(
            initialUrl = uiState.backendUrl,
            initialSecret = uiState.appSecret,
            initialQuality = uiState.jpegQuality,
            onDismiss = { showSettingsDialog = false },
            onSave = { url, secret, quality ->
                showSettingsDialog = false
                viewModel.saveSettings(url, secret, quality)
            },
        )
    }
}

@Composable
private fun DockedKeyboardBar(
    isPassword: Boolean,
    onSendText: (String, Boolean) -> Unit,
    onBackspace: () -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inputText by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            if (isPassword) "Type password..." else stringResource(R.string.dialog_type_placeholder),
                            maxLines = 1,
                        )
                    },
                    visualTransformation =
                        if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    singleLine = true,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text,
                            imeAction = ImeAction.Send,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onSend = {
                                if (inputText.isNotEmpty()) {
                                    onSendText(inputText, true)
                                    inputText = ""
                                }
                            },
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .testTag("type_input_field"),
                )
                IconButton(
                    onClick = {
                        if (inputText.isNotEmpty()) {
                            onSendText(inputText, false)
                            inputText = ""
                        }
                    },
                    modifier = Modifier.size(48.dp).testTag("type_send_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.dialog_type_send),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(
                    onClick = {
                        onSendText(inputText, true)
                        inputText = ""
                    },
                    modifier = Modifier.size(48.dp).testTag("type_send_enter_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SubdirectoryArrowLeft,
                        contentDescription = stringResource(R.string.dialog_type_send_enter),
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onBackspace,
                        modifier = Modifier.testTag("key_backspace_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = "Backspace",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Backspace")
                    }
                    TextButton(
                        onClick = onClearAll,
                        modifier = Modifier.testTag("key_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = "Clear field",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Clear")
                    }
                }
                IconButton(
                    onClick = {
                        keyboardController?.hide()
                        onDismiss()
                    },
                    modifier = Modifier.size(40.dp).testTag("close_keyboard_bar_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close keyboard bar",
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectingOrErrorCard(
    isLoading: Boolean,
    isConfigured: Boolean,
    errorMessage: String?,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.padding(24.dp).widthIn(max = 460.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.Cloud,
                contentDescription = stringResource(R.string.setup_title),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (isLoading) "Connecting to TabFace..." else stringResource(R.string.setup_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text =
                    when {
                        isLoading -> "Loading your cloud Facebook session. First startup can take ~20 seconds."
                        errorMessage != null -> errorMessage
                        else -> stringResource(R.string.setup_subtitle)
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!isLoading) {
                Spacer(modifier = Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (isConfigured) {
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.testTag("retry_button"),
                        ) {
                            Text(stringResource(R.string.action_retry))
                        }
                    } else {
                        Button(
                            onClick = onOpenSettings,
                            modifier = Modifier.testTag("configure_backend_button"),
                        ) {
                            Text(stringResource(R.string.setup_button))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabFaceBottomBar(
    isKeyboardOpen: Boolean,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRefresh: () -> Unit,
    onType: () -> Unit,
    onSettings: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 1.dp)
            Row(
                modifier = Modifier.fillMaxWidth().height(54.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarIconAction(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    label = stringResource(R.string.action_back),
                    tag = "nav_back_button",
                    highlighted = false,
                    onClick = onBack,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Home,
                    label = stringResource(R.string.action_home),
                    tag = "nav_home_button",
                    highlighted = false,
                    onClick = onHome,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Refresh,
                    label = stringResource(R.string.action_refresh),
                    tag = "nav_refresh_button",
                    highlighted = false,
                    onClick = onRefresh,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Keyboard,
                    label = stringResource(R.string.action_type),
                    tag = "nav_type_button",
                    highlighted = isKeyboardOpen,
                    onClick = onType,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Settings,
                    label = stringResource(R.string.action_settings),
                    tag = "nav_settings_button",
                    highlighted = false,
                    onClick = onSettings,
                )
            }
        }
    }
}

@Composable
private fun ToolbarIconAction(
    icon: ImageVector,
    label: String,
    tag: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp).testTag(tag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SettingsDialog(
    initialUrl: String,
    initialSecret: String,
    initialQuality: Int,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var urlText by remember { mutableStateOf(initialUrl) }
    var secretText by remember { mutableStateOf(initialSecret) }
    var qualityText by remember { mutableStateOf(initialQuality.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_settings_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    label = { Text(stringResource(R.string.dialog_settings_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_url_input"),
                )
                OutlinedTextField(
                    value = secretText,
                    onValueChange = { secretText = it },
                    label = { Text(stringResource(R.string.dialog_settings_secret)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_secret_input"),
                )
                OutlinedTextField(
                    value = qualityText,
                    onValueChange = { qualityText = it },
                    label = { Text(stringResource(R.string.dialog_settings_quality)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_quality_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(urlText, secretText, qualityText) },
                modifier = Modifier.testTag("settings_save_button"),
            ) {
                Text(stringResource(R.string.dialog_settings_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
