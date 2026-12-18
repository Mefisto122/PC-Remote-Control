package com.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_FILE = 41;
    private static final int DARK = Color.rgb(16, 21, 34);
    private static final int PANEL = Color.rgb(31, 43, 65);
    private static final int MUTED = Color.rgb(170, 185, 210);

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private String baseUrl = "";
    private String token = "";
    private LinearLayout content;
    private TextView status;
    private LinearLayout filesBox;
    private EditText textInput;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("pc_remote", MODE_PRIVATE);
        getWindow().setStatusBarColor(DARK);
        getWindow().setNavigationBarColor(DARK);
        showLogin();
    }

    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    private TextView label(String value, float size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(Color.WHITE);
        view.setTextSize(size);
        view.setPadding(0, dp(7), 0, dp(5));
        return view;
    }

    private EditText field(String hint, String value) {
        EditText view = new EditText(this);
        view.setSingleLine(true);
        view.setHint(hint);
        view.setText(value);
        view.setTextColor(Color.WHITE);
        view.setHintTextColor(Color.rgb(130, 145, 170));
        view.setTextSize(16);
        view.setPadding(dp(14), dp(6), dp(14), dp(6));
        view.setBackgroundColor(PANEL);
        return view;
    }

    private Button button(String text, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(text);
        view.setTextSize(15);
        view.setAllCaps(false);
        view.setOnClickListener(action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(0, dp(5), 0, dp(5));
        view.setLayoutParams(lp);
        return view;
    }

    private LinearLayout page() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(25), dp(22), dp(22));
        root.setBackgroundColor(DARK);
        return root;
    }

    private void showLogin() {
        LinearLayout root = page();
        TextView title = label("PC Remote Control", 28);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);
        TextView subtitle = label("Управление своим Windows-ПК в домашней сети", 14);
        subtitle.setTextColor(MUTED);
        subtitle.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(subtitle);
        root.addView(label("Адрес Windows-сервера", 14));
        EditText address = field("http://192.168.1.20:8765", prefs.getString("url", ""));
        root.addView(address);
        root.addView(label("PIN из окна START.bat", 14));
        EditText pin = field("6–12 цифр", "");
        pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        root.addView(pin);
        TextView info = label("Сервер не должен быть открыт в интернет. Для другой сети используйте Tailscale или WireGuard.", 13);
        info.setTextColor(MUTED);
        info.setPadding(0, dp(18), 0, dp(14));
        root.addView(info);
        Button connect = button("Подключиться", v -> {
            baseUrl = normalizeUrl(address.getText().toString());
            String enteredPin = pin.getText().toString().trim();
            if (baseUrl.isEmpty()) { setStatus("Введите адрес сервера"); return; }
            if (!enteredPin.matches("[0-9]{6,12}")) { setStatus("PIN должен содержать от 6 до 12 цифр"); return; }
            prefs.edit().putString("url", baseUrl).apply();
            setStatus("Подключение…");
            io.execute(() -> {
                try {
                    JSONObject body = new JSONObject().put("pin", enteredPin);
                    String response = request("POST", "/api/login", body.toString());
                    token = new JSONObject(response).getString("token");
                    runOnUiThread(this::showControls);
                } catch (Exception e) {
                    runOnUiThread(() -> setStatus(errorText(e)));
                }
            });
        });
        root.addView(connect);
        status = label("Введите адрес и PIN, показанный на Windows.", 14);
        status.setTextColor(MUTED);
        root.addView(status);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(DARK);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void showControls() {
        LinearLayout root = page();
        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = label("Управление ПК", 25);
        heading.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button disconnect = button("Выйти", v -> { token = ""; showLogin(); });
        disconnect.getLayoutParams().width = dp(90);
        heading.addView(disconnect);
        root.addView(heading);
        status = label("Подключено", 14);
        status.setTextColor(Color.rgb(126, 220, 150));
        root.addView(status);

        root.addView(label("Мышь", 20));
        TouchPad pad = new TouchPad(this);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210));
        padLp.setMargins(0, dp(5), 0, dp(8));
        root.addView(pad, padLp);
        root.addView(button("Левый клик", v -> action("click")));
        root.addView(button("Правый клик", v -> action("rightclick")));
        root.addView(button("Двойной клик", v -> action("doubleclick")));
        root.addView(button("Прокрутить вверх", v -> action("scrollup")));
        root.addView(button("Прокрутить вниз", v -> action("scrolldown")));

        root.addView(label("Клавиатура", 20));
        textInput = field("Текст, включая русский", "");
        root.addView(textInput);
        root.addView(button("Ввести текст", v -> {
            String value = textInput.getText().toString();
            if (!value.isEmpty()) type(value);
        }));
        String[][] keys = {{"Enter", "enter"}, {"Esc", "esc"}, {"Tab", "tab"}, {"Backspace", "backspace"}, {"Alt+Tab", "alt+tab"}, {"Win+D", "win+d"}, {"Ctrl+C", "ctrl+c"}, {"Ctrl+V", "ctrl+v"}};
        for (String[] item : keys) root.addView(button(item[0], v -> key(item[1])));

        root.addView(label("Мультимедиа", 20));
        root.addView(button("Пауза / Пуск", v -> key("playpause")));
        root.addView(button("Предыдущий трек", v -> key("prevtrack")));
        root.addView(button("Следующий трек", v -> key("nexttrack")));
        root.addView(button("Громкость +", v -> key("volumeup")));
        root.addView(button("Громкость −", v -> key("volumedown")));
        root.addView(button("Без звука", v -> key("volumemute")));

        root.addView(label("Питание", 20));
        root.addView(button("Заблокировать", v -> action("lock")));
        root.addView(button("Сон", v -> confirmPower("sleep", "Усыпить компьютер?")));
        root.addView(button("Перезагрузить через 15 секунд", v -> confirmPower("restart", "Перезагрузить компьютер?")));
        root.addView(button("Выключить через 15 секунд", v -> confirmPower("shutdown", "Выключить компьютер?")));
        root.addView(button("Отменить выключение / перезагрузку", v -> action("cancel_shutdown")));

        root.addView(label("Файлы", 20));
        root.addView(button("Отправить файл на ПК", v -> chooseFile()));
        root.addView(button("Обновить список файлов", v -> refreshFiles()));
        filesBox = new LinearLayout(this);
        filesBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(filesBox);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(DARK);
        scroll.addView(root);
        setContentView(scroll);
        refreshFiles();
    }

    private void confirmPower(String action, String message) {
        new AlertDialog.Builder(this).setTitle("Подтверждение").setMessage(message)
                .setNegativeButton("Отмена", null).setPositiveButton("Выполнить", (d, w) -> action(action)).show();
    }

    private String normalizeUrl(String value) {
        String result = value == null ? "" : value.trim();
        if (result.isEmpty()) return "";
        if (!result.startsWith("http://") && !result.startsWith("https://")) result = "http://" + result;
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    private String errorText(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? "Операция не выполнена" : message;
    }

    private void setStatus(String message) {
        if (status != null) status.setText(message);
    }

    private JSONObject json(String key, Object value) {
        try { return new JSONObject().put(key, value); }
        catch (Exception ignored) { return new JSONObject(); }
    }

    private void action(String value) {
        post("/api/action", json("action", value));
    }

    private void key(String value) {
        post("/api/key", json("key", value));
    }

    private void type(String value) {
        post("/api/type", json("text", value));
    }

    private void post(String path, JSONObject body) {
        io.execute(() -> {
            try {
                request("POST", path, body.toString());
                runOnUiThread(() -> setStatus("Готово"));
            } catch (Exception e) {
                runOnUiThread(() -> setStatus(errorText(e)));
            }
        });
    }

    private void move(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        io.execute(() -> {
            try {
                JSONObject body = json("dx", dx);
                body.put("dy", dy);
                request("POST", "/api/move", body.toString());
            } catch (Exception e) { runOnUiThread(() -> setStatus(errorText(e))); }
        });
    }

    private String request(String method, String path, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(15000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = connection.getResponseCode();
        InputStream source = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
        String response = readText(source);
        connection.disconnect();
        if (code < 200 || code >= 300) {
            try { response = new JSONObject(response).optString("error", "HTTP " + code); } catch (Exception ignored) { response = "HTTP " + code; }
            throw new IOException(response);
        }
        return response;
    }

    private String readText(InputStream source) throws IOException {
        if (source == null) return "";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        }
        return result.toString();
    }

    private void chooseFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, PICK_FILE);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) upload(data.getData());
    }

    private String displayName(Uri uri) {
        String result = null;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) result = cursor.getString(0);
        } catch (Exception ignored) { }
        return result == null ? "file" : result;
    }

    private void upload(Uri uri) {
        io.execute(() -> {
            String boundary = "----PCRemote" + System.currentTimeMillis();
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(baseUrl + "/api/upload").openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(120000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                String name = displayName(uri).replace("\"", "_");
                try (OutputStream out = connection.getOutputStream(); InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Не удалось открыть файл");
                    BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
                    writer.write("--" + boundary + "\r\n");
                    writer.write("Content-Disposition: form-data; name=\"file\"; filename=\"" + name + "\"\r\n");
                    writer.write("Content-Type: application/octet-stream\r\n\r\n");
                    writer.flush();
                    byte[] buffer = new byte[1024 * 1024];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    writer.write("\r\n--" + boundary + "--\r\n");
                    writer.flush();
                }
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                runOnUiThread(() -> { setStatus("Файл отправлен"); refreshFiles(); });
            } catch (Exception e) {
                runOnUiThread(() -> setStatus(errorText(e)));
            } finally { if (connection != null) connection.disconnect(); }
        });
    }

    private void refreshFiles() {
        if (filesBox == null) return;
        io.execute(() -> {
            try {
                String response = request("GET", "/api/files", null);
                JSONArray files = new JSONObject(response).getJSONArray("files");
                runOnUiThread(() -> renderFiles(files));
            } catch (Exception e) { runOnUiThread(() -> setStatus(errorText(e))); }
        });
    }

    private void renderFiles(JSONArray files) {
        filesBox.removeAllViews();
        if (files.length() == 0) {
            TextView empty = label("Папка PCRemote пока пуста.", 14);
            empty.setTextColor(MUTED);
            filesBox.addView(empty);
            return;
        }
        for (int i = 0; i < files.length(); i++) {
            try {
                JSONObject file = files.getJSONObject(i);
                String name = file.getString("name");
                long size = file.optLong("size", 0);
                Button download = button("Скачать: " + name + " (" + formatSize(size) + ")", v -> download(name));
                filesBox.addView(download);
            } catch (Exception ignored) { }
        }
    }

    private String formatSize(long value) {
        if (value < 1024) return value + " Б";
        if (value < 1024 * 1024) return String.format(Locale.US, "%.1f КБ", value / 1024.0);
        return String.format(Locale.US, "%.1f МБ", value / (1024.0 * 1024.0));
    }

    private void download(String name) {
        io.execute(() -> {
            HttpURLConnection connection = null;
            Uri destination = null;
            try {
                connection = (HttpURLConnection) new URL(baseUrl + "/api/download?name=" + URLEncoder.encode(name, "UTF-8")).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(120000);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                OutputStream out;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PCRemote");
                    destination = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (destination == null) throw new IOException("Не удалось создать файл загрузки");
                    out = getContentResolver().openOutputStream(destination);
                } else {
                    File folder = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PCRemote");
                    if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("Не удалось создать папку");
                    out = new FileOutputStream(new File(folder, name));
                }
                if (out == null) throw new IOException("Не удалось открыть файл загрузки");
                try (InputStream in = new BufferedInputStream(connection.getInputStream()); OutputStream target = out) {
                    byte[] buffer = new byte[1024 * 1024];
                    int count;
                    while ((count = in.read(buffer)) != -1) target.write(buffer, 0, count);
                }
                Uri saved = destination;
                runOnUiThread(() -> setStatus("Файл скачан в Downloads/PCRemote"));
            } catch (Exception e) {
                if (destination != null && Build.VERSION.SDK_INT >= 29) getContentResolver().delete(destination, null, null);
                runOnUiThread(() -> setStatus(errorText(e)));
            } finally { if (connection != null) connection.disconnect(); }
        });
    }

    private final class TouchPad extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float lastX, lastY;
        private long lastSent;
        TouchPad(Context context) {
            super(context);
            setBackgroundColor(PANEL);
            paint.setColor(Color.rgb(90, 110, 145));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            setFocusable(true);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float step = dp(24);
            for (float x = step; x < getWidth(); x += step) canvas.drawLine(x, 0, x, getHeight(), paint);
            for (float y = step; y < getHeight(); y += step) canvas.drawLine(0, y, getWidth(), y, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(dp(14));
            paint.setColor(MUTED);
            canvas.drawText("Проведите пальцем для движения мыши", dp(16), getHeight() / 2f, paint);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                lastX = event.getX(); lastY = event.getY(); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - lastX, dy = event.getY() - lastY;
                lastX = event.getX(); lastY = event.getY();
                long time = System.currentTimeMillis();
                if (time - lastSent >= 24) {
                    lastSent = time;
                    move(Math.max(-300, Math.min(300, Math.round(dx * 1.8f))), Math.max(-300, Math.min(300, Math.round(dy * 1.8f))));
                }
                return true;
            }
            return true;
        }
    }

    @Override protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }
}
