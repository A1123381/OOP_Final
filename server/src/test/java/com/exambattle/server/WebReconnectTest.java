package com.exambattle.server;

import com.exambattle.common.protocol.MessageType;
import com.exambattle.server.dao.TestRepositories;
import com.exambattle.server.web.WebConfig;
import com.exambattle.server.web.WebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 手機網頁暫時斷線（D-046）：訊息先暫存，重新接上後送出；超過等待時間視為斷線。時間縮短以加快測試。 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class WebReconnectTest {

    private static final String PING = "{\"type\":\"PING\",\"requestId\":\"p\",\"payload\":{}}";

    @Test
    void messagesWaitForReconnectAndConnectionExpiresAfterGrace() throws Exception {
        ServerContext context = ServerContext.create(ServerTestBase.testConfig(), TestRepositories.inMemory(),
                Clock.systemUTC());
        WebServer web = new WebServer(new WebConfig(0, "http://exam.test"), context, Duration.ofMillis(50),
                Duration.ofMillis(1500));
        web.start();
        try (WebTestClient phone = new WebTestClient(web.port()).open()) {
            assertEquals(1, web.sessionCount());

            // 串流中斷（例如手機螢幕關閉）：等伺服器發現後再送，回應會暫存
            phone.detach();
            Thread.sleep(400);
            phone.send(MessageType.PING, null);
            phone.attach();
            phone.nextOfType(MessageType.PONG);

            // 中斷超過等待時間：視為斷線，token 失效
            phone.detach();
            for (int i = 0; i < 100 && web.sessionCount() > 0; i++) {
                Thread.sleep(50);
            }
            assertEquals(0, web.sessionCount());
            assertEquals(404, phone.post(PING));
        } finally {
            web.close();
            context.games().close();
        }
    }

    @Test
    void connectionThatNeverOpensEventsExpires() throws Exception {
        ServerContext context = ServerContext.create(ServerTestBase.testConfig(), TestRepositories.inMemory(),
                Clock.systemUTC());
        WebServer web = new WebServer(new WebConfig(0, null), context, Duration.ofMillis(50), Duration.ofMillis(300));
        web.start();
        try (WebTestClient phone = new WebTestClient(web.port()).openWithoutEvents()) {
            assertEquals(1, web.sessionCount());
            for (int i = 0; i < 100 && web.sessionCount() > 0; i++) {
                Thread.sleep(50);
            }
            assertEquals(0, web.sessionCount());
        } finally {
            web.close();
            context.games().close();
        }
    }
}
