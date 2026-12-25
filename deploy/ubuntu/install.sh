#!/usr/bin/env bash
# Exam Battle 伺服器：Ubuntu 一次性安裝（見 deploy/README.md）
#
#   sudo bash install.sh [--public-url http://140.x.x.x:8080] [--web-port 8080] [--port 5555]
#
# 會做的事（可以重複執行，不會刪除既有資料；更新版本時再跑一次，沒給的參數沿用上次的設定）：
#   1. 安裝 Java 21、MariaDB（已有 MariaDB／MySQL 時沿用）
#   2. 建立系統帳號 exambattle，程式放在 /opt/exam-battle
#   3. 建立資料庫 exam_battle 與帳號 exam_battle（隨機密碼，只存在 config/db.properties）
#   4. 建立資料表、初始分類，執行升級檔
#   5. 寫入手機網頁設定 config/web.properties
#   6. 建立 systemd 服務 exam-battle（不會開機自動啟動）與管理指令 exam-battle
#   7. 檢查防火牆與 MariaDB 是否對外開放；伺服器執行中時重新啟動，套用新版
set -euo pipefail

APP_DIR=/opt/exam-battle
SERVICE=exam-battle
SERVICE_USER=exambattle
DB_NAME=exam_battle
DB_USER=exam_battle
PORT=""
WEB_PORT=""
PUBLIC_URL=""
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

say()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[注意]\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m[錯誤]\033[0m %s\n' "$*" >&2; exit 1; }

usage() {
    sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'
    exit "${1:-0}"
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --public-url) PUBLIC_URL="${2:-}"; shift 2 ;;
        --web-port)   WEB_PORT="${2:-}"; shift 2 ;;
        --port)       PORT="${2:-}"; shift 2 ;;
        -h|--help)    usage 0 ;;
        *)            warn "不認得的參數：$1"; usage 1 ;;
    esac
done

[[ $EUID -eq 0 ]] || die "請用 sudo 執行：sudo bash $0"

# 更新時沿用上次的埠號與網址（只讀取，不執行 deploy.env）
PREV_ENV="$APP_DIR/deploy.env"
prev() { [[ -f "$PREV_ENV" ]] && grep "^$1=" "$PREV_ENV" | head -1 | cut -d= -f2- || true; }
PREV_PORT="$(prev PORT)"
PREV_WEB_PORT="$(prev WEB_PORT)"
PREV_URL="$(prev PUBLIC_URL)"
PORT="${PORT:-${PREV_PORT:-5555}}"
WEB_PORT="${WEB_PORT:-${PREV_WEB_PORT:-8080}}"
if [[ -z "$PUBLIC_URL" && -n "$PREV_URL" ]]; then
    if [[ -n "$PREV_WEB_PORT" && "$WEB_PORT" != "$PREV_WEB_PORT" && "$PREV_URL" == *":$PREV_WEB_PORT" ]]; then
        PUBLIC_URL="${PREV_URL%:"$PREV_WEB_PORT"}:$WEB_PORT"
    else
        PUBLIC_URL="$PREV_URL"
    fi
fi
if [[ -f "$PREV_ENV" ]]; then
    say "偵測到既有安裝：沿用設定（電腦版埠號 $PORT、手機埠號 $WEB_PORT、網址 ${PUBLIC_URL:-自動偵測}）"
