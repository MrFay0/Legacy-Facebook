package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.MyApplicationTheme
import kotlin.math.hypot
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
    var showTypeDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            TabFaceBottomBar(
                onBack = { viewModel.sendNav("back") },
                onHome = { viewModel.sendNav("home") },
                onRefresh = { viewModel.sendNav("reload") },
                onType = {
                    if (uiState.isConfigured) {
                        showTypeDialog = true
                    } else {
                        showSettingsDialog = true
                    }
                },
                onSettings = { showSettingsDialog = true },
            )
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background)
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(uiState.isConfigured, uiState.isLoading, viewportSize) {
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
                            val width = viewportSize.width.coerceAtLeast(1)
                            val height = viewportSize.height.coerceAtLeast(1)
                            val dx = lastPos.x - downPos.x
                            val dy = lastPos.y - downPos.y
                            val distance = hypot(dx.toDouble(), dy.toDouble())
                            if (distance < 20.0) {
                                val remoteX =
                                    ((lastPos.x / width.toFloat()) * TabFaceViewModel.BACKEND_WIDTH)
                                        .roundToInt()
                                        .coerceIn(0, TabFaceViewModel.BACKEND_WIDTH - 1)
                                val remoteY =
                                    ((lastPos.y / height.toFloat()) * TabFaceViewModel.BACKEND_HEIGHT)
                                        .roundToInt()
                                        .coerceIn(0, TabFaceViewModel.BACKEND_HEIGHT - 1)
                                viewModel.sendTap(remoteX, remoteY)
                            } else {
                                val deltaY =
                                    (((downPos.y - lastPos.y) / height.toFloat()) *
                                            TabFaceViewModel.BACKEND_HEIGHT *
                                            1.4f)
                                        .roundToInt()
                                val scrollDy = if (deltaY == 0) {
                                    if (downPos.y >= lastPos.y) 180 else -180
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
                    contentScale = ContentScale.FillBounds,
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

    if (showTypeDialog) {
        TypeInputDialog(
            onDismiss = { showTypeDialog = false },
            onSend = { text, pressEnter ->
                showTypeDialog = false
                viewModel.sendType(text, pressEnter)
            },
        )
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
                modifier = Modifier.fillMaxWidth().height(56.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarIconAction(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    label = stringResource(R.string.action_back),
                    tag = "nav_back_button",
                    onClick = onBack,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Home,
                    label = stringResource(R.string.action_home),
                    tag = "nav_home_button",
                    onClick = onHome,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Refresh,
                    label = stringResource(R.string.action_refresh),
                    tag = "nav_refresh_button",
                    onClick = onRefresh,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Keyboard,
                    label = stringResource(R.string.action_type),
                    tag = "nav_type_button",
                    onClick = onType,
                )
                ToolbarIconAction(
                    icon = Icons.Filled.Settings,
                    label = stringResource(R.string.action_settings),
                    tag = "nav_settings_button",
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
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp).testTag(tag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun TypeInputDialog(
    onDismiss: () -> Unit,
    onSend: (String, Boolean) -> Unit,
) {
    var inputText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_type_title)) },
        text = {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text(stringResource(R.string.dialog_type_placeholder)) },
                modifier = Modifier.fillMaxWidth().testTag("type_input_field"),
                maxLines = 4,
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onSend(inputText, false) },
                    modifier = Modifier.testTag("type_send_button"),
                ) {
                    Text(stringResource(R.string.dialog_type_send))
                }
                Button(
                    onClick = { onSend(inputText, true) },
                    modifier = Modifier.testTag("type_send_enter_button"),
                ) {
                    Text(stringResource(R.string.dialog_type_send_enter))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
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
