package com.exambattle.client.gui;

import com.exambattle.client.gui.model.GameReport;
import com.exambattle.client.gui.model.GameReport.QuestionStat;
import com.exambattle.client.gui.model.QuestionTypes;
import com.exambattle.client.gui.model.ResultText;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.bank.QuestionData;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.game.GameRecordDetail;
import com.exambattle.common.protocol.game.GameRecordList;
import com.exambattle.common.protocol.game.GameRecordPlayer;
import com.exambattle.common.protocol.game.GameRecordRef;
import com.exambattle.common.protocol.game.GameRecordSummary;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.function.Function;

/**
 * 「競賽紀錄」分頁（D-047）：自己當房主開始的每一場競賽，每位玩家每一題的作答、誰答錯哪些題，
 * 可以匯出成 CSV（在本機產生）。
 */
final class GameRecordsPane {

    private final GuiSession session;
    private final ZoneId zone = ZoneId.systemDefault();
    private final VBox root = new VBox(10);
    private final TableView<GameRecordSummary> records = new TableView<>();
    private final Label info = new Label("在左邊選一場競賽");
    private final TableView<GameRecordPlayer> matrix = new TableView<>();
    private final TableView<QuestionStat> questions = new TableView<>();
    private final TextArea preview = new TextArea();
    private final FlowPane previewImages = new FlowPane(8, 8);
    private final Button export = new Button("匯出 CSV");
    private final Button delete = new Button("刪除這筆紀錄");
    private GameRecordDetail current;

    GameRecordsPane(GuiSession session) {
        this.session = session;
        Label heading = new Label("競賽紀錄");
        heading.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");
        Label note = new Label("只列出你當房主開始的競賽；玩家看不到這裡的內容。");
        note.setStyle("-fx-text-fill: #667;");

        // 左：競賽清單
        records.getColumns().add(column("開始時間", 120, r -> ResultText.dateTime(r.startedAt(), zone)));
        records.getColumns().add(column("名稱", 160, GameRecordSummary::title));
        records.getColumns().add(column("人數", 50, r -> String.valueOf(r.playerCount())));
        records.getColumns().add(column("題數", 70, GameReport::questionCount));
        records.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        records.setPlaceholder(new Label("還沒有競賽紀錄。\n在「房間」開始一場競賽，結束後會自動出現在這裡。"));
        records.getSelectionModel().selectedItemProperty().addListener((obs, a, b) -> open(b));
        Button refresh = new Button("重新整理");
        refresh.setOnAction(e -> refresh());
        VBox.setVgrow(records, Priority.ALWAYS);
        VBox left = new VBox(8, records, refresh);
        left.setMinWidth(300);

        // 右：作答表與各題統計
        info.setWrapText(true);
        matrix.setPlaceholder(new Label(""));
        matrix.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        Label legend = new Label(GameReport.LEGEND);
        legend.setStyle("-fx-text-fill: #555;");
        VBox.setVgrow(matrix, Priority.ALWAYS);
        VBox matrixBox = new VBox(6, legend, matrix);
        matrixBox.setPadding(new Insets(8, 0, 0, 0));

        questions.getColumns().add(statColumn("題號", 45, s -> String.valueOf(s.index() + 1)));
        questions.getColumns().add(statColumn("題型", 45, s -> QuestionTypes.label(s.question().type())));
        questions.getColumns().add(statColumn("題目", 240, s -> GameReport.summary(s.question(), 60)));
        questions.getColumns().add(statColumn("正確答案", 70, s -> ResultText.correctAnswer(s.question())));
        questions.getColumns().add(statColumn("答對率", 60, QuestionStat::correctRate));
        questions.getColumns().add(statColumn("答錯人數", 65, s -> String.valueOf(s.notCorrect())));
        questions.getColumns().add(statColumn("答錯的玩家", 260, s -> String.join("、", s.wrongPlayers())));
        questions.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        questions.setPlaceholder(new Label(""));
        questions.getSelectionModel().selectedItemProperty().addListener((obs, a, b) -> showQuestion(b));
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(8);
        SplitPane questionSplit = new SplitPane(questions, new VBox(6, preview, previewImages));
        questionSplit.setOrientation(javafx.geometry.Orientation.VERTICAL);
        questionSplit.setDividerPositions(0.55);
        VBox.setVgrow(preview, Priority.ALWAYS);

        TabPane views = new TabPane(new Tab("作答表（玩家 × 題目）", matrixBox), new Tab("各題統計", questionSplit));
        views.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(views, Priority.ALWAYS);

        export.setStyle("-fx-font-weight: bold;");
        export.setDisable(true);
        export.setOnAction(e -> exportCsv());
        delete.setDisable(true);
        delete.setOnAction(e -> deleteCurrent());
        VBox right = new VBox(8, new HBox(10, export, delete), info, views);
        right.setPadding(new Insets(0, 0, 0, 8));

        SplitPane split = new SplitPane(left, right);
        split.setDividerPositions(0.3);
        VBox.setVgrow(split, Priority.ALWAYS);
        root.getChildren().addAll(heading, note, split);
        root.setPadding(new Insets(16));
    }

