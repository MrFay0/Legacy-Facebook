package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class TabFaceUiState(
    val backendUrl: String = TabFaceViewModel.DEFAULT_BACKEND_URL,
    val appSecret: String = TabFaceViewModel.DEFAULT_APP_SECRET,
    val jpegQuality: Int = TabFaceViewModel.DEFAULT_QUALITY,
    val frameBitmap: Bitmap? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isConfigured: Boolean = false,
)

class TabFaceViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val BACKEND_WIDTH = 600
        const val BACKEND_HEIGHT = 900
        val DEFAULT_BACKEND_URL: String = BuildConfig.TABFACE_BACKEND_URL
        val DEFAULT_APP_SECRET: String = BuildConfig.TABFACE_APP_SECRET
        const val DEFAULT_QUALITY = 65

        private const val PREFS_NAME = "tabface_preview_prefs"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_APP_SECRET = "app_secret"
        private const val KEY_QUALITY = "jpeg_quality"
    }

    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val httpClient =
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<TabFaceUiState> = _uiState.asStateFlow()

    init {
        if (_uiState.value.isConfigured) {
            fetchFrame()
        }
    }

    private fun loadInitialState(): TabFaceUiState {
        val savedUrl = prefs.getString(KEY_BACKEND_URL, null)
        val savedSecret = prefs.getString(KEY_APP_SECRET, null)
        val url =
            if (savedUrl.isNullOrBlank() || savedUrl == "YOUR_BACKEND_URL") {
                DEFAULT_BACKEND_URL
            } else {
                savedUrl
            }
        val secret =
            if (savedSecret.isNullOrBlank() || savedSecret == "YOUR_SECRET_PIN") {
                DEFAULT_APP_SECRET
            } else {
                savedSecret
            }
        val quality = prefs.getInt(KEY_QUALITY, DEFAULT_QUALITY).coerceIn(15, 95)
        return TabFaceUiState(
            backendUrl = url,
            appSecret = secret,
            jpegQuality = quality,
            isConfigured = isUrlValid(url),
        )
    }

    fun saveSettings(rawUrl: String, rawSecret: String, rawQuality: String) {
        val normalizedUrl = normalizeUrl(rawUrl)
        val secret = rawSecret.trim()
        val quality = rawQuality.trim().toIntOrNull()?.coerceIn(15, 95) ?: DEFAULT_QUALITY
        val configured = isUrlValid(normalizedUrl)

        prefs.edit()
            .putString(KEY_BACKEND_URL, normalizedUrl.ifEmpty { DEFAULT_BACKEND_URL })
            .putString(KEY_APP_SECRET, secret)
            .putInt(KEY_QUALITY, quality)
            .apply()

        _uiState.update {
            it.copy(
                backendUrl = normalizedUrl.ifEmpty { DEFAULT_BACKEND_URL },
                appSecret = secret,
                jpegQuality = quality,
                isConfigured = configured,
                errorMessage = null,
            )
        }

        if (configured) {
            fetchFrame()
        }
    }

    fun fetchFrame() {
        val quality = _uiState.value.jpegQuality
        executeFrameRequest(isPost = false, pathAndQuery = "/frame?quality=$quality")
    }

    fun sendTap(x: Int, y: Int) {
        val clampedX = x.coerceIn(0, BACKEND_WIDTH - 1)
        val clampedY = y.coerceIn(0, BACKEND_HEIGHT - 1)
        val quality = _uiState.value.jpegQuality
        executeFrameRequest(isPost = true, pathAndQuery = "/tap?x=$clampedX&y=$clampedY&quality=$quality")
    }

    fun sendScroll(dy: Int) {
        val clampedDy = dy.coerceIn(-2400, 2400)
        val quality = _uiState.value.jpegQuality
        executeFrameRequest(isPost = true, pathAndQuery = "/scroll?dy=$clampedDy&quality=$quality")
    }

    fun sendType(text: String, pressEnter: Boolean) {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val quality = _uiState.value.jpegQuality
        executeFrameRequest(
            isPost = true,
            pathAndQuery = "/type?text=$encoded&enter=$pressEnter&quality=$quality",
        )
    }

    fun sendNav(action: String) {
        val quality = _uiState.value.jpegQuality
        executeFrameRequest(isPost = true, pathAndQuery = "/nav?action=$action&quality=$quality")
    }

    private fun executeFrameRequest(isPost: Boolean, pathAndQuery: String) {
        val state = _uiState.value
        if (!state.isConfigured) {
            return
        }
        val fullUrl = normalizeUrl(state.backendUrl) + pathAndQuery

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val requestBuilder =
                    Request.Builder()
                        .url(fullUrl)
                        .header("X-App-Token", state.appSecret)
                        .header("Accept", "image/jpeg")

                if (isPost) {
                    requestBuilder.post("".toRequestBody("text/plain".toMediaType()))
                } else {
                    requestBuilder.get()
                }

                httpClient.newCall(requestBuilder.build()).execute().use { response ->
                    when {
                        response.code == 401 -> {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Unauthorized (HTTP 401). Check APP_SECRET in Settings.",
                                )
                            }
                        }
                        !response.isSuccessful -> {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Backend returned HTTP ${response.code}.",
                                )
                            }
                        }
                        else -> {
                            val bytes = response.body?.bytes()
                            val options =
                                BitmapFactory.Options().apply {
                                    inPreferredConfig = Bitmap.Config.RGB_565
                                }
                            val bitmap =
                                if (bytes != null && bytes.isNotEmpty()) {
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                                } else {
                                    null
                                }
                            if (bitmap == null) {
                                _uiState.update {
                                    it.copy(
                                        isLoading = false,
                                        errorMessage = "Empty or unreadable JPEG frame received.",
                                    )
                                }
                            } else {
                                _uiState.update {
                                    it.copy(
                                        frameBitmap = bitmap,
                                        isLoading = false,
                                        errorMessage = null,
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Connection failed: ${e.message ?: "Network error"}",
                    )
                }
            }
        }
    }

    private fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

    private fun isUrlValid(raw: String): Boolean {
        val cleaned = normalizeUrl(raw)
        return cleaned.isNotEmpty() &&
            cleaned != DEFAULT_BACKEND_URL &&
            (cleaned.startsWith("http://") || cleaned.startsWith("https://"))
    }
}
