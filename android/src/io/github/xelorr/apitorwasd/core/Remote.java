// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static io.github.xelorr.apitorwasd.core.Tr.stepsWord;
import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Пульт: подключение, движение, свет, режимы и обработка клавиш — порт класса
 * Remote из apitor_remote.py. Платформенно-независимый: Android даёт ему
 * клавиши (символы + реальное нажатие/отпускание), Bluetooth и папку файлов.
 *
 * Потоки повторяют asyncio-модель оригинала: все клавиши и события идут
 * в одну очередь и обрабатываются по одному «главным циклом»; прогон
 * программы, подключение и ожидание остановки прогона — отдельные потоки.
 * Состояние меняется только под монитором this.
 */
public final class Remote {
    public static final double CONNECT_TIMEOUT = 8.0;
    public static final double SEND_DEBOUNCE = 0.06;
    /** key-state: минимальная длительность движения, чтобы мгновенный тап не терялся. */
    public static final double MIN_PULSE = 0.15;
    private double pressedAt;
    private int pressSeq;
    public static final double RUN_TICK = 0.02;
    public static final String DRAFT_FILE = "_draft.txt";

    /** Куда пульт пишет лог и о чём сообщает интерфейсу. Вызывается из любых потоков. */
    public interface Listener {
        void log(String tag, String text);

        /** Состояние поменялось — перерисовать. */
        void changed();

        /** e/E: открыть текст программы во «внешнем» редакторе; ответ — externalEditorDone. */
        void openEditor(String text);

        /** Ctrl+C: пульт остановил и отключил робота — закрыть приложение. */
        void quit();
    }

    // ---------------------------------------------------------------- клавиши
    /** Символ -> действие (как KEYMAP; стрелки — «up»/«down»/«left»/«right»). */
    public static final Map<String, String> KEYMAP = new HashMap<String, String>();
    /** Кириллица (и {}) -> та же физическая клавиша QWERTY (как _LAYOUT). */
    public static final Map<String, String> LAYOUT = new HashMap<String, String>();

    static {
        String[] km = {
                "q", "connect", "Q", "disconnect",
                "w", "fwd", "s", "back", "a", "left", "d", "right",
                "up", "fwd", "down", "back", "left", "left", "right", "right",
                " ", "stop", "esc", "stop", "enter", "run",
                "]", "speed_up", "=", "speed_up", "+", "speed_up",
                "[", "speed_down", "-", "speed_down", "_", "speed_down",
                "0", "lights_off", "b", "blink_led", "B", "blink_led",
                "v", "m3_fwd", "V", "m3_rev", "e", "edit_external", "E", "edit_external",
                "p", "prog", "P", "prog", "o", "once_prog", "O", "once_prog",
                "m", "record_macro", "M", "record_macro",
                "r", "rev_back", "R", "rev_back_np", "t", "rev_front", "T", "rev_front_np",
                "f", "save_prog", "F", "save_prog", "g", "load_prog", "G", "load_prog",
                "x", "clear_prog", "X", "clear_prog", "y", "test", "Y", "test",
                "i", "identify", "h", "help", "?", "help",
                "j", "hold", "J", "hold", "k", "latch", "K", "latch",
                "\u0003", "quit",
        };
        for (int i = 0; i < km.length; i += 2) KEYMAP.put(km[i], km[i + 1]);
        for (int c = 1; c <= 8; c++) KEYMAP.put(String.valueOf(c), "color:" + c);
        String lay = "йqцwуeфaыsвdеtрhдlлkоjшiкrаfпgсcиbчxзpьmнyтnщoх[ъ]ї]"
                + "ЙQЦWУEФAЫSВDЕTРHДLЛKОJШIКRАFПGСCИBЧXЗPЬMНYТNЩOХ[Ъ]Ї]{[}]";
        for (int i = 0; i < lay.length(); i += 2) {
            LAYOUT.put(String.valueOf(lay.charAt(i)), String.valueOf(lay.charAt(i + 1)));
        }
    }

    public static String toLatinLayout(String ch) {
        String v = LAYOUT.get(ch);
        return v == null ? ch : v;
    }

    // ---------------------------------------------------------------- состояние
    private final Settings cfg;
    private final Protocol.Profile profile;
    private final Robot.Transport transport;
    private final Listener out;
    public final File programDir;
    private final File journalFile;
    private final File cacheFile;

    private final String product;
    private int speed;
    private final double holdTimeout;
    private boolean latched;
    private final boolean sim, useCache, verbose, noKeyState;
    private final double scanTimeout;
    private final String cliAddress;
    private final double stepTime, turnTime, pauseTime, blinkTime;
    private final int maxSteps;
    private final boolean autosave, journal;

    private volatile Robot robot;
    private String move = "stop";
    private Integer m3Dir;
    private double lastInput;
    private boolean lowPowerWarned;
    private boolean lowPower;
    private boolean keyState;
    private final List<String> heldMoves = new ArrayList<String>();
    private Integer boostSpeed;
    private int boostHeld;

    private String mode = "remote";          // remote | editor | once | run
    private Prompt prompt;
    private int ledColor = Protocol.WHITE;
    private String programName;
    private boolean draftLoaded;
    public final ProgramEditor editor;
    public final ProgramEditor onceEditor;
    private final MacroRecorder macro = new MacroRecorder();
    private boolean recording;
    private int recShown;
    private boolean externalEditor;

    private Thread runThread;
    private RunPlan runPlan;
    private ProgramEditor runEditor;
    private String runSource = "editor";
    private volatile boolean partialPending;
    private volatile boolean runPaused;
    private volatile String runAbort;         // remote | editor | partial | resume
    private volatile int runStep;
    private volatile int runTotal;
    private volatile double runPlanned;
    private volatile int runRep = 1;
    private final List<Step> runDone = new ArrayList<Step>();
    private volatile Step runCurrent;
    private volatile double runProgress;
    private volatile int runLed = Protocol.WHITE;
    private volatile double runStarted;

    private Thread connectThread;
    private volatile boolean connectCancelled;
    private boolean sendScheduled;

    private final LinkedBlockingDeque<Object> queue = new LinkedBlockingDeque<Object>();
    private final ScheduledExecutorService timers = new ScheduledThreadPoolExecutor(1);
    private Thread loopThread;
    private volatile boolean closed;

    /** Ввод имени файла / выбор из списка / подтверждение. */
    public static final class Prompt {
        public String kind;        // save | confirm | load
        public String text = "";
        public String def;
        public String title;
        public String name;
        public List<File> files;
        public String target = "editor";
    }

    private static final class KeyItem {
        final String key;

        KeyItem(String key) {
            this.key = key;
        }
    }

    private static final class RunAbort extends RuntimeException {
        RunAbort() {
            super("run aborted");
        }
    }

    public Remote(Settings settings, Robot.Transport transport, File programDir, File configDir,
                  Listener listener) {
        this.cfg = settings.copy();
        Tr.lang = "en".equals(cfg.lang) ? "en" : "ru";
        this.profile = Protocol.profile(cfg.product).withOverrides(cfg.leftMotor, cfg.rightMotor,
                cfg.flipLeft, cfg.flipRight);
        this.transport = transport;
        this.out = listener;
        this.programDir = programDir;
        this.journalFile = new File(configDir, "runs.log");
        this.cacheFile = new File(configDir, "addresses.txt");
        this.product = profile.product;
        this.speed = Tr.clamp(cfg.speed, Program.SPEED_MIN, Program.SPEED_MAX);
        this.holdTimeout = Math.max(0.1, cfg.holdTimeout);
        this.latched = cfg.cruise;
        this.sim = cfg.simulate;
        this.useCache = cfg.useCache;
        this.scanTimeout = Math.max(2.0, cfg.scanTimeout);
        String addr = cfg.address == null ? "" : cfg.address.trim();
        this.cliAddress = addr.isEmpty() ? null : addr.toUpperCase(Locale.ROOT);
        this.verbose = cfg.verbose;
        this.noKeyState = !cfg.keyState;
        this.stepTime = Math.max(0.05, cfg.stepTime);
        this.turnTime = Math.max(0.05, cfg.turnTime);
        this.pauseTime = Math.max(0.05, cfg.pauseTime);
        this.blinkTime = Math.max(0.05, cfg.blinkTime);
        this.maxSteps = Math.max(0, cfg.maxSteps);
        this.autosave = cfg.autosave;
        this.journal = cfg.journal;
        this.editor = new ProgramEditor(stepTime, turnTime, pauseTime, blinkTime, maxSteps, speed);
        this.onceEditor = new ProgramEditor(stepTime, turnTime, pauseTime, blinkTime, maxSteps, speed);
        this.runEditor = editor;
    }

    public Protocol.Profile profile() {
        return profile;
    }

    // ================================================================ вход (любой поток)
    /** Нажатие клавиши-символа: «w», «Q», «enter», «s-enter», «esc», «backspace», «up»… */
    public void key(String token) {
        if (token == null || closed) return;
        queue.offer(new KeyItem(token));
    }

    /** Реальное нажатие/отпускание (key-state): fwd/back/left/right или boost (Shift). */
    public void keyState(final String action, final boolean pressed) {
        post(new Runnable() {
            @Override public void run() {
                onKeyState(action, pressed);
            }
        });
    }

    /** Ответ «внешнего» редактора: новый текст или null — закрыт без сохранения. */
    public void externalEditorDone(final String text) {
        post(new Runnable() {
            @Override public void run() {
                finishExternalEdit(text);
            }
        });
    }

    /** Отдать имя файла / номер из интерфейса (кнопки вместо клавиатуры). */
    public void promptSubmit(final String text) {
        post(new Runnable() {
            @Override public void run() {
                if (prompt == null) return;
                if ("confirm".equals(prompt.kind)) {
                    handlePromptKey(text);
                    return;
                }
                prompt.text = text;
                handlePromptKey("enter");
            }
        });
    }

    /** Подхватить файл программы при старте (как --program). */
    public void loadAtStart(final File file) {
        post(new Runnable() {
            @Override public void run() {
                loadProgramFile(file, true, "editor");
            }
        });
    }

    public void post(Runnable task) {
        if (!closed) queue.offer(task);
    }

