package com.tabface.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 1-click GitHub Releases auto-updater designed for Android 4.1.2 (API 16).
 */
public final class UpdateManager {

    public static final String GITHUB_OWNER = "YOUR_GITHUB_USERNAME";
    public static final String GITHUB_REPO = "YOUR_REPO_NAME";

    private static final String APK_FILE_NAME = "TabFaceUpdate.apk";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 60000;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UpdateManager() {
    }

    public static void checkForUpdates(final Activity activity, final boolean userInitiated) {
        if (activity == null || activity.isFinishing()) {
            return;
        }

        Thread checkThread = new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection connection = null;
                InputStream inputStream = null;
                try {
                    String apiUrl = "https://api.github.com/repos/"
                            + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest";

                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabFace-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/vnd.github+json");

                    connection = NetworkUtils.openConnectionWithRedirects(
                            apiUrl,
                            "GET",
                            headers,
                            CONNECT_TIMEOUT_MS,
                            READ_TIMEOUT_MS
                    );

                    int statusCode = connection.getResponseCode();
                    if (statusCode != HttpURLConnection.HTTP_OK) {
                        if (userInitiated) {
                            showToast(activity, "Update check failed (HTTP " + statusCode + ")");
                        }
                        return;
                    }

                    inputStream = connection.getInputStream();
                    String jsonText = NetworkUtils.readUtf8String(inputStream);
                    JSONObject releaseJson = new JSONObject(jsonText);

                    final String tagName = releaseJson.optString("tag_name", "").trim();
                    int remoteVersionCode = parseBuildNumber(tagName);
                    if (remoteVersionCode <= BuildConfig.VERSION_CODE) {
                        if (userInitiated) {
                            showToast(activity, activity.getString(R.string.update_up_to_date));
                        }
                        return;
                    }

                    final String apkUrl = findApkDownloadUrl(releaseJson.optJSONArray("assets"));
                    if (apkUrl == null) {
                        if (userInitiated) {
                            showToast(activity, "Release " + tagName + " has no APK asset.");
                        }
                        return;
                    }

                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!activity.isFinishing()) {
                                showUpdateAvailableDialog(activity, tagName, apkUrl);
                            }
                        }
                    });
                } catch (IOException e) {
                    if (userInitiated) {
                        showToast(activity, "Update check error: " + e.getMessage());
                    }
                } catch (JSONException e) {
                    if (userInitiated) {
                        showToast(activity, "Invalid GitHub release metadata.");
                    }
                } finally {
                    NetworkUtils.closeQuietly(inputStream);
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        }, "TabFace-UpdateCheck");
        checkThread.start();
    }

    /**
     * Parses build number integer from tag format "v1.0.<number>".
     */
    private static int parseBuildNumber(String tagName) {
        if (tagName == null || tagName.length() == 0) {
            return -1;
        }
        String cleaned = tagName.startsWith("v") || tagName.startsWith("V")
                ? tagName.substring(1)
                : tagName;
        int lastDot = cleaned.lastIndexOf('.');
        String numericPart = lastDot >= 0 ? cleaned.substring(lastDot + 1) : cleaned;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < numericPart.length(); i++) {
            char c = numericPart.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            } else {
                break;
            }
        }
        if (digits.length() == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String findApkDownloadUrl(JSONArray assets) {
        if (assets == null) {
            return null;
        }
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            String downloadUrl = asset.optString("browser_download_url", "");
            if (name.toLowerCase(Locale.US).endsWith(".apk") && downloadUrl.length() > 0) {
                return downloadUrl;
            }
        }
        return null;
    }

    private static void showUpdateAvailableDialog(
            final Activity activity,
            final String tagName,
            final String apkDownloadUrl
    ) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, AlertDialog.THEME_HOLO_DARK);
        builder.setTitle(activity.getString(R.string.update_dialog_title_fmt, tagName));
        builder.setMessage(activity.getString(R.string.update_dialog_message_fmt, tagName));
        builder.setCancelable(true);
        builder.setPositiveButton(R.string.update_now, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                downloadAndInstallApk(activity, apkDownloadUrl, tagName);
            }
        });
        builder.show();
    }

    private static void downloadAndInstallApk(
            final Activity activity,
            final String apkDownloadUrl,
            final String tagName
    ) {
        final ProgressDialog progressDialog = new ProgressDialog(activity, ProgressDialog.THEME_HOLO_DARK);
        progressDialog.setTitle(activity.getString(R.string.update_dialog_title_fmt, tagName));
        progressDialog.setMessage(activity.getString(R.string.update_downloading));
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setIndeterminate(false);
        progressDialog.setMax(100);
        progressDialog.setProgress(0);
        progressDialog.setCancelable(false);
        progressDialog.show();

        Thread downloadThread = new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection connection = null;
                InputStream inputStream = null;
                FileOutputStream fileOut = null;
                try {
                    File downloadsDir = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                    );
                    if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
                        throw new IOException("Unable to access Downloads directory.");
                    }

                    final File apkFile = new File(downloadsDir, APK_FILE_NAME);
                    if (apkFile.exists() && !apkFile.delete()) {
                        throw new IOException("Unable to overwrite existing update APK.");
                    }

                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabFace-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/octet-stream");

                    connection = NetworkUtils.openConnectionWithRedirects(
                            apkDownloadUrl,
                            "GET",
                            headers,
                            CONNECT_TIMEOUT_MS,
                            DOWNLOAD_READ_TIMEOUT_MS
                    );

                    int statusCode = connection.getResponseCode();
                    if (statusCode != HttpURLConnection.HTTP_OK) {
                        throw new IOException("Download failed with HTTP " + statusCode);
                    }

                    final int totalBytes = connection.getContentLength();
                    if (totalBytes <= 0) {
                        MAIN_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                if (progressDialog.isShowing()) {
                                    progressDialog.setIndeterminate(true);
                                }
                            }
                        });
                    }

                    inputStream = connection.getInputStream();
                    fileOut = new FileOutputStream(apkFile);

                    byte[] buffer = new byte[8192];
                    int bytesRead;
                    long downloadedBytes = 0;
                    int lastPercent = -1;

                    while ((bytesRead = inputStream.read(buffer)) != -1) {
                        fileOut.write(buffer, 0, bytesRead);
                        downloadedBytes += bytesRead;

                        if (totalBytes > 0) {
                            final int percent = (int) Math.min(100L, (downloadedBytes * 100L) / totalBytes);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                MAIN_HANDLER.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (progressDialog.isShowing()) {
                                            progressDialog.setProgress(percent);
                                        }
                                    }
                                });
                            }
                        }
                    }

                    fileOut.flush();
                    NetworkUtils.closeQuietly(fileOut);
                    fileOut = null;

                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            dismissQuietly(progressDialog);
                            if (!activity.isFinishing()) {
                                triggerApkInstall(activity, apkFile);
                            }
                        }
                    });
                } catch (final IOException e) {
                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            dismissQuietly(progressDialog);
                            Toast.makeText(
                                    activity,
                                    activity.getString(R.string.update_failed) + " (" + e.getMessage() + ")",
                                    Toast.LENGTH_LONG
                            ).show();
                        }
                    });
                } finally {
                    NetworkUtils.closeQuietly(fileOut);
                    NetworkUtils.closeQuietly(inputStream);
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        }, "TabFace-ApkDownload");
        downloadThread.start();
    }

    private static void triggerApkInstall(Activity activity, File apkFile) {
        Intent installIntent = new Intent(Intent.ACTION_VIEW);
        installIntent.setDataAndType(
                Uri.fromFile(apkFile),
                "application/vnd.android.package-archive"
        );
        installIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(installIntent);
    }

    private static void dismissQuietly(ProgressDialog dialog) {
        try {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (IllegalArgumentException ignored) {
            // Activity already detached from window manager.
        }
    }

    private static void showToast(final Activity activity, final String message) {
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                if (!activity.isFinishing()) {
                    Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }
}
