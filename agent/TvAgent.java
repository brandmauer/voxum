import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.net.*;
import java.util.*;

/** Резидентный агент на ТВ: мгновенные клавиши и нажатие элементов по названию. */
public class TvAgent {
    static final String VER = "V89";
    static final int PORT = 7912;
    static final String PULT = "com.pult.tv";
    static UiAutomation ui;
    static HandlerThread thread;

    public static void main(String[] args) throws Exception {
        ServerSocket server = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(15000);
        while (true) {
            Socket s;
            try {
                s = server.accept();
            } catch (SocketTimeoutException idle) {
                release(); // простой: отдаём UiAutomation, чтобы работал uiautomator dump
                continue;
            }
            String reply;
            boolean stop = false;
            try {
                s.setSoTimeout(3000);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                String line = in.readLine();
                String[] p = line == null ? new String[0] : line.trim().split(" ", 3);
                if (p.length < 2 || !p[0].equals(VER)) {
                    reply = "OLD";
                    stop = true;
                } else {
                    if (p[1].equals("free")) {
                        release();
                        reply = "OK";
                    } else {
                        long start = SystemClock.uptimeMillis();
                        if (ui == null) connect();
                        reply = run(p[1], p.length > 2 ? p[2] : "");
                        if (!p[1].equals("key") && !p[1].equals("fg"))
                            reply += " [" + (SystemClock.uptimeMillis() - start) + " мс]";
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
                reply = "ERR " + t;
                release();
            }
            try {
                s.getOutputStream().write((reply + "\n").getBytes("UTF-8"));
                s.close();
            } catch (IOException ignored) {
            }
            if (stop) System.exit(0);
            sleep(100);
            release(); // сразу отдаём управление, чтобы не мешать пульту
        }
    }

    // UiAutomation занимается только на время команды, чтобы не мешать uiautomator dump
    static void connect() throws Exception {
        thread = new HandlerThread("tvagent");
        thread.start();
        Class<?> conn = Class.forName("android.app.UiAutomationConnection");
        Class<?> iconn = Class.forName("android.app.IUiAutomationConnection");
        java.lang.reflect.Constructor<?> cc = conn.getDeclaredConstructor();
        cc.setAccessible(true);
        java.lang.reflect.Constructor<?> uc = UiAutomation.class.getDeclaredConstructor(Looper.class, iconn);
        uc.setAccessible(true);
        ui = (UiAutomation) uc.newInstance(thread.getLooper(), cc.newInstance());
        try {
            // 1 = FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES: службы кнопок пульта продолжают работать
            UiAutomation.class.getMethod("connect", int.class).invoke(ui, 1);
        } catch (NoSuchMethodException old) {
            UiAutomation.class.getMethod("connect").invoke(ui);
        }
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
    }

    static void release() {
        if (ui == null) return;
        try {
            UiAutomation.class.getMethod("disconnect").invoke(ui);
        } catch (Throwable t) {
            t.printStackTrace();
        }
        thread.quit();
        ui = null;
    }

    static String run(String cmd, String arg) {
        if (cmd.equals("fg")) return "OK " + pkg();
        if (cmd.equals("key")) {
            for (String k : arg.trim().split(" +")) {
                key(Integer.parseInt(k), false);
                sleep(40);
            }
            return "OK";
        }
        if (cmd.equals("cc")) return captions(arg.trim());
        if (cmd.equals("scan")) return scan();
        if (cmd.equals("closegrid")) return closeGrid();
        if (cmd.equals("speed")) return speed(arg.trim().split(" +"));
        if (cmd.equals("sub")) return sub(arg.trim().split("[ ,]+"));
        if (cmd.equals("chn")) return channel(Integer.parseInt(arg.trim()));
        return "ERR неизвестная команда " + cmd;
    }

    static void sleep(long ms) {
        SystemClock.sleep(ms);
    }

    static void key(int code, boolean longPress) {
        long t = SystemClock.uptimeMillis();
        send(t, KeyEvent.ACTION_DOWN, code, 0, 0);
        if (longPress) {
            sleep(ViewTimeout.LONG);
            send(t, KeyEvent.ACTION_DOWN, code, 1, KeyEvent.FLAG_LONG_PRESS);
        }
        send(t, KeyEvent.ACTION_UP, code, 0, 0);
    }

    static final class ViewTimeout {
        static final long LONG = 600;
    }

    static void send(long down, int action, int code, int repeat, int flags) {
        KeyEvent e = new KeyEvent(down, SystemClock.uptimeMillis(), action, code, repeat, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD);
        ui.injectInputEvent(e, true);
    }

    // ---------------------------------------------------------------- дерево экрана
    static AccessibilityNodeInfo root() {
        for (int i = 0; i < 30; i++) {
            AccessibilityNodeInfo r = ui.getRootInActiveWindow();
            if (r != null) return r;
            sleep(50);
        }
        return null;
    }

    static String pkg() {
        AccessibilityNodeInfo r = root();
        return r == null || r.getPackageName() == null ? "" : r.getPackageName().toString();
    }

    static List<AccessibilityNodeInfo> nodes() {
        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>();
        walk(root(), out);
        return out;
    }

    static void walk(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n == null || out.size() > 1500) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out);
    }

