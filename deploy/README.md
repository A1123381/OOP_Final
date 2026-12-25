# 部署到 Ubuntu 主機（手機掃碼 demo 用）

把伺服器放在有公網或校內 IP 的 Ubuntu 主機上，觀眾不論連哪個網路都能用手機掃 QR Code 加入競賽。
需要 Ubuntu 22.04 以上（有 `openjdk-21-jre-headless`）與 sudo 權限。

## 架構

| 連線 | 走法 | 對外開放 |
|---|---|---|
| 觀眾手機 → 手機網頁（8080） | 直接連主機 IP | 只在 `exam-battle start` 到 `stop` 之間 |
| 筆電的電腦版客戶端 → 伺服器（5555） | SSH 通道（加密） | 不開放（ufw 擋掉） |
| 伺服器 → MariaDB（3306） | 主機本機 | 不開放 |

Exam Battle 的連線沒有加密（D-014），所以電腦版走 SSH 通道；觀眾一律用暱稱以訪客加入，不要在手機上輸入密碼。

## 1. 在筆電打包

在專案根目錄（Git Bash）：

```bash
bash deploy/package.sh
```

會建置並產生 `dist/exam-battle-server.tar.gz`（約 7 MB），內含伺服器 jar（含所有套件）、`db/`、`install.sh`、`exam-battle.sh`。
不含任何密碼或設定檔；已經建置過可以加 `--skip-build`。

## 2. 上傳並安裝（只需要一次）

```bash
scp dist/exam-battle-server.tar.gz <帳號>@<主機IP>:~
```

```bash
ssh <帳號>@<主機IP>
```

在主機上：

```bash
tar xzf exam-battle-server.tar.gz && cd exam-battle-server
```

```bash
sudo bash install.sh --public-url http://<主機IP>:8080
```

`install.sh` 會：

- 安裝 Java 21 與 MariaDB（主機已有 MariaDB／MySQL 時沿用）。
- 建立系統帳號 `exambattle`，程式放在 `/opt/exam-battle`。
- 建立資料庫 `exam_battle` 與同名帳號，**密碼隨機產生**，只存在 `/opt/exam-battle/config/db.properties`（權限 640）。
- 建立資料表、初始分類，執行升級檔。
- 寫入 `config/web.properties`（手機加入網址）。
- 建立 systemd 服務 `exam-battle`（不會開機自動啟動），以及管理指令 `exam-battle`。
- 檢查防火牆與 MariaDB 是否對外開放，有問題時印出修正指令。

可以重複執行：更新版本、改網址（`--public-url`）或埠號（`--web-port`、`--port`）時再跑一次即可，不會刪除資料。
沒有給的參數會沿用上次的設定（記在 `/opt/exam-battle/deploy.env`）。

### 防火牆

建議啟用 ufw。**先放行 SSH**，避免把自己鎖在外面：

```bash
sudo ufw allow OpenSSH && sudo ufw enable
```

啟用後重新執行一次 `install.sh`，它會擋掉 5555；8080 由 `exam-battle start`／`stop` 自動開關。
ufw 沒有啟用時，伺服器執行期間 5555 與 8080 都直接對外開放。

## 3. Demo 當天

主機上：

```bash
sudo exam-battle start
```

顯示「伺服器已啟動」與手機加入網址。筆電上開 SSH 通道（保持視窗開著）：

```bash
ssh -N -L 5555:localhost:5555 <帳號>@<主機IP>
```

開啟電腦版客戶端，登入畫面的「伺服器」填 `localhost`、埠號 `5555`。
第一次使用時資料庫是空的，請先註冊一個房主帳號，再新增或匯入 demo 用的考卷（見下方「搬移題庫」）。

建立房間 → 按「放大顯示」投影 QR Code → 觀眾掃碼、輸入暱稱加入 → 開始競賽。

結束後：

```bash
sudo exam-battle stop
```

