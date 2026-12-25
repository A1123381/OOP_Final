package com.exambattle.server;

import com.exambattle.common.protocol.ErrorCode;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.bank.ExamRequest;
import com.exambattle.common.protocol.bank.ExamSummary;
import com.exambattle.common.protocol.bank.OptionData;
import com.exambattle.common.protocol.bank.QuestionData;
import com.exambattle.common.protocol.bank.QuestionRequest;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.bank.SubjectList;
import com.exambattle.common.protocol.game.GameOver;
import com.exambattle.common.protocol.game.GameQuestion;
import com.exambattle.common.protocol.game.QuestionResult;
import com.exambattle.common.protocol.game.StartGameRequest;
import com.exambattle.common.protocol.game.SubmitAnswerRequest;
import com.exambattle.common.protocol.payload.GuestLoginRequest;
import com.exambattle.common.protocol.payload.JoinRoomRequest;
import com.exambattle.common.protocol.payload.LoginOk;
import com.exambattle.common.protocol.payload.LoginRequest;
import com.exambattle.common.protocol.payload.RoomLeaveReason;
import com.exambattle.common.protocol.payload.RoomPlayerJoined;
import com.exambattle.common.protocol.payload.RoomPlayerLeft;
import com.exambattle.common.protocol.payload.RoomState;
import com.exambattle.common.protocol.payload.UserInfo;
import com.exambattle.common.protocol.practice.PracticeOption;
import com.exambattle.server.dao.Repositories;
import com.exambattle.server.dao.TestRepositories;
import com.exambattle.server.game.GameTiming;
import com.exambattle.server.web.WebConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 手機網頁加入競賽（D-046）：訪客、帳號登入、QR Code 網址、權限與斷線。 */
class WebJoinTest extends ServerTestBase {

    private static final GameTiming FAST = new GameTiming(Duration.ofMillis(40), Duration.ofMillis(50),
            Duration.ofMillis(100), Duration.ofMillis(50));
    private static final WebConfig WEB = new WebConfig(0, "http://exam.test:8080/");

    private final List<WebTestClient> phones = new ArrayList<>();
    private Repositories repos;

    private void startWithWeb() throws Exception {
        repos = TestRepositories.inMemory();
        restartServer(testConfig().withGameTiming(FAST).withWeb(WEB), repos);
    }

    private WebTestClient phone() throws Exception {
        WebTestClient phone = new WebTestClient(server.webPort()).open();
        phones.add(phone);
        return phone;
    }

    @AfterEach
    void closePhones() {
        phones.forEach(WebTestClient::close);
    }

    @Test
    void withoutWebConfigNothingChanges() throws Exception {
        assertEquals(-1, server.webPort());
        assertNull(server.webUrl());
        assertNull(loggedIn("teacher").createRoom().joinUrl(), "沒有開手機網頁時不帶加入網址");
    }