    static String str(CharSequence c) {
        return c == null ? "" : c.toString().toLowerCase(Locale.ROOT).replace('ё', 'е').trim();
    }

    static Rect rect(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r;
    }

    static AccessibilityNodeInfo byLabel(String... words) {
        List<AccessibilityNodeInfo> all = nodes();
        for (String w : words)
                for (AccessibilityNodeInfo n : all) {
                    if (!n.isVisibleToUser()) continue;
                    if (str(n.getContentDescription()).contains(w) || str(n.getText()).contains(w)) return n;
                }
        return null;
    }

    static boolean act(AccessibilityNodeInfo n, boolean longPress) {
        int action = longPress ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        for (AccessibilityNodeInfo p = n; p != null; p = p.getParent()) {
            if (longPress ? p.isLongClickable() : p.isClickable()) return p.performAction(action);
        }
        for (AccessibilityNodeInfo p = n; p != null; p = p.getParent()) {
            if (p.isFocusable()) {
                p.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                sleep(100);
                key(KeyEvent.KEYCODE_DPAD_CENTER, longPress);
                return true;
            }
        }
        return false;
    }

    static AccessibilityNodeInfo waitLabel(int ms, String... words) {
        long end = SystemClock.uptimeMillis() + ms;
        do {
            AccessibilityNodeInfo n = byLabel(words);
            if (n != null) return n;
            sleep(60);
        } while (SystemClock.uptimeMillis() < end);
        return null;
    }

    // ---------------------------------------------------------------- SmartTube
    static final String[] CC = {"closed caption", "субтитр", "subtitle"};
    static final String[] SPEED = {"video speed", "скорость видео", "скорость воспроизведения"};

    static boolean playerShown() {
        for (AccessibilityNodeInfo n : nodes()) {
            String id = String.valueOf(n.getViewIdResourceName());
            if (id.endsWith("/playback_progress") || id.endsWith("/controls_dock")) return true;
        }
        return false;
    }

    static AccessibilityNodeInfo panelButton(String[] words) {
        AccessibilityNodeInfo n = byLabel(words);
        if (n != null) return n;
        if (!playerShown()) {
            key(KeyEvent.KEYCODE_DPAD_DOWN, false);
            n = waitLabel(2000, words);
        }
        // панель открыта, но фокус уехал в ряды рекомендаций: поднимаемся обратно
        for (int i = 0; n == null && playerShown() && i < 4; i++) {
            key(KeyEvent.KEYCODE_DPAD_UP, false);
            n = waitLabel(350, words);
        }
        return n;
    }

    static String screen() {
        StringBuilder b = new StringBuilder(pkg()).append(": ");
        for (AccessibilityNodeInfo n : nodes()) {
            String d = str(n.getContentDescription());
            if (d.length() > 0 && b.length() < 400) b.append(d).append("; ");
        }
        return b.toString().replace('\n', ' ');
    }

    // ---------------------------------------------------------------- фокус с проверкой
    static AccessibilityNodeInfo focused() {
        for (AccessibilityNodeInfo n : nodes()) if (n.isFocused()) return n;
        return null;
    }

    interface Target {
        AccessibilityNodeInfo find();

        /** true, если элемент в фокусе и есть цель. */
        boolean hit(AccessibilityNodeInfo focused);
    }