    Parent root() {
        return root;
    }

    /** 重新載入清單，保留目前選取的紀錄。 */
    void refresh() {
        Long keep = current == null ? null : current.record().id();
        session.call(MessageType.LIST_GAME_RECORDS, null, GameRecordList.class, list -> {
            records.getItems().setAll(list.records());
            list.records().stream().filter(r -> keep != null && r.id() == keep).findFirst()
                    .ifPresentOrElse(r -> records.getSelectionModel().select(r), () -> show(null));
        });
    }

    private void open(GameRecordSummary summary) {
        if (summary == null) {
            show(null);
            return;
        }
        session.call(MessageType.GET_GAME_RECORD, new GameRecordRef(summary.id()), GameRecordDetail.class, this::show,
                error -> {
                    Dialogs.error(error);
                    refresh();
                });
    }

    private void show(GameRecordDetail detail) {
        current = detail;
        export.setDisable(detail == null);
        delete.setDisable(detail == null);
        matrix.getColumns().clear();
        matrix.getItems().clear();
        questions.getItems().clear();
        showQuestion(null);
        if (detail == null) {
            info.setText("在左邊選一場競賽");
            return;
        }
        GameRecordSummary r = detail.record();
        info.setText(r.title() + "　房間 " + r.roomCode() + "\n"
                + ResultText.dateTime(r.startedAt(), zone) + " – " + ResultText.dateTime(r.finishedAt(), zone)
                + "　" + GameReport.reason(r.reason()) + "　" + GameReport.questionCount(r) + "（每題 "
                + r.secondsPerQuestion() + " 秒）　" + r.playerCount() + " 人參賽");

        int n = detail.questions().size();
        matrix.getColumns().add(playerColumn("名次", 45, p -> String.valueOf(p.rank())));
        matrix.getColumns().add(playerColumn("玩家", 120, p -> p.displayName()
                + (p.guest() ? "（訪客）" : "") + (p.leftEarly() ? "（中途離開）" : "")));
        matrix.getColumns().add(playerColumn("總分", 60, p -> String.valueOf(p.score())));
        matrix.getColumns().add(playerColumn("答對", 55, p -> p.correctCount() + "/" + n));
        for (int i = 0; i < n; i++) {
            matrix.getColumns().add(answerColumn(detail.questions().get(i), i));
        }
        matrix.getItems().setAll(detail.players());
        questions.getItems().setAll(GameReport.questionStats(detail));
    }

