package com.pcremote;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a recognized Russian phrase into a remote-control command.
 * The parser is deterministic and works fully offline; the server never receives audio.
 */
public class VoiceCommands {
    public static class Command {
        public final String kind;     // action | key | type | tab | status | clip_get | clip_send | app | say | chat | time | settings | unknown
        public final String value;    // action name / key / text / tab index / app id
        public final String label;    // human readable description in Russian
        public final boolean dangerous;
        public final int repeat;
        public final String query;    // search query for app kinds

        public Command(String kind, String value, String label, boolean dangerous, int repeat) {
            this(kind, value, label, dangerous, repeat, "");
        }

        public Command(String kind, String value, String label, boolean dangerous, int repeat, String query) {
            this.kind = kind;
            this.value = value;
            this.label = label;
            this.dangerous = dangerous;
            this.repeat = Math.max(1, repeat);
            this.query = query == null ? "" : query;
        }

        public static Command unknown() { return new Command("unknown", "", "Команда не распознана", false, 1); }
    }

    private static final Pattern TYPE_PATTERN = Pattern.compile(
            "^(напиши|напечатай|введи|набери)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);

    private static final String RU_KEYS = "йцукенгшщзхъфывапролджэячсмитьбю";
    private static final String EN_KEYS = "qwertyuiop[]asdfghjkl;'zxcvbnm,.";

    private static String normalize(String raw) {
        String text = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replace('ё', 'е');
        text = text.replaceAll("[^\\p{L}\\p{N}\\s]", " ");
        return text.replaceAll("\\s+", " ").trim();
    }

    private static final String[] COMMAND_VERBS = {
            "открой", "запусти", "включи", "выключи", "закрой", "перенеси", "перемести",
            "выведи", "сверни", "разверни", "покажи", "найди", "напиши", "напечатай",
            "нажми", "сделай", "поставь", "заблокируй", "разблокируй", "громче", "тише",
            "пауза", "продолжи", "переключись", "усыпи", "разбуди", "выключи", "перезагрузи"
    };

    private static int editDistance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    private static String closestCommandVerb(String token) {
        String clean = normalize(token);
        if (clean.isEmpty()) return null;
        if (clean.equals("громко") || clean.equals("погромче") || clean.equals("громчее")) return "громче";
        if (clean.equals("тихо") || clean.equals("потише") || clean.equals("тишее")) return "тише";
        String best = null;
        int bestDistance = 99;
        for (String verb : COMMAND_VERBS) {
            if (clean.equals(verb)) return verb;
            int allowed = verb.length() >= 7 ? 2 : 1;
            if (Math.abs(clean.length() - verb.length()) > allowed) continue;
            int distance = editDistance(clean, verb);
            if (distance <= allowed && distance < bestDistance) {
                best = verb;
                bestDistance = distance;
            }
        }
        return best;
    }

    /**
     * Repairs the most common speech-recognition errors at the start of a command:
     * "от крой", "окрой", "в ключи", "вы ключи", "пе ре не си".
     * The rest of the phrase is preserved verbatim, including text after "напиши".
     */
    public static String repairRecognizedPhrase(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) return "";
        String[] parts = trimmed.split(" ");
        int start = 0;
        while (start < parts.length - 1) {
            String word = normalize(parts[start]);
            if (!(word.equals("пожалуйста") || word.equals("слушай") || word.equals("давай") || word.equals("мне"))) break;
            start++;
        }
        List<String> words = new ArrayList<>();
        for (int i = start; i < parts.length; i++) if (!parts[i].isEmpty()) words.add(parts[i]);
        if (words.isEmpty()) return trimmed;
        int maxTake = Math.min(5, words.size());
        // First prefer an exact verb after rejoining split words ("пе ре не си").
        for (int take = 1; take <= maxTake; take++) {
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < take; i++) joined.append(words.get(i));
            String verb = closestCommandVerb(joined.toString());
            if (verb == null || !normalize(joined.toString()).equals(verb)) continue;
            StringBuilder repaired = new StringBuilder(verb);
            for (int i = take; i < words.size(); i++) repaired.append(' ').append(words.get(i));
            return repaired.toString();
        }
        // No exact match: accept one/two misheard letters, preferring the longest prefix.
        for (int take = maxTake; take >= 1; take--) {
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < take; i++) joined.append(words.get(i));
            String verb = closestCommandVerb(joined.toString());
            if (verb == null) continue;
            StringBuilder repaired = new StringBuilder(verb);
            for (int i = take; i < words.size(); i++) repaired.append(' ').append(words.get(i));
            return repaired.toString();
        }
        return trimmed;
    }

    /** Extracts the song / artist / album name from a music request; empty when it is generic. */
    private static String songQuery(String t) {
        String s = t;
        s = s.replaceAll("^(включи|поставь|запусти|открой|поиграй|воспроизведи)\\s+", "");
        s = s.replaceAll("\\b(мне|пожалуйста|на компьютере|на пк|в компьютере|на компе)\\b", " ");
        s = s.replaceAll("\\b(в|из)\\s+яндекс\\s+музык[а-я]*", " ");
        s = s.replaceAll("\\bяндекс\\s+музык[а-я]*", " ");
        s = s.replaceAll("\\byandex\\s+music\\b", " ");
        s = s.replaceAll("\\b(песню|песни|трек|треки|композицию|музыку|исполнителя|группу|альбом)\\b", " ");
        s = s.replaceAll("\\b(любую|любой|какую нибудь|какой нибудь|что нибудь|что то|нибудь|рандомную|случайную)\\b", " ");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    private static Command action(String action, String label, boolean dangerous) {
        return new Command("action", action, label, dangerous, 1);
    }

    private static Command action(String action, String label, boolean dangerous, int repeat) {
        return new Command("action", action, label, dangerous, repeat);
    }

    private static Command key(String key, String label) {
        return new Command("key", key, label, false, 1);
    }

    private static int repeatCount(String text) {
        Matcher digits = Pattern.compile("(?:на\\s+)?(\\d{1,2})\\b").matcher(text);
        while (digits.find()) {
            try {
                int value = Integer.parseInt(digits.group(1));
                if (value >= 2 && value <= 10) return value;
            } catch (Exception ignored) { }
        }
        String[][] words = {
                {"два", "2"}, {"две", "2"}, {"три", "3"}, {"четыре", "4"}, {"пять", "5"},
                {"шесть", "6"}, {"семь", "7"}, {"восемь", "8"}, {"девять", "9"}, {"десять", "10"}
        };
        for (String[] pair : words) {
            if (text.matches(".*\\b" + pair[0] + "\\b.*")) return Integer.parseInt(pair[1]);
        }
        return 1;
    }

    private static String ruToLatin(String ch) {
        int index = RU_KEYS.indexOf(ch);
        if (index >= 0 && index < EN_KEYS.length()) return String.valueOf(EN_KEYS.charAt(index));
        return ch;
    }

    private static String namedKey(String text) {
        if (text.contains("энтер") || text.contains("enter") || text.contains("ввод")) return "enter";
        if (text.contains("пробел") || text.contains("space")) return "space";
        if (text.contains("таб") || text.contains("tab")) return "tab";
        if (text.contains("эскейп") || text.contains("escape") || text.contains("esc") || text.contains("эск")) return "esc";
        if (text.contains("бэкспейс") || text.contains("backspace") || text.contains("удали")) return "backspace";
        if (text.contains("делит") || text.contains("delete") || text.contains(" дел")) return "delete";
        if (text.contains("вверх") || text.contains("стрелк") && text.contains("верх")) return "up";
        if (text.contains("вниз") || text.contains("стрелк") && text.contains("низ")) return "down";
        if (text.contains("влево") || text.contains("налево")) return "left";
        if (text.contains("вправо") || text.contains("направо")) return "right";
        if (text.contains("хоум") || text.contains("home")) return "home";
        if (text.contains("энд") || text.contains("end")) return "end";
        if (text.contains("page up") || text.contains("пейдж ап")) return "pageup";
        if (text.contains("page down") || text.contains("пейдж даун")) return "pagedown";
        if (text.contains("капс") || text.contains("caps")) return "capslock";
        if (text.contains("принтскрин") || text.contains("printscreen") || text.contains("print screen")) return "printscreen";
        Matcher fn = Pattern.compile("\\bf([1-9]|1[0-2])\\b").matcher(text);
        if (fn.find()) return "f" + fn.group(1);
        Matcher letter = Pattern.compile("(?:букву|клавишу|буква)?\\s*([а-яa-z0-9])\\b").matcher(text);
        if (letter.find()) {
            String ch = letter.group(1);
            if (ch.matches("[а-я]")) ch = ruToLatin(ch);
            if (ch.matches("[a-z0-9]")) return ch;
        }
        return null;
    }

    public static Command parse(String raw) {
        String original = raw == null ? "" : raw.trim();
        if (original.isEmpty()) return Command.unknown();
        String t = normalize(original);
        // Wake word: "Джарвис, ..." — strip it; a bare "Джарвис" gets an answer.
        if (t.equals("джарвис") || t.equals("эй джарвис") || t.equals("джарвис ты тут") || t.equals("джарвис привет")) {
            return new Command("chat", "Слушаю, сэр.", "Приветствие", false, 1);
        }
        t = t.replaceFirst("^(?:эй\\s+)?джарвис\\s+", "").trim();
        original = original.replaceFirst("(?i)^(?:эй[,\\s]+)?джарвис[,\\s]+", "").trim();
        if (t.isEmpty()) return new Command("chat", "Слушаю, сэр.", "Приветствие", false, 1);

        Matcher typeMatcher = TYPE_PATTERN.matcher(original);
        if (typeMatcher.matches()) {
            String text = typeMatcher.group(2).trim();
            if (!text.isEmpty()) return new Command("type", text, "Написать: " + text, false, 1);
        }

        // Assistant: time, small talk, "say ..."
        if (t.contains("который час") || t.contains("сколько времени") || t.contains("сколько время")) {
            return new Command("time", "", "Который час", false, 1);
        }
        if (t.matches("^(привет|здравствуй|здравствуйте|хай|доброе утро|добрый день|добрый вечер).*")) {
            return new Command("chat", "Привет! Чем помочь?", "Приветствие", false, 1);
        }
        if (t.matches("^(спасибо|благодарю|спс).*")) {
            return new Command("chat", "Пожалуйста! Обращайся.", "Ответ на благодарность", false, 1);
        }
        if (t.contains("как тебя зовут") || t.contains("кто ты") || t.contains("как твое имя")) {
            return new Command("chat", "Я голосовой помощник PC Remote Control. Управляю твоим компьютером.", "Знакомство", false, 1);
        }
        Matcher sayMatcher = Pattern.compile("^скажи\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL).matcher(original);
        if (sayMatcher.matches()) {
            String text = sayMatcher.group(1).trim();
            return new Command("say", text, "Сказать: " + text, false, 1);
        }
        Matcher askMatcher = Pattern.compile("^(?:спроси(?:\\s+у\\s+ии)?|вопрос)\\s*[:,-]?\\s*(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL).matcher(original);
        if (askMatcher.matches()) {
            String question = askMatcher.group(1).trim();
            if (!question.isEmpty()) return new Command("ai", question, "Спросить ИИ: " + question, false, 1);
        }

        // Allow-listed apps and web search ("Jarvis"-style requests)
        boolean turnOff = t.contains("выключ") || t.contains("отключ") || t.contains("закрой")
                || t.contains("закрыть") || t.contains("останов");
        boolean saysOn = !turnOff && (t.contains("включи") || t.contains("поставь")
                || t.contains("запусти") || t.contains("открой"));
        boolean volumeWord = t.contains("громч") || t.contains("тише") || t.contains("громкост")
                || t.contains("звук") || t.contains("пауз");
        Matcher ytMatcher = Pattern.compile("(?:на\\s+)?(?:ютубе|ютуб|youtube)\\s+(.+)$").matcher(t);
        if (ytMatcher.find() && (t.contains("найди") || saysOn
                || t.contains("поищи") || t.contains("покажи") || t.contains("поиск"))) {
            String q = ytMatcher.group(1).replaceFirst("^(песню|видео|клип|трек|музыку|канал)\\s+", "").trim();
            if (!q.isEmpty()) return new Command("app", "youtube_search", "Найти на YouTube: " + q, false, 1, q);
        }
        Matcher searchMatcher = Pattern.compile("^(?:загугли|найди в (?:гугле|интернете|яндексе|сети)|поищи в (?:гугле|интернете|яндексе|сети)|поищи)\\s+(.+)$").matcher(t);
        if (searchMatcher.matches()) {
            String q = searchMatcher.group(1).trim();
            if (!q.isEmpty()) return new Command("app", "web_search", "Найти в интернете: " + q, false, 1, q);
        }

        // Music: closing, launching, playing and searching in Yandex Music
        boolean yandexMention = t.contains("яндекс музыка") || t.contains("яндекс музык") || t.contains("yandex music");
        if (turnOff && yandexMention) {
            return new Command("app_close", "yandex_music", "Закрыть Яндекс Музыку", false, 1);
        }
        if (turnOff && (t.contains("телеграм") || t.contains("telegram"))) {
            return new Command("app_close", "telegram", "Закрыть Telegram", false, 1);
        }
        if (turnOff && (t.contains("ютуб") || t.contains("браузер"))) {
            return key("alt+f4", "Закрыть окно");
        }
        if (!volumeWord && (yandexMention || (saysOn && t.contains("музык")))) {
            String q = songQuery(t);
            String rest = t.replaceAll("\\b(в\\s+)?яндекс\\s+музык[а-я]*", " ")
                    .replaceAll("\\byandex\\s+music\\b", " ");
            boolean playIntent = rest.matches(".*\\b(песн[а-я]*|трек[а-я]*|композиц[а-я]*|воспроизв[а-я]*|поигра[а-я]*)\\b.*")
                    || rest.matches(".*\\b(включи|поставь|запусти|открой)\\b.*\\bмузык[а-я]*\\b.*");
            boolean searchExtra = yandexMention && saysOn && !q.isEmpty();
            if (playIntent || searchExtra) {
                if (q.isEmpty()) return new Command("app", "yandex_music_play", "Включить музыку в Яндекс Музыке", false, 1);
                return new Command("app", "yandex_music_search", "Искать в Яндекс Музыке: " + q, false, 1, q);
            }
            return new Command("app", "yandex_music", "Включить Яндекс Музыку", false, 1);
        }
        if (!turnOff && !volumeWord) {
            Matcher songOnly = Pattern.compile("^(?:включи|поставь|запусти|поиграй|воспроизведи)\\s+(?:мне\\s+)?(?:песню|трек|композицию|музыку|исполнителя|группу|альбом)\\b.*").matcher(t);
            if (songOnly.matches()) {
                String q = songQuery(t);
                if (q.isEmpty()) return new Command("app", "yandex_music_play", "Включить музыку в Яндекс Музыке", false, 1);
                return new Command("app", "yandex_music_search", "Искать в Яндекс Музыке: " + q, false, 1, q);
            }
        }
        if (saysOn && t.contains("ютуб")) {
            return new Command("app", "youtube", "Открыть YouTube", false, 1);
        }
        if (saysOn && (t.contains("телеграм") || t.contains("telegram"))) {
            return new Command("app", "telegram", "Открыть Telegram", false, 1);
        }
        if (saysOn && t.contains("браузер")) {
            return new Command("app", "browser", "Открыть браузер", false, 1);
        }
        if ((t.contains("открой") || t.contains("запусти")) && t.contains("калькулятор")) {
            return new Command("app", "calculator", "Открыть калькулятор", false, 1);
        }
        if ((t.contains("открой") || t.contains("запусти")) && t.contains("блокнот")) {
            return new Command("app", "notepad", "Открыть блокнот", false, 1);
        }
        if (t.contains("параметры windows") || t.contains("настройки windows") || t.contains("параметры компьютера")) {
            return new Command("app", "settings", "Открыть параметры Windows", false, 1);
        }
        if (t.matches("^(открой|покажи) настройки$")) {
            return new Command("settings", "", "Открыть настройки приложения", false, 1);
        }

        // Power and lock
        if (t.contains("разблокир")) return action("unlock", "Разблокировать ПК", false);
        if (t.contains("заблокир")) return action("lock", "Заблокировать ПК", false);
        if (t.contains("отмен") && (t.contains("выключ") || t.contains("перезагруз"))) {
            return action("cancel_shutdown", "Отменить выключение", false);
        }
        if (t.contains("перезагруз")) return action("restart", "Перезагрузить ПК", true);
        if (t.contains("гиберн")) return action("hibernate", "Гибернация", true);
        if (t.contains("спящ") || t.contains("усып")) return action("sleep", "Спящий режим", true);
        if (t.contains("выключ")) {
            if (t.contains("звук")) return action("volumemute", "Выключить звук", false);
            if (t.contains("музык")) return key("stop", "Стоп");
            return action("shutdown", "Выключить ПК", true);
        }
        if (t.contains("тишина") || t.contains("без звука") || t.contains("выключи звук") || t.contains("отключи звук")) {
            return action("volumemute", "Выключить звук", false);
        }

        // Volume
        if (t.contains("громче") || t.contains("прибавь звук") || t.contains("увеличь громкость")
                || t.contains("громкость больше") || t.contains("громкость плюс") || t.contains("погромче")) {
            int count = repeatCount(t);
            return action("volumeup", count > 1 ? "Громче ×" + count : "Громче", false, count);
        }
        if (t.contains("тише") || t.contains("убавь звук") || t.contains("уменьши громкость")
                || t.contains("громкость меньше") || t.contains("громкость минус") || t.contains("потише")) {
            int count = repeatCount(t);
            return action("volumedown", count > 1 ? "Тише ×" + count : "Тише", false, count);
        }

        // Media
        if (t.contains("предыдущ")) return key("prevtrack", "Предыдущий трек");
        if (t.contains("следующ") || t.equals("дальше") || t.contains("переключи трек")) {
            return key("nexttrack", "Следующий трек");
        }
        if (t.contains("пауз") || t.contains("воспроизвед") || t.contains("продолжи") || t.contains("играй") || t.contains("плей")) {
            return key("playpause", "Пауза / пуск");
        }
        if (t.contains("стоп")) return key("stop", "Стоп");

        // Clipboard
        if (t.contains("буфер") || t.contains("скопируй с пк") || t.contains("скопируй с компьютера")) {
            if (t.contains("отправ") || t.contains("на пк")) return new Command("clip_send", "", "Отправить буфер обмена на ПК", false, 1);
            return new Command("clip_get", "", "Получить буфер обмена с ПК", false, 1);
        }

        // Multi-monitor: move the active window between displays (Win+Shift+Left/Right)
        boolean monitorWord = t.contains("монитор")
                || ((t.contains("друг") || t.contains("втор") || t.contains("следующ") || t.contains("предыдущ") || t.contains("перв")) && t.contains("экран"));
        if (monitorWord) {
            if (t.contains("предыдущ") || t.contains("перв") || t.contains("лев")) return key("win+shift+left", "Окно на предыдущий монитор");
            return key("win+shift+right", "Окно на другой монитор");
        }

        // Screenshots
        if (t.contains("скриншот") || t.contains("снимок экрана") || t.contains("скрин экрана")) {
            return action("screenshot", "Скриншот", false);
        }

        // Windows shortcuts
        if ((t.contains("разверн") || t.contains("максимиз")) && (t.contains("окн") || t.contains("программ"))) {
            return action("maximize", "Развернуть окно", false);
        }
        if ((t.contains("сверни") || t.contains("минимиз")) && t.contains("окно") && !t.contains("все")) {
            return action("minimize", "Свернуть окно", false);
        }
        if (t.contains("сверни") || t.contains("рабочий стол") || t.contains("покажи стол")) {
            return key("win+d", "Свернуть все окна");
        }
        if ((t.contains("переключ") && (t.contains("окн") || t.contains("программ"))) || t.contains("альт таб")
                || t.contains("следующее окно")) {
            return key("alt+tab", "Переключить окно");
        }
        if (t.contains("закрой окно") || t.contains("закрыть окно")) return key("alt+f4", "Закрыть окно");
        if (t.contains("проводник")) return key("win+e", "Открыть проводник");
        if (t.contains("диспетчер задач")) return key("ctrl+shift+esc", "Диспетчер задач");
        if (t.contains("выдели все") || t.contains("выделить все")) return key("ctrl+a", "Выделить всё");
        if (t.contains("сохрани")) return key("ctrl+s", "Сохранить");
        if (t.contains("отмен")) return key("ctrl+z", "Отменить действие");
        if (t.contains("копируй") || t.contains("копир")) return key("ctrl+c", "Копировать");
        if (t.contains("вставь")) return key("ctrl+v", "Вставить");

        // Local screens
        if (t.contains("открой") || t.contains("покажи")) {
            if (t.contains("экран")) return new Command("tab", "6", "Открыть вкладку «Экран»", false, 1);
            if (t.contains("клавиатур")) return new Command("tab", "1", "Открыть вкладку «Клавиатура»", false, 1);
            if (t.contains("мышь") || t.contains("тачпад")) return new Command("tab", "0", "Открыть вкладку «Мышь»", false, 1);
            if (t.contains("медиа") || t.contains("музык")) return new Command("tab", "2", "Открыть вкладку «Медиа»", false, 1);
            if (t.contains("питани")) return new Command("tab", "3", "Открыть вкладку «Питание»", false, 1);
            if (t.contains("файл")) return new Command("tab", "4", "Открыть вкладку «Файлы»", false, 1);
            if (t.contains("компьютер") || t.contains(" пк")) return new Command("tab", "5", "Открыть вкладку «ПК»", false, 1);
            if (t.contains("голос")) return new Command("tab", "7", "Открыть вкладку «Голос»", false, 1);
        }

        // Status
        if (t.contains("статус") || t.contains("состояние") || t.contains("что на компьютер")
                || t.contains("что происходит") || t.contains("как дела") || t.contains("что там")) {
            return new Command("status", "", "Показать состояние ПК", false, 1);
        }

        // Mouse
        if (t.contains("двойн") && (t.contains("клик") || t.contains("щелч"))) return action("doubleclick", "Двойной клик", false);
        if ((t.contains("прав") && (t.contains("клик") || t.contains("щелч"))) || t.contains("клик правой")) {
            return action("rightclick", "Правый клик", false);
        }
        if (t.contains("средн") && (t.contains("клик") || t.contains("кнопк"))) return action("middleclick", "Средняя кнопка мыши", false);
        if (t.contains("клик") || t.contains("щелк") || t.contains("щелч")) return action("click", "Клик", false);
        if (t.contains("прокрут") || t.contains("скролл") || t.contains("пролист")) {
            if (t.contains("вниз")) return action("scrolldown", "Прокрутка вниз", false);
            if (t.contains("вверх")) return action("scrollup", "Прокрутка вверх", false);
        }

        // Named keys
        if (t.startsWith("нажми") || t.startsWith("нажать") || t.startsWith("клавиша") || t.startsWith("стрелк")) {
            String keyName = namedKey(t);
            if (keyName != null) return key(keyName, "Клавиша " + keyName.toUpperCase(Locale.ROOT));
        }

        // Sites by URL ("открой сайт vk.com") — matched on the original text because normalize() strips dots
        Matcher siteMatcher = Pattern.compile(
                "^(?:открой|открыть|запусти|перейди на|зайди на)\\s+(?:сайт\\s+|страницу\\s+)?((?:https?://)?[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(?:/\\S*)?)$",
                Pattern.CASE_INSENSITIVE).matcher(original);
        if (siteMatcher.matches()) {
            String url = siteMatcher.group(1);
            return new Command("app", "web_open", "Открыть сайт: " + url, false, 1, url);
        }

        // Any installed app from the Start Menu ("открой стим", "запусти дискорд")
        Matcher openAny = Pattern.compile("^(?:открой|открыть|запусти|запустить|включи|включить|покажи)\\s+(?:мне\\s+)?(?:приложение\\s+|программу\\s+)?(.+)$").matcher(t);
        if (openAny.matches()) {
            String name = openAny.group(1).trim();
            // Web assistants do not normally have a Windows Start Menu entry.
            if (name.matches(".*(?:гемини|гэмини|джемини|gemini).*")) {
                return new Command("app", "web_open", "Открыть Gemini", false, 1, "https://gemini.google.com");
            }
            if (name.startsWith("сайт") || name.startsWith("страниц")) {
                String site = name.replaceFirst("^(сайт|страниц[ау])\\s*", "").trim();
                if (site.contains("вконтакте") || site.equals("вк") || site.equals("vk")) site = "https://vk.com";
                else if (site.contains("одноклассник")) site = "https://ok.ru";
                else if (site.contains("гугл")) site = "https://google.com";
                else if (site.contains("яндекс")) site = "https://ya.ru";
                else if (site.contains("почт") || site.contains("gmail") || site.contains("джимейл")) site = "https://mail.google.com";
                else site = "";
                if (!site.isEmpty()) return new Command("app", "web_open", "Открыть сайт: " + site, false, 1, site);
                return new Command("app", "web_search", "Найти в интернете: " + name, false, 1, name);
            }
            if (!name.isEmpty() && name.length() <= 60) {
                return new Command("app", "start_menu", "Открыть: " + name, false, 1, name);
            }
        }

        return Command.unknown();
    }

    /** Examples shown in the voice tab. */
    public static List<String> examples() {
        List<String> list = new ArrayList<>();
        list.add("Джарвис");
        list.add("Включи Яндекс Музыку");
        list.add("Включи любую песню");
        list.add("Закрой Яндекс Музыку");
        list.add("Который час");
        list.add("Громче");
        list.add("Тише");
        list.add("Пауза");
        list.add("Следующий трек");
        list.add("Заблокировать");
        list.add("Разблокировать");
        list.add("Сверни все окна");
        list.add("Переключи окно");
        list.add("Выведи окно на другой монитор");
        list.add("Статус");
        return list;
    }
}
