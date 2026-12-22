package com.pcremote;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTP/HTTPS client for the PC Remote Control server.
 *
 * HTTPS certificates are self-signed, so the client pins the SHA-256 fingerprint
 * of the server certificate (trust on first use, confirmed by the user against
 * the code shown in the server console). The PIN is only ever sent over HTTPS
 * (or over a private VPN tunnel when the user explicitly uses http://).
 */
public class ApiClient {
    public interface ProgressListener {
        void onProgress(long done, long total);
    }

    public static class ApiException extends Exception {
        public final int code;
        public ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public static class ProbeResult {
        public String fingerprint = "";
        public String shortCode = "";
        public JSONObject health;
    }

    private final String baseUrl;
    private final String pinnedFingerprint;
    private volatile String token;

    public ApiClient(String baseUrl, String token, String pinnedFingerprint) {
        this.baseUrl = baseUrl;
        this.token = token == null ? "" : token;
        this.pinnedFingerprint = pinnedFingerprint == null ? "" : pinnedFingerprint;
    }

    public String baseUrl() { return baseUrl; }
    public String token() { return token; }
    public void setToken(String value) { token = value == null ? "" : value; }
    public boolean isHttps() { return baseUrl.startsWith("https://"); }

    public static String normalizeUrl(String value) {
        String result = value == null ? "" : value.trim();
        if (result.isEmpty()) return "";
        if (!result.startsWith("http://") && !result.startsWith("https://")) result = "https://" + result;
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Short human readable code, e.g. ABF3-59AF-D7D5-4E91. */
    public static String shortCode(String fingerprintHex) {
        String upper = fingerprintHex == null ? "" : fingerprintHex.toUpperCase(Locale.US);
        String raw = upper.length() > 16 ? upper.substring(0, 16) : upper;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i += 4) {
            if (sb.length() > 0) sb.append('-');
            sb.append(raw, i, Math.min(raw.length(), i + 4));
        }
        return sb.toString();
    }

    public static String friendlyError(Throwable e) {
        if (e instanceof ApiException) {
            String msg = e.getMessage();
            return msg == null || msg.isEmpty() ? "Ошибка сервера" : msg;
        }
        if (e instanceof UnknownHostException) return "Сервер не найден. Проверьте адрес и сеть.";
        if (e instanceof SocketTimeoutException) return "Превышено время ожидания. Проверьте, что ПК включён и сервер запущен.";
        if (e instanceof ConnectException) return "Не удалось подключиться. Сервер выключен или порт закрыт.";
        if (e instanceof SSLException) return "Ошибка защищённого соединения: " + safe(e.getMessage());
        if (e instanceof IOException) {
            String m = e.getMessage();
            if (m != null && !m.isEmpty()) return m;
            return "Сетевая ошибка";
        }
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "Операция не выполнена" : m;
    }

    private static String safe(String s) { return s == null ? "" : s; }

    // ------------------------------------------------------------------
    // TLS with certificate pinning
    // ------------------------------------------------------------------

    private SSLSocketFactory pinnedSocketFactory(final String pin, final String[] captured) throws Exception {
        TrustManager[] managers = new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }

            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Сервер не прислал сертификат");
                String actual;
                try {
                    actual = sha256Hex(chain[0].getEncoded());
                } catch (Exception e) {
                    throw new CertificateException("Не удалось прочитать сертификат сервера");
                }
                if (captured != null) captured[0] = actual;
                if (pin != null && !pin.isEmpty() && !pin.equalsIgnoreCase(actual)) {
                    throw new CertificateException("Сертификат сервера изменился. Подключение остановлено для безопасности.");
                }
            }

            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers, new SecureRandom());
        return context.getSocketFactory();
    }

    private HttpURLConnection open(String path, String method, int connectTimeout, int readTimeout) throws Exception {
        URL url = new URL(baseUrl + path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(connectTimeout);
        connection.setReadTimeout(readTimeout);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (connection instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) connection;
            https.setSSLSocketFactory(pinnedSocketFactory(pinnedFingerprint, null));
            // Certificate fingerprint pinning replaces classic hostname verification.
            https.setHostnameVerifier(new HostnameVerifier() {
                @Override public boolean verify(String hostname, SSLSession session) { return true; }
            });
        }
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String errorMessage(String response, int code) {
        try {
            JSONObject object = new JSONObject(response);
            Object error = object.opt("error");
            if (error instanceof JSONObject) {
                String msg = ((JSONObject) error).optString("message", "");
                if (!msg.isEmpty()) return msg;
            } else if (error instanceof String && !((String) error).isEmpty()) {
                return (String) error;
            }
            String msg = object.optString("message", "");
            if (!msg.isEmpty()) return msg;
        } catch (Exception ignored) { }
        if (code == 401) return "Требуется авторизация";
        if (code == 429) return "Слишком много попыток. Подождите минуту.";
        return "HTTP " + code;
    }

    private static byte[] readLimited(InputStream source, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (source == null) return out.toByteArray();
        byte[] buffer = new byte[32768];
        int count;
        while ((count = source.read(buffer)) != -1) {
            if (out.size() + count > maxBytes) throw new IOException("Ответ сервера слишком большой");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    public String request(String method, String path, String body, String contentType) throws Exception {
        return request(method, path, body, contentType, 15000);
    }

    public String request(String method, String path, String body, String contentType, int readTimeoutMs) throws Exception {
        HttpURLConnection connection = open(path, method, 5000, readTimeoutMs);
        try {
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", contentType != null ? contentType : "application/json; charset=utf-8");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = connection.getResponseCode();
            InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            String response = readAll(source);
            if (source != null) {
                try { source.close(); } catch (IOException ignored) { }
            }
            if (code < 200 || code >= 300) {
                connection.disconnect();
                throw new ApiException(code, errorMessage(response, code));
            }
            // Do NOT call disconnect() on success: the HTTP/1.1 keep-alive
            // connection is reused for the next request (much lower latency
            // for mouse movement).
            return response;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            connection.disconnect();
            throw e;
        }
    }

    public JSONObject get(String path) throws Exception {
        return new JSONObject(request("GET", path, null, null));
    }

    /** GET returning raw bytes (screen frames). Keeps the connection alive on success. */
    public byte[] getBytes(String path) throws Exception {
        HttpURLConnection connection = open(path, "GET", 5000, 15000);
        try {
            int code = connection.getResponseCode();
            InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            if (source != null) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = source.read(buffer)) != -1) out.write(buffer, 0, count);
                source.close();
            }
            if (code < 200 || code >= 300) {
                connection.disconnect();
                throw new ApiException(code, errorMessage(new String(out.toByteArray(), StandardCharsets.UTF_8), code));
            }
            return out.toByteArray();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            connection.disconnect();
            throw e;
        }
    }

    /** POSTs JSON to the PC and returns a binary response (JARVIS speech audio). */
    public byte[] postBytes(String path, JSONObject body, int readTimeoutMs) throws Exception {
        HttpURLConnection connection = open(path, "POST", 5000, readTimeoutMs);
        try {
            connection.setRequestProperty("Accept", "audio/*, application/octet-stream");
            byte[] bytes = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int code = connection.getResponseCode();
            InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            byte[] response = readLimited(source, code >= 200 && code < 300 ? 8 * 1024 * 1024 : 256 * 1024);
            if (source != null) {
                try { source.close(); } catch (IOException ignored) { }
            }
            if (code < 200 || code >= 300) {
                connection.disconnect();
                throw new ApiException(code, errorMessage(new String(response, StandardCharsets.UTF_8), code));
            }
            return response;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            connection.disconnect();
            throw e;
        }
    }

    /** Direct HTTPS request to an external speech API, used when the PC proxy is unavailable. */
    public static byte[] directPostBytes(String target, String bearer, JSONObject body, int readTimeoutMs) throws Exception {
        URL url = new URL(target);
        if (!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("Недопустимый адрес API озвучки");
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(readTimeoutMs);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "audio/*, application/octet-stream");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (bearer != null && !bearer.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + bearer);
        try {
            byte[] bytes = (body == null ? new JSONObject() : body).toString().getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int code = connection.getResponseCode();
            InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            byte[] response = readLimited(source, code >= 200 && code < 300 ? 8 * 1024 * 1024 : 256 * 1024);
            if (source != null) {
                try { source.close(); } catch (IOException ignored) { }
            }
            if (code < 200 || code >= 300) {
                throw new ApiException(code, errorMessage(new String(response, StandardCharsets.UTF_8), code));
            }
            return response;
        } finally {
            connection.disconnect();
        }
    }

    public JSONObject post(String path, JSONObject body) throws Exception {
        return post(path, body, 15000);
    }

    public JSONObject post(String path, JSONObject body, int readTimeoutMs) throws Exception {
        return new JSONObject(request("POST", path, body == null ? "{}" : body.toString(), null, readTimeoutMs));
    }

    public JSONObject post(String path) throws Exception {
        return post(path, new JSONObject());
    }

    public JSONObject delete(String path) throws Exception {
        return new JSONObject(request("DELETE", path, null, null));
    }

    /** Unauthenticated health check, used by the connection monitor. */
    public JSONObject health() throws Exception {
        return get("/health");
    }

    /**
     * First connection: accepts the certificate without pinning and returns
     * its SHA-256 fingerprint plus the /health payload. The caller must show
     * the code to the user and only then store the fingerprint.
     */
    public static ProbeResult probe(String normalizedBaseUrl) throws Exception {
        ProbeResult result = new ProbeResult();
        URL url = new URL(normalizedBaseUrl + "/health");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(10000);
        connection.setUseCaches(false);
        try {
            if (connection instanceof HttpsURLConnection) {
                final String[] captured = new String[1];
                HttpsURLConnection https = (HttpsURLConnection) connection;
                ApiClient temp = new ApiClient(normalizedBaseUrl, "", "");
                https.setSSLSocketFactory(temp.pinnedSocketFactory(null, captured));
                https.setHostnameVerifier(new HostnameVerifier() {
                    @Override public boolean verify(String hostname, SSLSession session) { return true; }
                });
                // Trigger the handshake before reading the response.
                int code = connection.getResponseCode();
                InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
                String response = readAll(source);
                result.fingerprint = captured[0] == null ? "" : captured[0];
                result.shortCode = shortCode(result.fingerprint);
                if (code < 200 || code >= 300) throw new ApiException(code, errorMessage(response, code));
                result.health = new JSONObject(response);
            } else {
                int code = connection.getResponseCode();
                InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
                String response = readAll(source);
                if (code < 200 || code >= 300) throw new ApiException(code, errorMessage(response, code));
                result.health = new JSONObject(response);
            }
        } finally {
            connection.disconnect();
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Upload / download
    // ------------------------------------------------------------------

    public JSONObject upload(String displayName, InputStream source, long size, ProgressListener listener) throws Exception {
        String boundary = "----PCRemote" + System.currentTimeMillis();
        String safeName = displayName.replace("\"", "_").replace("\r", " ").replace("\n", " ");
        byte[] header = (
                "--" + boundary + "\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"" + safeName + "\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        ).getBytes(StandardCharsets.UTF_8);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        long total = header.length + size + footer.length;

        HttpURLConnection connection = open("/api/upload", "POST", 7000, 300000);
        try {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setFixedLengthStreamingMode(total);
            long done = 0;
            try (OutputStream out = connection.getOutputStream()) {
                out.write(header);
                done += header.length;
                byte[] buffer = new byte[256 * 1024];
                int count;
                while ((count = source.read(buffer)) != -1) {
                    out.write(buffer, 0, count);
                    done += count;
                    if (listener != null) listener.onProgress(done, total);
                }
                out.write(footer);
                done += footer.length;
                if (listener != null) listener.onProgress(total, total);
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            String response = readAll(stream);
            if (code < 200 || code >= 300) throw new ApiException(code, errorMessage(response, code));
            return new JSONObject(response);
        } finally {
            connection.disconnect();
        }
    }

    public long download(String name, OutputStream target, ProgressListener listener) throws Exception {
        String encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        HttpURLConnection connection = open("/api/download?name=" + encoded, "GET", 7000, 300000);
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new ApiException(code, errorMessage(readAll(connection.getErrorStream()), code));
            }
            long total = connection.getContentLengthLong();
            long done = 0;
            try (InputStream in = new BufferedInputStream(connection.getInputStream())) {
                byte[] buffer = new byte[256 * 1024];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    target.write(buffer, 0, count);
                    done += count;
                    if (listener != null) listener.onProgress(done, total);
                }
            }
            return done;
        } finally {
            connection.disconnect();
        }
    }
}
