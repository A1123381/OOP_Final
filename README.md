# Exam Battle

不限定科目的考試題庫、單人練習與多人即時競賽系統（Java 21、JavaFX、MariaDB）。

- 題庫：單選／多選／是非題、題組（閱讀測驗、克漏字等）、題目圖片、公開／私人考卷
- 練習：完整考卷、隨機抽題、錯題複習，紀錄與個人成績、錯題本
- 多人競賽：伺服器同步出題、計時、判分與排行榜；學生可用手機掃 QR Code 加入；競賽紀錄可匯出 CSV
- 考卷匯入：PDF 文字層與 OCR（Tesseract，在本機執行），切題後人工校正再匯入

題目都由使用者匯入或手動建立，不使用 AI 產生題目或判斷答案。

## 下載執行版

到 Releases 下載 `exam-battle-windows.zip`，解壓後依其中的 `README.txt` 操作（需要 Java 21 以上；架設伺服器另需 MariaDB）。

## 從原始碼建置

需要 JDK 21 以上與 Maven 3.9 以上。

```bash
mvn package                                   # 編譯、測試並打包
java -jar server/target/server-1.0.0.jar      # 伺服器（需要 MariaDB，見 docs/DATABASE.md）
java -jar client/target/client-1.0.0.jar      # JavaFX 客戶端
```

資料庫設定見 [docs/DATABASE.md](docs/DATABASE.md)，OCR 語言資料見 [docs/OCR.md](docs/OCR.md)，
Ubuntu 部署見 [deploy/README.md](deploy/README.md)。

## 文件

| 文件 | 內容 |
|---|---|
| [docs/MANUAL.md](docs/MANUAL.md) | 使用手冊 |
| [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) | 需求 |
| [docs/PROTOCOL.md](docs/PROTOCOL.md) | 通訊協定 |
| [docs/DECISIONS.md](docs/DECISIONS.md) | 設計決策 |
| [docs/TESTING.md](docs/TESTING.md) | 測試方法 |