    @Test
    void roomStateCarriesJoinUrlAndPageIsServed() throws Exception {
        startWithWeb();
        assertEquals("http://exam.test:8080", server.webUrl(), "去掉結尾的 /");
        RoomState room = loggedIn("teacher").createRoom();
        assertEquals("http://exam.test:8080/join/" + room.roomCode(), room.joinUrl());

        try (WebTestClient web = new WebTestClient(server.webPort())) {
            HttpResponse<String> page = web.get("/join/" + room.roomCode());
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("Exam Battle"));
            assertEquals(200, web.get("/").statusCode());
            assertEquals(404, web.get("/admin").statusCode());
            assertEquals(404, web.get("/api/events?token=0123456789abcdef0123456789abcdef").statusCode());
        }
    }

    @Test
    void guestJoinsPlaysAndHasNoWrongBook() throws Exception {
        startWithWeb();
        TestClient owner = loggedIn("teacher");
        long examId = createExam(owner);
        String code = owner.createRoom().roomCode();

        WebTestClient phone = phone();
        UserInfo guest = phone.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("  小明 "), MessageType.LOGIN_OK)
                .payloadAs(LoginOk.class).user();
        assertTrue(guest.userId() < 0, "訪客的 userId 是負數");
        assertEquals("guest-" + -guest.userId(), guest.username());
        assertEquals("小明", guest.displayName());

        RoomState joined = phone.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code.toLowerCase()),
                MessageType.ROOM_STATE).payloadAs(RoomState.class);
        assertEquals(List.of("teacher", guest.username()), joined.players().stream().map(UserInfo::username).toList());
        assertEquals(guest, owner.nextOfType(MessageType.ROOM_PLAYER_JOINED).payloadAs(RoomPlayerJoined.class).player());

        owner.request(MessageType.START_GAME, new StartGameRequest(examId, null, false, null, 10),
                MessageType.GAME_STARTED);
        phone.nextOfType(MessageType.GAME_STARTED);

        // 第 1 題兩人都答錯；第 2 題房主答對、訪客答錯
        GameQuestion q1 = phone.nextOfType(MessageType.GAME_QUESTION).payloadAs(GameQuestion.class);
        phone.request(MessageType.SUBMIT_ANSWER, submit(q1, "1"), MessageType.ANSWER_ACCEPTED);
        phone.expectError(MessageType.SUBMIT_ANSWER, submit(q1, "2"), ErrorCode.ALREADY_ANSWERED);
        owner.request(MessageType.SUBMIT_ANSWER, submit(q1, "1"), MessageType.ANSWER_ACCEPTED);
        QuestionResult r1 = phone.nextOfType(MessageType.QUESTION_RESULT).payloadAs(QuestionResult.class);
        assertEquals(0, r1.you().points());

        GameQuestion q2 = phone.nextOfType(MessageType.GAME_QUESTION).payloadAs(GameQuestion.class);
        owner.request(MessageType.SUBMIT_ANSWER, submit(q2, "4"), MessageType.ANSWER_ACCEPTED);
        phone.request(MessageType.SUBMIT_ANSWER, submit(q2, "5"), MessageType.ANSWER_ACCEPTED);

        GameOver guestOver = phone.nextOfType(MessageType.GAME_OVER).payloadAs(GameOver.class);
        assertEquals(0, guestOver.wrongAdded(), "訪客沒有錯題本");
        assertEquals(List.of("teacher", guest.username()),
                guestOver.leaderboard().stream().map(e -> e.player().username()).toList());
        assertEquals(1, owner.nextOfType(MessageType.GAME_OVER).payloadAs(GameOver.class).wrongAdded());

        // 錯題本依玩家順序在背景寫入：房主的寫好之後，訪客的若有寫也已經寫了
        long ownerId = guestOver.leaderboard().get(0).player().userId();
        for (int i = 0; i < 100 && repos.wrongs().list(ownerId, null).isEmpty(); i++) {
            Thread.sleep(20);
        }
        assertEquals(1, repos.wrongs().list(ownerId, null).size());
        Thread.sleep(100);
        assertTrue(repos.wrongs().list(guest.userId(), null).isEmpty(), "訪客的錯題不寫入資料庫");

        // 競賽紀錄（D-047）：訪客以暱稱列出，沒有 userId
        var record = repos.gameRecords().listByHost(ownerId);
        for (int i = 0; i < 100 && record.isEmpty(); i++) {
            Thread.sleep(20);
            record = repos.gameRecords().listByHost(ownerId);
        }
        var players = repos.gameRecords().find(record.get(0).id()).orElseThrow().players();
        var guestRow = players.stream().filter(p -> p.guest()).findFirst().orElseThrow();
        assertEquals("小明", guestRow.displayName());
        assertEquals(null, guestRow.userId());
        assertEquals(List.of(false, false), guestRow.answers().stream().map(a -> a.correct()).toList());
        phone.expectError(MessageType.LIST_GAME_RECORDS, null, ErrorCode.UNKNOWN_TYPE);
    }

    @Test
    void guestNicknameMustBeUniqueInRoom() throws Exception {
        startWithWeb();
        TestClient owner = loggedIn("teacher");
        String code = owner.createRoom().roomCode();

        WebTestClient amy = phone();
        amy.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("Amy"), MessageType.LOGIN_OK);
        amy.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code), MessageType.ROOM_STATE);

        WebTestClient other = phone();
        long id = other.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("amy"), MessageType.LOGIN_OK)
                .payloadAs(LoginOk.class).user().userId();
        other.expectError(MessageType.JOIN_ROOM, new JoinRoomRequest(code), ErrorCode.NICKNAME_TAKEN);
        other.expectError(MessageType.GUEST_LOGIN, new GuestLoginRequest("   "), ErrorCode.INVALID_PAYLOAD);
        other.expectError(MessageType.GUEST_LOGIN, new GuestLoginRequest("x".repeat(33)), ErrorCode.INVALID_PAYLOAD);

        // 不在房間時可以改暱稱，userId 不變；進房後就不能改
        UserInfo renamed = other.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("Amy 2"), MessageType.LOGIN_OK)
                .payloadAs(LoginOk.class).user();
        assertEquals(id, renamed.userId());
        other.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code), MessageType.ROOM_STATE);
        other.expectError(MessageType.GUEST_LOGIN, new GuestLoginRequest("Amy 3"), ErrorCode.ALREADY_IN_ROOM);

        // 也不能和房主的顯示名稱相同（TEACHER）
        WebTestClient third = phone();
        third.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("teacher"), MessageType.LOGIN_OK);
        third.expectError(MessageType.JOIN_ROOM, new JoinRoomRequest(code), ErrorCode.NICKNAME_TAKEN);
    }

    @Test
    void accountCanLoginOnPhone() throws Exception {
        startWithWeb();
        String code = loggedIn("teacher").createRoom().roomCode();
        TestClient desktop = connect();
        desktop.hello();
        desktop.register("student", "Student");

        WebTestClient phone = phone();
        UserInfo user = phone.request(MessageType.LOGIN, new LoginRequest("student", TestClient.PASSWORD),
                MessageType.LOGIN_OK).payloadAs(LoginOk.class).user();
        assertEquals("student", user.username());
        assertTrue(user.userId() > 0);
        phone.expectError(MessageType.GUEST_LOGIN, new GuestLoginRequest("小明"), ErrorCode.ALREADY_LOGGED_IN);
        phone.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code), MessageType.ROOM_STATE);
        desktop.expectError(MessageType.LOGIN, new LoginRequest("student", TestClient.PASSWORD),
                ErrorCode.ALREADY_LOGGED_IN);
    }

    @Test
    void phoneCanOnlyJoinAndPlay() throws Exception {
        startWithWeb();
        WebTestClient phone = phone();
        phone.expectError(MessageType.JOIN_ROOM, new JoinRoomRequest("ABCDEF"), ErrorCode.NOT_LOGGED_IN);
        phone.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("小華"), MessageType.LOGIN_OK);
        phone.expectError(MessageType.CREATE_ROOM, null, ErrorCode.UNKNOWN_TYPE);
        phone.expectError(MessageType.LIST_EXAMS, null, ErrorCode.UNKNOWN_TYPE);
        phone.expectError(MessageType.LIST_WRONG, null, ErrorCode.UNKNOWN_TYPE);
        phone.expectError(MessageType.JOIN_ROOM, new JoinRoomRequest("ABCDEF"), ErrorCode.ROOM_NOT_FOUND);
        phone.request(MessageType.PING, null, MessageType.PONG);
        assertEquals(204, phone.post("not json"));
        assertEquals(ErrorCode.BAD_JSON, phone.nextOfType(MessageType.ERROR)
                .payloadAs(com.exambattle.common.protocol.payload.ErrorPayload.class).code());

        TestClient socket = connect();
        socket.hello();
        socket.expectError(MessageType.GUEST_LOGIN, new GuestLoginRequest("小華"), ErrorCode.UNKNOWN_TYPE);
    }

    @Test
    void byeLeavesRoomAndEndsConnection() throws Exception {
        startWithWeb();
        TestClient owner = loggedIn("teacher");
        String code = owner.createRoom().roomCode();
        WebTestClient phone = phone();
        UserInfo guest = phone.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("小明"), MessageType.LOGIN_OK)
                .payloadAs(LoginOk.class).user();
        phone.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code), MessageType.ROOM_STATE);

        phone.send(MessageType.BYE, null);
        RoomPlayerLeft left = owner.nextOfType(MessageType.ROOM_PLAYER_LEFT).payloadAs(RoomPlayerLeft.class);
        assertEquals(guest, left.player());
        assertEquals(RoomLeaveReason.DISCONNECTED, left.reason());
        assertEquals(404, phone.post("{\"type\":\"PING\",\"requestId\":\"x\",\"payload\":{}}"), "連線已結束");
    }

    @Test
    void phoneSeesRoomClosedWhenOwnerLeaves() throws Exception {
        startWithWeb();
        TestClient owner = loggedIn("teacher");
        String code = owner.createRoom().roomCode();
        WebTestClient phone = phone();
        phone.request(MessageType.GUEST_LOGIN, new GuestLoginRequest("小明"), MessageType.LOGIN_OK);
        phone.request(MessageType.JOIN_ROOM, new JoinRoomRequest(code), MessageType.ROOM_STATE);
        owner.request(MessageType.LEAVE_ROOM, null, MessageType.LEFT_ROOM);
        phone.nextOfType(MessageType.ROOM_CLOSED);
        phone.expectError(MessageType.GET_ROOM, null, ErrorCode.NOT_IN_ROOM);
    }

    private static SubmitAnswerRequest submit(GameQuestion q, String content) {
        long id = q.question().options().stream().filter(o -> o.content().equals(content)).findFirst()
                .map(PracticeOption::id).orElseThrow();
        return new SubmitAnswerRequest(q.gameId(), q.index(), List.of(id), null);
    }

    private static long createExam(TestClient owner) throws Exception {
        long math = owner.request(MessageType.LIST_SUBJECTS, null, MessageType.SUBJECTS).payloadAs(SubjectList.class)
                .subjects().stream().filter(s -> s.name().equals("數學")).findFirst().orElseThrow().id();
        long examId = owner.request(MessageType.CREATE_EXAM, new ExamRequest(null, "手機競賽", math, null, null),
                MessageType.EXAM_SAVED).payloadAs(ExamSummary.class).id();
        addChoice(owner, examId, "1 + 1", "1", "2*");
        addChoice(owner, examId, "2 + 2", "4*", "5");
        return examId;
    }

    private static void addChoice(TestClient owner, long examId, String content, String... options) throws Exception {
        List<OptionData> list = new ArrayList<>();
        for (String o : options) {
            boolean correct = o.endsWith("*");
            list.add(new OptionData(null, correct ? o.substring(0, o.length() - 1) : o, correct));
        }
        owner.request(MessageType.ADD_QUESTION, new QuestionRequest(examId, null,
                new QuestionData(null, QuestionType.SINGLE_CHOICE, content, null, list, null, false)),
                MessageType.QUESTION_SAVED);
    }
}
