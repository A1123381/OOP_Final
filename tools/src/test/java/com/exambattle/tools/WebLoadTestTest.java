package com.exambattle.tools;

import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.bank.ExamRequest;
import com.exambattle.common.protocol.bank.ExamSummary;
import com.exambattle.common.protocol.bank.OptionData;
import com.exambattle.common.protocol.bank.QuestionData;
import com.exambattle.common.protocol.bank.QuestionRequest;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.bank.SubjectList;
import com.exambattle.common.protocol.game.StartGameRequest;
import com.exambattle.common.protocol.payload.RoomState;
import com.exambattle.server.ChatServer;
import com.exambattle.server.ServerConfig;
import com.exambattle.server.TestClient;
import com.exambattle.server.dao.TestRepositories;
import com.exambattle.server.game.GameTiming;
import com.exambattle.server.web.WebConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 90, unit = TimeUnit.SECONDS)
class WebLoadTestTest {

    /** 「1 秒」= 40 毫秒；每題 60「秒」= 2.4 秒，機器人最多想 1.44 秒。 */
    private static final GameTiming FAST = new GameTiming(Duration.ofMillis(40), Duration.ofMillis(100),
            Duration.ofMillis(100), Duration.ofMillis(200));

    @Test
    void fortyPhonesJoinAndPlayAFullGame() throws Exception {
        ServerConfig config = new ServerConfig(0, Duration.ofSeconds(30), 50, 1_000, FAST)
                .withWeb(new WebConfig(0, "http://exam.test/"));
        try (ChatServer server = new ChatServer(config, TestRepositories.inMemory());
             TestClient owner = new TestClient(portOf(server))) {
            owner.signUpAndLogin("teacher");
            long math = owner.request(MessageType.LIST_SUBJECTS, null, MessageType.SUBJECTS).payloadAs(SubjectList.class)
                    .subjects().get(0).id();
            long exam = owner.request(MessageType.CREATE_EXAM, new ExamRequest(null, "壓測卷", math, null, null),
                    MessageType.EXAM_SAVED).payloadAs(ExamSummary.class).id();
            add(owner, exam, QuestionType.SINGLE_CHOICE, "1 + 1", null, "1", "2*");
            add(owner, exam, QuestionType.MULTIPLE_CHOICE, "質數", null, "2*", "3*", "4");
            add(owner, exam, QuestionType.TRUE_FALSE, "地球是圓的", true);
            String room = owner.createRoom().roomCode();

            WebLoadTest test = new WebLoadTest(new WebLoadTest.Options(URI.create("http://127.0.0.1:" + server.webPort()),
                    List.of(room), 40, Duration.ofMillis(5), Duration.ofSeconds(60), "bot"), line -> { });
            CompletableFuture<WebLoadTest.Result> running = CompletableFuture.supplyAsync(() -> {
                try {
                    return test.run();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            for (int i = 0; i < 300; i++) {
                RoomState state = owner.request(MessageType.GET_ROOM, null, MessageType.ROOM_STATE).payloadAs(RoomState.class);
                if (state.players().size() == 41) {
                    break;
                }
                Thread.sleep(50);
            }
            owner.request(MessageType.START_GAME, new StartGameRequest(exam, null, false, null, 60),
                    MessageType.GAME_STARTED);

            WebLoadTest.Result r = running.get(60, TimeUnit.SECONDS);
            StringBuilder text = new StringBuilder();
            WebLoadTest.report(r, line -> text.append(line).append('\n'));
            assertEquals(40, r.joined(), text::toString);
            assertEquals(40, r.finished(), text::toString);
            assertTrue(r.errors().isEmpty(), text::toString);
            assertEquals(3, r.questions().size(), text::toString);
            r.questions().values().forEach(q -> {
                assertEquals(40, q.received(), text::toString);
                assertEquals(40, q.accepted(), text::toString);
            });
        }
    }

    @Test
    void reportsJoinErrorsForUnknownRoom() throws Exception {
        ServerConfig config = new ServerConfig(0, Duration.ofSeconds(30), 50, 1_000, FAST)
                .withWeb(new WebConfig(0, "http://exam.test/"));
        try (ChatServer server = new ChatServer(config, TestRepositories.inMemory())) {
            server.start();
            WebLoadTest.Result r = new WebLoadTest(new WebLoadTest.Options(
                    URI.create("http://127.0.0.1:" + server.webPort()), List.of("NOPE99"), 3, Duration.ZERO,
                    Duration.ofSeconds(20), "bot"), line -> { }).run();
            assertEquals(0, r.joined());
            assertEquals(3, r.errors().get("ROOM_NOT_FOUND"));
        }
    }

    @Test
    void optionsLimitBotsPerRoom() {
        assertThrows(IllegalArgumentException.class, () -> new WebLoadTest.Options(URI.create("http://x"),
                List.of("A"), 50, Duration.ZERO, Duration.ofSeconds(1), "b"));
        new WebLoadTest.Options(URI.create("http://x"), List.of("A", "B"), 98, Duration.ZERO, Duration.ofSeconds(1), "b");
    }

    private static int portOf(ChatServer server) throws Exception {
        server.start();
        return server.port();
    }

    private static void add(TestClient owner, long exam, QuestionType type, String content, Boolean tf,
                            String... options) throws Exception {
        List<OptionData> list = java.util.Arrays.stream(options)
                .map(o -> new OptionData(null, o.replace("*", ""), o.endsWith("*"))).toList();
        owner.request(MessageType.ADD_QUESTION, new QuestionRequest(exam, null,
                new QuestionData(null, type, content, null, list, tf, tf != null || !list.isEmpty())),
                MessageType.QUESTION_SAVED);
    }
}
