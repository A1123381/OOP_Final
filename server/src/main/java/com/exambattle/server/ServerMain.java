package com.exambattle.server;

import com.exambattle.common.protocol.Protocol;
import com.exambattle.server.dao.DataAccessException;
import com.exambattle.server.dao.Database;
import com.exambattle.server.dao.DbConfig;
import com.exambattle.server.dao.Repositories;
import com.exambattle.server.web.WebConfig;

import java.io.IOException;

/**
 * 伺服器進入點。資料庫設定見 docs/DATABASE.md；有 config/web.properties 時另外開手機網頁（D-046）。
 *
 * <pre>java -jar server/target/server-1.0.0.jar [port]</pre>
 */
public final class ServerMain {

    private ServerMain() {
    }

    public static void main(String[] args) throws IOException {
        System.setProperty("java.util.logging.SimpleFormatter.format", "%1$tT %4$s %5$s%6$s%n");

        int port = Protocol.DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("埠號必須是數字: " + args[0]);
                System.exit(2);
            }
        }

        Database database;
        try {
            database = new Database(DbConfig.load(System.getenv(), DbConfig.DEFAULT_FILE));
            database.verify();
        } catch (IllegalStateException | DataAccessException e) {
            System.err.println("資料庫設定錯誤：" + e.getMessage());
            System.err.println("設定步驟請見 docs/DATABASE.md。");
            System.exit(1);
            return;
        }

        WebConfig web;
        try {
            web = WebConfig.load(WebConfig.DEFAULT_FILE).orElse(null);
            if (web != null && web.port() == port) {
                throw new IllegalStateException("web.port 不能和伺服器埠號 " + port + " 相同");
            }
        } catch (IllegalStateException e) {
            System.err.println("手機網頁設定錯誤：" + e.getMessage());
            System.err.println("請檢查 " + WebConfig.DEFAULT_FILE + "（可參考 config/web.properties.example），或刪除它以關閉手機網頁。");
            System.exit(1);
            return;
        }

        ChatServer server = new ChatServer(ServerConfig.defaults().withPort(port).withWeb(web),
                Repositories.jdbc(database));
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "shutdown"));
        System.out.println("Exam Battle 伺服器已啟動，埠號 " + server.port() + "，按 Ctrl+C 結束。");
        if (server.webUrl() != null) {
            System.out.println("手機網頁已啟動，埠號 " + server.webPort() + "，加入網址 " + server.webUrl());
            if (web.publicUrl() == null) {
                System.out.println("（網址是自動偵測的；手機連不到時，請在 " + WebConfig.DEFAULT_FILE + " 設定 web.publicUrl）");
            }
        }
    }
}
