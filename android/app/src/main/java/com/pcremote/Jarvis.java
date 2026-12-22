package com.pcremote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JARVIS 4.0 command planner for Android.
 *
 * Turns one spoken phrase into an ordered plan of steps. Each step is either a typed
 * call to the Windows server (allow-listed /api/... endpoint, never a shell command)
 * or a local action handled by MainActivity. The planner keeps a small dialogue
 * context (last app / window / folder) so pronouns like "его" resolve to the
 * previously used application, and it asks a clarifying question when the target
 * is unknown.
 */
public class Jarvis {
    public static final String CLARIFY = "clarify";

    public static class Step {
        public final String path;          // server endpoint or CLARIFY
        public final JSONObject body;
        public final String label;
        public final boolean dangerous;    // needs an explicit "подтверждаю"
        public final String localKind;     // chat | say | tab | time | status | clip_get | clip_send | settings | ai | unknown
        public final String localValue;

        private Step(String path, JSONObject body, String label, boolean dangerous, String localKind, String localValue) {
            this.path = path;
            this.body = body == null ? new JSONObject() : body;
            this.label = label == null ? "" : label;
            this.dangerous = dangerous;
            this.localKind = localKind == null ? "" : localKind;
            this.localValue = localValue == null ? "" : localValue;
        }

        public boolean isLocal() { return path == null; }
        public boolean isClarify() { return CLARIFY.equals(path); }
    }

    public static class Plan {
        public final List<Step> steps = new ArrayList<>();
        public String clarification = "";  // non-empty: ask the user instead of executing
        public String reply = "";          // non-empty with empty steps: just say this
        public boolean fromAi = false;
    }

    public static class ContextState {
        public String lastApp = "";
        public String lastTitle = "";
        public String lastFolder = "";
    }

    // Pending clarification: the user was asked "which app?" and the next short phrase is the answer.
    private String pendingPath = "";
    private JSONObject pendingBody;
    private String pendingLabel = "";
    private String pendingQuestion = "";

    public void clearPending() {
        pendingPath = "";
        pendingBody = null;
        pendingLabel = "";
        pendingQuestion = "";
    }

    public String pendingQuestion() { return pendingQuestion; }

    private static Step server(String path, JSONObject body, String label, boolean dangerous) {
        return new Step(path, body, label, dangerous, null, null);
    }

    private static Step local(String kind, String value, String label) {
        return new Step(null, null, label, false, kind, value);
    }

    private static Step clarify(String question) {
        return new Step(CLARIFY, null, question, false, null, null);
    }

    // ------------------------------------------------------------------
    // Text helpers
    // ------------------------------------------------------------------

    static String norm(String raw) {
        String text = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replace('ё', 'е');
        text = text.replaceAll("[^\\p{L}\\p{N}\\s]", " ");
        return text.replaceAll("\\s+", " ").trim();
    }

