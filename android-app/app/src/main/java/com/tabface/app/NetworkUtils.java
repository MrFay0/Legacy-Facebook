package com.tabface.app;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Legacy Android 4.1.2 (API 16) networking utility providing:
 * 1. Explicit TLSv1.1 / TLSv1.2 enablement on every SSLSocket.
 * 2. Permissive TrustManager to bypass expired Android 4.1.2 system root CAs.
 * 3. Manual HTTP 301/302/303/307/308 redirect handling that re-attaches TLS 1.2 on every hop.
 */
public final class NetworkUtils {

    private static final int MAX_REDIRECTS = 10;
    private static final int IO_BUFFER_SIZE = 8192;

    private static volatile SSLSocketFactory cachedSocketFactory;
    private static final HostnameVerifier TRUST_ALL_HOSTNAMES = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return hostname != null && hostname.length() > 0;
        }
    };

    private NetworkUtils() {
    }

    public static SSLSocketFactory getTlsSocketFactory() throws IOException {
        if (cachedSocketFactory == null) {
            synchronized (NetworkUtils.class) {
                if (cachedSocketFactory == null) {
                    try {
                        TrustManager[] trustManagers = new TrustManager[]{
                                new LegacyTrustManager()
                        };
                        SSLContext sslContext = SSLContext.getInstance("TLS");
                        sslContext.init(null, trustManagers, new SecureRandom());
                        cachedSocketFactory = new TLSSocketFactory(sslContext.getSocketFactory());
                    } catch (NoSuchAlgorithmException e) {
                        throw new IOException("TLS algorithm unavailable on device", e);
                    } catch (KeyManagementException e) {
                        throw new IOException("Failed to initialize TLS SSLContext", e);
                    }
                }
            }
        }
        return cachedSocketFactory;
    }

    /**
     * Opens an HttpURLConnection and manually follows HTTP 301/302/303/307/308 redirects,
     * re-attaching TLSSocketFactory on every HTTPS hop.
     */
    public static HttpURLConnection openConnectionWithRedirects(
            String urlString,
            String method,
            Map<String, String> headers,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws IOException {
        URL currentUrl = new URL(urlString);
        String originalHost = currentUrl.getHost();
        String currentMethod = method;

        for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
            HttpURLConnection connection = (HttpURLConnection) currentUrl.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setUseCaches(false);
            connection.setRequestMethod(currentMethod);

            if (connection instanceof HttpsURLConnection) {
                HttpsURLConnection httpsConn = (HttpsURLConnection) connection;
                httpsConn.setSSLSocketFactory(getTlsSocketFactory());
                httpsConn.setHostnameVerifier(TRUST_ALL_HOSTNAMES);
            }

            if (headers != null) {
                boolean sameHost = originalHost != null && originalHost.equalsIgnoreCase(currentUrl.getHost());
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    String key = entry.getKey();
                    String value = entry.getValue();
                    if (key == null || value == null) {
                        continue;
                    }
                    // Never forward private app auth tokens across third-party redirect domains.
                    if (!sameHost && "X-App-Token".equalsIgnoreCase(key)) {
                        continue;
                    }
                    connection.setRequestProperty(key, value);
                }
            }

            if ("POST".equalsIgnoreCase(currentMethod)) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(0);
            }

            int statusCode = connection.getResponseCode();
            if (isRedirectStatus(statusCode)) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.trim().length() == 0) {
                    throw new IOException("Redirect status " + statusCode + " missing Location header");
                }
                currentUrl = new URL(currentUrl, location.trim());
                if (statusCode == HttpURLConnection.HTTP_MOVED_PERM
                        || statusCode == HttpURLConnection.HTTP_MOVED_TEMP
                        || statusCode == HttpURLConnection.HTTP_SEE_OTHER) {
                    currentMethod = "GET";
                }
                continue;
            }

            return connection;
        }

        throw new IOException("Too many HTTP redirects (>" + MAX_REDIRECTS + ") for " + urlString);
    }

    private static boolean isRedirectStatus(int statusCode) {
        return statusCode == HttpURLConnection.HTTP_MOVED_PERM
                || statusCode == HttpURLConnection.HTTP_MOVED_TEMP
                || statusCode == HttpURLConnection.HTTP_SEE_OTHER
                || statusCode == 307
                || statusCode == 308;
    }

    public static byte[] readAllBytes(InputStream inputStream) throws IOException {
        if (inputStream == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(16384);
        byte[] buffer = new byte[IO_BUFFER_SIZE];
        int bytesRead;
        while ((bytesRead = inputStream.read(buffer)) != -1) {
            output.write(buffer, 0, bytesRead);
        }
        return output.toByteArray();
    }

    public static String readUtf8String(InputStream inputStream) throws IOException {
        byte[] data = readAllBytes(inputStream);
        return new String(data, "UTF-8");
    }

    public static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // Ignored during cleanup.
            }
        }
    }

    /**
     * Custom TrustManager allowing HTTPS connections on Android 4.1.2 devices whose
     * built-in root CA store has expired.
     */
    private static final class LegacyTrustManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // Accepted for legacy API 16 compatibility.
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // Accepted to bypass expired Android 4.1.2 system root certificates.
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * Custom SSLSocketFactory that explicitly enables TLSv1.2 and TLSv1.1 on every socket.
     * Required on Android 4.1.2 (API 16) where TLS 1.2 is supported by OpenSSL but disabled by default.
     */
    public static final class TLSSocketFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;

        public TLSSocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return enableModernTls(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return enableModernTls(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return enableModernTls(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return enableModernTls(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return enableModernTls(delegate.createSocket(address, port, localAddress, localPort));
        }

        @Override
        public Socket createSocket() throws IOException {
            return enableModernTls(delegate.createSocket());
        }

        private Socket enableModernTls(Socket socket) {
            if (socket instanceof SSLSocket) {
                SSLSocket sslSocket = (SSLSocket) socket;
                String[] supported = sslSocket.getSupportedProtocols();
                List<String> enabled = new ArrayList<String>();
                if (supported != null) {
                    for (String protocol : supported) {
                        if ("TLSv1.2".equals(protocol) || "TLSv1.1".equals(protocol)) {
                            enabled.add(protocol);
                        }
                    }
                }
                if (!enabled.isEmpty()) {
                    sslSocket.setEnabledProtocols(enabled.toArray(new String[enabled.size()]));
                }
            }
            return socket;
        }
    }
}