| 指令 | 說明 |
|---|---|
| `sudo exam-battle start` | 啟動伺服器，ufw 開放 8080 |
| `sudo exam-battle stop` | 停止伺服器，ufw 關閉 8080 |
| `sudo exam-battle restart` | 重新啟動伺服器 |
| `sudo exam-battle status` | 伺服器、埠號、防火牆狀態 |
| `sudo exam-battle logs` | 持續顯示伺服器紀錄（Ctrl+C 離開） |
| `exam-battle url` | 顯示手機加入網址 |

## 更新版本

程式改版後（例如新增競賽紀錄，需要新的資料表），照下面做。資料（帳號、考卷、紀錄）都會保留。

在筆電打包並上傳：

```bash
bash deploy/package.sh
```

```bash
scp dist/exam-battle-server.tar.gz <帳號>@<主機IP>:~
```

在主機上（先刪掉舊的解壓縮資料夾，避免混到舊檔案）：

```bash
rm -rf exam-battle-server && tar xzf exam-battle-server.tar.gz && cd exam-battle-server
```

```bash
sudo bash install.sh
```

- 不用再加 `--public-url`、`--web-port`：會沿用上次的網址與埠號（畫面會印出「偵測到既有安裝：沿用設定…」，請確認埠號正確）。
- 會換掉 `/opt/exam-battle` 裡的伺服器程式，執行新的升級檔（例如 `004_game_records.sql`），資料庫密碼不變。
- 伺服器正在執行時會自動重新啟動；沒在執行就等 demo 時再 `sudo exam-battle start`。
- 確認：`sudo exam-battle status`，或 `sudo exam-battle logs` 看到「Exam Battle 伺服器已啟動」。

**電腦版客戶端也要換成新版**（`client/target/client-1.0.0.jar`，或重新打包的發行版），新功能（例如「競賽紀錄」分頁）才會出現。舊版客戶端仍可連新版伺服器，只是看不到新分頁。手機網頁由伺服器提供，不用另外更新。

## 前一天的測試

1. `sudo exam-battle start`。
2. 手機**關掉 Wi-Fi、只用行動數據**，用瀏覽器開手機加入網址。看得到加入頁面，表示從外部連得到。
3. 筆電開 SSH 通道、登入、建立房間，用手機掃碼加入，跑一題測試競賽。
4. `sudo exam-battle stop`。

手機打不開時：
- `sudo exam-battle status` 確認 8080 有在監聽、ufw 有放行。
- 學校邊界防火牆可能擋了 8080，需要向電算中心申請開放；或改用 80 埠：
  `sudo bash install.sh --web-port 80 --public-url http://<主機IP>`。

## 搬移題庫（選用）

筆電上的考卷在筆電的資料庫裡。要整份搬到主機（帳號、考卷、圖片、紀錄都會一起搬）：

在筆電匯出（會詢問筆電上 `exam_battle` 帳號的密碼）：

```bash
"/c/Program Files/MariaDB 13.0/bin/mariadb-dump.exe" -u exam_battle -p --default-character-set=utf8mb4 exam_battle > exam_battle.sql
```

```bash
scp exam_battle.sql <帳號>@<主機IP>:~
```

在主機匯入（先停止伺服器）：

```bash
sudo exam-battle stop
```

```bash
sudo mariadb --default-character-set=utf8mb4 exam_battle < ~/exam_battle.sql
```

匯入會覆蓋主機上的同名資料表。也可以不搬，直接在主機上新增 demo 考卷，或用「匯入」分頁匯入 PDF。

## 移除

```bash
sudo exam-battle stop
```

```bash
sudo rm -rf /opt/exam-battle /etc/systemd/system/exam-battle.service /usr/local/bin/exam-battle && sudo systemctl daemon-reload
```

資料庫不會被刪除；要一併刪除請以 `sudo mariadb` 執行 `DROP DATABASE exam_battle; DROP USER 'exam_battle'@'localhost';`。