    /** Поставить фокус на цель; положение перепроверяется после каждого шага. */
    static boolean focusOn(Target target) {
        AccessibilityNodeInfo t = target.find();
        if (t == null) return false;
        settle();
        if (target.hit(focused())) {
            sleep(250);
            if (target.hit(focused())) return true;
        }
        for (AccessibilityNodeInfo p = t; p != null; p = p.getParent()) {
            if (p.isFocusable()) {
                p.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                break;
            }
        }
        sleep(200);
        for (int i = 0; i < 24; i++) {
            t = target.find();
            if (t == null) return false;
            AccessibilityNodeInfo f = focused();
            if (target.hit(f)) {
                sleep(250); // SmartTube может перекинуть фокус после открытия панели
                if (target.hit(focused())) return true;
                continue;
            }
            if (f == null) {
                key(KeyEvent.KEYCODE_DPAD_UP, false);
            } else {
                Rect a = rect(f), b = rect(t);
                int code;
                if (b.centerY() > a.bottom) code = KeyEvent.KEYCODE_DPAD_DOWN;
                else if (b.centerY() < a.top) code = KeyEvent.KEYCODE_DPAD_UP;
                else if (b.centerX() > a.centerX()) code = KeyEvent.KEYCODE_DPAD_RIGHT;
                else code = KeyEvent.KEYCODE_DPAD_LEFT;
                key(code, false);
            }
            sleep(160);
        }
        return target.hit(focused());
    }

    /** Ждём, пока фокус перестанет меняться (не дольше 1,5 с). */
    static void settle() {
        String last = null;
        int same = 0;
        long end = SystemClock.uptimeMillis() + 1500;
        while (same < 2 && SystemClock.uptimeMillis() < end) {
            sleep(130);
            AccessibilityNodeInfo f = focused();
            String now = f == null ? "" : rect(f).toShortString();
            same = now.equals(last) ? same + 1 : 0;
            last = now;
        }
    }

    static String focusName() {
        AccessibilityNodeInfo f = focused();
        return f == null ? "нет фокуса" : str(f.getContentDescription()) + " " + str(f.getText());
    }

    static Target button(final String[] words) {
        return new Target() {
            public AccessibilityNodeInfo find() {
                return byLabel(words);
            }

            public boolean hit(AccessibilityNodeInfo f) {
                if (f == null) return false;
                String label = str(f.getContentDescription()) + " " + str(f.getText());
                for (String w : words) if (label.contains(w)) return true;
                return false;
            }
        };
    }

    // ---------------------------------------------------------------- диалоги SmartTube
    static final String DUMP = "/data/local/tmp/tvscreen.txt";

    /** Снимок экрана для отчёта. */
    static void dump(String stage, boolean append) {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(DUMP, append), "UTF-8");
            w.write("--- " + stage + "\n");
            for (AccessibilityNodeInfo n : nodes()) {
                String t = str(n.getText()), d = str(n.getContentDescription());
                if (t.length() == 0 && d.length() == 0 && !n.isFocused() && !n.isChecked()) continue;
                String c = String.valueOf(n.getClassName());
                w.write(c.substring(c.lastIndexOf('.') + 1) + " '" + t + "' '" + d + "' "
                        + rect(n).toShortString() + (n.isFocused() ? " FOCUS" : "") + (n.isChecked() ? " CHECKED" : "")
                        + (n.isVisibleToUser() ? "" : " hidden") + "\n");
            }
            w.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static final class Row {
        String name;
        boolean checked;
    }

    static AccessibilityNodeInfo focusableOf(AccessibilityNodeInfo n) {
        for (AccessibilityNodeInfo p = n; p != null; p = p.getParent()) if (p.isFocusable()) return p;
        return null;
    }

    static boolean checkedIn(AccessibilityNodeInfo n) {
        List<AccessibilityNodeInfo> sub = new ArrayList<AccessibilityNodeInfo>();
        walk(n, sub);
        for (AccessibilityNodeInfo c : sub) if (c.isChecked()) return true;
        return false;
    }

    /** Строки открытого списка: видимый текст внутри фокусируемого элемента. */
    static List<Row> rows() {
        List<Row> out = new ArrayList<Row>();
        for (AccessibilityNodeInfo n : nodes()) {
            String t = str(n.getText());
            if (t.length() == 0 || !n.isVisibleToUser()) continue;
            AccessibilityNodeInfo f = focusableOf(n);
            if (f == null || rect(f).height() > 250) continue;
            Row r = new Row();
            r.name = t;
            r.checked = checkedIn(f);
            out.add(r);
        }
        return out;
    }

