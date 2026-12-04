package com.tabface.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fullscreen Cloud-Rendered Facebook client optimized for Samsung Galaxy Tab 2 (Android 4.1.2, 1GB RAM).
 */
public class MainActivity extends Activity {

    private static final int BACKEND_VIEWPORT_WIDTH = 600;
    private static final int BACKEND_VIEWPORT_HEIGHT = 900;
    private static final float TAP_MOVEMENT_THRESHOLD_PX = 20.0f;
    private static final float SCROLL_MULTIPLIER = 1.4f;

    private static final String PREFS_NAME = "tabface_prefs";
    private static final String KEY_BACKEND_URL = "backend_url";
    private static final String KEY_APP_SECRET = "app_secret";
    private static final String KEY_JPEG_QUALITY = "jpeg_quality";

    private static final String DEFAULT_BACKEND_URL = BuildConfig.DEFAULT_BACKEND_URL;
    private static final String DEFAULT_APP_SECRET = BuildConfig.DEFAULT_APP_SECRET;
    private static final int DEFAULT_JPEG_QUALITY = 65;

    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 60000;

    private ImageView viewportImageView;
    private ProgressBar topLoadingBar;
    private View statusOverlay;
    private TextView statusMessageText;

    private SharedPreferences prefs;
    private ExecutorService networkExecutor;
    private Handler mainHandler;

    private Bitmap currentBitmap;
    private volatile boolean isActivityDestroyed = false;
    private volatile boolean isRequestInFlight = false;

    private float touchDownX;
    private float touchDownY;
    private long lastBackPressMs = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        networkExecutor = Executors.newSingleThreadExecutor();
        mainHandler = new Handler(Looper.getMainLooper());

        viewportImageView = (ImageView) findViewById(R.id.viewportImageView);
        topLoadingBar = (ProgressBar) findViewById(R.id.topLoadingBar);
        statusOverlay = findViewById(R.id.statusOverlay);
        statusMessageText = (TextView) findViewById(R.id.statusMessageText);

        setupViewportTouchListener();
        setupToolbarButtons();

        UpdateManager.checkForUpdates(this, false);