    // UNICODE_CHARACTER_CLASS is not supported on every Android ROM, so Unicode word
    // boundaries are emulated with explicit lookarounds around \p{L}\p{N}.
    private static final int RX = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static String boundary(String p) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '\\' && i + 1 < p.length()) {
                char n = p.charAt(i + 1);
                if (n == 'b') {
                    boolean afterWord = out.length() > 0;
                    if (afterWord) {
                        char last = out.charAt(out.length() - 1);
                        if (last == '(' || last == '|' || last == ':') afterWord = false;
                    }
                    out.append(afterWord ? "(?![\\p{L}\\p{N}])" : "(?<![\\p{L}\\p{N}])");
                    i++;
                    continue;
                }
                out.append(c).append(n);
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static Pattern compile(String pattern) {
        return Pattern.compile(boundary(pattern), RX);
    }

    private static boolean has(String t, String pattern) {
        return compile(pattern).matcher(t).find();
    }

    private static String firstGroup(String t, String pattern) {
        Matcher m = compile(pattern).matcher(t);
        return m.find() ? m.group(1).trim() : "";
    }

    public static boolean isConfirm(String phrase) {
        String t = norm(phrase);
        return t.matches("^(да|ага|угу|ок|окей|точно|подтверждаю|подтвердить|подтверди|выполняй|выполни|давай|да подтверждаю|подтверждаю действие|yes|confirm)$")
                || t.startsWith("подтверждаю") || t.startsWith("да подтверждаю");
    }

    public static boolean isCancel(String phrase) {
        String t = norm(phrase);
        return t.matches("^(отмена|отмени|нет|не надо|не нужно|стоп|хватит|прекрати|отставить|отбой|cancel|стоп джарвис|джарвис стоп|джарвис отмена)$")
                || t.startsWith("отмен");
    }

    private static final String[] PRONOUNS = {"его", "ее", "это окно", "это приложение", "эту программу", "этот браузер", "ее окно", "его окно", "этот файл", "эту папку"};

    private static boolean hasPronoun(String t) {
        for (String p : PRONOUNS) {
            if (compile("\\b" + Pattern.quote(p) + "\\b").matcher(t).find()) return true;
        }
        return false;
    }

    private static String cleanApp(String raw) {
        String s = norm(raw);
        s = s.replaceFirst("^(?:окно|приложение|программу|программа|приложение|вкладку)\\s+", "");
        s = s.replaceFirst("\\s+(?:окно|приложение|программу)$", "");
        s = s.replaceAll("^(?:мне|пожалуйста)\\s+", "");
        return s.trim();
    }

    private static String appAlias(String name) {
        String n = norm(name);
        if (n.isEmpty()) return n;
        if (n.matches(".*(яндекс\\s*музык|yandex\\s*music|яндекс\\s*музыка).*")) return "yandex_music";
        if (n.matches(".*(телеграм|telegram|телега|тг).*")) return "telegram";
        if (n.matches(".*(ютуб|youtube).*")) return "youtube";
        return n;
    }

    // ------------------------------------------------------------------
    // Splitting a phrase into sequential commands
    // ------------------------------------------------------------------

    static List<String> split(String phrase) {
        String p = phrase == null ? "" : phrase.trim();
        List<String> parts = new ArrayList<>();
        if (p.isEmpty()) return parts;
        // Commas / semicolons / "потом" / "затем" / "после этого" / "и" as separate commands.
        String[] raw = compile("\\s*(?:,|;|\\s+а\\s+потом\\s+|\\s+и\\s+потом\\s+|\\s+потом\\s+|\\s+и\\s+затем\\s+|\\s+затем\\s+|\\s+после\\s+этого\\s+|\\s+и\\s+)\\s*").split(p);
        for (String s : raw) {
            String part = s == null ? "" : s.trim();
            if (!part.isEmpty()) parts.add(part);
        }
        if (parts.isEmpty()) parts.add(p);
        return parts;
    }

    // ------------------------------------------------------------------
    // Public parsing entry point
    // ------------------------------------------------------------------

    public Plan parse(String phrase, ContextState ctx) {
        // A planner failure must never escape into a worker thread and crash the app.
        try {
            return parseInner(phrase, ctx == null ? new ContextState() : ctx);
        } catch (Throwable t) {
            Plan safe = new Plan();
            safe.reply = "Не удалось разобрать команду, сэр. Попробуйте сформулировать иначе.";
            return safe;
        }
    }

    private Plan parseInner(String phrase, ContextState ctx) {
        Plan plan = new Plan();
        String original = phrase == null ? "" : phrase.trim();
        // Wake word is stripped here as well (the caller normally strips it first).
        String withoutWake = compile("^(?:эй[,\\s]+)?джарвис[,\\s]+").matcher(original).replaceFirst("").trim();
        if (!withoutWake.equals(original)) {
            original = withoutWake;
            if (original.isEmpty()) {
                plan.reply = "Слушаю, сэр.";
                return plan;
            }
        }
        String t = norm(original);
        if (t.isEmpty()) {
            plan.reply = "Слушаю, сэр.";
            return plan;
        }
        // Answer to a pending clarification ("Какое окно перенести?" -> "телеграм")
        if (!pendingPath.isEmpty()) {
            String path = pendingPath;
            JSONObject body = pendingBody == null ? new JSONObject() : pendingBody;
            String label = pendingLabel;
            clearPending();
            int words = t.split("\\s+").length;
            if (words <= 4 && !isConfirm(original) && !isCancel(original) && !looksLikeStandaloneCommand(t)) {
                try {
                    if ("/api/windows/move".equals(path) || "/api/windows/action".equals(path)) {
                        String app = cleanApp(t);
                        if (app.startsWith("это окно") || app.startsWith("окно") || app.equals("его") || app.equals("ее")) {
                            if (!ctx.lastApp.isEmpty()) app = ctx.lastApp; else app = "";
                        }
                        if (!app.isEmpty()) app = appAlias(app);
                        body.put("app", app);
                        body.put("active", app.isEmpty());
                    } else {
                        body.put("name", original);
                    }
                } catch (Exception ignored) { }
                plan.steps.add(server(path, body, label, false));
                return plan;
            }
            // Not an answer — the question is dropped and normal parsing continues.
        }

        List<String> parts = split(original);
        String plannedApp = "";
        for (String part : parts) {
            ContextState stepCtx = new ContextState();
            stepCtx.lastApp = plannedApp.isEmpty() ? ctx.lastApp : plannedApp;
            stepCtx.lastTitle = ctx.lastTitle;
            stepCtx.lastFolder = ctx.lastFolder;
            Step step = parseOne(part, stepCtx, plan);
            if (step == null) {
                plan.steps.clear();
                plan.clarification = "Не понял: «" + part + "». Переформулируйте, пожалуйста.";
                return plan;
            }
            if (step.isClarify()) {
                plan.steps.clear();
                plan.clarification = step.label;
                return plan;
            }
            plan.steps.add(step);
            // Keep track of the app opened earlier in the same phrase ("открой Telegram, перенеси его...").
            if (step.path != null && !step.isLocal()) {
                if (step.path.equals("/api/apps/open")) {
                    String name = step.body.optString("name", "");
                    if (!name.isEmpty()) plannedApp = name;
                } else if (step.path.equals("/api/open") && !step.body.optBoolean("close", false)) {
                    String app = step.body.optString("app", "");
                    if (!app.isEmpty() && !app.equals("web_search") && !app.equals("youtube_search")
                            && !app.equals("yandex_music_search") && !app.equals("start_menu") && !app.equals("web_open")) {
                        plannedApp = app;
                    }
                }
            }
        }
        if (plan.steps.isEmpty()) plan.reply = "Не понял команду, сэр.";
        return plan;
    }

    private static boolean looksLikeStandaloneCommand(String t) {
        return t.matches("^(открой|запусти|включи|выключи|закрой|найди|сделай|поставь|перенеси|перемести|выведи|разверни|сверни|напиши|нажми|покажи|переключись|создай|переименуй|установи|спроси|скажи|заблокируй|разблокируй|перезагрузи|громче|тише|пауза|стоп|статус|который).*");
    }

    // ------------------------------------------------------------------
    // One command
    // ------------------------------------------------------------------

    private Step parseOne(String raw, ContextState ctx, Plan plan) {
        String original = raw.trim();
        String t = norm(original);
        if (t.isEmpty()) return null;

        // 1. Typing keeps the original case.
        Matcher typeMatcher = Pattern.compile("^(напиши|напечатай|введи|набери)\\s+(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL).matcher(original);
        if (typeMatcher.matches()) {
            String text = typeMatcher.group(2).trim();
            if (!text.isEmpty()) {
                try {
                    return server("/api/type", new JSONObject().put("text", text), "Написать: " + text, false);
                } catch (Exception ignored) { }
            }
        }

        // 2. Volume (master and per-application)
        Step vol = parseVolume(t);
        if (vol != null) return vol;

        // 2b. Monitor brightness (DDC/CI)
        Step brightness = parseBrightness(t);
        if (brightness != null) return brightness;

        // 3. Media transport
        Step media = parseMedia(t);
        if (media != null) return media;

        // 4. Power & lock
        Step power = parsePower(t);
        if (power != null) return power;

        // 5. "открой <app> на втором мониторе" -> launch/activate and move
        if (has(t, "^(открой|запусти|включи|покажи)\\s+.+\\s+(на|во)\\s+.*(монитор|экран)") && !hasPronoun(t)) {
            String name = firstGroup(t, "^(?:открой|запусти|включи|покажи)\\s+(?:мне\\s+)?(?:приложение\\s+|программу\\s+)?(.+?)\\s+(?:на|во)\\s+.*(?:монитор|экран).*$");
            String app = cleanApp(name);
            String sel = monitorSelector(t);
            String mode = monitorMode(t);
            if (!app.isEmpty()) {
                try {
                    JSONObject b = new JSONObject().put("app", app).put("active", false).put("monitor", sel).put("mode", mode);
                    return server("/api/windows/move", b, "Открыть " + app + " на мониторе", false);
                } catch (Exception ignored) { }
            }
        }

        // 6. Move an existing window between monitors
        Step move = parseWindowMove(original, t, ctx, plan);
        if (move != null) return move;

        // 7. Window actions (maximize, minimize, restore, close, focus, show desktop)
        Step win = parseWindowAction(original, t, ctx, plan);
        if (win != null) return win;

        // 8. Files and folders
        Step files = parseFiles(original, t, ctx, plan);
        if (files != null) return files;

        // 9. Windows settings / system tools
        Step sys = parseSystem(t);
        if (sys != null) return sys;

        // 10. Screenshot
        if (t.contains("скриншот") || t.contains("снимок экрана") || t.contains("скрин экрана")) {
            return server("/api/action", json("action", "screenshot"), "Скриншот экрана ПК", false);
        }

        // 11. "открой <app> в новом окне" -> new instance
        if (has(t, "^(открой|запусти)\\s+.+\\s+(в новом окне|новое окно|новый экземпляр|еще одно окно|второе окно|еще один экземпляр)")) {
            String name = firstGroup(t, "^(?:открой|запусти)\\s+(?:мне\\s+)?(?:приложение\\s+|программу\\s+)?(.+?)\\s+(?:в новом окне|новое окно|новый экземпляр|еще одно окно|второе окно|еще один экземпляр).*$");
            String app = cleanApp(name);
            if (!app.isEmpty()) {
                try {
                    return server("/api/apps/open", new JSONObject().put("name", app).put("new_instance", true),
                            "Открыть " + app + " в новом окне", false);
                } catch (Exception ignored) { }
            }
        }

        // 12. Music: generic "включи любую песню / включи музыку"
        if (has(t, "^(включи|поставь|запусти|поиграй|воспроизведи)\\s+(?:мне\\s+)?(?:любую|любой|какую нибудь|какой нибудь|что нибудь|что то|случайную|рандомную|какую-нибудь|любимую)?\\s*(?:песню|трек|композицию|музыку)\\b.*")
                && !t.contains("яндекс") && !t.contains("yandex")) {
            String q = compile("^(?:включи|поставь|запусти|поиграй|воспроизведи)\\s+").matcher(t).replaceFirst("");
            q = compile("\\b(?:мне|пожалуйста|любую|любой|какую нибудь|какой нибудь|что нибудь|что то|случайную|рандомную|песню|трек|композицию|музыку|исполнителя|группу|альбом)\\b").matcher(q).replaceAll(" ");
            q = q.replaceAll("\\s+", " ").trim();
            if (q.isEmpty()) return server("/api/open", json("app", "yandex_music_play"), "Включить музыку в Яндекс Музыке", false);
            return server("/api/open", obj("app", "yandex_music_search", "query", q), "Искать в Яндекс Музыке: " + q, false);
        }

        // 13. Plain "найди <query>" -> web search (file search handled in parseFiles)
        Matcher findWeb = Pattern.compile("^(?:найди|поищи|поиск)\\s+(.+)$").matcher(t);
        if (findWeb.matches()) {
            String q = findWeb.group(1).trim();
            if (q.contains("ютуб") || q.contains("youtube")) {
                // fall through to the shared parser below (youtube_search)
            } else {
                q = q.replaceFirst("^(?:в (?:гугле|интернете|яндексе|сети|браузере)|в ютубе|в youtube)\\s+", "").trim();
                if (!q.isEmpty()) return server("/api/open", obj("app", "web_search", "query", q), "Найти в интернете: " + q, false);
            }
        }

        // 13. Fallback to the shared deterministic parser (apps, music, keys, chat, tabs...)
        return fromCommand(VoiceCommands.parse(original));
    }

    private static JSONObject json(String key, Object value) {
        JSONObject o = new JSONObject();
        try { o.put(key, value); } catch (Exception ignored) { }
        return o;
    }

    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put(String.valueOf(kv[i]), kv[i + 1]);
        } catch (Exception ignored) { }
        return o;
    }

    // ------------------------------------------------------------------
    // Volume
    // ------------------------------------------------------------------

    private static String volumeApp(String t) {
        String app = firstGroup(t, "(?:звук|громкость)\\s+(?:в|у|для)\\s+([\\p{L}\\p{N}]+(?:\\s+[\\p{L}\\p{N}]+)?)\\s+(?:потише|погромче|тише|громче|на\\s+\\d|до\\s+\\d|выключи|включи|приглуши|убавь|прибавь|сделай|поставь)");
        if (app.isEmpty()) app = firstGroup(t, "([\\p{L}\\p{N}]+)\\s+(?:потише|погромче)$");
        app = app.replaceAll("^(?:сделай|поставь|звук|громкость)\\s+", "").trim();
        if (app.equals("звук") || app.equals("громкость") || app.equals("музыку") || app.equals("музыка") || app.isEmpty()) return "";
        String a = appAlias(app);
        return a;
    }

    private static Step parseVolume(String t) {
        boolean soundWord = t.contains("звук") || t.contains("громкост") || t.contains("звука");
        // Per-app loudness ("звук в телеграме на 30 процентов")
        if (soundWord && has(t, "(в|у|для)\\s+[\\p{L}\\p{N}]+.*(на\\s+\\d|до\\s+\\d|потише|погромче|тише|громче|выключ|включ|приглуш)")) {
            String app = volumeApp(t);
            if (!app.isEmpty()) {
                String level = firstGroup(t, "(?:на|до)\\s+(\\d{1,3})");
                if (!level.isEmpty()) {
                    int lv = clamp(Integer.parseInt(level), 0, 100);
                    return server("/api/volume", obj("app", app, "level", lv), "Громкость " + app + ": " + lv + "%", false);
                }
                if (t.matches(".*(выключ|отключ|приглуш|убери).*")) {
                    return server("/api/volume", obj("app", app, "mute", true), "Выключить звук: " + app, false);
                }
                if (t.matches(".*(включ|верни).*")) {
                    return server("/api/volume", obj("app", app, "mute", false), "Включить звук: " + app, false);
                }
                return local("chat", "Для отдельного приложения укажите уровень, например: «звук в телеграме на 30 процентов».", "Ответ");
            }
        }
        // Mute / unmute master
        if (has(t, "\\b(выключи|отключи|убери|приглуши)\\s+(звук|звука|громкость)") || t.contains("без звука") || t.equals("тишина") || t.equals("режим тишины")) {
            return server("/api/volume", json("mute", true), "Выключить звук", false);
        }
        if (has(t, "\\b(включи|верни|восстанови)\\s+(звук|звука|громкость)") && !t.contains("выключ")) {
            return server("/api/volume", json("mute", false), "Включить звук", false);
        }
        // Exact level
        if (soundWord) {
            String level = firstGroup(t, "(?:громкость|звук)\\s+(?:на|до)\\s+(\\d{1,3})");
            if (level.isEmpty()) level = firstGroup(t, "(?:сделай|поставь|установи)\\s+(?:громкость|звук)?\\s*(?:на|до)?\\s*(\\d{1,3})\\s*(?:%|процент)");
            if (level.isEmpty()) level = firstGroup(t, "(?:на|до)\\s+(\\d{1,3})\\s*(?:%|процент)");
            if (!level.isEmpty()) {
                int lv = clamp(Integer.parseInt(level), 0, 100);
                return server("/api/volume", json("level", lv), "Громкость " + lv + "%", false);
            }
        }
        // Step louder / quieter
        int dir = 0;
        if (has(t, "\\b(громче|погромче|прибавь|прибавь звук|увеличь|подними|добавь звук)\\b")) dir = 1;
        if (has(t, "\\b(тише|потише|убавь|убавь звук|уменьши|сбавь|опусти|сделай тише)\\b")) dir = -1;
        if (dir == 0) return null;
        int amount = 10;
        String digits = firstGroup(t, "(?:на|по)\\s+(\\d{1,3})\\b");
        if (!digits.isEmpty()) amount = clamp(Integer.parseInt(digits), 1, 100);
        else if (has(t, "\\b(два|две|три|четыре|пять|шесть|семь|восемь|девять|десять)\\b")) amount = 10 * wordNumber(t);
        int delta = dir * amount;
        return server("/api/volume", json("delta", delta), dir > 0 ? "Громче на " + amount + "%" : "Тише на " + amount + "%", false);
    }

    private static int wordNumber(String t) {
        String[][] words = {{"два", "2"}, {"две", "2"}, {"три", "3"}, {"четыре", "4"}, {"пять", "5"}, {"шесть", "6"}, {"семь", "7"}, {"восемь", "8"}, {"девять", "9"}, {"десять", "10"}};
        for (String[] p : words) if (has(t, "\\b" + p[0] + "\\b")) return Integer.parseInt(p[1]);
        return 1;
    }

    private static Step parseBrightness(String t) {
        boolean brightnessWord = t.contains("яркост") || t.contains("свет");
        if (!brightnessWord && !has(t, "\\b(ярче|поярче|темнее|потемнее)\\b")) return null;
        if (brightnessWord) {
            String level = firstGroup(t, "(?:яркость|свет)\\s+(?:экрана\\s+)?(?:на|до)?\\s*(\\d{1,3})");
            if (level.isEmpty()) level = firstGroup(t, "(?:яркость|свет)\\s+.*?(?:на|до)\\s+(\\d{1,3})");
            if (!level.isEmpty()) {
                int lv = clamp(Integer.parseInt(level), 0, 100);
                return server("/api/brightness", json("level", lv), "Яркость " + lv + "%", false);
            }
        }
        if (has(t, "\\b(ярче|поярче|ярчи|ярчей|светлее|светлей|прибавь свет|добавь свет|больше света|увеличь яркость|подними яркость|прибавь яркость)\\b")) {
            return server("/api/brightness", json("delta", 10), "Ярче на 10%", false);
        }
        if (has(t, "\\b(темнее|потемнее|темней|темние|мрачнее|убавь свет|меньше света|уменьши яркость|снизь яркость|опусти яркость)\\b")) {
            return server("/api/brightness", json("delta", -10), "Темнее на 10%", false);
        }
        return local("chat", "Назовите уровень яркости, например: «яркость на 60 процентов».", "Ответ");
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    // ------------------------------------------------------------------
    // Media
    // ------------------------------------------------------------------

    private static Step parseMedia(String t) {
        String action = "";
        String label = "";
        if (t.matches("^(поставь на )?паузу?$") || t.contains("на паузу") || t.contains("приостанови")
                || t.contains("продолжи воспроизведение") || t.contains("возобнови") || t.equals("продолжи музыку")
                || t.equals("продолжи трек") || t.equals("плей") || t.equals("play")) {
            action = "playpause"; label = "Пауза / воспроизведение";
        } else if (has(t, "(следующ[а-я]*\\s+(трек|песн|композиц))|(переключи\\s+(на\\s+)?(трек|песню|музыку|следующ))|^(дальше|следующий|следующий трек)$")
                || t.contains("включи следующий трек")) {
            action = "nexttrack"; label = "Следующий трек";
        } else if (has(t, "(предыдущ[а-я]*\\s+(трек|песн|композиц))|(переключи\\s+на\\s+предыдущ)|^(назад|предыдущий|предыдущий трек)$")) {
            action = "prevtrack"; label = "Предыдущий трек";
        } else if (has(t, "^(останови|стоп)\\s+(музыку|воспроизведение|трек|песню)$") || t.equals("останови музыку")) {
            action = "stop"; label = "Остановить воспроизведение";
        }
        if (action.isEmpty()) return null;
        return server("/api/media", json("action", action), label, false);
    }

    // ------------------------------------------------------------------
    // Power & lock
    // ------------------------------------------------------------------

    private static Step parsePower(String t) {
        if (t.contains("отмен") && (t.contains("выключ") || t.contains("перезагруз") || t.contains("завершен"))) {
            return server("/api/action", json("action", "cancel_shutdown"), "Отменить выключение", false);
        }
        if (t.contains("перезагруз")) return server("/api/action", json("action", "restart"), "Перезагрузить ПК", true);
        if (t.contains("гиберн")) return server("/api/action", json("action", "hibernate"), "Гибернация", true);
        if (t.contains("спящий режим") || t.contains("усыпи") || t.contains("перевести в сон") || t.contains("режим сна")) {
            return server("/api/action", json("action", "sleep"), "Спящий режим", true);
        }
        if (has(t, "^(выключи|выключить|отключи|отключить|заверши работу|завершить работу|шатдаун|shutdown)\\s*(компьютер|пк|комп|систему|windows|виндовс)?\\s*$")) {
            return server("/api/action", json("action", "shutdown"), "Выключить ПК", true);
        }
        if (t.contains("разблокир")) return server("/api/action", json("action", "unlock"), "Разблокировать ПК", false);
        if (t.contains("заблокир") || t.equals("блокировка") || t.equals("блок")) {
            return server("/api/action", json("action", "lock"), "Заблокировать ПК", false);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Windows: move between monitors
    // ------------------------------------------------------------------

    private static String monitorSelector(String t) {
        if (t.contains("основн") || t.contains("главн")) return "primary";
        if (t.contains("дополнит")) return "secondary";
        if (t.contains("предыдущ")) return "prev";
        if (t.contains("следующ") || t.contains("друг") || t.contains("соседн")) return "next";
        String num = firstGroup(t, "(?:монитор|экран|дисплей)\\s*(\\d{1,2})\\b");
        if (!num.isEmpty()) return num;
        String words = "первый второй третий четвертый";
        String[] w = words.split(" ");
        String[] nums = {"1", "2", "3", "4"};
        for (int i = 0; i < w.length; i++) if (has(t, "\\b" + w[i] + "\\b")) return nums[i];
        if (has(t, "\\bлев(ый|ом|ую|ая)?\\b")) return "left";
        if (has(t, "\\bправ(ый|ом|ую|ая)?\\b")) return "right";
        return "next";
    }

    private static String monitorMode(String t) {
        if (t.contains("левую половину") || t.contains("левую часть") || t.contains("слева") || t.contains("пол экрана слева")) return "left_half";
        if (t.contains("правую половину") || t.contains("правую часть") || t.contains("справа") || t.contains("пол экрана справа")) return "right_half";
        if (t.contains("по центру") || t.contains("центр")) return "center";
        if (t.contains("на весь экран") || t.contains("разверн") || t.contains("максимиз")) return "maximized";
        return "normal";
    }

    private Step parseWindowMove(String original, String t, ContextState ctx, Plan plan) {
        boolean mentionsMonitor = t.contains("монитор") || t.contains("дисплей")
                || has(t, "на\\s+(?:друг|втор|перв|след|пред|сосед|основн|лев|прав|дополн|\\d)[а-я0-9]*\\s+экран")
                || has(t, "^(?:перенеси|перемести|выведи|перекинь|отправь|перетащи|подвинь).*\\sна\\s+(?:перв|втор|трет|четверт|друг|след|пред|сосед|основн|дополн)[а-я0-9]*(?:\\s|$)")
                || has(t, "на\\s+экран\\b");
        boolean half = has(t, "(на\\s+)?(левую|правую)\\s+(половину|часть)|пол экрана");
        if (!mentionsMonitor && !half) return null;
        if (has(t, "^(открой|запусти|включи)\\s+экран")) return null; // app tab
        if (t.contains("настройк") || t.contains("параметр")) return null; // handled by system

        String sel = monitorSelector(t);
        String mode = monitorMode(t);
        if (half && !mentionsMonitor) sel = "current";
        String app = "";
        if (hasPronoun(t)) {
            if (ctx.lastApp.isEmpty()) {
                String q = "Какое окно перенести? Скажите, например: «перенеси Telegram на второй монитор».";
                plan.clarification = q;
                pendingPath = "/api/windows/move";
                pendingBody = new JSONObject();
                try { pendingBody.put("monitor", sel).put("mode", mode).put("active", false); } catch (Exception ignored) { }
                pendingLabel = "Перенести окно на монитор";
                pendingQuestion = q;
                return clarify(q);
            }
            app = ctx.lastApp;
        } else {
            String cand = firstGroup(t, "(?:перенеси|перемести|выведи|перекинь|отправь|перетащи|подвинь)\\s+(?:окно\\s+|приложение\\s+)?(.+?)\\s+(?:на|во|в)\\s+(?:друг|втор|перв|след|пред|основн|лев|прав|сосед|дополн|монитор|экран|дисплей|половин|пол экрана)");
            cand = cleanApp(cand);
            if (!cand.isEmpty() && !cand.equals("окно") && !cand.equals("это")) app = cand;
        }
        JSONObject body = new JSONObject();
        try {
            body.put("app", app);
            body.put("active", app.isEmpty());
            body.put("monitor", sel);
            body.put("mode", mode);
        } catch (Exception ignored) { }
        String where = mode.equals("left_half") ? "левую половину" : mode.equals("right_half") ? "правую половину"
                : mode.equals("center") ? "центр" : sel.equals("next") ? "другой монитор" : sel.equals("prev") ? "предыдущий монитор"
                : sel.equals("secondary") ? "второй монитор" : sel.equals("primary") ? "основной монитор"
                : sel.equals("current") ? "текущий экран" : sel.equals("left") ? "левый монитор" : sel.equals("right") ? "правый монитор" : "монитор " + sel;
        return server("/api/windows/move", body, "Перенести " + (app.isEmpty() ? "активное окно" : app) + " на " + where, false);
    }

    // ------------------------------------------------------------------
    // Windows: maximize / minimize / restore / close / focus
    // ------------------------------------------------------------------

    private static Step parseWindowAction(String original, String t, ContextState ctx, Plan plan) {
        // Show desktop / minimize all
        if (t.contains("сверни все") || t.contains("свернуть все") || t.contains("закрой все окна") || t.contains("сверни окна")
                || t.contains("покажи рабочий стол") || t.contains("свернуть всё") || t.contains("убери все окна") || t.contains("сверни всё")) {
            return server("/api/windows/action", json("action", "minimize_all"), "Свернуть все окна", false);
        }
        if (t.contains("представление задач") || t.contains("режим задач") || t.equals("все окна")) {
            return server("/api/key", json("key", "win+tab"), "Представление задач", false);
        }
        // Determine verb and target
        String verb = "";
        String action = "";
        if (has(t, "^(разверни|развернуть|максимизируй|максимизировать|раскрой)")) { verb = "max"; action = "maximize"; }
        else if (has(t, "^(восстанови|восстановить|верни|вернуть)\\b") && (t.contains("окн") || t.contains("свернут") || t.contains("панели") || t.contains("сверн"))) { verb = "restore"; action = "restore"; }
        else if (has(t, "^(сверни|свернуть|минимизируй|минимизировать|спрячь)")) { verb = "min"; action = "minimize"; }
        else if (has(t, "^(активируй|активировать|переключись на|переключись|фокус на|перейди в|перейди на|покажи окно|открой окно|выведи окно на передний план)")) { verb = "focus"; action = "focus"; }
        else if (has(t, "^(закрой|закрыть|заверши|завершить|убей)\\s+(окно|это окно|активное окно|приложение|программу|его|ее)\\b")) { verb = "close"; action = "close"; }

        if (!action.isEmpty()) {
            String rest = compile("^(разверни|развернуть|максимизируй|максимизировать|раскрой|восстанови|восстановить|верни|вернуть|сверни|свернуть|минимизируй|минимизировать|спрячь|активируй|активировать|переключись на|переключись|фокус на|перейди в|перейди на|покажи окно|открой окно|выведи окно на передний план|закрой|закрыть|заверши|завершить|убей)\\s*").matcher(original).replaceFirst("").trim();
            String app = "";
            String rn = cleanApp(rest);
            boolean generic = rn.isEmpty() || rn.matches("(окно|это окно|активное окно|приложение|программу|программа|приложение|его|ее|ее окно|его окно|окно на весь экран|на весь экран|во весь экран|из свернутого|из панели задач)");
            if (rn.contains("на весь экран") || rn.contains("во весь экран")) rn = rn.replaceAll("(на|во) весь экран", "").trim();
            if (rn.equals("из свернутого") || rn.equals("из панели задач") || rn.equals("с панели задач")) rn = "";
            if (!rn.isEmpty() && !rn.matches("(окно|это окно|активное окно|приложение|программу|программа|приложение|его|ее)")) app = rn;
            if (app.isEmpty() && hasPronoun(t)) app = ctx.lastApp;
            if (action.equals("focus") && app.isEmpty() && rest.isEmpty()) return null;
            JSONObject body = new JSONObject();
            try {
                body.put("action", action);
                body.put("app", app);
                body.put("active", app.isEmpty());
            } catch (Exception ignored) { }
            String[] labels = {"maximize", "Развернуть", "minimize", "Свернуть", "restore", "Восстановить", "close", "Закрыть", "focus", "Активировать"};
            String label = "";
            for (int i = 0; i < labels.length; i += 2) if (labels[i].equals(action)) label = labels[i + 1];
            label += app.isEmpty() ? " окно" : " " + app;
            return server("/api/windows/action", body, label, false);
        }

        // "закрой <app>" / "выключи <app>" / "выйди из <app>"
        Matcher closeM = Pattern.compile("^(закрой|закрыть|выключи|выключить|заверши|завершить|убей|выйди из)\\s+(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(t);
        if (closeM.matches()) {
            String name = cleanApp(closeM.group(2));
            if (name.isEmpty() || name.equals("окно") || name.equals("это окно") || name.equals("приложение")) return null;
            // Do not swallow power commands or unknown verbs like "закрой все окна" (handled above).
            if (name.startsWith("компьютер") || name.startsWith("пк") || name.startsWith("систему")) return null;
            String alias = appAlias(name);
            if (alias.equals("yandex_music") || alias.equals("telegram")) {
                JSONObject body = new JSONObject();
                try { body.put("app", alias).put("close", true); } catch (Exception ignored) { }
                return server("/api/open", body, "Закрыть " + (alias.equals("yandex_music") ? "Яндекс Музыку" : "Telegram"), false);
            }
            JSONObject body = new JSONObject();
            try { body.put("name", name); } catch (Exception ignored) { }
            return server("/api/apps/close", body, "Закрыть " + name, false);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Files and folders
    // ------------------------------------------------------------------

    private static String folderKey(String t) {
        if (t.contains("загрузк") || t.contains("downloads")) return "downloads";
        if (t.contains("документ") || t.contains("documents")) return "documents";
        if (t.contains("рабочий стол") || t.contains("рабочем столе") || t.contains("desktop")) return "desktop";
        if (t.contains("картинк") || t.contains("изображен") || t.contains("фото") || t.contains("pictures")) return "pictures";
        if (t.contains("видео") || t.contains("videos")) return "videos";
        if (t.contains("музык") || t.contains("music")) return "music";
        return "";
    }

    private static String folderPath(String t) {
        if (t.contains("загрузк")) return "Downloads";
        if (t.contains("документ")) return "Documents";
        if (t.contains("рабоч") && t.contains("стол")) return "Desktop";
        if (t.contains("картинк") || t.contains("изображен")) return "Pictures";
        if (t.contains("видео")) return "Videos";
        if (t.contains("музык")) return "Music";
        return "";
    }

    private static Step parseFiles(String original, String t, ContextState ctx, Plan plan) {
        // Open a known folder
        if (has(t, "^(открой|открыть|покажи|показать|зайди в|перейди в)\\s+(папку\\s+|папка\\s+)?(загрузк|документ|рабочий стол|рабочем столе|картинк|изображен|видео|музык|downloads|documents|desktop|pictures|videos|music)")) {
            String key = folderKey(t);
            if (!key.isEmpty()) return server("/api/files/open", json("folder", key), "Открыть папку " + key, false);
        }
        // File search
        if (has(t, "^(найди|поищи|поиск)\\s+(файл|папку|на компьютере|на пк|в файлах)")) {
            String q = firstGroup(original, "^(?:найди|поищи|поиск)\\s+(?:файл|папку|на компьютере|на пк|в файлах)?\\s*(.+)$");
            if (!q.isEmpty()) return server("/api/files/search", json("query", q), "Найти файл: " + q, false);
        }
        // Create folder (original case is kept for the name)
        Matcher mk = Pattern.compile("^(создай|сделай|создать)\\s+папку\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(original);
        if (mk.matches()) {
            String rest = mk.group(2).trim();
            String parent = "";
            Matcher in = Pattern.compile("^(.+?)\\s+(?:в|на)\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(rest);
            String name = rest;
            if (in.matches()) {
                String where = norm(in.group(2));
                String p = folderPath(where);
                if (!p.isEmpty()) { parent = p; name = in.group(1).trim(); }
            }
            name = compile("^(?:называться|с именем|под названием)\\s+").matcher(name).replaceFirst("").trim();
            if (name.isEmpty()) return local("chat", "Как назвать папку?", "Ответ");
            JSONObject body = new JSONObject();
            try { body.put("parent", parent).put("name", name); } catch (Exception ignored) { }
            return server("/api/files/mkdir", body, "Создать папку " + name, false);
        }
        // Rename (destructive -> confirmation)
        Matcher rn = Pattern.compile("^переименуй\\s+(?:файл\\s+|папку\\s+)?(.+?)\\s+в\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(original);
        if (rn.matches()) {
            String path = rn.group(1).trim();
            String newName = rn.group(2).trim();
            if (path.equals("его") || path.equals("ее") || path.equals("этот файл") || path.equals("эту папку")) {
                return local("chat", "Назовите файл или папку, которую нужно переименовать.", "Ответ");
            }
            JSONObject body = new JSONObject();
            try { body.put("path", path).put("new_name", newName).put("confirm", true); } catch (Exception ignored) { }
            return server("/api/files/rename", body, "Переименовать «" + path + "» в «" + newName + "»", true);
        }
        // Move file (destructive -> confirmation); original case is kept for the path
        Matcher mv = Pattern.compile("^(перемести|перенеси)\\s+(?:файл\\s+|папку\\s+)(.+?)\\s+в\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(original);
        if (mv.matches()) {
            String path = mv.group(2).trim();
            String dest = mv.group(3).trim();
            String p = folderPath(norm(dest));
            if (!p.isEmpty()) dest = p;
            JSONObject body = new JSONObject();
            try { body.put("path", path).put("destination", dest).put("confirm", true); } catch (Exception ignored) { }
            return server("/api/files/move", body, "Переместить «" + path + "» в «" + dest + "»", true);
        }
        // Delete: intentionally not supported over voice
        if (has(t, "^(удали|удалить|сотри|стереть)\\s+(файл|папку|все файлы)")) {
            return local("chat", "Удаление файлов голосом я не выполняю — это слишком рискованно. Удалите вручную во вкладке «Файлы».", "Ответ");
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Windows settings and system tools
    // ------------------------------------------------------------------

    private static Step parseSystem(String t) {
        if (t.contains("диспетчер задач")) return server("/api/system", json("what", "taskmgr"), "Диспетчер задач", false);
        if (has(t, "^(открой|запусти|покажи)\\s+проводник") || t.equals("проводник")) {
            return server("/api/system", json("what", "explorer"), "Проводник", false);
        }
        boolean settingsWord = t.contains("настройк") || t.contains("параметр");
        if (settingsWord && t.contains("windows") || t.contains("настройки компьютера") || t.contains("параметры компьютера") || t.contains("системные настройки")) {
            if (t.contains("экран") || t.contains("дисплей")) return server("/api/system", json("what", "display"), "Настройки экрана Windows", false);
            if (t.contains("звук")) return server("/api/system", json("what", "sound"), "Настройки звука Windows", false);
            if (t.contains("блютуз") || t.contains("блютус") || t.contains("bluetooth")) return server("/api/system", json("what", "bluetooth"), "Настройки Bluetooth", false);
            if (t.contains("вайфай") || t.contains("wifi") || t.contains("wi fi")) return server("/api/system", json("what", "wifi"), "Настройки Wi-Fi", false);
            if (t.contains("сет")) return server("/api/system", json("what", "network"), "Настройки сети Windows", false);
            return server("/api/system", json("what", "settings"), "Параметры Windows", false);
        }
        if (has(t, "^(?:(?:открой|включи|покажи|настрой|перейди в)\\s+)?(?:настройки\\s+|параметры\\s+)?(блютуз|блютус|bluetooth)[а-я]*(\\s|$).*")) {
            return server("/api/system", json("what", "bluetooth"), "Настройки Bluetooth", false);
        }
        if (has(t, "^(?:(?:открой|покажи|настрой|перейди в)\\s+)?(?:настройки\\s+|параметры\\s+)?(вайфай|wifi|wi fi|wi-fi)[а-я]*(\\s|$).*")) {
            return server("/api/system", json("what", "wifi"), "Настройки Wi-Fi", false);
        }
        if (has(t, "^(?:(?:открой|покажи|настрой|перейди в)\\s+)?(?:настройки\\s+|параметры\\s+)?(экран[а-я]*|диспле[а-я]+|дисплей)(\\s|$).*")) {
            return server("/api/system", json("what", "display"), "Настройки экрана Windows", false);
        }
        if (has(t, "^(?:(?:открой|покажи|настрой|перейди в)\\s+)?(?:настройки\\s+|параметры\\s+)?звук[а-я]*(\\s|$).*")) {
            return server("/api/system", json("what", "sound"), "Настройки звука Windows", false);
        }
        if (has(t, "^(?:(?:открой|покажи|настрой|перейди в)\\s+)?(?:настройки\\s+|параметры\\s+)?(сеть|сети|сетей|сетевы[а-я]*|network)(\\s|$).*")) {
            return server("/api/system", json("what", "network"), "Настройки сети Windows", false);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Conversion of shared VoiceCommands.Command into a Step
    // ------------------------------------------------------------------

    public static Step fromCommand(VoiceCommands.Command c) {
        if (c == null || c.kind == null || c.kind.equals("unknown")) return null;
        try {
            switch (c.kind) {
                case "app": {
                    String v = c.value == null ? "" : c.value;
                    if (v.equals("start_menu")) {
                        return server("/api/apps/open", json("name", c.query.isEmpty() ? c.label : c.query), c.label, false);
                    }
                    JSONObject body = json("app", v);
                    if (!c.query.isEmpty()) body.put("query", c.query);
                    return server("/api/open", body, c.label, c.dangerous);
                }
                case "app_close": {
                    String v = c.value == null ? "" : c.value;
                    if (v.equals("yandex_music") || v.equals("telegram")) {
                        return server("/api/open", json("app", v).put("close", true), c.label, false);
                    }
                    return server("/api/apps/close", json("name", v), c.label, false);
                }
                case "key":
                    return server("/api/key", json("key", c.value), c.label, false);
                case "action":
                    return server("/api/action", json("action", c.value), c.label, c.dangerous);
                case "type":
                    return server("/api/type", json("text", c.value), c.label, false);
                case "tab":
                case "chat":
                case "say":
                case "time":
                case "status":
                case "clip_get":
                case "clip_send":
                case "settings":
                case "ai":
                    return local(c.kind, c.value, c.label);
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // AI plan conversion (JARVIS 4.0 extended schema)
    // ------------------------------------------------------------------

    /** Converts the JSON returned by the AI into a Plan, or null when it is an old-style single command. */
    public static Plan planFromAi(JSONObject obj) {
        if (obj == null) return null;
        Plan plan = new Plan();
        plan.fromAi = true;
        try {
            JSONArray steps = obj.optJSONArray("steps");
            if (steps != null && steps.length() > 0) {
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject s = steps.optJSONObject(i);
                    if (s == null) continue;
                    Step step = aiStep(s);
                    if (step == null) {
                        VoiceCommands.Command c = MainActivity.normalizeAiCommand(s);
                        step = fromCommand(c);
                    }
                    if (step == null) return null;
                    plan.steps.add(step);
                }
                String reply = obj.optString("reply", "").trim();
                if (!reply.isEmpty() && plan.steps.isEmpty()) plan.reply = reply;
                if (!plan.steps.isEmpty()) return plan;
            }
            Step single = aiStep(obj);
            if (single != null) {
                plan.steps.add(single);
                return plan;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static Step aiStep(JSONObject o) {
        String kind = o.optString("kind", "").trim().toLowerCase(Locale.ROOT);
        String value = o.optString("value", "").trim();
        String query = o.optString("query", "").trim();
        String label = o.optString("label", "").trim();
        boolean dangerous = o.optBoolean("dangerous", false);
        try {
            switch (kind) {
                case "app_open":
                case "apps_open": {
                    String name = query.isEmpty() ? value : query;
                    if (name.isEmpty()) return null;
                    JSONObject body = json("name", name);
                    if (has(value, "(new|нов)")) body.put("new_instance", true);
                    return server("/api/apps/open", body, label.isEmpty() ? "Открыть " + name : label, false);
                }
                case "apps_close":
                case "app_close_any": {
                    String name = query.isEmpty() ? value : query;
                    if (name.isEmpty()) return null;
                    return server("/api/apps/close", json("name", name), label.isEmpty() ? "Закрыть " + name : label, false);
                }
                case "window_move": {
                    String app = query;
                    String sel = value.isEmpty() ? "next" : value;
                    String mode = o.optString("mode", "normal");
                    if (mode.isEmpty()) mode = "normal";
                    JSONObject body = json("app", app).put("active", app.isEmpty()).put("monitor", sel).put("mode", mode);
                    return server("/api/windows/move", body, label.isEmpty() ? "Перенести окно" : label, false);
                }
                case "window_action": {
                    String action = value.toLowerCase(Locale.ROOT);
                    if (action.equals("task_view")) return server("/api/key", json("key", "win+tab"), label.isEmpty() ? "Представление задач" : label, false);
                    if (action.equals("show_desktop")) action = "minimize_all";
                    JSONObject body = json("action", action).put("app", query).put("active", query.isEmpty());
                    return server("/api/windows/action", body, label.isEmpty() ? "Действие с окном" : label, false);
                }
                case "volume": {
                    JSONObject body = new JSONObject();
                    String v = value.toLowerCase(Locale.ROOT).replace("%", "").trim();
                    if (v.equals("mute") || v.equals("выключить") || v.equals("off")) body.put("mute", true);
                    else if (v.equals("unmute") || v.equals("включить") || v.equals("on")) body.put("mute", false);
                    else if (v.startsWith("+") || v.startsWith("-")) body.put("delta", Integer.parseInt(v));
                    else if (v.matches("-?\\d+")) {
                        int n = Integer.parseInt(v);
                        if (n < 0) body.put("delta", n); else body.put("level", clamp(n, 0, 100));
                    } else return null;
                    if (!query.isEmpty()) body.put("app", query);
                    return server("/api/volume", body, label.isEmpty() ? "Громкость" : label, false);
                }
                case "media":
                    return server("/api/media", json("action", value), label.isEmpty() ? "Медиа" : label, false);
                case "files_open":
                    return server("/api/files/open", json("folder", value.isEmpty() ? query : value), label.isEmpty() ? "Открыть папку" : label, false);
                case "files_search":
                    return server("/api/files/search", json("query", value.isEmpty() ? query : value), label.isEmpty() ? "Поиск файла" : label, false);
                case "files_mkdir":
                    return server("/api/files/mkdir", json("parent", query).put("name", value), label.isEmpty() ? "Создать папку" : label, false);
                case "files_rename": {
                    String[] parts = value.split("\\|", 2);
                    if (parts.length < 2) return null;
                    return server("/api/files/rename", json("path", parts[0].trim()).put("new_name", parts[1].trim()).put("confirm", true),
                            label.isEmpty() ? "Переименовать" : label, true);
                }
                case "files_move": {
                    String[] parts = value.split("\\|", 2);
                    if (parts.length < 2) return null;
                    return server("/api/files/move", json("path", parts[0].trim()).put("destination", parts[1].trim()).put("confirm", true),
                            label.isEmpty() ? "Переместить" : label, true);
                }
                case "system":
                    return server("/api/system", json("what", value), label.isEmpty() ? "Настройки Windows" : label, false);
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Examples shown in the JARVIS voice screen. */
    public static List<String> examples() {
        List<String> list = new ArrayList<>();
        list.add("Джарвис");
        list.add("Открой Telegram");
        list.add("Перенеси его на второй монитор");
        list.add("Открой Telegram, перенеси его на второй монитор, включи музыку, сделай звук потише");
        list.add("Открой браузер и найди погоду на завтра");
        list.add("Включи Яндекс Музыку");
        list.add("Следующий трек");
        list.add("Громкость на 30 процентов");
        list.add("Тише на 10");
        list.add("Яркость на 60 процентов");
        list.add("Звук в телеграме на 50 процентов");
        list.add("Разверни окно");
        list.add("Сверни все окна");
        list.add("Открой папку загрузки");
        list.add("Найди файл отчёт");
        list.add("Открой настройки Bluetooth");
        list.add("Сделай скриншот");
        list.add("Выключи компьютер");
        list.add("Который час");
        return list;
    }
}