    private TableColumn<GameRecordPlayer, String> answerColumn(QuestionData q, int index) {
        TableColumn<GameRecordPlayer, String> c = playerColumn(String.valueOf(index + 1), 62,
                p -> GameReport.cell(q, GameReport.answer(p, index)));
        Label header = new Label(String.valueOf(index + 1));
        header.setTooltip(new Tooltip("第 " + (index + 1) + " 題（正確答案 " + ResultText.correctAnswer(q) + "）\n"
                + GameReport.summary(q, 200)));
        c.setText(null);
        c.setGraphic(header);
        c.setSortable(false);
        c.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                if (empty || value == null) {
                    setStyle("");
                } else if (value.startsWith(GameReport.CORRECT)) {
                    setStyle("-fx-text-fill: #2e7d32; -fx-alignment: center;");
                } else if (value.startsWith(GameReport.PARTIAL)) {
                    setStyle("-fx-text-fill: #ef6c00; -fx-alignment: center;");
                } else if (value.startsWith(GameReport.WRONG)) {
                    setStyle("-fx-text-fill: #c62828; -fx-font-weight: bold; -fx-alignment: center;");
                } else {
                    setStyle("-fx-text-fill: #888; -fx-alignment: center;");
                }
            }
        });
        return c;
    }

    private void showQuestion(QuestionStat stat) {
        previewImages.getChildren().clear();
        if (stat == null) {
            preview.clear();
            return;
        }
        QuestionData q = stat.question();
        addPreviewImage("文章圖", q.passageImageId());
        addPreviewImage("題目圖", q.imageId());
        for (int i = 0; i < q.options().size(); i++) {
            addPreviewImage("選項 " + ResultText.letter(i), q.options().get(i).imageId());
        }
        StringBuilder text = new StringBuilder();
        text.append("第 ").append(stat.index() + 1).append(" 題　答對 ").append(stat.correct()).append(" 人、答錯 ")
                .append(stat.notCorrect()).append(" 人（答對率 ").append(stat.correctRate()).append("）\n");
        text.append("答錯的玩家：").append(stat.wrongPlayers().isEmpty() ? "沒有" : String.join("、", stat.wrongPlayers()))
                .append("\n\n");
        if (q.passage() != null) {
            text.append("【題組文章】\n").append(q.passage()).append("\n\n");
        }
        text.append("［").append(QuestionTypes.label(q.type())).append("題］").append(q.content()).append("\n\n");
        if (q.type() != QuestionType.TRUE_FALSE) {
            for (int i = 0; i < q.options().size(); i++) {
                boolean correct = Boolean.TRUE.equals(q.options().get(i).correct());
                text.append(correct ? "✔ " : "　 ").append(ImageViews.optionText(ResultText.letter(i),
                        q.options().get(i).content(), q.options().get(i).imageId())).append("\n");
            }
        }
        text.append("\n正確答案：").append(ResultText.correctAnswer(q));
        if (q.explanation() != null && !q.explanation().isBlank()) {
            text.append("\n\n解說：").append(q.explanation());
        }
        preview.setText(text.toString());
    }

    private void addPreviewImage(String label, String imageId) {
        javafx.scene.Node view = ImageViews.of(session.images(), imageId, 150);
        if (view != null) {
            previewImages.getChildren().add(new VBox(2, new Label(label), view));
        }
    }

    private void exportCsv() {
        GameRecordDetail detail = current;
        if (detail == null) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("匯出競賽紀錄");
        chooser.setInitialFileName(GameReport.fileName(detail.record(), zone));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV（Excel 可開啟）", "*.csv"));
        File file = chooser.showSaveDialog(root.getScene().getWindow());
        if (file == null) {
            return;
        }
        try {
            Files.write(file.toPath(), GameReport.csvBytes(detail, zone));
            Dialogs.info("已匯出：" + file.getAbsolutePath());
        } catch (IOException e) {
            Dialogs.error("無法寫入檔案：" + e.getMessage());
        }
    }

    private void deleteCurrent() {
        GameRecordDetail detail = current;
        if (detail == null || !Dialogs.confirm("確定要刪除「" + detail.record().title() + "」這場競賽的紀錄嗎？\n"
                + "刪除後無法復原；玩家的錯題本不受影響。")) {
            return;
        }
        session.call(MessageType.DELETE_GAME_RECORD, new GameRecordRef(detail.record().id()), GameRecordRef.class,
                ref -> {
                    current = null;
                    refresh();
                });
    }

    private static TableColumn<GameRecordSummary, String> column(String title, double width,
                                                                 Function<GameRecordSummary, String> value) {
        TableColumn<GameRecordSummary, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    /** 作答表依名次排列，不提供點欄位排序（數字會被當成文字排序）。 */
    private static TableColumn<GameRecordPlayer, String> playerColumn(String title, double width,
                                                                      Function<GameRecordPlayer, String> value) {
        TableColumn<GameRecordPlayer, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        c.setPrefWidth(width);
        c.setSortable(false);
        return c;
    }

    private static TableColumn<QuestionStat, String> statColumn(String title, double width,
                                                                Function<QuestionStat, String> value) {
        TableColumn<QuestionStat, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        c.setPrefWidth(width);
        return c;
    }
}