        if (isBackendConfigured()) {
            showStatusOverlay(getString(R.string.status_connecting));
            requestFrame("GET", "/frame?quality=" + getJpegQuality());
        } else {
            showStatusOverlay(getString(R.string.status_configure_backend));
        }
    }

    @Override
    protected void onDestroy() {
        isActivityDestroyed = true;
        if (networkExecutor != null) {
            networkExecutor.shutdownNow();
        }
        if (viewportImageView != null) {
            viewportImageView.setImageDrawable(null);
        }
        if (currentBitmap != null && !currentBitmap.isRecycled()) {
            currentBitmap.recycle();
            currentBitmap = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 2000L) {
            super.onBackPressed();
            return;
        }
        lastBackPressMs = now;
        if (isBackendConfigured() && !isRequestInFlight) {
            requestFrame("POST", "/nav?action=back&quality=" + getJpegQuality());
        }
        Toast.makeText(this, R.string.toast_press_back_exit, Toast.LENGTH_SHORT).show();
    }

    private void setupViewportTouchListener() {
        viewportImageView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (!isBackendConfigured()) {
                    if (event.getAction() == MotionEvent.ACTION_UP) {
                        showSettingsDialog();
                    }
                    return true;
                }

                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        touchDownX = event.getX();
                        touchDownY = event.getY();
                        return true;

                    case MotionEvent.ACTION_UP:
                        if (isRequestInFlight) {
                            return true;
                        }
                        int viewWidth = v.getWidth();
                        int viewHeight = v.getHeight();
                        if (viewWidth <= 0 || viewHeight <= 0) {
                            return true;
                        }

                        float upX = event.getX();
                        float upY = event.getY();
                        float dx = upX - touchDownX;
                        float dy = upY - touchDownY;
                        double distance = Math.hypot(dx, dy);

                        if (distance < TAP_MOVEMENT_THRESHOLD_PX) {
                            int remoteX = mapCoordinate(upX, viewWidth, BACKEND_VIEWPORT_WIDTH);
                            int remoteY = mapCoordinate(upY, viewHeight, BACKEND_VIEWPORT_HEIGHT);
                            String endpoint = "/tap?x=" + remoteX
                                    + "&y=" + remoteY
                                    + "&quality=" + getJpegQuality();
                            requestFrame("POST", endpoint);
                        } else {
                            // Finger dragged up (touchDownY > upY) scrolls viewport down (+dy).
                            float deltaViewportY = ((touchDownY - upY) / (float) viewHeight)
                                    * BACKEND_VIEWPORT_HEIGHT
                                    * SCROLL_MULTIPLIER;
                            int scrollDy = Math.round(deltaViewportY);
                            if (scrollDy == 0) {
                                scrollDy = (touchDownY >= upY) ? 180 : -180;
                            }
                            scrollDy = Math.max(-2400, Math.min(2400, scrollDy));
                            String endpoint = "/scroll?dy=" + scrollDy
                                    + "&quality=" + getJpegQuality();
                            requestFrame("POST", endpoint);
                        }
                        return true;

                    default:
                        return true;
                }
            }
        });
    }

    private static int mapCoordinate(float viewPos, int viewSize, int backendSize) {
        float clamped = Math.max(0f, Math.min(viewPos, (float) viewSize));
        int mapped = Math.round((clamped / (float) viewSize) * backendSize);
        return Math.max(0, Math.min(backendSize - 1, mapped));
    }

    private void setupToolbarButtons() {
        Button btnBack = (Button) findViewById(R.id.btnBack);
        Button btnHome = (Button) findViewById(R.id.btnHome);
        Button btnRefresh = (Button) findViewById(R.id.btnRefresh);
        Button btnType = (Button) findViewById(R.id.btnType);
        Button btnSettings = (Button) findViewById(R.id.btnSettings);
        Button btnOverlayRetry = (Button) findViewById(R.id.btnOverlayRetry);
        Button btnOverlaySettings = (Button) findViewById(R.id.btnOverlaySettings);

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestFrame("POST", "/nav?action=back&quality=" + getJpegQuality());
            }
        });

        btnHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestFrame("POST", "/nav?action=home&quality=" + getJpegQuality());
            }
        });

        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestFrame("POST", "/nav?action=reload&quality=" + getJpegQuality());
            }
        });

        btnRefresh.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                requestFrame("GET", "/frame?quality=" + getJpegQuality());
                return true;
            }
        });

        btnType.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTypeDialog();
            }
        });

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
            }
        });

        btnOverlayRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBackendConfigured()) {
                    requestFrame("GET", "/frame?quality=" + getJpegQuality());
                } else {
                    showSettingsDialog();
                }
            }
        });

        btnOverlaySettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
            }
        });
    }

    private void showTypeDialog() {
        if (!isBackendConfigured()) {
            showSettingsDialog();
            return;
        }

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_type_text, null);
        final EditText inputField = (EditText) dialogView.findViewById(R.id.editTypeInput);

        AlertDialog.Builder builder = new AlertDialog.Builder(this, AlertDialog.THEME_HOLO_DARK);
        builder.setTitle(R.string.dialog_type_title);
        builder.setView(dialogView);
        builder.setPositiveButton(R.string.dialog_type_send_enter, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                sendTypedText(inputField.getText().toString(), true);
            }
        });
        builder.setNeutralButton(R.string.dialog_type_send, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                sendTypedText(inputField.getText().toString(), false);
            }
        });
        builder.setNegativeButton(R.string.dialog_cancel, null);

        final AlertDialog dialog = builder.create();
        inputField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendTypedText(inputField.getText().toString(), true);
                    dialog.dismiss();
                    return true;
                }
                return false;
            }
        });

        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
        inputField.requestFocus();
    }

    private void sendTypedText(String text, boolean pressEnter) {
        try {
            String encoded = URLEncoder.encode(text, "UTF-8");
            String endpoint = "/type?text=" + encoded
                    + "&enter=" + (pressEnter ? "true" : "false")
                    + "&quality=" + getJpegQuality();
            requestFrame("POST", endpoint);
        } catch (UnsupportedEncodingException e) {
            Toast.makeText(this, "UTF-8 encoding error", Toast.LENGTH_SHORT).show();
        }
    }

    private void showSettingsDialog() {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        final EditText editUrl = (EditText) dialogView.findViewById(R.id.editBackendUrl);
        final EditText editSecret = (EditText) dialogView.findViewById(R.id.editAppSecret);
        final EditText editQuality = (EditText) dialogView.findViewById(R.id.editJpegQuality);

        editUrl.setText(getBackendUrl());
        editSecret.setText(getAppSecret());
        editQuality.setText(String.valueOf(getJpegQuality()));

        AlertDialog.Builder builder = new AlertDialog.Builder(this, AlertDialog.THEME_HOLO_DARK);
        builder.setTitle(R.string.dialog_settings_title);
        builder.setView(dialogView);
        builder.setPositiveButton(R.string.dialog_settings_save, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String normalizedUrl = normalizeBaseUrl(editUrl.getText().toString());
                String secret = editSecret.getText().toString().trim();
                int quality = parseQuality(editQuality.getText().toString().trim());

                prefs.edit()
                        .putString(KEY_BACKEND_URL, normalizedUrl)
                        .putString(KEY_APP_SECRET, secret)
                        .putInt(KEY_JPEG_QUALITY, quality)
                        .apply();

                Toast.makeText(MainActivity.this, R.string.toast_settings_saved, Toast.LENGTH_SHORT).show();

                if (isBackendConfigured()) {
                    requestFrame("GET", "/frame?quality=" + quality);
                } else {
                    showStatusOverlay(getString(R.string.status_configure_backend));
                }
            }
        });
        builder.setNeutralButton(R.string.dialog_settings_check_update, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                UpdateManager.checkForUpdates(MainActivity.this, true);
            }
        });
        builder.setNegativeButton(R.string.dialog_cancel, null);
        builder.show();
    }

    private void requestFrame(final String method, final String pathAndQuery) {
        if (!isBackendConfigured()) {
            showStatusOverlay(getString(R.string.status_configure_backend));
            return;
        }
        if (isActivityDestroyed) {
            return;
        }

        final String fullUrl = normalizeBaseUrl(getBackendUrl()) + pathAndQuery;
        final String secret = getAppSecret();

        setLoadingState(true);
        isRequestInFlight = true;

        networkExecutor.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection connection = null;
                InputStream inputStream = null;
                try {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("X-App-Token", secret);
                    headers.put("User-Agent", "TabFace-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "image/jpeg");

                    connection = NetworkUtils.openConnectionWithRedirects(
                            fullUrl,
                            method,
                            headers,
                            CONNECT_TIMEOUT_MS,
                            READ_TIMEOUT_MS
                    );

                    int statusCode = connection.getResponseCode();
                    if (statusCode == HttpURLConnection.HTTP_UNAUTHORIZED) {
                        postError("Unauthorized (HTTP 401): Check your APP_SECRET in Settings.");
                        return;
                    }
                    if (statusCode != HttpURLConnection.HTTP_OK) {
                        postError("Backend returned HTTP " + statusCode);
                        return;
                    }

                    inputStream = connection.getInputStream();
                    byte[] jpegBytes = NetworkUtils.readAllBytes(inputStream);
                    final Bitmap decoded = decodeRgb565Bitmap(jpegBytes);
                    if (decoded == null) {
                        postError("Received empty or unreadable frame from backend.");
                        return;
                    }

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isActivityDestroyed || isFinishing()) {
                                if (!decoded.isRecycled()) {
                                    decoded.recycle();
                                }
                                return;
                            }
                            Bitmap previous = currentBitmap;
                            currentBitmap = decoded;
                            viewportImageView.setImageBitmap(decoded);
                            statusOverlay.setVisibility(View.GONE);
                            if (previous != null && previous != decoded && !previous.isRecycled()) {
                                previous.recycle();
                            }
                            setLoadingState(false);
                            isRequestInFlight = false;
                        }
                    });
                } catch (IOException e) {
                    postError("Connection error: " + e.getMessage());
                } catch (OutOfMemoryError oom) {
                    System.gc();
                    postError("Low memory while decoding frame. Lower JPEG quality in Settings.");
                } finally {
                    NetworkUtils.closeQuietly(inputStream);
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        });
    }

    @SuppressWarnings("deprecation")
    private Bitmap decodeRgb565Bitmap(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0) {
            return null;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        options.inDither = true;
        options.inPurgeable = true;
        options.inInputShareable = true;
        return BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, options);
    }

    private void postError(final String message) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isActivityDestroyed || isFinishing()) {
                    return;
                }
                setLoadingState(false);
                isRequestInFlight = false;
                if (currentBitmap == null) {
                    showStatusOverlay(message);
                } else {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void setLoadingState(final boolean loading) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!isActivityDestroyed && topLoadingBar != null) {
                    topLoadingBar.setVisibility(loading ? View.VISIBLE : View.GONE);
                }
            }
        });
    }

    private void showStatusOverlay(String message) {
        statusMessageText.setText(message);
        statusOverlay.setVisibility(View.VISIBLE);
    }

    private String getBackendUrl() {
        String saved = prefs.getString(KEY_BACKEND_URL, null);
        if (saved == null || saved.trim().length() == 0 || "YOUR_BACKEND_URL".equals(saved.trim())) {
            return DEFAULT_BACKEND_URL;
        }
        return saved;
    }

    private String getAppSecret() {
        String saved = prefs.getString(KEY_APP_SECRET, null);
        if (saved == null || saved.trim().length() == 0 || "YOUR_SECRET_PIN".equals(saved.trim())) {
            return DEFAULT_APP_SECRET;
        }
        return saved;
    }

    private int getJpegQuality() {
        return prefs.getInt(KEY_JPEG_QUALITY, DEFAULT_JPEG_QUALITY);
    }

    private boolean isBackendConfigured() {
        String url = normalizeBaseUrl(getBackendUrl());
        return url.length() > 0
                && !"YOUR_BACKEND_URL".equals(url)
                && (url.startsWith("http://") || url.startsWith("https://"));
    }

    private static String normalizeBaseUrl(String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static int parseQuality(String rawQuality) {
        try {
            int parsed = Integer.parseInt(rawQuality);
            return Math.max(15, Math.min(95, parsed));
        } catch (NumberFormatException e) {
            return DEFAULT_JPEG_QUALITY;
        }
    }
}
