package com.exambattle.tools;

import com.exambattle.common.protocol.Message;
import com.exambattle.common.protocol.MessageCodec;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.game.GameQuestion;
import com.exambattle.common.protocol.game.SubmitAnswerRequest;
import com.exambattle.common.protocol.payload.ErrorPayload;
import com.exambattle.common.protocol.payload.GuestLoginRequest;
import com.exambattle.common.protocol.payload.JoinRoomRequest;
import com.exambattle.common.protocol.practice.PracticeOption;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * 手機網頁壓力測試（D-046）：模擬多支手機以訪客暱稱加入房間、在競賽中隨機作答，量測延遲與錯誤。
 * 走的是和手機瀏覽器相同的 HTTP POST＋SSE（PROTOCOL 第 1.1 節）。房間要先由房主用電腦版建立，
 * 機器人加入後由房主開始競賽；每間房最多 49 個機器人（含房主 50 人）。
 *
 * <pre>java -cp tools/target/tools-1.0.0.jar com.exambattle.tools.WebLoadTest &lt;網址&gt; &lt;房間代碼[,代碼…]&gt; [人數] [加入間隔ms] [最長分鐘]</pre>
 */
public final class WebLoadTest {

    /** 測試設定。rooms 為房間代碼，機器人依序平均分配。 */
    public record Options(URI baseUrl, List<String> rooms, int players, Duration joinInterval, Duration maxDuration,
                          String namePrefix) {

        public Options {
            if (rooms.isEmpty()) {
                throw new IllegalArgumentException("至少要一個房間代碼");
            }
            if (players < 1 || players > 490) {
                throw new IllegalArgumentException("人數必須介於 1–490（伺服器最多 500 條手機連線）");
            }
            if (players > rooms.size() * 49) {
                throw new IllegalArgumentException("每個房間最多 49 個機器人（含房主 50 人），" + players + " 人需要 "
                        + (players + 48) / 49 + " 個房間");
            }
            rooms = List.copyOf(rooms);
        }
    }

    /** 測試結果，給 {@link #report} 印出或給測試檢查。 */
    public record Result(int players, int joined, int finished, Map<String, Integer> errors, Stats open, Stats login,
                         Stats join, Stats ack, Map<Integer, QuestionStats> questions, long elapsedMs) {
    }

    /** 一題：收到題目的人數、最晚比最早晚多久、送出與成功數。 */
    public record QuestionStats(int received, long spreadMs, int submitted, int accepted) {
    }

    /** 延遲統計（毫秒）。 */
    public record Stats(int count, long median, long p95, long max) {