    static boolean dialogShown() {
        return pkg().contains("smarttube") && byLabel(CC) == null && byLabel(SPEED) == null && !rows().isEmpty();
    }

    static boolean waitDialog(int ms) {
        long end = SystemClock.uptimeMillis() + ms;
        do {
            sleep(150);
            if (dialogShown()) return true;
        } while (SystemClock.uptimeMillis() < end);
        return false;
    }

    /** Долгое нажатие на кнопку, уже стоящую в фокусе. */
    static boolean openDialog() {
        AccessibilityNodeInfo f = focused();
        if (f != null && f.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) && waitDialog(1200)) return true;
        dump("после LONG_CLICK список не открылся", true);
        if (byLabel(CC) == null && byLabel(SPEED) == null) return false;
        key(KeyEvent.KEYCODE_DPAD_CENTER, true);
        boolean ok = waitDialog(1500);
        dump("после долгого OK, список " + (ok ? "открыт" : "не открылся"), true);
        return ok;
    }

    static void closeDialog() {
        sleep(200);
        if (dialogShown()) key(KeyEvent.KEYCODE_BACK, false);
    }

    static Target row(final String name) {
        return new Target() {
            public AccessibilityNodeInfo find() {
                for (AccessibilityNodeInfo n : nodes())
                    if (n.isVisibleToUser() && str(n.getText()).equals(name)) return n;
                return null;
            }

            public boolean hit(AccessibilityNodeInfo f) {
                if (f == null || rect(f).height() > 250) return false;
                List<AccessibilityNodeInfo> sub = new ArrayList<AccessibilityNodeInfo>();
                walk(f, sub);
                for (AccessibilityNodeInfo n : sub) if (str(n.getText()).equals(name)) return true;
                return false;
            }
        };
    }

    static boolean choose(String name) {
        if (!focusOn(row(name))) return false;
        key(KeyEvent.KEYCODE_DPAD_CENTER, false);
        return true;
    }

    static String names(List<Row> list) {
        StringBuilder b = new StringBuilder();
        for (Row r : list) b.append(r.name).append(r.checked ? "*" : "").append("; ");
        return b.toString();
    }

    static boolean isOff(String s) {
        return s.matches(".*(выкл|отключ|без субтитр|\\boff\\b|\\bnone\\b|disable|^нет$).*");
    }

    // ---------------------------------------------------------------- субтитры и скорость
    /** Видна ли панель плеера. */
    static boolean controlsVisible() {
        for (AccessibilityNodeInfo n : nodes()) {
            String id = String.valueOf(n.getViewIdResourceName());
            if ((id.endsWith("/playback_progress") || id.endsWith("/controls_dock")) && n.isVisibleToUser()) return true;
        }
        return false;
    }

    static boolean small(AccessibilityNodeInfo n) {
        Rect r = rect(n);
        return r.width() > 0 && r.width() <= 300 && r.height() > 0 && r.height() <= 220;
    }

    /** Кнопка субтитров: по подписи, иначе по точке CC_XY. */
    static AccessibilityNodeInfo ccButton(int x, int y) {
        List<AccessibilityNodeInfo> all = nodes();
        for (AccessibilityNodeInfo n : all) {
            if (!n.isVisibleToUser() || !small(n)) continue;
            String s = str(n.getContentDescription()) + " " + str(n.getText());
            if (s.contains("closed caption") || s.contains("субтитр") || s.contains("subtitle")) return n;
        }
        AccessibilityNodeInfo best = null;
        int area = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : all) {
            if (!n.isVisibleToUser() || !small(n) || !(n.isClickable() || n.isFocusable())) continue;
            Rect r = rect(n);
            if (!r.contains(x, y)) continue;
            if (r.width() * r.height() < area) {
                area = r.width() * r.height();
                best = n;
            }
        }
        return best;
    }

    /** Настоящее касание экрана: запасной способ, если фокус на кнопку не встаёт. */
    static void tap(int x, int y) {
        long down = SystemClock.uptimeMillis();
        int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP};
        for (int action : actions) {
            MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            ui.injectInputEvent(e, true);
            e.recycle();
            sleep(60);
        }
    }

    static String shell(String command) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
            return p.waitFor() == 0 ? "" : " (код " + p.exitValue() + ")";
        } catch (Exception e) {
            return " (" + e + ")";
        }
    }

    /** Показать панель, если она скрыта, и дождаться кнопки субтитров. */
    static AccessibilityNodeInfo ccShow(int x, int y) {
        if (byLabel(CC) == null) {
            if (!controlsVisible()) key(KeyEvent.KEYCODE_DPAD_CENTER, false);
            waitLabel(2500, CC);
        }
        settle();
        sleep(300);
        AccessibilityNodeInfo b = byLabel(CC);
        return b != null ? b : ccButton(x, y);
    }


    /** Аргумент: «номер x y». Варианты 1–5; шестой выполняется в tv.sh без агента. */
    static String captions(String arg) {
        String[] a = arg.split(" +");
        int v = Integer.parseInt(a[0]);
        int x = a.length > 2 ? Integer.parseInt(a[1]) : -1;
        int y = a.length > 2 ? Integer.parseInt(a[2]) : -1;
        AccessibilityNodeInfo b = ccShow(x, y);
        if (b == null && (x < 0 || v == 1 || v == 2 || v == 5)) return "ERR кнопка субтитров не найдена";
        Rect r = new Rect(x, y, x, y);
        if (b != null) r = rect(b);
        if (v == 1) {
            for (AccessibilityNodeInfo p = b; p != null && small(p); p = p.getParent())
                if (p.isClickable())
                    return p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            ? "OK клик службой" : "ERR клик службой отклонён";
            return "ERR кнопка не кликабельна";
        }
        if (v == 2) {
            if (byLabel(CC) == null || !focusOn(button(CC)))
                return "ERR фокус не встал на кнопку (фокус: " + focusName() + ")";
            key(KeyEvent.KEYCODE_DPAD_CENTER, false);
            return "OK стрелки и OK";
        }
        if (v == 3) {
            tap(r.centerX(), r.centerY());
            return "OK касание агентом " + r.centerX() + " " + r.centerY();
        }
        if (v == 4) {
            String e = shell("input tap " + r.centerX() + " " + r.centerY());
            return "OK input tap " + r.centerX() + " " + r.centerY() + e;
        }
        if (v == 5) {
            AccessibilityNodeInfo f = focusableOf(b);
            if (f == null) return "ERR кнопка не принимает фокус";
            f.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            sleep(250);
            if (!f.refresh() || !f.isFocused()) return "ERR фокус не поставлен (фокус: " + focusName() + ")";
            return "OK фокус и input keyevent 23" + shell("input keyevent 23");
        }
        return "ERR нет варианта " + v;
    }

    static float rate(String t) {
        t = t.replace(',', '.');
        if (t.equals("normal") || t.startsWith("обычн") || t.startsWith("нормальн")) return 1f;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([0-9](\\.[0-9]+)?)\\s*([xх×].*|\\(.*)?$").matcher(t);
        return m.matches() ? Float.parseFloat(m.group(1)) : -1;
    }

    // ---- списки скоростей SmartTube, в сотых долях
    static int[] speeds(String name) {
        if (name.equals("short"))
            return new int[]{25, 50, 75, 100, 125, 150, 175, 200, 225, 250, 275, 300, 325, 350, 375, 400};
        if (name.equals("extra")) {
            int[] all = new int[80];
            for (int i = 0; i < 80; i++) all[i] = (i + 1) * 5;
            return all;
        }
        return new int[]{25, 50, 75, 80, 85, 90, 95, 100, 105, 110, 115, 120, 125, 130, 135, 140, 145, 150, 160,
                175, 180, 200, 225, 250, 275, 300, 325, 350, 375, 400};
    }

    static int nearest(int[] list, int want) {
        int best = list[0];
        for (int v : list) if (Math.abs(v - want) <= Math.abs(best - want)) best = v;
        return best;
    }

    /** Где окажется скорость после n нажатий (n < 0 — вниз). */
    static int after(int[] list, int from, int n) {
        int v = from;
        for (int k = 0; k < n; k++)
            for (int x : list) if (x > v) { v = x; break; }
        for (int k = 0; k < -n; k++)
            for (int i = list.length - 1; i >= 0; i--) if (list[i] < v) { v = list[i]; break; }
        return v;
    }

    /** Сколько нажатий от from до значения goal из списка. */
    static int presses(int[] list, int from, int goal) {
        int n = 0;
        for (int x : list) {
            if (goal > from && x > from && x <= goal) n++;
            if (goal < from && x < from && x >= goal) n--;
        }
        return n;
    }

    /** Текущая скорость из медиасессии SmartTube, в сотых; -1 — не читается. */
    static int current() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"dumpsys", "media_session"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            java.util.regex.Pattern pat = java.util.regex.Pattern.compile("speed=([0-9.]+)");
            boolean tube = false;
            int found = -1;
            String line;
            while ((line = r.readLine()) != null) {
                if (line.contains("package=")) tube = line.contains("smarttube");
                java.util.regex.Matcher m = pat.matcher(line);
                if (tube && found < 0 && m.find()) found = Math.round(Float.parseFloat(m.group(1)) * 100);
            }
            r.close();
            return found;
        } catch (IOException e) {
            return -1;
        }
    }

    static String text(int v) {
        return String.format(Locale.US, "%d.%02d", v / 100, v % 100);
    }

    /** Аргумент: «цель список клавиша_вверх клавиша_вниз». Все нажатия идут одной очередью. */
    static String speed(String[] a) {
        if (!pkg().contains("smarttube")) return "ERR откройте видео в SmartTube";
        int want = Integer.parseInt(a[0]);
        String name = a[1];
        int up = Integer.parseInt(a[2]), down = Integer.parseInt(a[3]);
        // при открытой панели стрелки двигают фокус, а не скорость
        if (dialogShown() || controlsVisible()) {
            key(KeyEvent.KEYCODE_BACK, false);
            sleep(350);
        }
        int cur = current();
        if (cur <= 0) return "ERR скорость не читается (видео играет?)";
        for (int round = 0; round < 4; round++) {
            int[] list = speeds(name);
            int goal = nearest(list, want);
            int n = presses(list, cur, goal);
            if (n == 0) return "OK " + text(cur) + " " + name;
            for (int i = 0; i < Math.abs(n); i++) {
                key(n > 0 ? up : down, false);
                sleep(30);
            }
            int expect = after(list, cur, n);
            int got = current();
            long end = SystemClock.uptimeMillis() + 1200;
            while (got != expect && SystemClock.uptimeMillis() < end) {
                sleep(150);
                got = current();
            }
            if (got == cur) { // эта пара клавиш не действует: пробуем Page Up/Down
                up = KeyEvent.KEYCODE_PAGE_UP;
                down = KeyEvent.KEYCODE_PAGE_DOWN;
            } else if (got != expect) { // в SmartTube выбран другой список: определяем какой
                for (String other : new String[]{"long", "short", "extra"}) {
                    if (after(speeds(other), cur, n) == got) {
                        name = other;
                        break;
                    }
                }
            }
            if (got > 0) cur = got;
        }
        if (cur == nearest(speeds(name), want)) return "OK " + text(cur) + " " + name;
        return "ERR скорость не установилась, сейчас " + text(cur);
    }

    // ---------------------------------------------------------------- выбор языка в открытом списке
    static void page(int code) {
        for (int i = 0; i < 5 && dialogShown(); i++) {
            key(code, false);
            sleep(50);
        }
        sleep(150);
    }

    static boolean langMatch(String name, String lang) {
        if (lang.equals("off")) return isOff(name);
        if (isOff(name)) return false;
        if (lang.equals("ru")) return name.contains("рус") || name.contains("russian");
        if (lang.equals("en")) return name.contains("english") || name.contains("англ");
        return name.contains(lang);
    }

    /** Просмотреть список сверху вниз и выбрать строку нужного языка. */
    static String seek(String lang, boolean allowAuto) {
        String last = "";
        for (int i = 0; i < 40; i++) {
            String seen = names(rows());
            if (seen.equals(last)) break;
            last = seen;
            page(KeyEvent.KEYCODE_DPAD_UP);
        }
        last = "";
        for (int i = 0; i < 40; i++) {
            List<Row> list = rows();
            for (Row r : list) {
                boolean auto = r.name.contains("auto") || r.name.contains("авто");
                if (langMatch(r.name, lang) && (allowAuto || !auto)) return choose(r.name) ? r.name : null;
            }
            String seen = names(list);
            if (seen.equals(last)) break;
            last = seen;
            page(KeyEvent.KEYCODE_DPAD_DOWN);
        }
        return null;
    }

    /** a[0] = toggle | on | off | en | ru ..., далее языки по умолчанию по порядку. */
    static String sub(String[] a) {
        if (!waitDialog(2000)) return "ERR список субтитров не открылся (проверьте CC_XY в tv.conf)";
        dump("список субтитров", false);
        String mode = a[0];
        List<String> langs = new ArrayList<String>();
        if (mode.equals("off")) {
            langs.add("off");
        } else if (mode.equals("on") || mode.equals("toggle")) {
            boolean active = false;
            for (Row r : rows()) if (r.checked && !isOff(r.name)) active = true;
            if (mode.equals("toggle") && active) langs.add("off");
            else for (int i = 1; i < a.length; i++) langs.add(a[i]);
        } else {
            langs.add(mode);
        }
        for (String lang : langs) {
            String got = seek(lang, false);
            if (got == null) got = seek(lang, true);
            if (got != null) {
                closeDialog();
                return "OK субтитры: " + got;
            }
        }
        String shown = names(rows());
        closeDialog();
        return "ERR нужных субтитров нет: " + langs + ". Видно в списке: " + shown;
    }

    // ---------------------------------------------------------------- Pult: сетка каналов
    static final class Grid {
        final Map<Integer, Rect> numbers = new TreeMap<Integer, Rect>();
        final Map<Integer, AccessibilityNodeInfo> labels = new HashMap<Integer, AccessibilityNodeInfo>();
        final List<AccessibilityNodeInfo> all = nodes();
        int focused = -1;
        int cols = 4;

        Grid() {
            Rect focus = null;
            for (AccessibilityNodeInfo n : all) {
                String t = str(n.getText());
                if (t.matches("[0-9]{1,4}")) {
                    // номер стоит в левом верхнем углу карточки, названия-числа — по центру
                    Rect r = rect(n);
                    Integer k = Integer.valueOf(t);
                    Rect old = numbers.get(k);
                    if (old == null || r.left < old.left) {
                        numbers.put(k, r);
                        labels.put(k, n);
                    }
                }
                if (n.isFocused()) focus = rect(n);
            }
            Map<Integer, Integer> rows = new HashMap<Integer, Integer>();
            for (Rect r : numbers.values()) {
                Integer c = rows.get(r.top);
                rows.put(r.top, c == null ? 1 : c + 1);
            }
            int m = 0;
            for (int c : rows.values()) m = Math.max(m, c);
            if (m >= 2) cols = m;
            if (focus != null && focus.height() < 500 && focus.width() < 700) {
                int best = Integer.MAX_VALUE;
                for (Map.Entry<Integer, Rect> e : numbers.entrySet()) {
                    Rect r = e.getValue();
                    if (!focus.contains(r.centerX(), r.centerY())) continue;
                    int d = (r.top - focus.top) + (r.left - focus.left);
                    if (d < best) {
                        best = d;
                        focused = e.getKey();
                    }
                }
            }
        }
    }

    static Grid waitGrid(int ms) {
        long end = SystemClock.uptimeMillis() + ms;
        Grid g = new Grid();
        while (g.numbers.size() < 2 && SystemClock.uptimeMillis() < end) {
            sleep(50);
            g = new Grid();
        }
        return g;
    }

    /** Открыть сетку (в Pult это двойное «назад»). */
    static Grid grid() {
        if (!pkg().equals(PULT)) return null;
        // сразу после подключения дерево экрана бывает неполным: сначала ждём сетку,
        // иначе «назад» закрывает уже открытое избранное
        Grid g = waitGrid(200);
        if (g.numbers.size() < 2) {
            key(KeyEvent.KEYCODE_BACK, false);
            sleep(80);
            key(KeyEvent.KEYCODE_BACK, false);
            g = waitGrid(2000);
        }
        return pkg().equals(PULT) ? g : null;
    }

    /** Если фокуса в сетке нет, ввести его. */
    static Grid focusGrid(Grid g) {
        for (int i = 0; i < 3 && g.focused < 0 && g.numbers.size() >= 2; i++) {
            key(KeyEvent.KEYCODE_DPAD_DOWN, false);
            sleep(150);
            g = new Grid();
        }
        // фокус на вкладке или боковом меню: ставим прямо на первую видимую карточку
        if (g.focused < 0) {
            for (Integer number : new TreeSet<Integer>(g.numbers.keySet())) {
                if (jump(g, number)) return new Grid();
            }
        }
        return g;
    }

    /** Закрыть открытую сетку, чтобы «следующий/предыдущий» переключали канал, а не курсор. */
    static String closeGrid() {
        if (!pkg().equals(PULT)) return "OK";
        Grid g = waitGrid(400);
        if (g.numbers.size() >= 2 && g.focused > 0) {
            key(KeyEvent.KEYCODE_BACK, false);
            sleep(400);
        }
        return "OK";
    }

    static void press(int code, int times) {
        for (int i = 0; i < times; i++) {
            key(code, false);
            sleep(50);
        }
    }

    /** Фокус на видимую карточку без перемещения курсора. */
    static boolean jump(Grid g, int want) {
        AccessibilityNodeInfo n = g.labels.get(want);
        if (n == null || !n.isVisibleToUser()) return false;
        AccessibilityNodeInfo f = focusableOf(n);
        if (f == null || rect(f).height() >= 500 || rect(f).width() >= 700) return false;
        if (!f.isFocused()) f.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        sleep(30);
        return new Grid().focused == want;
    }

    static String channel(int want) {
        Grid g = grid();
        if (g == null) return "ERR Pult не на экране";
        if (g.numbers.size() < 2) return "ERR не вижу сетку каналов Pult";
        for (int attempt = 0; attempt < 5; attempt++) {
            if (jump(g, want) || g.focused == want) {
                key(KeyEvent.KEYCODE_DPAD_CENTER, false);
                return "OK канал " + want;
            }
            g = focusGrid(new Grid());
            if (g.focused < 0) return "ERR не вижу сетку каналов Pult";
            int rows = (want - 1) / g.cols - (g.focused - 1) / g.cols;
            int cols = (want - 1) % g.cols - (g.focused - 1) % g.cols;
            // сначала влево, чтобы неполный последний ряд не мешал
            if (cols < 0) press(KeyEvent.KEYCODE_DPAD_LEFT, -cols);
            press(rows > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP, Math.abs(rows));
            if (cols > 0) press(KeyEvent.KEYCODE_DPAD_RIGHT, cols);
            // не фиксированная пауза, а ожидание фокуса на нужной карточке
            long end = SystemClock.uptimeMillis() + 300;
            do {
                sleep(30);
                g = new Grid();
            } while (g.focused != want && SystemClock.uptimeMillis() < end);
        }
        return "ERR канала " + want + " нет в списке";
    }

    /** Названия видимых карточек: номер -> название. */
    static void collect(Grid g, Map<Integer, String> out) {
        for (Map.Entry<Integer, Rect> e : g.numbers.entrySet()) {
            Rect m = e.getValue();
            String name = null;
            int best = Integer.MAX_VALUE;
            for (AccessibilityNodeInfo n : g.all) {
                String t = str(n.getText());
                if (t.length() == 0) continue;
                Rect r = rect(n);
                int dx = r.centerX() - m.left, dy = r.top - m.top;
                if (dx >= 0 && dx < 290 && dy > 30 && dy < 150 && dy < best) {
                    best = dy;
                    name = t;
                }
            }
            if (name != null) out.put(e.getKey(), name.replaceAll("[\"$`\\\\;=\\[\\]\r\n]", " ").trim());
        }
    }

    /** Один проход по всей сетке: список всех каналов с номерами. */
    static String scan() {
        Grid g = grid();
        if (g == null) return "ERR Pult не на экране";
        g = focusGrid(g);
        if (g.focused < 0) return "ERR не вижу сетку каналов Pult";
        for (int i = 0; i < 200 && g.focused > g.cols; i++) {
            int last = g.focused;
            key(KeyEvent.KEYCODE_DPAD_UP, false);
            sleep(90);
            g = focusGrid(new Grid());
            if (g.focused < 0 || g.focused >= last) break;
        }
        Map<Integer, String> out = new TreeMap<Integer, String>();
        collect(g, out);
        int same = 0;
        for (int i = 0; i < 300 && same < 2 && g.focused > 0; i++) {
            int last = g.focused;
            key(KeyEvent.KEYCODE_DPAD_DOWN, false);
            sleep(180);
            g = new Grid();
            collect(g, out);
            same = g.focused <= last ? same + 1 : 0;
        }
        if (out.isEmpty()) return "ERR список каналов пуст";
        StringBuilder b = new StringBuilder("OK ");
        for (Map.Entry<Integer, String> e : out.entrySet())
            b.append(e.getKey()).append('=').append(e.getValue()).append(';');
        return b.toString();
    }
}