    /** Запуск главного цикла (как Remote.run в Python). */
    public synchronized void start() {
        if (loopThread != null) return;
        loopThread = new Thread(new Runnable() {
            @Override public void run() {
                loop();
            }
        }, "apitor-remote");
        loopThread.setDaemon(true);
        loopThread.start();
        timers.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                post(new Quiet() {
                    @Override public void run() {
                        watchdog();
                    }
                });
            }
        }, 50, 50, TimeUnit.MILLISECONDS);
    }

    /** Закрытие без Ctrl+C (приложение уничтожено): стоп, черновик, отключение. */
    public void shutdown() {
        key("\u0003");
    }

    // ================================================================ главный цикл
    private void loop() {
        synchronized (this) {
            enableKeyState();
            printBanner();
            if (keyState) {
                say("hint", tr("key-state (android): нажатие и отпускание клавиш приходят от Android — "
                                + "робот встаёт в момент отпускания",
                        "key-state (android): key presses and releases come from Android — "
                                + "the robot stops the moment a key is released"));
            }
            if (journal) {
                say("log", tr("журнал включён: " + journalFile, "journal is on: " + journalFile));
            }
            changed();
        }
        while (true) {
            Object item;
            try {
                item = queue.take();
            } catch (InterruptedException e) {
                break;
            }
            boolean go = true;
            synchronized (this) {
                try {
                    if (item instanceof KeyItem) {
                        go = handleKey(((KeyItem) item).key);
                    } else {
                        ((Runnable) item).run();
                    }
                } catch (RuntimeException exc) {
                    dbg("ошибка обработки: " + exc);
                }
                if (!(item instanceof Quiet)) changed();
            }
            if (!go) break;
        }
        finish();
    }

    private void finish() {
        Thread worker;
        synchronized (this) {
            worker = runThread;
            if (worker != null && worker.isAlive() && runAbort == null) runAbort = "remote";
        }
        if (worker != null) {
            try {
                worker.join(3000);
            } catch (InterruptedException ignored) {
            }
        }
        boolean wasConnected;
        synchronized (this) {
            autosaveDraft();
            if (connectThread != null && connectThread.isAlive()) {
                connectCancelled = true;
                connectThread.interrupt();
            }
            wasConnected = isConnected();
            cleanup();
            say("ok", wasConnected ? tr("робот остановлен и отключён", "the robot is stopped and disconnected")
                    : tr("выход", "exiting"));
            closed = true;
            changed();
        }
        timers.shutdownNow();
        out.quit();
    }

    private void cleanup() {
        Robot r = robot;
        if (r != null) {
            try {
                r.send(Protocol.stopAll());
            } catch (Exception ignored) {
            }
            r.disconnect();
            robot = null;
        }
    }

    /** Выбросить нажатия, сделанные во время долгой операции (но не выход). */
    private void drainKeys() {
        boolean quitSeen = false;
        for (Iterator<Object> it = queue.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (item instanceof KeyItem) {
                String k = ((KeyItem) item).key;
                if ("quit".equals(k) || "\u0003".equals(k)) quitSeen = true;
                it.remove();
            }
        }
        if (quitSeen) queue.offer(new KeyItem("\u0003"));
    }

    // ================================================================ вывод
    private void say(String tag, String message) {
        out.log(tag, message);
    }

    private void dbg(String message) {
        if (verbose) out.log("dbg", message);
    }

    private volatile Status lastStatus;

    /** Снять снимок состояния (под монитором) и попросить интерфейс перерисоваться. */
    private synchronized void changed() {
        lastStatus = buildStatus();
        out.changed();
    }

    /** Последний снимок состояния — без блокировок, можно звать из UI-потока. */
    public Status snapshot() {
        Status s = lastStatus;
        if (s == null) {
            s = new Status();
            s.robotName = profile.name;
            s.product = profile.product;
            s.mode = "remote";
            s.move = "stop";
            s.programLine = "";
            s.onceLine = "";
            s.hint = "";
            s.speed = speed;
        }
        return s;
    }

    /** Тихая задача цикла: не перерисовывает экран сама. */
    private abstract static class Quiet implements Runnable {
    }

    private static double now() {
        return System.nanoTime() / 1e9;
    }

    private static void sleep(double seconds) {
        if (seconds <= 0) return;
        try {
            Thread.sleep((long) Math.ceil(seconds * 1000.0));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ================================================================ связь
    private boolean isConnected() {
        Robot r = robot;
        return r != null && r.isConnected();
    }

    private boolean isConnecting() {
        return connectThread != null && connectThread.isAlive();
    }

    private synchronized void connectionLost(String exc) {
        if (robot == null) return;
        Robot r = robot;
        robot = null;
        r.disconnect();
        move = "stop";
        m3Dir = null;
        if (recording) {
            macro.move(null, now(), speed);
            stopRecording();
        }
        say("err", tr("потеряна связь с роботом (" + exc + ") — нажмите q, чтобы подключиться снова",
                "lost connection to the robot (" + exc + ") — press q to reconnect"));
        changed();
    }

    /** Отправить кадр, переживая разрыв связи (как Remote._call). */
    private boolean call(byte[] frame) {
        Robot r = robot;
        if (r == null) return false;
        try {
            r.send(frame);
            return true;
        } catch (Exception exc) {
            dbg("вызов робота не удался: " + exc);
            String msg = exc.getMessage() == null ? exc.toString() : exc.getMessage();
            connectionLost(msg);
            return false;
        }
    }

    // -- кэш адреса
    private Map<String, String> cacheLoad() {
        Map<String, String> data = new LinkedHashMap<String, String>();
        try {
            for (String line : readText(cacheFile).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) data.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        } catch (IOException ignored) {
        }
        return data;
    }

    private void cacheSave(Map<String, String> data) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : data.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        try {
            writeText(cacheFile, sb.toString());
        } catch (IOException exc) {
            dbg("не смог записать кэш адреса: " + exc);
        }
    }

    private String cacheRead() {
        if (!useCache) return null;
        String a = cacheLoad().get(product);
        return a == null || a.isEmpty() ? null : a;
    }

    private void cacheWrite(String address) {
        if (!useCache || address == null || address.isEmpty()) return;
        Map<String, String> data = cacheLoad();
        data.put(product, address);
        cacheSave(data);
    }

    private void cacheForget() {
        if (!useCache) return;
        Map<String, String> data = cacheLoad();
        if (data.remove(product) != null) cacheSave(data);
    }

    // -- подключение
    private void onConnectKey() {
        if (isConnected()) {
            say("warn", tr("уже подключено (Shift+Q — отключиться)", "already connected (Shift+Q to disconnect)"));
            return;
        }
        if (isConnecting()) {
            say("warn", tr("подключение уже идёт, подождите...", "connection in progress, please wait..."));
            return;
        }
        if (sim) {
            say("robot", tr("подключаюсь (режим --simulate, без Bluetooth)...",
                    "connecting (--simulate mode, no Bluetooth)..."));
        } else {
            say("robot", tr("ищу робота (включён и не занят телефоном?)...",
                    "looking for the robot (powered on and not connected to a phone?)..."));
        }
        connectCancelled = false;
        connectThread = new Thread(new Runnable() {
            @Override public void run() {
                connectWorker();
            }
        }, "apitor-connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    private void queueEvent(final String name, final String payload) {
        post(new Runnable() {
            @Override public void run() {
                handleEvent(name, payload);
            }
        });
    }

    private void connectWorker() {
        try {
            if (sim) {
                final Robot r = new SimRobot(new SimRobot.Echo() {
                    @Override public void line(String text) {
                        out.log(null, text);
                    }
                });
                synchronized (this) {
                    robot = r;
                }
                queueEvent("connected", r.address());
                return;
            }
            String promised = cliAddress;
            boolean fromCache = false;
            if (promised == null) {
                synchronized (this) {
                    promised = cacheRead();
                }
                fromCache = promised != null;
            }
            if (promised != null) {
                say("robot", tr("пробую подключиться к " + promised + "...", "trying to connect to " + promised + "..."));
                try {
                    connectTo(promised, CONNECT_TIMEOUT);
                    return;
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception exc) {
                    if (connectCancelled) throw new InterruptedException();
                    dbg("прямой коннект не удался: " + exc);
                    if (fromCache) {
                        synchronized (this) {
                            cacheForget();
                        }
                    }
                    say("warn", tr("адрес не ответил — ищу заново...", "the address did not answer — scanning again..."));
                }
            }
            say("robot", tr("сканирую Bluetooth ~" + Tr.fixed(scanTimeout, 0) + " с...",
                    "scanning Bluetooth for ~" + Tr.fixed(scanTimeout, 0) + " s..."));
            String[] found = scanForRobot();
            String address = found[0], name = found[1];
            say("robot", tr("нашёл " + name + " (" + address + "), подключаюсь...",
                    "found " + name + " (" + address + "), connecting..."));
            if (promised != null && !address.equalsIgnoreCase(promised)) {
                String where = fromCache ? tr("был в кэше", "was in the cache")
                        : tr("указан в настройках (адрес)", "given in the settings (address)");
                say("warn", tr("внимание: это ДРУГОЙ робот — не тот, что " + where + " (" + promised + ")",
                        "warning: this is a DIFFERENT robot — not the one that " + where + " (" + promised + ")"));
                say("warn", tr("подключаюсь к нему; кэш будет обновлён "
                                + "(вернуть прежнего: включить только его и снова нажать q)",
                        "connecting to it anyway; the cache will be updated "
                                + "(to return to the previous one: power only it on and press q again)"));
            } else if (promised == null && useCache) {
                say("info", tr("кэш был пуст — адрес этого робота будет запомнен",
                        "the cache was empty — this robot's address will be remembered"));
            }
            connectTo(address, CONNECT_TIMEOUT);
        } catch (InterruptedException e) {
            queueEvent("connect_cancelled", "");
        } catch (Exception exc) {
            if (connectCancelled) {
                queueEvent("connect_cancelled", "");
            } else {
                queueEvent("connect_failed", exc.getMessage() == null ? exc.toString() : exc.getMessage());
            }
        }
    }

    private String[] scanForRobot() throws Exception {
        double deadline = now() + scanTimeout;
        Exception lastError = null;
        while (true) {
            if (connectCancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            double remaining = deadline - now();
            if (remaining <= 0.2) break;
            String[] found = null;
            try {
                found = transport.scanOnce(product, Math.min(remaining, 6.0));
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception exc) {
                lastError = exc;
                dbg("ошибка сканирования: " + exc);
                sleep(0.3);
            }
            if (found != null) {
                String name = found[1] == null || found[1].isEmpty() ? profile.name : found[1];
                return new String[]{found[0], name};
            }
        }
        if (lastError != null) {
            throw new Exception(tr("не удалось просканировать эфир: " + lastError.getMessage(),
                    "could not scan the air: " + lastError.getMessage()));
        }
        throw new Exception(tr("робот не найден — проверьте, что он включён и не подключён к телефону",
                "robot not found — check that it is powered on and not connected to a phone"));
    }

    private void connectTo(String address, double timeout) throws Exception {
        Robot r = transport.connect(address, product, timeout, new Robot.Listener() {
            @Override public void onNotify(byte[] frame) {
                if (Protocol.lowPower(frame)) {
                    post(new Runnable() {
                        @Override public void run() {
                            onLowPower();
                        }
                    });
                }
            }

            @Override public void onDisconnected(final Robot which, final String reason) {
                post(new Runnable() {
                    @Override public void run() {
                        if (robot == which) connectionLost(reason);
                    }
                });
            }
        });
        if (connectCancelled) {
            r.disconnect();
            throw new InterruptedException();
        }
        synchronized (this) {
            robot = r;
            lowPowerWarned = false;
            cacheWrite(r.address() == null ? address : r.address());
        }
        queueEvent("connected", r.address() == null ? address : r.address());
    }

    private void onLowPower() {
        lowPower = true;
        if (!lowPowerWarned) {
            lowPowerWarned = true;
            say("warn", tr("у робота низкий заряд батареи — скоро нужно зарядить",
                    "the robot's battery is low — charge it soon"));
        }
    }

    private void onDisconnectKey() {
        if (isConnecting()) {
            say("warn", tr("подключение ещё идёт, отменяю...", "a connection is still in progress, cancelling..."));
            connectCancelled = true;
            connectThread.interrupt();
            return;
        }
        if (!isConnected()) {
            say("warn", tr("не подключено", "not connected"));
            return;
        }
        if ("run".equals(mode)) runAbort = "remote";
        stop(tr("перед отключением", "disconnecting"));
        stopRecording();
        Robot r = robot;
        if (r != null) r.disconnect();
        robot = null;
        lowPower = false;
        say("ok", tr("отключено. Нажмите q, чтобы подключиться снова", "disconnected. Press q to connect again"));
    }

    private void handleEvent(String name, String payload) {
        if ("connected".equals(name)) {
            drainKeys();
            move = "stop";
            lastInput = now();
            lowPower = false;
            say("ok", tr("подключено: " + profile.name + " (" + payload + ")",
                    "connected: " + profile.name + " (" + payload + ")"));
            if (keyState && !heldMoves.isEmpty() && "remote".equals(mode)) {
                onMove(heldMoves.get(heldMoves.size() - 1));
            }
            if (!sim && !profile.calibrated) {
                say("hint", tr("направления для этой модели не проверены на железе: "
                                + "нажмите y (тест) и при необходимости разверните колесо в настройках",
                        "directions for this model are not verified on hardware: "
                                + "press y (test) and, if needed, flip a wheel in the settings"));
            }
        } else if ("connect_failed".equals(name)) {
            say("err", tr("подключиться не удалось: " + payload, "could not connect: " + payload));
        } else if ("connect_cancelled".equals(name)) {
            say("warn", tr("подключение отменено", "connection cancelled"));
        }
    }

    // ================================================================ движение
    private boolean rawDrive(String mv, int sp) {
        int[] d = Protocol.driveDirections(profile, Program.leftForward(mv), Program.rightForward(mv));
        if (!call(Protocol.motor(d[0], d[1], sp))) return false;
        if (robot == null) return false;
        return call(Protocol.motor(d[2], d[3], sp));
    }

    private void sendMove(String mv) {
        if (!isConnected() || !Program.isMove(mv)) return;
        if (!rawDrive(mv, speed)) return;
        say("motor", tr(Program.moveLabel(mv) + " — скорость " + speed, Program.moveLabel(mv) + " — speed " + speed));
    }

    private void scheduleSend() {
        if (sendScheduled) return;
        sendScheduled = true;
        timers.schedule(new Runnable() {
            @Override public void run() {
                post(new Runnable() {
                    @Override public void run() {
                        sendScheduled = false;
                        if (isConnected() && !"stop".equals(move)) sendMove(move);
                    }
                });
            }
        }, (long) (SEND_DEBOUNCE * 1000), TimeUnit.MILLISECONDS);
    }

    private void warnNotConnected() {
        say("warn", tr("нет подключения — нажмите q", "not connected — press q"));
    }

    private void onMove(String mv) {
        if (!isConnected()) {
            if (isConnecting()) {
                say("warn", tr("подождите, идёт подключение...", "wait, connecting..."));
            } else {
                warnNotConnected();
            }
            return;
        }
        lastInput = now();
        if (mv.equals(move)) return;
        move = mv;
        if (recording) {
            macro.move(mv, lastInput, speed);
            showRecorded();
        }
        if (keyState) {
            sendMove(mv);      // реальное нажатие: мотор сразу, без склейки
        } else {
            scheduleSend();
        }
    }

    private void stop(String reason) {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        move = "stop";
        m3Dir = null;
        if (recording) {
            macro.move(null, now(), speed);
            showRecorded();
        }
        if (call(Protocol.stopAll())) say("motor", tr("стоп (" + reason + ")", "stop (" + reason + ")"));
    }

    private void stopIfMoving(String reason) {
        if (isConnected() && !"stop".equals(move)) stop(reason);
    }

    private void testDrive() {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        move = "stop";
        say("test", tr("тест-поездка (скорость 4). Смотрите на робота:", "test drive (speed 4). Watch the robot:"));
        changed();
        for (String mv : new String[]{"fwd", "back", "left", "right"}) {
            say("test", "-> " + Program.moveLabel(mv));
            if (!rawDrive(mv, 4)) return;
            sleep(1.2);
            if (!call(Protocol.stopAll())) return;
            sleep(0.5);
        }
        say("test", tr("готово. Если направления неверные — см. раздел калибровки (h или README)",
                "done. If the directions are wrong — see calibration (h or README)"));
    }

    private void identify() {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        move = "stop";
        say("test", tr("по очереди кручу моторы 1, 2, 3 (скорость 4):", "running motors 1, 2, 3 one by one (speed 4):"));
        changed();
        for (int number = 1; number <= 3; number++) {
            int motor = Protocol.motorFromNumber(number);
            say("test", tr("-> мотор " + number, "-> motor " + number));
            if (!call(Protocol.motor(motor, Protocol.D1, 4))) return;
            sleep(1.2);
            if (!call(Protocol.motor(motor, Protocol.DIR_STOP, 0))) return;
            sleep(0.4);
        }
        say("test", tr("готово. Запомните, какой порт крутит какое колесо (настройки: мотор левого/правого колеса)",
                "done. Note which port spins which wheel (settings: left/right wheel motor)"));
    }

    // -- свет и мотор 3
    private void setLed(int color, String name) {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        if (call(Protocol.led(color))) {
            ledColor = color;
            say("led", tr("подсветка: " + name, "light: " + name));
            Integer number = Protocol.numberByColor(color);
            if (number != null) recEvent("color", number);
        }
    }

    private void ledBlink() {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        int base = ledColor;
        int flash = base == Protocol.OFF ? Protocol.WHITE : Protocol.OFF;
        if (!call(Protocol.led(flash))) return;
        sleep(blinkTime);
        if (call(Protocol.led(base))) {
            say("led", tr("подсветка мигнула", "the light blinked"));
            recEvent("blink", 1);
        }
    }

    private void onM3(int direction, String labelRu, String labelEn) {
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        if (m3Dir != null && m3Dir == direction) {
            m3Dir = null;
            if (call(Protocol.motor(Protocol.M3, Protocol.DIR_STOP, 0))) say("motor", tr("мотор 3: стоп", "motor 3: stop"));
        } else {
            m3Dir = direction;
            if (call(Protocol.motor(Protocol.M3, direction, speed))) {
                String label = tr(labelRu, labelEn);
                say("motor", tr("мотор 3: " + label + " — скорость " + speed, "motor 3: " + label + " — speed " + speed));
            }
        }
    }

    // -- скорость и режим
    private void onSpeed(int delta) {
        int ns = Tr.clamp(speed + delta, Program.SPEED_MIN, Program.SPEED_MAX);
        if (ns == speed) {
            say("speed", tr("скорость уже " + speed + " (предел 1..12)", "speed is already " + speed + " (range 1..12)"));
            return;
        }
        speed = ns;
        say("speed", tr("скорость " + speed, "speed " + speed));
        if (isConnected() && !"stop".equals(move)) scheduleSend();
    }

    private String holdTimeoutText() {
        return Program.secsText(holdTimeout);
    }

    private void onLatch(boolean value) {
        latched = value;
        if (latched) {
            say("mode", tr("круиз-контроль: робот едет сам, пока не нажмёте пробел (тормоз) или другое",
                    "cruise control: the robot drives on until you press space (brake) or another key"));
        } else if (keyState) {
            say("mode", tr("удержание: стоп в момент отпускания клавиши (key-state)",
                    "hold: stop the moment the key is released (key-state)"));
        } else {
            say("mode", tr("удержание: авто-стоп через " + holdTimeoutText() + " с после отпускания",
                    "hold: auto-stop " + holdTimeoutText() + " s after release"));
        }
    }

    private int ticks;

    private void watchdog() {
        ticks++;
        if ("run".equals(mode) && ticks % 2 == 0) changed();   // прогресс прогона ~10 раз в секунду
        if (latched || "stop".equals(move) || !isConnected() || keyState) return;
        if (!"remote".equals(mode) || prompt != null || externalEditor) return;
        if (now() - lastInput > holdTimeout) stop(tr("клавиша отпущена", "key released"));
    }

    // -- key-state
    private void enableKeyState() {
        if (noKeyState) {
            say("info", tr("key-state выключен (настройки): удержание с авто-стопом",
                    "key-state off (settings): hold with auto-stop"));
            return;
        }
        keyState = true;
    }

    private void onKeyState(String action, boolean pressed) {
        if (!keyState) return;
        if ("boost".equals(action)) {
            onBoost(pressed);
            return;
        }
        boolean active = "remote".equals(mode) && prompt == null && !externalEditor;
        if (pressed) {
            pressSeq++;
            pressedAt = now();
            heldMoves.remove(action);
            heldMoves.add(action);
            if (active) onMove(action);
            return;
        }
        heldMoves.remove(action);
        if (latched || !active) return;
        if (!heldMoves.isEmpty()) {
            onMove(heldMoves.get(heldMoves.size() - 1));
        } else if (!"stop".equals(move)) {
            stopAfterPulse();
        }
    }

    private void stopAfterPulse() {
        double left = pressedAt + MIN_PULSE - now();
        if (left <= 0) {
            stop(tr("клавиша отпущена", "key released"));
            return;
        }
        final int seq = pressSeq;
        timers.schedule(new Runnable() {
            @Override public void run() {
                post(new Runnable() {
                    @Override public void run() {
                        if (seq == pressSeq && heldMoves.isEmpty() && !latched && "remote".equals(mode)
                                && !"stop".equals(move)) {
                            stop(tr("клавиша отпущена", "key released"));
                        }
                    }
                });
            }
        }, (long) (left * 1000), TimeUnit.MILLISECONDS);
    }

    private void onBoost(boolean pressed) {
        if (!pressed) {
            boostHeld = Math.max(0, boostHeld - 1);
            if (boostHeld == 0) {
                // Shift может «дребезжать» (up/down подряд): отпускаем буст с задержкой
                timers.schedule(new Runnable() {
                    @Override public void run() {
                        post(new Runnable() {
                            @Override public void run() {
                                if (boostHeld == 0) boostRelease();
                            }
                        });
                    }
                }, 100, TimeUnit.MILLISECONDS);
            }
            return;
        }
        boostHeld += 1;
        if (boostSpeed != null) return;
        if (!"remote".equals(mode) || prompt != null) return;
        boostSpeed = speed;
        if (speed != Program.SPEED_MAX) {
            speed = Program.SPEED_MAX;
            say("speed", tr("буст: скорость 12 (отпустите Shift — вернётся " + boostSpeed + ")",
                    "boost: speed 12 (release Shift — back to " + boostSpeed + ")"));
            applySpeedIfMoving();
        }
    }

    private void boostRelease() {
        if (boostSpeed == null) return;
        int was = boostSpeed;
        boostSpeed = null;
        if (speed == Program.SPEED_MAX && was != Program.SPEED_MAX) {
            speed = was;
            say("speed", tr("скорость как была: " + was, "speed is back to " + was));
            applySpeedIfMoving();
        }
    }

    private boolean shiftHeld() {
        return boostHeld > 0;
    }

    private void applySpeedIfMoving() {
        if (isConnected() && !"stop".equals(move)) scheduleSend();
        if (recording) {
            macro.speedChanged(speed, now());
            showRecorded();
        }
    }

    // ================================================================ макрос
    private void startRecording() {
        if (recording) {
            say("rec", tr("запись уже идёт — стоп: Esc или n", "already recording — stop with Esc or n"));
            return;
        }
        if (!"remote".equals(mode)) {
            say("warn", tr("запись макроса — только в пульте (Esc — назад)",
                    "macro recording works only in remote mode (Esc — back)"));
            return;
        }
        if (!isConnected()) {
            say("warn", tr("запись макроса: сначала подключитесь (q)", "recording a macro: connect first (q)"));
            return;
        }
        macro.start(speed);
        recording = true;
        recShown = 0;
        say("rec", tr("запись макроса: езда, свет, скорость — всё запишется, паузы станут "
                        + "ожиданием; Esc или n — стоп",
                "recording a macro: driving, light, speed are all recorded, pauses "
                        + "become waits; Esc or n — stop"));
    }

    private void stopRecording() {
        if (!recording) return;
        List<Step> steps = macro.stop(now());
        recording = false;
        if (steps.isEmpty()) {
            say("rec", tr("запись остановлена — ничего не записалось", "recording stopped — nothing was recorded"));
            return;
        }
        editor.setProgram(steps, 1, speed);
        draftLoaded = true;
        programName = null;
        int n = steps.size();
        String secs = Program.secsText(editor.estimate());
        say("rec", tr("макрос записан: " + n + " " + stepsWord(n) + " · " + secs + " с — "
                        + "Enter — проехать, r/t — обратно, f — сохранить, p — править",
                "macro recorded: " + n + " " + stepsWord(n) + " · " + secs + " s — "
                        + "Enter — drive, r/t — back, f — save, p — edit"));
        say("prog", editor.line());
    }

    private void recEvent(String kind, int value) {
        if (!recording) return;
        macro.event(kind, value, now());
        showRecorded();
    }

    private void showRecorded() {
        List<Step> steps = macro.steps;
        while (recShown < steps.size()) {
            say("rec", Program.stepText(steps.get(recShown)));
            recShown += 1;
        }
    }

    // ================================================================ подсказки и справка
    public synchronized String keysHint() {
        if (recording) return tr("ездите и светите как обычно · Esc или n — стоп", "drive and light as usual · Esc or n — stop");
        if ("editor".equals(mode)) return progHint();
        if ("once".equals(mode)) return onceHint();
        if ("run".equals(mode)) {
            return tr("пробел — пауза/продолжить · Enter на паузе — с места · "
                            + "r/t — обратно по проеханному · Esc — стоп · p — редактор",
                    "space — pause/resume · Enter when paused — from here · "
                            + "r/t — drive back what was done · Esc — stop · p — editor");
        }
        return tr("q — подключиться · Shift+Q — отключиться · w/a/s/d — ехать · "
                        + "Enter — пуск · пробел — стоп · m — макрос · p — программа · "
                        + "o — разово · r/t — обратно · h — все клавиши · Ctrl+C — выход",
                "q — connect · Shift+Q — disconnect · w/a/s/d — drive · "
                        + "Enter — run · space — stop · m — macro · p — program · "
                        + "o — one-time · r/t — drive back · h — all keys · Ctrl+C — quit");
    }

    private String progHint() {
        return tr("w/a/s/d — шаги · 0..9 — число · c цвет · b мигнуть · пробел пауза · "
                        + "] [ — скорость (цифры сразу: ]12) · * — повтор · Backspace — убрать шаг · "
                        + "Enter — запуск (с Shift — без пауз) · r/R/t/T — обратно · x — очистить · "
                        + "e/E — редактор · Esc — пульт · f/g — файл · h — справка",
                "w/a/s/d — steps · 0..9 — number · c color · b blink · space pause · "
                        + "] [ — speed (digits right after: ]12) · * — repeat · Backspace — delete step · "
                        + "Enter — run (Shift — without pauses) · r/R/t/T — drive back · x — clear · "
                        + "e/E — editor · Esc — remote · f/g — file · h — help");
    }

    private String onceHint() {
        return tr("w/a/s/d — шаги · 0..9 — число · c цвет · b мигнуть · "
                        + "пробел пауза · ] [ — скорость (]12) · * — повтор · Backspace — убрать · "
                        + "Enter — проехать один раз (с Shift — без пауз) · r/R/t/T — обратно · "
                        + "x — очистить · Esc или o — пульт · p — обычная программа · h — справка",
                "w/a/s/d — steps · 0..9 — number · c color · b blink · "
                        + "space pause · ] [ — speed (]12) · * — repeat · Backspace — delete · "
                        + "Enter — drive once (Shift — without pauses) · r/R/t/T — back · "
                        + "x — clear · Esc or o — remote · p — usual program · h — help");
    }

    private void printLines(String[] lines) {
        for (String line : lines) out.log(null, line);
    }

    private void printBanner() {
        say("info", tr("пульт Apitor — " + profile.name + " (product '" + profile.product + "')",
                "Apitor remote — " + profile.name + " (product '" + profile.product + "')"));
        String m;
        if (latched) {
            m = tr("круиз-контроль (робот едет сам, пока не остановите)", "cruise control (the robot drives on until you stop it)");
        } else if (keyState) {
            m = tr("удержание (стоп в момент отпускания, key-state)", "hold (stop the moment the key is released, key-state)");
        } else {
            m = tr("удержание (авто-стоп через " + holdTimeoutText() + " с)", "hold (auto-stop " + holdTimeoutText() + " s after release)");
        }
        say("info", tr("скорость " + speed + ", режим: " + m, "speed " + speed + ", mode: " + m));
    }

    private void printHelp() {
        if ("editor".equals(mode)) {
            printProgHelp();
            return;
        }
        if ("once".equals(mode)) {
            printOnceHelp();
            return;
        }
        if ("run".equals(mode)) {
            printRunHelp();
            return;
        }
        say("help", tr("клавиши пульта:", "remote keys:"));
        if (Tr.en()) {
            printLines(new String[]{
                    "  q             connect (scan or cached address)",
                    "  Shift+Q       disconnect",
                    "  w / s         forward / back           (arrows ↑ ↓ too)",
                    "  a / d         turn left / right        (arrows ← → too)",
                    "  space, Esc    STOP (everything at once)",
                    "  Enter         run the program (a recorded macro or a loaded file)",
                    "  Shift+Enter   run it without pauses",
                    "  ] [  or + -  speed up / down (1..12)",
                    "  Shift (hold)  boost: speed 12, release — the previous speed",
                    "                (Shift+Q still disconnects)",
                    "  1..8          light: 1 red, 2 orange, 3 yellow, 4 green,",
                    "                5 cyan, 6 blue, 7 purple, 8 white",
                    "  0             lights off",
                    "  b / B         blink the light (its color is kept)",
                    "  v / V         motor 3 (accessory): forward / back — toggle",
                    "  e / E         edit the program as text (remote or editor mode)",
                    "  p             program mode: enter steps, run, files",
                    "  o             one-time program: like p, but not saved and gone",
                    "                after the run (the p program is not touched)",
                    "  m / n         record a macro / stop it (m starts, Esc or n — stop)",
                    "                (actions are timed, pauses become waits)",
                    "  x             clear the program (stay in the current mode)",
                    "  r / R         drive the route back: r — driving backwards,",
                    "                R — the same without pauses",
                    "  t / T         the robot was turned around by hand: t — drive it",
                    "                back, T — the same without pauses",
                    "                on a paused run r/t drive back only what was done,",
                    "                Enter — continue the normal program from here",
                    "  F / G         save / load a program file",
                    "  y             test drive: forward, back, left, right",
                    "  i             spin motors 1, 2, 3 one by one (calibration)",
                    "  j / k         mode: hold / cruise control",
                    "  h, ?          this help              Ctrl+C — quit",
                    "",
                    "calibration (if the robot drives the wrong way) — in the settings (⚙):",
                    "  flip the left / right wheel, left / right wheel motor 1..3",
                    "",
                    "hold mode: Android reports key presses and releases — the robot",
                    "stops the moment the key is released; with key-state turned off",
                    "in the settings — auto-stop by the hold timeout",
            });
        } else {
            printLines(new String[]{
                    "  q             подключиться (поиск или кэш адреса)",
                    "  Shift+Q       отключиться",
                    "  w / s         вперёд / назад          (стрелки ↑ ↓ тоже)",
                    "  a / d         разворот влево/вправо   (стрелки ← → тоже)",
                    "  пробел, Esc   СТОП (мгновенно всё)",
                    "  Enter         выполнить программу (записанный макрос или файл)",
                    "  Shift+Enter   то же, но без пауз",
                    "  ] [  или + -  скорость больше / меньше (1..12)",
                    "  Shift зажать  буст: скорость 12, отпустить — прежняя скорость",
                    "                (Shift+Q по-прежнему отключает)",
                    "  1..8          подсветка: 1 красный, 2 оранжевый, 3 жёлтый,",
                    "                4 зелёный, 5 голубой, 6 синий, 7 фиолетовый, 8 белый",
                    "  0             выключить подсветку",
                    "  b / B         мигнуть подсветкой (цвет не меняется)",
                    "  v / V         мотор 3 (аксессуар, если есть): вперёд / назад — тумблер",
                    "  e / E         править программу текстом (в обоих режимах)",
                    "  p             режим программы: набор шагов, запуск, файлы",
                    "  o             разовая программа: как p, но не сохраняется и",
                    "                исчезает после прогона (программу из p не трогает)",
                    "  m / n         записать макрос / закончить запись (m начинает, Esc или n — стоп)",
                    "                (действия записываются с секундами, паузы — как ожидание)",
                    "  x             очистить программу (режим не меняется)",
                    "  r / R         проехать маршрут обратно: r — задним ходом,",
                    "                R — то же самое, но без пауз",
                    "  t / T         робота развернули рукой: t — проехать обратно передом,",
                    "                T — то же самое, но без пауз",
                    "                на паузе прогона r/t везут обратно только проеханное,",
                    "                Enter — продолжить обычную программу с текущего места",
                    "  F / G         сохранить / загрузить программу файлом",
                    "  y             тест-поездка: вперёд, назад, влево, вправо",
                    "  i             крутить моторы 1, 2, 3 по очереди (калибровка)",
                    "  j / k         режим движения: удержание / круиз-контроль",
                    "  h, ?          эта справка            Ctrl+C — выход",
                    "",
                    "калибровка (если робот едет не туда) — в настройках (⚙):",
                    "  развернуть левое / правое колесо, мотор левого / правого колеса 1..3",
                    "",
                    "удержание: Android сообщает о нажатии и отпускании клавиш — робот",
                    "встаёт в момент отпускания; если key-state выключен в настройках —",
                    "авто-стоп по таймауту удержания",
            });
        }
    }

    private void printProgHelp() {
        say("help", tr("клавиши режима программы:", "program mode keys:"));
        if (Tr.en()) {
            printLines(new String[]{
                    "  w a s d       steps: forward/back/left/right (arrows too)",
                    "                pressing again — +1 to the last step's number",
                    "  0..9          number of the last step (0 = 10); w w w w w = «forward 5»",
                    "  space         «pause» step (again — +1)",
                    "  c             «color» step: c, c, c — cycles; c3 — yellow directly",
                    "  b             «blink» step (again — +1)",
                    "  (macro)       timed steps: ↑1.2s — forward 1.2 s (1.2с, 1.2sec too);",
                    "                »8 — change the speed from here (a recorded macro)",
                    "  ] [ + - = _   speed; digits right after set it exactly: ]12",
                    "  *             program repeat +1 (*5 — exactly 5 times)",
                    "  Backspace     delete the last step",
                    "  x             clear the program (stay in this mode)",
                    "  e / E         edit the program as text",
                    "  Enter         run",
                    "  Shift+Enter   run without pauses",
                    "  r / R / t / T drive the route back: backwards / robot turned",
                    "                (capitals — the same without pauses)",
                    "  f / g         save / load a program file",
                    "  o             one-time program (like p, but not saved)",
                    "  Esc           back to remote (the program stays)",
                    "  h, ?          this help (Ctrl+C — quit)",
            });
        } else {
            printLines(new String[]{
                    "  w a s d       шаги: вперёд/назад/влево/вправо (стрелки тоже)",
                    "                повторное нажатие — +1 к числу последнего шага",
                    "  0..9          число последнего шага (0 = 10); w w w w w = «вперёд 5»",
                    "  пробел        шаг «пауза» (повтор — +1)",
                    "  c             шаг «цвет»: c, c, c — по кругу; c3 — сразу жёлтый",
                    "  b             шаг «мигнуть» (повтор — +1)",
                    "  (макрос)      шаги с секундами: ↑1.2с — вперёд 1.2 с (можно 1.2s, 1.2сек);",
                    "                »8 — сменить скорость с этого места (запись макроса)",
                    "  ] [ + - = _   скорость; цифры сразу после — точное значение: ]12",
                    "  *             повтор программы +1 (*5 — ровно 5 раз)",
                    "  Backspace     удалить последний шаг",
                    "  x             очистить программу (остаться в этом режиме)",
                    "  e / E         редактировать программу текстом",
                    "  Enter         запустить",
                    "  Shift+Enter   запустить без пауз",
                    "  r / R / t / T проехать маршрут обратно: задним ходом / развернув",
                    "                робота (заглавные — то же самое, но без пауз)",
                    "  f / g         сохранить / загрузить программу",
                    "  o             разовая программа (как p, но не сохраняется)",
                    "  Esc           назад в пульт (программа остаётся)",
                    "  h, ?          эта справка (Ctrl+C — выход)",
            });
        }
    }

    private void printOnceHelp() {
        say("help", tr("клавиши разовой программы:", "one-time program keys:"));
        if (Tr.en()) {
            printLines(new String[]{
                    "  w a s d       steps: forward/back/left/right (arrows too)",
                    "  0..9          number of the last step; space — pause step",
                    "  c / b         color / blink step",
                    "  ] [ + - = _   speed; digits right after set it exactly: ]12",
                    "  *             repeat +1 (*5 — exactly 5 times)",
                    "  Backspace     delete the last step",
                    "  x             clear the one-time program",
                    "  g             load a file into the one-time program",
                    "  Enter         drive it once (Shift+Enter — without pauses)",
                    "  r / R / t / T drive it once in reverse (capitals — no pauses)",
                    "  Esc, o        back to remote (the program stays until it is run)",
                    "  p             the usual program (p program)",
                    "  f / e         not saved: use the p program for files/text editing",
                    "  h, ?          this help (Ctrl+C — quit)",
                    "  after the run the one-time program disappears; the p program,",
                    "  the macro and the loaded file stay as they were",
            });
        } else {
            printLines(new String[]{
                    "  w a s d       шаги: вперёд/назад/влево/вправо (стрелки тоже)",
                    "  0..9          число последнего шага; пробел — шаг «пауза»",
                    "  c / b         шаг «цвет» / «мигнуть»",
                    "  ] [ + - = _   скорость; цифры сразу после — точное значение: ]12",
                    "  *             повтор +1 (*5 — ровно 5 раз)",
                    "  Backspace     удалить последний шаг",
                    "  x             очистить разовую программу",
                    "  g             загрузить файл в разовую программу",
                    "  Enter         проехать один раз (Shift+Enter — без пауз)",
                    "  r / R / t / T проехать один раз обратно (заглавные — без пауз)",
                    "  Esc, o        назад в пульт (программа остаётся до прогона)",
                    "  p             обычная программа (режим p)",
                    "  f / e         не сохраняется: для файлов/правки текстом — режим p",
                    "  h, ?          эта справка (Ctrl+C — выход)",
                    "  после прогона разовая программа исчезает; программа из p,",
                    "  макрос и загруженный файл остаются как были",
            });
        }
    }

    private void printRunHelp() {
        say("help", tr("клавиши во время выполнения:", "keys while running:"));
        if (Tr.en()) {
            printLines(new String[]{
                    "  space         pause / resume",
                    "  r / R / t / T paused: drive back only what was done",
                    "                (capitals — the same without pauses)",
                    "  Esc           abort (back to remote)",
                    "  p             abort and switch to program mode",
                    "  Shift+Q       disconnect (the program stops)",
                    "  h, ?          this help (Ctrl+C — quit)",
            });
        } else {
            printLines(new String[]{
                    "  пробел        пауза / продолжить",
                    "  r / R / t / T на паузе: обратно только по проеханному",
                    "                (заглавные — то же самое, но без пауз)",
                    "  Esc           прервать (вернуться в пульт)",
                    "  p             прервать и перейти в режим программы",
                    "  Shift+Q       отключиться (программа остановится)",
                    "  h, ?          эта справка (Ctrl+C — выход)",
            });
        }
    }

    // ================================================================ диспетчер клавиш
    private boolean handleKey(String item) {
        if (externalEditor) {
            return !"\u0003".equals(item);   // клавиатура у текстового редактора
        }
        if (prompt != null) return handlePromptKey(item);
        String key = item.length() == 1 ? toLatinLayout(item) : item;
        if ("\u0003".equals(key) || "quit".equals(key)) return false;
        if (recording && ("esc".equals(key) || "n".equals(key) || "N".equals(key))) {
            stopIfMoving(tr("запись макроса", "macro recording"));
            stopRecording();
            return true;
        }
        if ("s-enter".equals(key) || ("enter".equals(key) && shiftHeld())) {
            if ("run".equals(mode) && runPaused) {
                partialResume(true);
                return true;
            }
            onRunKey(true, "once".equals(mode) ? "once" : "editor");
            return true;
        }
        if (("editor".equals(mode) || "once".equals(mode)) && handleEditorKey(key)) return true;
        if ("run".equals(mode) && handleRunKey(key)) return true;
        String action = KEYMAP.get(key);
        if (action == null) return true;
        return handleAction(action);
    }

    private boolean handleAction(String action) {
        if ("quit".equals(action)) return false;
        if ("run".equals(mode) && !"connect".equals(action) && !"disconnect".equals(action) && !"help".equals(action)) {
            return true;
        }
        if (("editor".equals(mode) || "once".equals(mode)) && Arrays.asList(
                "test", "identify", "m3_fwd", "m3_rev", "hold", "latch", "blink_led").contains(action)) {
            return true;
        }
        if ("once".equals(mode) && ("save_prog".equals(action) || "edit_external".equals(action))) {
            say("warn", tr("разовая программа не сохраняется — p — обычная программа",
                    "the one-time program is not saved — p — usual program"));
            return true;
        }
        if (recording && Arrays.asList("prog", "once_prog", "run", "save_prog", "load_prog", "clear_prog",
                "test", "identify", "rev_back", "rev_back_np", "rev_front", "rev_front_np",
                "edit_external").contains(action)) {
            say("rec", tr("идёт запись макроса — сначала Esc или n (стоп)",
                    "a macro is being recorded — press Esc or n first"));
            return true;
        }
        if ("connect".equals(action)) {
            onConnectKey();
        } else if ("disconnect".equals(action)) {
            onDisconnectKey();
        } else if (Program.isMove(action)) {
            if (!keyState) onMove(action);
        } else if ("stop".equals(action)) {
            stop(tr("клавиша стоп", "stop key"));
        } else if ("speed_up".equals(action)) {
            onSpeed(+1);
        } else if ("speed_down".equals(action)) {
            onSpeed(-1);
        } else if ("lights_off".equals(action)) {
            setLed(Protocol.OFF, tr("выключена", "off"));
        } else if ("blink_led".equals(action)) {
            ledBlink();
        } else if (action.startsWith("color:")) {
            int number = Integer.parseInt(action.substring(6));
            int color = Protocol.colorByNumber(number);
            setLed(color, Protocol.colorName(color));
        } else if ("m3_fwd".equals(action)) {
            onM3(Protocol.D1, "вперёд", "forward");
        } else if ("m3_rev".equals(action)) {
            onM3(Protocol.D2, "назад", "back");
        } else if ("edit_external".equals(action)) {
            editProgramExternal();
        } else if ("hold".equals(action)) {
            onLatch(false);
        } else if ("latch".equals(action)) {
            onLatch(true);
        } else if ("prog".equals(action)) {
            onProgKey();
        } else if ("once_prog".equals(action)) {
            onOnceKey();
        } else if ("record_macro".equals(action)) {
            startRecording();
        } else if ("run".equals(action)) {
            onRunKey(false, null);
        } else if (action.startsWith("rev_")) {
            onReverseKey(action);
        } else if ("save_prog".equals(action)) {
            openSavePrompt();
        } else if ("load_prog".equals(action)) {
            openLoadPrompt("once".equals(mode) ? "once" : "editor");
        } else if ("clear_prog".equals(action)) {
            onClearProg();
        } else if ("test".equals(action)) {
            testDrive();
            drainKeys();
        } else if ("identify".equals(action)) {
            identify();
            drainKeys();
        } else if ("help".equals(action)) {
            printHelp();
        }
        return true;
    }

    // ================================================================ режим программы
    private ProgramEditor activeEditor() {
        return "once".equals(mode) ? onceEditor : editor;
    }

    private void onProgKey() {
        stopIfMoving(tr("режим программы", "program mode"));
        editor.speed = speed;
        if (editor.isEmpty() && autosave) loadDraft();
        mode = "editor";
        say("prog", editor.line());
        say("hint", progHint());
    }

    private void onOnceKey() {
        if ("once".equals(mode)) {
            onRemoteKey();
            return;
        }
        stopIfMoving(tr("разовая программа", "one-time program"));
        onceEditor.speed = "editor".equals(mode) ? editor.speed : speed;
        mode = "once";
        say("prog", tr("разовая программа — не сохраняется и исчезнет после прогона",
                "one-time program — not saved and gone after the run"));
        say("prog", onceEditor.line());
        say("hint", onceHint());
    }

    private void onRemoteKey() {
        speed = editor.speed;
        mode = "remote";
        say("mode", tr("пульт (скорость " + speed + ")", "remote (speed " + speed + ")"));
    }

    private void onClearProg() {
        if ("once".equals(mode)) {
            onceEditor.clear();
            say("prog", tr("разовая программа очищена", "one-time program cleared"));
            say("prog", onceEditor.line());
            return;
        }
        editor.clear();
        draftLoaded = false;
        File draft = new File(programDir, DRAFT_FILE);
        if (draft.exists() && !draft.delete()) dbg("черновик не стереть");
        say("prog", tr("программа очищена", "program cleared"));
        if ("editor".equals(mode)) say("prog", editor.line());
    }

    // -- «внешний» редактор: на телефоне — экран с текстом программы
    private void editProgramExternal() {
        externalEditor = true;
        drainKeys();
        say("prog", tr("открываю редактор текста — горячие клавиши пульта выключены",
                "opening the text editor — the remote hotkeys are off"));
        out.openEditor(editor.serialize());
    }

    private void finishExternalEdit(String text) {
        if (!externalEditor) return;
        externalEditor = false;
        if (text == null) {
            say("prog", tr("редактор закрыт — программа не изменена", "editor closed — the program is unchanged"));
            if ("editor".equals(mode)) say("prog", editor.line());
            return;
        }
        Program.Parsed parsed = Program.parse(text, maxSteps);
        if (!parsed.errors.isEmpty()) {
            reportErrors(tr("редактор", "editor"), parsed.errors);
            say("warn", tr("программа не изменена — исправьте ошибки в файле и повторите",
                    "the program is unchanged — fix the errors and try again"));
            if ("editor".equals(mode)) say("prog", editor.line());
            return;
        }
        editor.setProgram(parsed.steps, parsed.repeat, parsed.speed);
        speed = editor.speed;
        int n = parsed.steps.size();
        say("prog", tr("обновлено из редактора (" + n + " " + stepsWord(n) + ")",
                "updated from the editor (" + n + " " + stepsWord(n) + ")"));
        say("prog", editor.line());
    }

    private void reportErrors(String name, List<String> errors) {
        for (int i = 0; i < Math.min(5, errors.size()); i++) say("err", name + ": " + errors.get(i));
        if (errors.size() > 5) {
            int more = errors.size() - 5;
            say("err", tr("…и ещё " + more + " ошибок", "…and " + more + " more errors"));
        }
    }

    private void loadDraft() {
        String text;
        try {
            text = readText(new File(programDir, DRAFT_FILE));
        } catch (IOException e) {
            return;
        }
        Program.Parsed parsed = Program.parse(text, maxSteps);
        if (!parsed.errors.isEmpty() || parsed.steps.isEmpty()) return;
        editor.setProgram(parsed.steps, parsed.repeat, parsed.speed);
        draftLoaded = true;
        int n = parsed.steps.size();
        say("info", tr("подхватил черновик (" + n + " " + stepsWord(n) + ")", "restored the draft (" + n + " " + stepsWord(n) + ")"));
    }

    private boolean handleEditorKey(String key) {
        ProgramEditor ed = activeEditor();
        String source = "once".equals(mode) ? "once" : "editor";
        EditorResult result = ed.key(key, now());
        if (result == null) return false;
        if ("line".equals(result.action)) {
            // живая строка и так на экране, лог не засоряем (как в TUI)
            changed();
        } else if ("note".equals(result.action)) {
            say("prog", result.text);
        } else if ("warn".equals(result.action)) {
            say("warn", result.text);
        } else if ("run".equals(result.action)) {
            startProgramRun(true, null, false, source);
        } else if ("save".equals(result.action)) {
            if ("once".equals(source)) {
                say("warn", tr("разовая программа не сохраняется — "
                                + "нажмите p и наберите её там или f в режиме программы",
                        "the one-time program is not saved — "
                                + "press p and enter it there, or f in program mode"));
            } else {
                openSavePrompt();
            }
        } else if ("load".equals(result.action)) {
            openLoadPrompt(source);
        } else if ("remote".equals(result.action)) {
            if ("once".equals(source)) {
                say("hint", tr("разовая программа останется до прогона — o снова откроет её",
                        "the one-time program stays until it is run — o opens it again"));
            }
            onRemoteKey();
        }
        return true;
    }

    // ================================================================ прогон: клавиши
    private boolean handleRunKey(String key) {
        if (" ".equals(key)) {
            runPaused = !runPaused;
            if (runPaused) {
                say("run", tr("пауза", "paused"));
                say("hint", tr("пробел — продолжить · Enter — с места · r/t — обратно по проеханному · Esc — стоп",
                        "space — resume · Enter — from here · r/t — drive back what was done · Esc — stop"));
            } else {
                if ("partial".equals(runAbort) || "resume".equals(runAbort)) runAbort = null;
                partialPending = false;
                say("run", tr("продолжаю", "resuming"));
            }
            return true;
        }
        if ("enter".equals(key) && runPaused) {
            partialResume(false);
            return true;
        }
        if ("esc".equals(key)) {
            runAbort = "remote";
            partialPending = false;
            return true;
        }
        if ("p".equals(key)) {
            runAbort = "editor";
            partialPending = false;
            return true;
        }
        if ("r".equals(key) || "R".equals(key) || "t".equals(key) || "T".equals(key)) {
            partialReverse(key);
            return true;
        }
        return false;
    }

    private ResumeInfo resumeInfoFromRun() {
        RunPlan plan = runPlan;
        if (plan == null) return null;
        int index = runStep - 1;
        double used = runProgress;
        if (runCurrent == null) {
            index = runStep;
            used = 0.0;
        }
        return new ResumeInfo(plan.steps, index, used, plan.editor != null ? plan.editor : runEditor,
                plan.source, speed, Protocol.numberByColor(runLed), plan.repeat, runRep);
    }

    private RunPlan resumePlan(boolean dropPauses) {
        RunPlan plan = runPlan;
        if (plan == null) return null;
        ProgramEditor ed = plan.editor != null ? plan.editor : runEditor;
        List<Step> steps;
        int sp;
        if (plan.rev == null) {
            ResumeInfo info = resumeInfoFromRun();
            steps = info != null ? info.remainingAll() : new ArrayList<Step>();
            sp = speed;
        } else {
            List<Step> prefix;
            synchronized (runDone) {
                prefix = Program.copy(runDone);
            }
            Step current = runCurrent;
            if (current != null && Program.isMove(current.kind)) {
                double duration = ed.stepSeconds(current);
                double seconds = Math.min(Math.min(Math.max(runProgress, 0.0), duration), Program.MAX_STEP_SECONDS);
                if (seconds >= Program.MIN_STEP_SECONDS) {
                    prefix.add(new Step(current.kind, 1, Tr.round(seconds, Program.STEP_PRECISION)));
                }
            }
            List<Step> undo = Program.reversedSteps(ed, plan.rev, plan.dropPauses, null, prefix);
            List<Step> rest = plan.origin != null ? plan.origin.remainingAll() : new ArrayList<Step>();
            if (!rest.isEmpty() && plan.origin != null) {
                Object[] end = Program.routeEndState(undo, plan.speed, plan.origin.led);
                int endSpeed = (Integer) end[0];
                Integer endLed = (Integer) end[1];
                if (plan.origin.speed != null && endSpeed != plan.origin.speed) {
                    undo.add(new Step("speed", plan.origin.speed));
                }
                if (plan.origin.led != null && !plan.origin.led.equals(endLed)) {
                    undo.add(new Step("color", plan.origin.led));
                }
            }
            List<Step> all = new ArrayList<Step>(undo);
            all.addAll(rest);
            steps = Program.mergeMoves(all);
            sp = plan.speed;
        }
        if (dropPauses) {
            List<Step> kept = new ArrayList<Step>();
            for (Step s : steps) if (!"pause".equals(s.kind)) kept.add(s);
            steps = kept;
        }
        if (steps.isEmpty()) return null;
        return new RunPlan(steps, sp, 1, null, dropPauses, true, ed, plan.source, null);
    }

    private void partialResume(boolean dropPauses) {
        if (!runPaused) return;
        if (partialPending) {
            say("hint", tr("уже останавливаю прогон — секунду", "already stopping the run — one moment"));
            return;
        }
        RunPlan plan = resumePlan(dropPauses);
        if (plan == null) {
            say("warn", tr("продолжать нечего — маршрут уже проехан", "nothing left to continue — the route is already done"));
            return;
        }
        runAbort = "resume";
        partialPending = true;
        say("run", tr("останавливаю прогон — сейчас продолжу с текущего места", "stopping the run — continuing from here"));
        afterRunStops(plan);
    }

    private void partialReverse(String key) {
        if (!runPaused) {
            say("hint", tr("обратно по проеханному — сначала пауза (пробел), потом r или t",
                    "to drive back what was done, pause first (space), then r or t"));
            return;
        }
        if (partialPending) {
            say("hint", tr("уже останавливаю прогон и поворачиваю обратно", "already stopping the run and turning back"));
            return;
        }
        String rmode = ("r".equals(key) || "R".equals(key)) ? "back" : "front";
        boolean dropPauses = Character.isUpperCase(key.charAt(0));
        String source = runSource;
        ProgramEditor ed = "once".equals(source) ? runEditor : editor;
        List<Step> done;
        synchronized (runDone) {
            done = Program.copy(runDone);
        }
        List<Step> steps = Program.partialReverseSteps(done, ed, rmode, runCurrent, runProgress, dropPauses,
                Protocol.numberByColor(runLed));
        boolean anyMove = false;
        for (Step s : steps) if (Program.isMove(s.kind)) anyMove = true;
        if (!anyMove) {
            say("warn", tr("возвращаться некуда: робот ещё не проехал ни одного движения",
                    "nothing to drive back: the robot has not moved yet"));
            return;
        }
        RunPlan plan = new RunPlan(steps, ed.speed, 1, rmode, dropPauses, true, ed, source, resumeInfoFromRun());
        runAbort = "partial";
        partialPending = true;
        say("run", tr("останавливаю прогон — сейчас повезу обратно по проеханному",
                "stopping the run — driving back over what was done"));
        afterRunStops(plan);
    }

    /** Дождаться остановки старого прогона (в фоне) и запустить следующий (_finish_partial). */
    private void afterRunStops(final RunPlan plan) {
        final Thread task = runThread;
        if (task == null || !task.isAlive()) {
            launchRun(plan);
            return;
        }
        Thread waiter = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    task.join(3000);
                } catch (InterruptedException ignored) {
                }
                final boolean stuck = task.isAlive();
                post(new Runnable() {
                    @Override public void run() {
                        if (stuck) {
                            if (!partialPending) return;
                            runThread = null;
                            runPlan = null;
                            runAbort = null;
                            runRep = 1;
                            runPaused = false;
                            partialPending = false;
                            runSource = "editor";
                            runEditor = editor;
                            mode = "remote";
                            say("warn", tr("прогон не остановился — сброшен; проверьте робота",
                                    "the run did not stop — it was reset; check the robot"));
                            return;
                        }
                        if (!partialPending) return;
                        if (!isConnected()) {
                            partialPending = false;
                            say("warn", tr("связь с роботом потеряна — следующий прогон не начат",
                                    "the robot is no longer connected — the next run was not started"));
                            return;
                        }
                        launchRun(plan);
                    }
                });
            }
        }, "apitor-partial");
        waiter.setDaemon(true);
        waiter.start();
    }

    // ================================================================ файлы
    private void openSavePrompt() {
        if (editor.isEmpty()) {
            say("warn", tr("нечего сохранять — программа пуста", "nothing to save — the program is empty"));
            return;
        }
        stopIfMoving(tr("сохранение программы", "saving the program"));
        String stamp = new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(new Date());
        String def = programName != null ? programName : defaultFileName(stamp);
        Prompt p = new Prompt();
        p.kind = "save";
        p.def = def;
        p.title = tr("имя файла", "file name") + " [" + def + "]";
        prompt = p;
    }

    private String defaultFileName(String stamp) {
        if (editor.hasTimed()) return tr("макрос-" + stamp + ".txt", "macro-" + stamp + ".txt");
        return tr("программа-" + stamp + ".txt", "program-" + stamp + ".txt");
    }

    static String sanitizeName(String name) {
        name = name.trim().replace("/", "_").replace("\\", "_").replace("\u0000", "");
        if (name.length() > 80) name = name.substring(0, 80);
        if (name.isEmpty()) name = "program.txt";
        if (!name.toLowerCase(Locale.ROOT).endsWith(".txt")) name += ".txt";
        return name;
    }

    private void writeProgramFile(String name) {
        File path = new File(programDir, name);
        try {
            writeText(path, editor.serialize());
        } catch (IOException exc) {
            say("err", tr("не удалось сохранить: " + exc.getMessage(), "could not save: " + exc.getMessage()));
            return;
        }
        programName = name;
        int n = editor.steps.size();
        say("save", tr("сохранено: " + path + " (" + n + " " + stepsWord(n) + ")", "saved: " + path + " (" + n + " " + stepsWord(n) + ")"));
    }

    public boolean loadProgramFile(File path, boolean announce, String target) {
        String text;
        try {
            text = readText(path);
        } catch (IOException exc) {
            say("err", tr("не прочитать " + path + ": " + exc.getMessage(), "cannot read " + path + ": " + exc.getMessage()));
            return false;
        }
        Program.Parsed parsed = Program.parse(text, maxSteps);
        if (!parsed.errors.isEmpty()) {
            reportErrors(path.getName(), parsed.errors);
            return false;
        }
        ProgramEditor ed = "once".equals(target) ? onceEditor : editor;
        ed.setProgram(parsed.steps, parsed.repeat, parsed.speed);
        int n = parsed.steps.size();
        if ("once".equals(target)) {
            if (announce) {
                say("load", tr("загружено разово: " + path.getName() + " (" + n + " " + stepsWord(n) + " · скор. " + ed.speed + ")",
                        "loaded one-time: " + path.getName() + " (" + n + " " + stepsWord(n) + " · speed " + ed.speed + ")"));
                if ("once".equals(mode)) {
                    say("prog", ed.line());
                } else {
                    say("hint", tr("o — открыть разовую программу · Enter — проехать один раз",
                            "o — open the one-time program · Enter — drive once"));
                }
            }
            return true;
        }
        speed = editor.speed;
        programName = path.getName();
        if (announce) {
            say("load", tr("загружено: " + path.getName() + " (" + n + " " + stepsWord(n) + " · скор. " + editor.speed + ")",
                    "loaded: " + path.getName() + " (" + n + " " + stepsWord(n) + " · speed " + editor.speed + ")"));
            if ("editor".equals(mode)) {
                say("prog", editor.line());
            } else {
                say("hint", tr("Enter — запустить · r/t — обратно · p — редактор", "Enter — run · r/t — drive back · p — editor"));
            }
        }
        return true;
    }

    /** Файлы программ для списка g (без _черновиков), по имени. */
    public List<File> programFiles() {
        List<File> files = new ArrayList<File>();
        File[] all = programDir.listFiles();
        if (all != null) {
            for (File f : all) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".txt") && !f.getName().startsWith("_")) {
                    files.add(f);
                }
            }
        }
        Collections.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().toLowerCase(Locale.ROOT).compareTo(b.getName().toLowerCase(Locale.ROOT));
            }
        });
        return files;
    }

    private void openLoadPrompt(String target) {
        stopIfMoving(tr("загрузка программы", "loading a program"));
        List<File> files = programFiles();
        if (files.isEmpty()) {
            say("load", tr("нет сохранённых программ (" + programDir + ")", "no saved programs (" + programDir + ")"));
            return;
        }
        List<File> shown = new ArrayList<File>(files.subList(0, Math.min(12, files.size())));
        say("load", tr("программы (" + programDir + "):", "programs (" + programDir + "):"));
        for (int i = 0; i < shown.size(); i++) {
            say("load", "  " + (i + 1) + ") " + shown.get(i).getName() + " — " + describeFile(shown.get(i)));
        }
        if (files.size() > shown.size()) {
            int more = files.size() - shown.size();
            say("load", tr("…и ещё " + more, "…and " + more + " more"));
        }
        Prompt p = new Prompt();
        p.kind = "load";
        p.files = shown;
        p.target = target;
        p.title = tr("номер", "number");
        prompt = p;
    }

    public String describeFile(File path) {
        String text;
        try {
            text = readText(path);
        } catch (IOException e) {
            return tr("не прочитать", "unreadable");
        }
        Program.Parsed parsed = Program.parse(text, maxSteps);
        if (!parsed.errors.isEmpty()) return tr("ошибка", "error");
        if (parsed.steps.isEmpty()) return tr("пусто", "empty");
        int n = parsed.steps.size();
        if (Program.stepsAreTimed(parsed.steps)) return tr("макрос · " + n + " " + stepsWord(n), "macro · " + n + " " + stepsWord(n));
        return n + " " + stepsWord(n);
    }

    private static boolean printable(String s) {
        if (s.length() != 1) return false;
        char c = s.charAt(0);
        return !Character.isISOControl(c) && Character.isDefined(c);
    }

    private boolean handlePromptKey(String item) {
        Prompt p = prompt;
        if (p == null) return true;
        if ("\u0003".equals(item)) return false;
        if ("save".equals(p.kind)) {
            if ("esc".equals(item)) {
                prompt = null;
                say("save", tr("отменено", "cancelled"));
            } else if ("enter".equals(item) || "s-enter".equals(item)) {
                String name = sanitizeName(p.text.trim().isEmpty() ? p.def : p.text.trim());
                prompt = null;
                if (new File(programDir, name).exists()) {
                    Prompt c = new Prompt();
                    c.kind = "confirm";
                    c.name = name;
                    c.title = tr("«" + name + "» уже есть — перезаписать? y/n", "«" + name + "» already exists — overwrite? y/n");
                    prompt = c;
                } else {
                    writeProgramFile(name);
                }
            } else if ("backspace".equals(item)) {
                if (!p.text.isEmpty()) p.text = p.text.substring(0, p.text.length() - 1);
            } else if (printable(item)) {
                p.text += item;
            }
            return true;
        }
        if ("confirm".equals(p.kind)) {
            String name = p.name;
            prompt = null;
            if ("y".equals(item) || "Y".equals(item) || "д".equals(item) || "Д".equals(item)
                    || "н".equals(item) || "Н".equals(item)) {
                writeProgramFile(name);
            } else {
                say("save", tr("отменено", "cancelled"));
            }
            return true;
        }
        if ("load".equals(p.kind)) {
            if ("esc".equals(item)) {
                prompt = null;
                say("load", tr("отменено", "cancelled"));
            } else if ("enter".equals(item) || "s-enter".equals(item)) {
                String text = p.text;
                int number = -1;
                if (!text.isEmpty() && text.length() < 6 && text.matches("[0-9]+")) number = Integer.parseInt(text);
                if (number >= 1 && number <= p.files.size()) {
                    File chosen = p.files.get(number - 1);
                    prompt = null;
                    loadProgramFile(chosen, true, p.target);
                } else {
                    say("warn", tr("нет такого номера", "no such number"));
                }
            } else if ("backspace".equals(item)) {
                if (!p.text.isEmpty()) p.text = p.text.substring(0, p.text.length() - 1);
            } else if (item.length() == 1 && Character.isDigit(item.charAt(0))) {
                p.text += item;
            }
            return true;
        }
        return true;
    }

    // ================================================================ журнал и черновик
    private void journalWrite(String result, int steps, double planned, double actual, String name) {
        if (!journal) return;
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date());
        String nm = name != null ? name : (programName != null ? programName : tr("(без имени)", "(unnamed)"));
        String line = stamp + " · " + nm + " · " + steps + " " + stepsWord(steps) + " · "
                + tr("план", "plan") + " " + Tr.fixed(planned, 2) + " " + tr("с", "s") + " · "
                + tr("факт", "actual") + " " + Tr.fixed(actual, 2) + " " + tr("с", "s") + " · " + result;
        try {
            File parent = journalFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("mkdir " + parent);
            OutputStream os = new FileOutputStream(journalFile, true);
            try {
                os.write((line + "\n").getBytes("UTF-8"));
            } finally {
                os.close();
            }
        } catch (IOException exc) {
            dbg("журнал не записался: " + exc);
        }
    }

    /** Черновик программы p: пишется при выходе и при уходе приложения в фон. */
    public synchronized void autosaveDraft() {
        if (!autosave) return;
        File draft = new File(programDir, DRAFT_FILE);
        try {
            if (!editor.isEmpty()) {
                writeText(draft, editor.serialize());
            } else if (draftLoaded && draft.exists()) {
                if (!draft.delete()) dbg("черновик не стереть");
            }
        } catch (IOException exc) {
            dbg("черновик не сохранился: " + exc);
        }
    }

    // ================================================================ прогон
    private void onRunKey(boolean dropPauses, String source) {
        if (source == null) source = "once".equals(mode) ? "once" : "editor";
        ProgramEditor ed = "once".equals(source) ? onceEditor : editor;
        if (ed.isEmpty()) {
            if ("once".equals(source)) {
                say("warn", tr("разовая программа пуста — наберите шаги (o)", "the one-time program is empty — enter steps (o)"));
            } else {
                say("warn", tr("программы нет — запишите макрос (m) или наберите шаги (p)",
                        "no program — record a macro (m) or enter steps (p)"));
            }
            return;
        }
        startProgramRun(false, null, dropPauses, source);
    }

    private void onReverseKey(String action) {
        String source = "once".equals(mode) ? "once" : "editor";
        ProgramEditor ed = "once".equals(source) ? onceEditor : editor;
        if (ed.isEmpty()) {
            if ("once".equals(source)) {
                say("warn", tr("разовая программа пуста — обращать нечего (наберите шаги)",
                        "the one-time program is empty — nothing to reverse"));
            } else {
                say("warn", tr("обратный проезд нечего выполнять — сначала запишите макрос (m) или программу (p)",
                        "nothing to reverse — record a macro (m) or make a program (p) first"));
            }
            return;
        }
        String rmode = action.startsWith("rev_back") ? "back" : "front";
        startProgramRun(false, rmode, action.endsWith("_np"), source);
    }

    private void startProgramRun(boolean fromEditor, String rev, boolean dropPauses, String source) {
        if (runThread != null && runThread.isAlive()) return;
        if (recording) {
            say("rec", tr("идёт запись макроса — сначала Esc или n (стоп)", "a macro is being recorded — press Esc or n first"));
            return;
        }
        ProgramEditor ed = "once".equals(source) ? onceEditor : editor;
        if (ed.isEmpty()) {
            if (fromEditor) {
                if ("once".equals(source)) {
                    say("warn", tr("разовая программа пуста — добавьте шаги (w/a/s/d)", "the one-time program is empty — add steps (w/a/s/d)"));
                } else {
                    say("warn", tr("программа пуста — добавьте шаги (w/a/s/d)", "the program is empty — add steps (w/a/s/d)"));
                }
            }
            return;
        }
        if (!isConnected()) {
            warnNotConnected();
            return;
        }
        List<Step> steps = Program.copy(ed.steps);
        if (rev != null) {
            steps = Program.reversedSteps(ed, rev, dropPauses, Protocol.numberByColor(ledColor), null);
            if (steps.isEmpty()) {
                say("warn", tr("обратный проезд пуст: в программе одни паузы", "nothing to drive back: the program is all pauses"));
                return;
            }
        } else if (dropPauses) {
            List<Step> kept = new ArrayList<Step>();
            for (Step s : steps) if (!"pause".equals(s.kind)) kept.add(s);
            steps = kept;
            if (steps.isEmpty()) {
                say("warn", tr("в программе одни паузы — ехать некуда", "the program is all pauses — nothing to drive"));
                return;
            }
        }
        ResumeInfo origin = null;
        if (rev != null) {
            origin = new ResumeInfo(ed.steps, ed.steps.size(), 0.0, ed, source, ed.speed,
                    Protocol.numberByColor(ledColor), 1, 1);
        }
        launchRun(new RunPlan(steps, ed.speed, rev != null ? 1 : Math.max(1, ed.repeat), rev, dropPauses,
                false, ed, source, origin));
    }

    private void launchRun(RunPlan plan) {
        runPlan = plan;
        runEditor = plan.editor != null ? plan.editor : editor;
        runSource = plan.source;
        partialPending = false;
        speed = plan.speed;
        runPaused = false;
        runAbort = null;
        runTotal = plan.steps.size();
        double planned = 0;
        for (Step s : plan.steps) planned += runEditor.stepSeconds(s);
        runPlanned = planned * Math.max(1, plan.repeat);
        runStep = 0;
        runRep = 1;
        synchronized (runDone) {
            runDone.clear();
        }
        runCurrent = null;
        runProgress = 0.0;
        runStarted = now();
        mode = "run";
        final RunPlan p = plan;
        runThread = new Thread(new Runnable() {
            @Override public void run() {
                runWorker(p);
            }
        }, "apitor-run");
        runThread.setDaemon(true);
        runThread.start();
    }

    private void checkRun() {
        if (runAbort != null) throw new RunAbort();
        if (!isConnected()) {
            runAbort = "remote";
            throw new RunAbort();
        }
    }

    private void tick(double seconds) {
        sleep(seconds);
    }

    private void sleepChecked(double duration) {
        double left = duration;
        double deadline = now() + left;
        while (left > 0) {
            checkRun();
            runProgress = duration - left;
            if (runPaused) {
                tick(RUN_TICK);
                deadline = now() + left;
                continue;
            }
            left = deadline - now();
            if (left > 0) tick(Math.min(RUN_TICK, left));
        }
    }

    private void runMotion(String mv, double duration, int sp) {
        double left = duration;
        boolean sent = false;
        double deadline = 0.0;
        try {
            while (left > 0) {
                checkRun();
                runProgress = duration - left;
                if (runPaused) {
                    if (sent) {
                        call(Protocol.stopAll());
                        sent = false;
                        left = Math.max(0.0, deadline - now());
                    }
                    tick(RUN_TICK);
                    continue;
                }
                if (!sent) {
                    if (!rawDrive(mv, sp)) {
                        runAbort = "remote";
                        throw new RunAbort();
                    }
                    sent = true;
                    deadline = now() + left;
                }
                left = deadline - now();
                if (left > 0) tick(Math.min(RUN_TICK, left));
            }
        } finally {
            if (sent && isConnected()) call(Protocol.stopAll());
        }
    }

    private void ledFlash(int color, double seconds, int restore) {
        if (!isConnected()) return;
        if (!call(Protocol.led(color))) return;
        sleep(seconds);
        if (isConnected()) call(Protocol.led(restore));
    }

    private void runWorker(RunPlan plan) {
        double started = now();
        ProgramEditor ed = plan.editor != null ? plan.editor : editor;
        List<Step> steps = plan.steps;
        int total = steps.size();
        int repeat = plan.repeat;
        int sp = plan.speed;
        double planned = 0;
        for (Step s : steps) planned += ed.stepSeconds(s);
        planned *= repeat;
        String journalName;
        int prevLed;
        int[] runLedBox = new int[1];
        synchronized (this) {
            runPlanned = planned;
            journalName = "once".equals(plan.source) ? tr("(разово)", "(one-time)") : null;
            prevLed = ledColor;
            runLedBox[0] = ledColor;
            runTotal = total;
            runStep = 0;
            runRep = 1;
            synchronized (runDone) {
                runDone.clear();
            }
            runCurrent = null;
            runProgress = 0.0;
            runLed = runLedBox[0];
            String head = tr("старт: " + total + " " + stepsWord(total) + " · скор. " + sp,
                    "start: " + total + " " + stepsWord(total) + " · speed " + sp);
            if ("back".equals(plan.rev)) {
                head += plan.partial ? tr(" · реверс проеханной части (задним ходом)", " · reversed: the part already done (driving backwards)")
                        : tr(" · реверс задним ходом", " · reversed (driving backwards)");
            } else if ("front".equals(plan.rev)) {
                head += plan.partial ? tr(" · реверс проеханной части (робот развёрнут)", " · reversed: the part already done (robot turned around)")
                        : tr(" · реверс передом (робот развёрнут)", " · reversed (robot turned around)");
            } else if (plan.partial) {
                head += tr(" · продолжение с места", " · resumed from here");
            } else if (Program.stepsAreTimed(steps)) {
                head += tr(" · макрос", " · macro");
            }
            if ("once".equals(plan.source)) head += tr(" · разово", " · one-time");
            if (plan.dropPauses) head += tr(" · без пауз", " · without pauses");
            if (repeat > 1) head += tr(" · повтор " + repeat, " · repeat " + repeat);
            say("run", head);
            say("hint", tr("пробел — пауза/продолжить, на паузе Enter — с места, "
                            + "r/t — обратно по проеханному, Esc — стоп",
                    "space — pause/resume, Enter when paused — from here, "
                            + "r/t — drive back what was done, Esc — stop"));
            changed();
        }
        ledFlash(Protocol.GREEN, 0.35, runLedBox[0]);
        boolean finished = false;
        try {
            for (int rep = 1; rep <= repeat; rep++) {
                runRep = rep;
                for (int idx = 1; idx <= total; idx++) {
                    Step step = steps.get(idx - 1);
                    runStep = idx;
                    checkRun();
                    String suffix = repeat > 1 ? tr(" · повтор " + rep + "/" + repeat, " · repeat " + rep + "/" + repeat) : "";
                    say("run", "▶ " + Program.stepText(step) + suffix);
                    runCurrent = step;
                    runProgress = 0.0;
                    synchronized (this) {
                        changed();
                    }
                    if ("color".equals(step.kind)) {
                        runLedBox[0] = Protocol.colorByNumber(step.value);
                        runLed = runLedBox[0];
                        if (!call(Protocol.led(runLedBox[0]))) {
                            runAbort = "remote";
                            throw new RunAbort();
                        }
                    } else if ("blink".equals(step.kind)) {
                        double blinkDone = 0.0;
                        for (int b = 0; b < step.value; b++) {
                            if (!call(Protocol.led(Protocol.OFF))) {
                                runAbort = "remote";
                                throw new RunAbort();
                            }
                            sleepChecked(blinkTime);
                            blinkDone += blinkTime;
                            runProgress = blinkDone;
                            if (!call(Protocol.led(runLedBox[0]))) {
                                runAbort = "remote";
                                throw new RunAbort();
                            }
                            sleepChecked(blinkTime);
                            blinkDone += blinkTime;
                            runProgress = blinkDone;
                        }
                    } else if ("speed".equals(step.kind)) {
                        sp = Tr.clamp(step.value, Program.SPEED_MIN, Program.SPEED_MAX);
                        synchronized (this) {
                            speed = sp;
                        }
                    } else if ("pause".equals(step.kind)) {
                        sleepChecked(ed.stepSeconds(step));
                    } else {
                        runMotion(step.kind, ed.stepSeconds(step), sp);
                    }
                    synchronized (runDone) {
                        runDone.add(step);
                    }
                    runCurrent = null;
                    runProgress = 0.0;
                }
            }
            finished = true;
        } catch (RunAbort ignored) {
        } catch (RuntimeException exc) {
            dbg("программа упала: " + exc);
        }
        double elapsed = now() - started;
        if (isConnected()) call(Protocol.stopAll());
        if (finished) {
            ledFlash(Protocol.GREEN, 0.15, runLedBox[0]);
            ledFlash(Protocol.GREEN, 0.15, runLedBox[0]);
            synchronized (this) {
                speed = sp;
                mode = "remote";
                say("run", tr("готово: " + total + " " + stepsWord(total) + " за " + Tr.fixed(elapsed, 2) + " с (план " + Tr.fixed(planned, 2) + " с)",
                        "done: " + total + " " + stepsWord(total) + " in " + Tr.fixed(elapsed, 2) + " s (planned " + Tr.fixed(planned, 2) + " s)"));
                if ("once".equals(plan.source)) {
                    say("hint", tr("разовая программа больше не в памяти · Enter — программа из p · p — редактор",
                            "the one-time program is gone · Enter — the p program · p — editor"));
                } else {
                    say("hint", tr("Enter — ещё раз · r — назад · t — развернув робота · p — редактор",
                            "Enter — again · r — back · t — robot turned · p — editor"));
                }
                journalWrite(tr("готово", "done"), total, planned, elapsed, journalName);
            }
        } else {
            ledFlash(Protocol.RED, 0.35, prevLed);
            synchronized (this) {
                String result;
                String abort = runAbort;
                int st = runStep;
                if ("editor".equals(abort)) {
                    mode = "editor";
                    say("run", tr("прервано на шаге " + st + " из " + total + " — режим программы",
                            "aborted at step " + st + " of " + total + " — program mode"));
                    say("prog", editor.line());
                    result = tr("прервано на шаге " + st + "/" + total, "aborted at step " + st + "/" + total);
                } else if ("partial".equals(abort)) {
                    mode = "remote";
                    say("run", tr("пауза на шаге " + st + " из " + total + " — везу обратно по проеханному",
                            "paused at step " + st + " of " + total + " — driving back what was done"));
                    result = tr("пауза на шаге " + st + "/" + total, "paused at step " + st + "/" + total);
                } else if ("resume".equals(abort)) {
                    mode = "remote";
                    say("run", tr("пауза на шаге " + st + " из " + total + " — продолжаю с места",
                            "paused at step " + st + " of " + total + " — continuing from here"));
                    result = tr("продолжение с шага " + st + "/" + total, "continued from step " + st + "/" + total);
                } else {
                    mode = "remote";
                    say("run", tr("прервано на шаге " + st + " из " + total + " — пульт",
                            "aborted at step " + st + " of " + total + " — remote"));
                    result = tr("прервано на шаге " + st + "/" + total, "aborted at step " + st + "/" + total);
                }
                journalWrite(result, total, planned, elapsed, journalName);
            }
        }
        synchronized (this) {
            ledColor = prevLed;
        }
        if (isConnected()) call(Protocol.led(prevLed));
        synchronized (this) {
            if ("once".equals(plan.source) && !"partial".equals(runAbort) && !"resume".equals(runAbort)) {
                onceEditor.clear();
            }
            runPaused = false;
            runAbort = null;
            runPlan = null;
            runRep = 1;
            runSource = "editor";
            runEditor = editor;
            if (runThread == Thread.currentThread()) runThread = null;
            changed();
        }
    }

    // ================================================================ снимок для экрана
    /** Всё, что рисует интерфейс (как статус-строка и рамки TUI). */
    public static final class Status {
        public String robotName, product, mode, move, programName, programLine, onceLine, hint, programText;
        public boolean programEmpty = true, onceEmpty = true;
        public boolean connected, connecting, latched, keyState, recording, paused, boost, lowPower, sim, closed;
        public int speed, led, recSteps;
        public Integer m3;
        public Prompt prompt;
        public int runStep, runTotal, runRep, runRepeat;
        public double runPlanned, runElapsed, runFraction;
        public String runCurrent;
        public String runSourceName;
        public boolean externalEditor;
    }

    private Status buildStatus() {
        Status s = new Status();
        s.robotName = profile.name;
        s.product = profile.product;
        s.mode = mode;
        s.move = move;
        s.programName = programName;
        s.programLine = editor.line();
        s.onceLine = onceEditor.line();
        s.programText = editor.serialize();
        s.programEmpty = editor.isEmpty();
        s.onceEmpty = onceEditor.isEmpty();
        s.hint = keysHint();
        s.connected = isConnected();
        s.connecting = isConnecting();
        s.latched = latched;
        s.keyState = keyState;
        s.recording = recording;
        s.recSteps = macro.steps.size();
        s.paused = runPaused;
        s.boost = boostSpeed != null;
        s.lowPower = lowPower;
        s.sim = sim;
        s.closed = closed;
        s.speed = speed;
        Integer led = Protocol.numberByColor("run".equals(mode) ? runLed : ledColor);
        s.led = led == null ? 0 : led;
        s.m3 = m3Dir;
        s.externalEditor = externalEditor;
        if (prompt != null) {
            Prompt p = new Prompt();
            p.kind = prompt.kind;
            p.text = prompt.text;
            p.def = prompt.def;
            p.title = prompt.title;
            p.name = prompt.name;
            p.files = prompt.files;
            p.target = prompt.target;
            s.prompt = p;
        }
        RunPlan plan = runPlan;
        if ("run".equals(mode) && plan != null) {
            s.runStep = runStep;
            s.runTotal = runTotal;
            s.runRep = runRep;
            s.runRepeat = plan.repeat;
            s.runPlanned = runPlanned;
            s.runElapsed = now() - runStarted;
            Step cur = runCurrent;
            s.runCurrent = cur == null ? null : Program.stepText(cur);
            double done = 0;
            for (int i = 0; i < Math.min(runStep - 1, plan.steps.size()); i++) done += runEditor.stepSeconds(plan.steps.get(i));
            double per = 0;
            for (Step st : plan.steps) per += runEditor.stepSeconds(st);
            double all = per * Math.max(1, plan.repeat);
            double sofar = per * (runRep - 1) + done + (cur == null ? 0 : runProgress);
            s.runFraction = all <= 0 ? (runTotal == 0 ? 0 : (double) runStep / runTotal) : Math.min(1.0, sofar / all);
            s.runSourceName = plan.source;
        }
        return s;
    }

    // ================================================================ файлы (UTF-8)
    public static String readText(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            String s = new String(buf.toByteArray(), "UTF-8");
            if (s.startsWith("\uFEFF")) s = s.substring(1);
            return s;
        } finally {
            in.close();
        }
    }

    public static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        OutputStream os = new FileOutputStream(f);
        try {
            os.write(text.getBytes("UTF-8"));
        } finally {
            os.close();
        }
    }
}