        static Stats of(List<Long> values) {
            List<Long> sorted = new ArrayList<>(values);
            Collections.sort(sorted);
            if (sorted.isEmpty()) {
                return new Stats(0, 0, 0, 0);
            }
            return new Stats(sorted.size(), sorted.get(sorted.size() / 2),
                    sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95) - 1)),
                    sorted.get(sorted.size() - 1));
        }

        @Override
        public String toString() {
            return count == 0 ? "（無資料）" : "中位 " + median + " ms，95% " + p95 + " ms，最大 " + max + " ms（" + count + " 筆）";
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Options options;
    private final Consumer<String> log;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient http;
    private final List<Long> openTimes = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> loginTimes = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> joinTimes = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> ackTimes = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, AtomicInteger> errors = new ConcurrentHashMap<>();
    /** 題號 → 每個機器人收到的時間（nanoTime）。 */
    private final Map<Integer, List<Long>> received = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicInteger> submitted = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicInteger> accepted = new ConcurrentHashMap<>();
    private final AtomicInteger joined = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final AtomicInteger questionsSeen = new AtomicInteger(-1);
    private final CountDownLatch done;

    public WebLoadTest(Options options, Consumer<String> log) {
        this.options = options;
        this.log = log;
        this.done = new CountDownLatch(options.players());
        this.http = HttpClient.newBuilder().executor(threads).connectTimeout(Duration.ofSeconds(10))
                .version(HttpClient.Version.HTTP_1_1).build();
    }

    public Result run() throws InterruptedException {
        long start = System.nanoTime();
        List<Bot> bots = new ArrayList<>();
        for (int i = 0; i < options.players(); i++) {
            Bot bot = new Bot(i, options.rooms().get(i % options.rooms().size()));
            bots.add(bot);
            threads.execute(bot::start);
            Thread.sleep(options.joinInterval().toMillis());
        }
        boolean allDone = done.await(options.maxDuration().toMillis(), TimeUnit.MILLISECONDS);
        if (!allDone) {
            log.accept("已到最長時間 " + options.maxDuration().toMinutes() + " 分鐘，結束測試");
        }
        bots.forEach(Bot::bye);
        threads.shutdownNow();
        threads.awaitTermination(5, TimeUnit.SECONDS);

        Map<Integer, QuestionStats> perQuestion = new TreeMap<>();
        received.forEach((index, times) -> {
            List<Long> copy;
            synchronized (times) {
                copy = List.copyOf(times);
            }
            long spread = (Collections.max(copy) - Collections.min(copy)) / 1_000_000;
            perQuestion.put(index, new QuestionStats(copy.size(), spread, count(submitted, index), count(accepted, index)));
        });
        Map<String, Integer> errorCounts = new TreeMap<>();
        errors.forEach((k, v) -> errorCounts.put(k, v.get()));
        return new Result(options.players(), joined.get(), finished.get(), errorCounts, Stats.of(openTimes),
                Stats.of(loginTimes), Stats.of(joinTimes), Stats.of(ackTimes), perQuestion,
                (System.nanoTime() - start) / 1_000_000);
    }

    private static int count(Map<Integer, AtomicInteger> map, int index) {
        AtomicInteger n = map.get(index);
        return n == null ? 0 : n.get();
    }

    private void error(String key) {
        errors.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    /** 一支模擬手機。 */
    private final class Bot {

        private final int number;
        private final String room;
        private final String nickname;
        private final Map<String, Long> pending = new ConcurrentHashMap<>();
        private final AtomicInteger requestIds = new AtomicInteger();
        private volatile String token;
        private volatile boolean ended;

        Bot(int number, String room) {
            this.number = number;
            this.room = room;
            this.nickname = options.namePrefix() + String.format("%03d", number + 1);
        }

        void start() {
            try {
                long t = System.nanoTime();
                HttpResponse<String> open = http.send(post("/api/open", ""), HttpResponse.BodyHandlers.ofString());
                if (open.statusCode() != 200) {
                    fail("open 回 HTTP " + open.statusCode());
                    return;
                }
                openTimes.add(ms(t));
                token = JSON.readTree(open.body()).path("token").asText();
                threads.execute(this::listen);
                send(MessageType.GUEST_LOGIN, new GuestLoginRequest(nickname));
            } catch (IOException e) {
                fail("連線失敗：" + e.getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /** SSE：每個 data 事件是一則訊息。 */
        private void listen() {
            try {
                HttpRequest request = HttpRequest.newBuilder(url("/api/events?token=" + token))
                        .header("Accept", "text/event-stream").GET().build();
                HttpResponse<Stream<String>> response = http.send(request, HttpResponse.BodyHandlers.ofLines());
                if (response.statusCode() != 200) {
                    fail("events 回 HTTP " + response.statusCode());
                    return;
                }
                try (Stream<String> lines = response.body()) {
                    lines.filter(l -> l.startsWith("data:")).forEach(l -> {
                        try {
                            onMessage(MessageCodec.decode(l.substring(5).strip()));
                        } catch (Exception e) {
                            error("訊息格式錯誤");
                        }
                    });
                }
                if (!ended) {
                    fail("SSE 中斷");
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                // 測試結束時關閉連線也會走到這裡，那時不算錯誤
                if (!ended) {
                    fail("SSE 中斷：" + e.getClass().getSimpleName());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void onMessage(Message m) throws Exception {
            MessageType type = MessageType.fromWire(m.type()).orElse(null);
            if (type == null) {
                return;
            }
            Long sentAt = m.requestId() == null ? null : pending.remove(m.requestId());
            switch (type) {
                case LOGIN_OK -> {
                    loginTimes.add(sentAt == null ? 0 : ms(sentAt));
                    send(MessageType.JOIN_ROOM, new JoinRoomRequest(room));
                }
                case ROOM_STATE -> {
                    if (sentAt != null) {
                        joinTimes.add(ms(sentAt));
                        int n = joined.incrementAndGet();
                        if (n % 10 == 0 || n == options.players()) {
                            log.accept("已加入 " + n + " / " + options.players() + " 人");
                        }
                    }
                }
                case GAME_QUESTION -> {
                    GameQuestion q = m.payloadAs(GameQuestion.class);
                    received.computeIfAbsent(q.index(), k -> Collections.synchronizedList(new ArrayList<>()))
                            .add(System.nanoTime());
                    if (questionsSeen.getAndAccumulate(q.index(), Math::max) < q.index()) {
                        log.accept("第 " + (q.index() + 1) + " / " + q.total() + " 題開始");
                    }
                    threads.execute(() -> answer(q));
                }
                case ANSWER_ACCEPTED -> {
                    if (sentAt != null) {
                        ackTimes.add(ms(sentAt));
                    }
                    accepted.computeIfAbsent(m.payload().path("index").asInt(), k -> new AtomicInteger())
                            .incrementAndGet();
                }
                case GAME_OVER -> {
                    finished.incrementAndGet();
                    end();
                }
                case ROOM_CLOSED, KICKED -> {
                    error(type == MessageType.KICKED ? "被房主移出" : "房間解散");
                    end();
                }
                case ERROR -> {
                    ErrorPayload e = m.payloadAs(ErrorPayload.class);
                    error(e.code().name());
                    if (!isAnswerError(e)) {
                        end(); // 登入或加入房間失敗，這個機器人結束
                    }
                }
                default -> {
                    // 排行榜、進度、玩家進出等不需處理
                }
            }
        }

        /** 作答失敗（例如 TIME_UP）時繼續下一題；其他錯誤（登入、加入房間失敗）就結束。 */
        private boolean isAnswerError(ErrorPayload e) {
            return switch (e.code()) {
                case TIME_UP, ALREADY_ANSWERED, WRONG_QUESTION -> true;
                default -> false;
            };
        }

        /** 等一段隨機時間（像真人思考）後隨機作答。 */
        private void answer(GameQuestion q) {
            try {
                long max = Math.max(500, Math.min(q.durationMs() * 6 / 10, 6_000));
                Thread.sleep(ThreadLocalRandom.current().nextLong(300, max));
                List<Long> ids = new ArrayList<>(q.question().options().stream().map(PracticeOption::id).toList());
                Collections.shuffle(ids);
                SubmitAnswerRequest request;
                if (q.question().type() == QuestionType.TRUE_FALSE) {
                    request = new SubmitAnswerRequest(q.gameId(), q.index(), List.of(),
                            ThreadLocalRandom.current().nextBoolean());
                } else {
                    int k = q.question().type() == QuestionType.MULTIPLE_CHOICE
                            ? 1 + ThreadLocalRandom.current().nextInt(Math.max(1, ids.size())) : 1;
                    request = new SubmitAnswerRequest(q.gameId(), q.index(), ids.subList(0, Math.min(k, ids.size())), null);
                }
                submitted.computeIfAbsent(q.index(), x -> new AtomicInteger()).incrementAndGet();
                send(MessageType.SUBMIT_ANSWER, request);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                error("送出答案失敗：" + e.getClass().getSimpleName());
            }
        }

        private void send(MessageType type, Object payload) throws IOException, InterruptedException {
            String id = "b" + number + "-" + requestIds.incrementAndGet();
            pending.put(id, System.nanoTime());
            HttpResponse<Void> r = http.send(post("/api/send?token=" + token,
                    MessageCodec.encode(Message.of(type, id, payload))), HttpResponse.BodyHandlers.discarding());
            if (r.statusCode() != 204) {
                pending.remove(id);
                error(type + " 回 HTTP " + r.statusCode());
            }
        }

        void bye() {
            if (token == null) {
                return;
            }
            end();
            try {
                http.send(post("/api/send?token=" + token, MessageCodec.encode(Message.empty(MessageType.BYE, null))),
                        HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                // 連線可能已經結束
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void fail(String reason) {
            error(reason);
            end();
        }

        private synchronized void end() {
            if (!ended) {
                ended = true;
                done.countDown();
            }
        }
    }

    private URI url(String path) {
        String base = options.baseUrl().toString().replaceAll("/+$", "");
        return URI.create(base + path);
    }

    private HttpRequest post(String path, String body) {
        return HttpRequest.newBuilder(url(path)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** 印出結果。 */
    public static void report(Result r, Consumer<String> out) {
        out.accept("");
        out.accept("===== 結果（" + r.elapsedMs() / 1000 + " 秒） =====");
        out.accept("加入房間：" + r.joined() + " / " + r.players() + " 人；收到競賽結束：" + r.finished() + " 人");
        out.accept("開連線（POST /api/open）：" + r.open());
        out.accept("訪客登入：" + r.login());
        out.accept("加入房間：" + r.join());
        out.accept("送出答案到伺服器確認：" + r.ack());
        r.questions().forEach((i, q) -> out.accept("第 " + (i + 1) + " 題：" + q.received() + " 人收到題目（最晚比最早晚 "
                + q.spreadMs() + " ms），送出 " + q.submitted() + "，伺服器接受 " + q.accepted()));
        if (r.errors().isEmpty()) {
            out.accept("錯誤：無");
        } else {
            out.accept("錯誤：");
            r.errors().forEach((k, v) -> out.accept("  " + k + " × " + v));
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Options options;
        try {
            if (args.length < 2) {
                throw new IllegalArgumentException("缺少參數");
            }
            options = new Options(URI.create(args[0].startsWith("http") ? args[0] : "http://" + args[0]),
                    List.of(args[1].toUpperCase().split(",")),
                    args.length > 2 ? Integer.parseInt(args[2]) : 30,
                    Duration.ofMillis(args.length > 3 ? Long.parseLong(args[3]) : 200),
                    Duration.ofMinutes(args.length > 4 ? Long.parseLong(args[4]) : 15), "壓測");
        } catch (IllegalArgumentException e) {
            System.err.println("用法：WebLoadTest <網址，例如 http://140.x.x.x:6767> <房間代碼[,代碼…]> [人數=30] "
                    + "[加入間隔ms=200] [最長分鐘=15]\n" + e.getMessage());
            System.exit(2);
            return;
        }
        System.out.println("連到 " + options.baseUrl() + "，" + options.players() + " 支模擬手機加入房間 "
                + String.join("、", options.rooms()) + "。全部加入後請房主開始競賽（Ctrl+C 中止）。");
        Result result = new WebLoadTest(options, System.out::println).run();
        report(result, System.out::println);
        System.exit(0);
    }
}
