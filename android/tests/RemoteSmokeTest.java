// SPDX-License-Identifier: GPL-3.0-only
import io.github.xelorr.apitorwasd.core.*;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Сценарий пульта целиком в режиме симуляции (без Android и Bluetooth):
 * подключение, удержание, свет, программа, сохранение/загрузка, реверс,
 * пауза с продолжением, макрос и выход. Проверяет лог и кадры робота.
 */
public final class RemoteSmokeTest {
    static final List<String> log = new ArrayList<String>();
    static volatile boolean quit;
    static int failures;

    static synchronized void add(String line) {
        log.add(line);
    }

    static synchronized int size() {
        return log.size();
    }

    static synchronized boolean seen(int from, String needle) {
        for (int i = from; i < log.size(); i++) if (log.get(i).contains(needle)) return true;
        return false;
    }

    static void waitFor(int from, String needle, double seconds) throws Exception {
        long end = System.nanoTime() + (long) (seconds * 1e9);
        while (System.nanoTime() < end) {
            if (seen(from, needle)) return;
            Thread.sleep(10);
        }
        failures++;
        System.out.println("FAIL: no «" + needle + "» within " + seconds + " s; log since:");
        synchronized (RemoteSmokeTest.class) {
            for (int i = Math.max(from, log.size() - 25); i < log.size(); i++) System.out.println("   " + log.get(i));
        }
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("apitor-smoke").toFile();
        File programs = new File(tmp, "programs");
        Settings s = new Settings();
        s.simulate = true;
        s.lang = "ru";
        s.journal = true;
        s.stepTime = 0.1;
        s.turnTime = 0.1;
        s.pauseTime = 0.1;
        s.blinkTime = 0.05;
        Remote r = new Remote(s, null, programs, tmp, new Remote.Listener() {
            @Override public void log(String tag, String text) {
                add(tag == null ? text : "[" + tag + "] " + text);
            }

            @Override public void changed() {
            }

            @Override public void openEditor(String text) {
                add("<editor> " + text.replace("\n", "⏎"));
            }

            @Override public void quit() {
                quit = true;
            }
        });
        r.start();
        int m = size();
        r.keyState("fwd", true);
        r.keyState("fwd", false);
        waitFor(m, "нет подключения — нажмите q", 2);

        m = size();
        r.key("q");
        waitFor(m, "[ok] подключено: Robot R (SIM)", 2);

        // удержание (key-state): нажали — едем, отпустили — стоп
        m = size();
        r.keyState("fwd", true);
        waitFor(m, "[motor] вперёд — скорость 6", 2);
        waitFor(m, "55aa03060106", 2);           // Robot R: M1 вперёд = D1
        r.keyState("fwd", false);
        waitFor(m, "[motor] стоп (клавиша отпущена)", 2);
        waitFor(m, "55aa03100000", 2);

        // Shift-буст и русская раскладка (ц = w, ъ = ])
        m = size();
        r.keyState("boost", true);
        waitFor(m, "буст: скорость 12", 2);
        r.keyState("boost", false);
        waitFor(m, "скорость как была: 6", 2);
        m = size();
        r.key("ъ");
        waitFor(m, "[speed] скорость 7", 2);
        r.key("[");

        // свет: 8 — белый (протокол 10 = 0x0a)
        m = size();
        r.key("3");
        waitFor(m, "подсветка: жёлтый", 2);
        waitFor(m, "55aa04040300", 2);
        r.key("8");
        waitFor(m, "55aa04040a00", 2);

        // программа: p, w w, d, c c c (жёлтый), Enter
        m = size();
        r.key("p");
        waitFor(m, "[hint] w/a/s/d — шаги", 2);
        for (String k : new String[]{"w", "w", "d", "c", "c", "c"}) r.key(k);
        r.key("enter");
        waitFor(m, "[run] старт: 3 шага · скор. 6", 2);
        waitFor(m, "[run] готово: 3 шага", 5);

        // сохранить (f, Enter) и загрузить (g, 1, Enter)
        m = size();
        r.key("f");
        Thread.sleep(100);
        for (char c : "мой".toCharArray()) r.key(String.valueOf(c));
        r.key("enter");
        waitFor(m, "[save] сохранено:", 2);
        if (!new File(programs, "мой.txt").isFile()) {
            failures++;
            System.out.println("FAIL: мой.txt not written");
        }
        m = size();
        r.key("x");
        waitFor(m, "программа очищена", 2);
        r.key("g");
        waitFor(m, "1) мой.txt — 3 шага", 2);
        r.key("1");
        r.key("enter");
        waitFor(m, "[load] загружено: мой.txt (3 шага · скор. 6)", 2);

        // реверс задним ходом без пауз (R)
        m = size();
        r.key("R");
        waitFor(m, "реверс задним ходом · без пауз", 2);
        waitFor(m, "[run] готово:", 5);

        // повтор и пауза посреди прогона, затем Enter — продолжение с места
        m = size();
        r.key("p");
        r.key("*");
        r.key("*");
        r.key("enter");
        waitFor(m, "повтор 3", 2);
        Thread.sleep(150);
        r.key(" ");
        waitFor(m, "[run] пауза", 2);
        r.key("enter");
        waitFor(m, "продолжение с места", 3);
        waitFor(m, "[run] готово:", 6);

        // пауза и r — обратно по проеханному
        m = size();
        r.key("p");
        r.key("enter");
        waitFor(m, "▶ ↑2", 2);
        Thread.sleep(120);
        r.key(" ");
        waitFor(m, "[run] пауза", 2);
        r.key("r");
        waitFor(m, "реверс проеханной части (задним ходом)", 3);
        waitFor(m, "[run] готово:", 6);

        // макрос: m, едем, свет, стоп записи n
        m = size();
        r.key("m");
        waitFor(m, "запись макроса:", 2);
        r.keyState("left", true);
        Thread.sleep(300);
        r.keyState("left", false);
        Thread.sleep(200);
        r.key("5");
        r.key("n");
        waitFor(m, "[rec] макрос записан:", 2);
        waitFor(m, "←0.3", 2);

        // e — текстовый редактор, ответ парсится как файл
        m = size();
        r.key("e");
        waitFor(m, "<editor>", 2);
        r.externalEditorDone("скорость 9\nвперёд 2\nвлево 1.5с\n");
        waitFor(m, "обновлено из редактора (2 шага)", 2);
        m = size();
        r.key("e");
        r.externalEditorDone("вперёд 200\n");
        waitFor(m, "допустимо 1..99", 2);
        waitFor(m, "программа не изменена", 2);

        // разовая программа исчезает после прогона
        m = size();
        r.key("o");
        r.key("s");
        r.key("enter");
        waitFor(m, "· разово", 2);
        waitFor(m, "разовая программа больше не в памяти", 4);

        // Ctrl+C — стоп и отключение
        m = size();
        r.key("\u0003");
        waitFor(m, "робот остановлен и отключён", 4);
        long end = System.nanoTime() + 2_000_000_000L;
        while (!quit && System.nanoTime() < end) Thread.sleep(10);
        if (!quit) {
            failures++;
            System.out.println("FAIL: quit() not called");
        }
        File journal = new File(tmp, "runs.log");
        if (!journal.isFile() || Remote.readText(journal).split("\n").length < 5) {
            failures++;
            System.out.println("FAIL: journal not written");
        }
        System.out.println("remote smoke: " + (failures == 0 ? "ok" : failures + " failure(s)") + " (" + size() + " log lines)");
        if (failures > 0) System.exit(1);
    }
}
