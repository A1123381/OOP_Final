package com.exambattle.client.gui;

import com.exambattle.client.gui.model.QrMatrix;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

/**
 * 房主畫面的手機加入 QR Code（D-046）：小圖放在房間玩家下方，可以放大給全班掃描。
 */
final class QrCodeView {

    private final VBox root = new VBox(6);
    private final ImageView image = new ImageView();
    private final Label url = new Label();
    private String current;
    private String roomCode;

    QrCodeView() {
        Label title = new Label("手機掃碼加入");
        title.setStyle("-fx-font-weight: bold;");
        url.setWrapText(true);
        url.setStyle("-fx-text-fill: #555; -fx-font-size: 11px;");
        Button enlarge = new Button("放大顯示");
        enlarge.setOnAction(e -> showLarge());
        Button copy = new Button("複製網址");
        copy.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(current);
            Clipboard.getSystemClipboard().setContent(content);
        });
        image.setOnMouseClicked(e -> showLarge());
        image.setStyle("-fx-cursor: hand;");
        root.getChildren().addAll(title, image, url, new HBox(6, enlarge, copy));
        root.setPadding(new Insets(10, 0, 0, 0));
    }

    VBox root() {
        return root;
    }

    /** 更新內容；joinUrl 為 null 時隱藏。 */
    void show(String joinUrl, String code) {
        boolean visible = joinUrl != null;
        root.setVisible(visible);
        root.setManaged(visible);
        if (!visible || joinUrl.equals(current)) {
            return;
        }
        current = joinUrl;
        roomCode = code;
        image.setImage(render(joinUrl, 200));
        url.setText(joinUrl);
    }

    /** 投影用的大圖。 */
    private void showLarge() {
        if (current == null) {
            return;
        }
        Label heading = new Label("用手機相機掃描，加入房間 " + roomCode);
        heading.setStyle("-fx-font-size: 26px; -fx-font-weight: bold;");
        Label link = new Label(current);
        link.setStyle("-fx-font-size: 20px;");
        VBox box = new VBox(16, heading, new ImageView(render(current, 520)), link);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(24));
        box.setStyle("-fx-background-color: white;");
        Stage stage = new Stage();
        stage.setTitle("手機掃碼加入 " + roomCode);
        stage.setScene(new Scene(box));
        stage.show();
    }

    /** 畫成大約 size 像素見方的黑白圖，每格整數像素，避免縮放後模糊。 */
    static WritableImage render(String text, int size) {
        boolean[][] cells = QrMatrix.encode(text);
        int n = cells.length;
        int scale = Math.max(1, size / n);
        WritableImage out = new WritableImage(n * scale, n * scale);
        PixelWriter writer = out.getPixelWriter();
        for (int y = 0; y < n * scale; y++) {
            for (int x = 0; x < n * scale; x++) {
                writer.setColor(x, y, cells[y / scale][x / scale] ? Color.BLACK : Color.WHITE);
            }
        }
        return out;
    }
}