fi
[[ -r /etc/os-release ]] && . /etc/os-release
[[ "${ID:-}" == "ubuntu" || "${ID_LIKE:-}" == *debian* ]] || warn "這個腳本是為 Ubuntu 寫的，目前系統：${PRETTY_NAME:-未知}"
[[ "$PORT" =~ ^[0-9]+$ && "$WEB_PORT" =~ ^[0-9]+$ ]] || die "埠號必須是數字"
(( PORT >= 1 && PORT <= 65535 && WEB_PORT >= 1 && WEB_PORT <= 65535 )) || die "埠號必須在 1–65535"
[[ "$PORT" != "$WEB_PORT" ]] || die "--web-port 不能和伺服器埠號 $PORT 相同"
if [[ -n "$PUBLIC_URL" && ! "$PUBLIC_URL" =~ ^https?:// ]]; then
    die "--public-url 必須是 http:// 開頭，例如 http://140.x.x.x:$WEB_PORT"
fi

JAR_SRC="$SRC/exam-battle-server.jar"
[[ -f "$JAR_SRC" ]] || die "找不到 $JAR_SRC。請在筆電用 deploy/package.sh 打包後，解壓縮再執行。"
[[ -f "$SRC/db/schema.sql" ]] || die "找不到 $SRC/db/schema.sql"

# ---------- 1. 套件

say "安裝套件（Java 21、MariaDB）"
export DEBIAN_FRONTEND=noninteractive
if ! apt-get update -qq; then
    # 常見原因：主機上其他第三方套件庫（PPA）改了名稱或標示，需要確認一次
    warn "apt-get update 失敗（通常是主機上其他第三方套件庫的問題），改用 --allow-releaseinfo-change 再試一次"
    apt-get update -qq --allow-releaseinfo-change || warn "套件清單仍無法完整更新，繼續使用現有的清單安裝"
fi
if ! apt-cache show openjdk-21-jre-headless >/dev/null 2>&1; then
    die "這個 Ubuntu 版本沒有 openjdk-21-jre-headless（需要 22.04 以上）。請先升級系統，或自行安裝 Java 21。"
fi
PKGS=(openjdk-21-jre-headless openssl)
DB_SERVICE=""
for s in mariadb mysql; do
    if systemctl list-unit-files "$s.service" --no-legend 2>/dev/null | grep -q "^$s.service"; then
        DB_SERVICE="$s"
        break
    fi
done
if [[ -z "$DB_SERVICE" ]]; then
    PKGS+=(mariadb-server)
    DB_SERVICE=mariadb
fi
apt-get install -y -qq "${PKGS[@]}" >/dev/null
systemctl enable --now "$DB_SERVICE" >/dev/null

JAVA=""
for candidate in /usr/lib/jvm/java-21-openjdk-*/bin/java; do
    [[ -x "$candidate" ]] && JAVA="$candidate" && break
done
[[ -n "$JAVA" ]] || die "找不到 Java 21（/usr/lib/jvm/java-21-openjdk-*）"
DB_CLI="$(command -v mariadb || command -v mysql)" || die "找不到 mariadb／mysql 指令"

# ---------- 2. 帳號與檔案

say "安裝程式到 $APP_DIR"
if ! id -u "$SERVICE_USER" >/dev/null 2>&1; then
    useradd --system --home-dir "$APP_DIR" --no-create-home --shell /usr/sbin/nologin "$SERVICE_USER"
fi
install -d -m 755 "$APP_DIR" "$APP_DIR/db" "$APP_DIR/db/migrations"
install -d -m 750 -g "$SERVICE_USER" "$APP_DIR/config"
install -m 644 "$JAR_SRC" "$APP_DIR/exam-battle-server.jar"
install -m 644 "$SRC"/db/*.sql "$APP_DIR/db/"
install -m 644 "$SRC"/db/migrations/*.sql "$APP_DIR/db/migrations/"
install -m 755 "$SRC/exam-battle.sh" "$APP_DIR/exam-battle.sh"
ln -sf "$APP_DIR/exam-battle.sh" /usr/local/bin/exam-battle

# ---------- 3. 資料庫與帳號

DB_PROPS="$APP_DIR/config/db.properties"
if [[ -f "$DB_PROPS" ]] && grep -q '^db.password=.\+' "$DB_PROPS"; then
    say "沿用既有的資料庫設定 $DB_PROPS"
    DB_PASSWORD="$(grep '^db.password=' "$DB_PROPS" | head -1 | cut -d= -f2-)"
else
    say "產生資料庫帳號密碼（只存在 $DB_PROPS）"
    DB_PASSWORD="$(openssl rand -hex 16)"
fi
[[ "$DB_PASSWORD" =~ ^[A-Za-z0-9._-]+$ ]] || die "$DB_PROPS 的密碼含有特殊字元，請改成英數字後再執行"

say "建立資料庫 $DB_NAME 與帳號 $DB_USER"
"$DB_CLI" <<SQL
CREATE DATABASE IF NOT EXISTS $DB_NAME CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS '$DB_USER'@'localhost' IDENTIFIED BY '$DB_PASSWORD';
ALTER USER '$DB_USER'@'localhost' IDENTIFIED BY '$DB_PASSWORD';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX ON $DB_NAME.* TO '$DB_USER'@'localhost';
FLUSH PRIVILEGES;
SQL

umask 027
cat > "$DB_PROPS" <<EOF
# 由 install.sh 產生；密碼為隨機產生，只存在這個檔案中
db.url=jdbc:mariadb://localhost:3306/$DB_NAME
db.user=$DB_USER
db.password=$DB_PASSWORD
EOF
chown root:"$SERVICE_USER" "$DB_PROPS"
chmod 640 "$DB_PROPS"
umask 022

say "建立資料表、初始分類、執行升級檔（都可以重複執行）"
"$DB_CLI" --default-character-set=utf8mb4 "$DB_NAME" < "$APP_DIR/db/schema.sql"
"$DB_CLI" --default-character-set=utf8mb4 "$DB_NAME" < "$APP_DIR/db/seed_subjects.sql"
# 升級檔用到 MariaDB 的 ADD COLUMN IF NOT EXISTS；MySQL 不支援，而新建立的 schema.sql 已是最新版
if "$DB_CLI" -N -e "SELECT VERSION()" | grep -qi mariadb; then
    for m in "$APP_DIR"/db/migrations/*.sql; do
        "$DB_CLI" --default-character-set=utf8mb4 "$DB_NAME" < "$m"
    done
else
    warn "資料庫是 MySQL：略過 db/migrations（新安裝不需要；若是從舊版升級，請手動處理）"
fi

# ---------- 4. 手機網頁設定

WEB_PROPS="$APP_DIR/config/web.properties"
if [[ -z "$PUBLIC_URL" && -f "$WEB_PROPS" ]] && grep -q '^web.publicUrl=.\+' "$WEB_PROPS"; then
    PUBLIC_URL="$(grep '^web.publicUrl=' "$WEB_PROPS" | head -1 | cut -d= -f2-)"
    say "沿用既有的手機加入網址 $PUBLIC_URL"
fi
if [[ -z "$PUBLIC_URL" ]]; then
    IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
    [[ -n "$IP" ]] || die "偵測不到主機 IP，請用 --public-url http://<主機IP>:$WEB_PORT 指定"
    PUBLIC_URL="http://$IP:$WEB_PORT"
    warn "沒有指定 --public-url，使用偵測到的 $PUBLIC_URL；若不是手機連得到的位址，請加上 --public-url 重新執行"
fi
cat > "$WEB_PROPS" <<EOF
# 由 install.sh 產生（D-046）
web.port=$WEB_PORT
web.publicUrl=$PUBLIC_URL
EOF
chown root:"$SERVICE_USER" "$WEB_PROPS"
chmod 640 "$WEB_PROPS"

# ---------- 5. systemd 服務

say "建立 systemd 服務 $SERVICE（不開機自動啟動）"
CAPS=""
if (( WEB_PORT < 1024 || PORT < 1024 )); then
    CAPS="AmbientCapabilities=CAP_NET_BIND_SERVICE"
fi
cat > "/etc/systemd/system/$SERVICE.service" <<EOF
[Unit]
Description=Exam Battle server (socket $PORT, mobile web $WEB_PORT)
After=network-online.target $DB_SERVICE.service
Wants=network-online.target
Requires=$DB_SERVICE.service

[Service]
Type=simple
User=$SERVICE_USER
Group=$SERVICE_USER
WorkingDirectory=$APP_DIR
ExecStart=$JAVA -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar $APP_DIR/exam-battle-server.jar $PORT
Restart=on-failure
RestartSec=3
$CAPS
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload

cat > "$APP_DIR/deploy.env" <<EOF
PORT=$PORT
WEB_PORT=$WEB_PORT
PUBLIC_URL=$PUBLIC_URL
EOF

# ---------- 6. 安全檢查

say "檢查網路暴露"
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
    # 先移除可能存在的放行規則（ufw 依順序比對，先符合的規則生效）
    ufw delete allow "$PORT/tcp" >/dev/null 2>&1 || true
    ufw deny "$PORT/tcp" >/dev/null
    echo "  ufw 啟用中：$PORT（電腦版）已擋掉，電腦版請走 SSH 通道；$WEB_PORT（手機）在 exam-battle start 時才開放。"
else
    warn "ufw 沒有啟用：伺服器啟動後 $PORT 與 $WEB_PORT 會直接對網際網路開放（連線未加密）。"
    warn "建議啟用防火牆（先放行 SSH，避免把自己鎖在外面）："
    echo "    sudo ufw allow OpenSSH && sudo ufw enable && sudo bash $0"
fi
if ss -ltn 2>/dev/null | awk '{print $4}' | grep -Eq '^(0\.0\.0\.0|\*|\[::\]):3306$'; then
    warn "MariaDB 監聽所有介面（3306 對外）。請把 bind-address 改成 127.0.0.1："
    echo "    sudo sed -i 's/^bind-address.*/bind-address = 127.0.0.1/' /etc/mysql/mariadb.conf.d/50-server.cnf && sudo systemctl restart $DB_SERVICE"
fi

if systemctl is-active --quiet "$SERVICE"; then
    say "伺服器執行中，重新啟動以套用新版"
    systemctl restart "$SERVICE"
fi

say "安裝完成"
cat <<EOF

  啟動 demo：   sudo exam-battle start     （啟動伺服器並開放手機埠號 $WEB_PORT）
  結束 demo：   sudo exam-battle stop      （停止伺服器並關閉 $WEB_PORT）
  狀態／紀錄：  sudo exam-battle status ／ sudo exam-battle logs

  手機加入網址：$PUBLIC_URL
  電腦版客戶端：在筆電執行 SSH 通道後，登入畫面伺服器填 localhost、埠號 $PORT
      ssh -N -L $PORT:localhost:$PORT <帳號>@<主機IP>

EOF
