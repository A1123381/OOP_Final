package com.exambattle.server.web;

import java.io.IOException;
import java.io.Reader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * 手機網頁的設定（D-046），來自 {@code config/web.properties}；沒有這個檔就不開手機網頁。
 *
 * @param port      手機網頁的埠號；0 表示由系統挑選（測試用）
 * @param publicUrl 放進 QR Code 的網址前綴（例如 {@code http://192.168.1.20:8080}，不含結尾的 /）；
 *                  null 表示啟動時自動選一個區網位址
 */
public record WebConfig(int port, String publicUrl) {

    public static final Path DEFAULT_FILE = Path.of("config", "web.properties");

    private static final Pattern URL = Pattern.compile("https?://[^\\s/?#]+(/[^\\s?#]*)?");
    /** 常見的虛擬網卡名稱；自動選位址時略過，避免選到手機連不到的位址。 */
    private static final List<String> VIRTUAL_NAMES = List.of("virtual", "vmware", "vbox", "hyper-v", "wsl",
            "docker", "vethernet", "loopback", "tap", "tun");

    public WebConfig {
        if (port < 0 || port > 65_535) {
            throw new IllegalStateException("web.port 必須介於 1–65535");
        }
        if (publicUrl != null) {
            publicUrl = publicUrl.strip();
            while (publicUrl.endsWith("/")) {
                publicUrl = publicUrl.substring(0, publicUrl.length() - 1);
            }
            if (publicUrl.isEmpty()) {
                publicUrl = null;
            } else if (!URL.matcher(publicUrl).matches()) {
                throw new IllegalStateException("web.publicUrl 必須是 http:// 或 https:// 開頭的網址，例如 http://192.168.1.20:8080");
            }
        }
    }

    /** 讀取設定檔；檔案不存在時回傳 empty（不開手機網頁）。設定錯誤時丟出 IllegalStateException。 */
    public static Optional<WebConfig> load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        String rawPort = props.getProperty("web.port", "").strip();
        int port;
        try {
            port = Integer.parseInt(rawPort);
        } catch (NumberFormatException e) {
            throw new IllegalStateException(file + " 的 web.port 必須是數字（例如 8080），目前是「" + rawPort + "」");
        }
        if (port == 0) {
            throw new IllegalStateException(file + " 的 web.port 必須介於 1–65535");
        }
        return Optional.of(new WebConfig(port, props.getProperty("web.publicUrl")));
    }

    /**
     * 猜一個手機連得到的區網 IPv4 位址：優先 192.168.x.x、10.x.x.x、172.16–31.x.x，略過虛擬網卡；
     * 都找不到時回傳 localhost。
     */
    public static String guessLanAddress() {
        List<String> candidates = new ArrayList<>();
        try {
            for (NetworkInterface nic : NetworkInterface.networkInterfaces().toList()) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual() || nic.isPointToPoint() || looksVirtual(nic)) {
                    continue;
                }
                for (InetAddress address : nic.inetAddresses().toList()) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        candidates.add(address.getHostAddress());
                    }
                }
            }
        } catch (SocketException e) {
            return "localhost";
        }
        return candidates.stream()
                .sorted((a, b) -> Integer.compare(rank(a), rank(b)))
                .findFirst()
                .orElse("localhost");
    }

    private static boolean looksVirtual(NetworkInterface nic) {
        String names = (nic.getName() + " " + nic.getDisplayName()).toLowerCase(Locale.ROOT);
        return VIRTUAL_NAMES.stream().anyMatch(names::contains);
    }

    private static int rank(String address) {
        if (address.startsWith("192.168.")) {
            return 0;
        }
        return address.startsWith("10.") ? 1 : 2;
    }
}
