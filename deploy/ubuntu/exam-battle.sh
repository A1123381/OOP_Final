#!/usr/bin/env bash
# Exam Battle demo 管理指令（install.sh 會安裝成 /usr/local/bin/exam-battle）
#
#   sudo exam-battle start    啟動伺服器，並在 ufw 開放手機埠號
#   sudo exam-battle stop     停止伺服器，並關閉手機埠號
#   sudo exam-battle restart  重新啟動伺服器
#   sudo exam-battle status   顯示伺服器、埠號與防火牆狀態
#   sudo exam-battle logs     持續顯示伺服器紀錄（Ctrl+C 離開）
#   sudo exam-battle url      顯示手機加入網址
set -euo pipefail

APP_DIR=/opt/exam-battle
SERVICE=exam-battle

die() { printf '\033[1;31m[錯誤]\033[0m %s\n' "$*" >&2; exit 1; }

[[ -f "$APP_DIR/deploy.env" ]] || die "找不到 $APP_DIR/deploy.env，請先執行 install.sh"
# shellcheck source=/dev/null
. "$APP_DIR/deploy.env"

ufw_active() {
    command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"
}

need_root() {
    [[ $EUID -eq 0 ]] || die "請用 sudo 執行：sudo exam-battle $1"
}

wait_for_port() {
    for _ in $(seq 1 30); do
        if ss -ltn | awk '{print $4}' | grep -Eq "[:.]$1\$"; then
            return 0
        fi
        if ! systemctl is-active --quiet "$SERVICE"; then
            return 1
        fi
        sleep 1
    done
    return 1
}

case "${1:-}" in
    start)
        need_root start
        systemctl start "$SERVICE"
        if ! wait_for_port "$WEB_PORT"; then
            journalctl -u "$SERVICE" -n 30 --no-pager || true
            die "伺服器沒有成功啟動，請看上面的紀錄"
        fi
        if ufw_active; then
            ufw allow "$WEB_PORT/tcp" >/dev/null
            echo "ufw：已開放手機埠號 $WEB_PORT"
        fi
        echo "伺服器已啟動。"
        echo "  手機加入網址：$PUBLIC_URL"
        echo "  電腦版：筆電執行 ssh -N -L $PORT:localhost:$PORT <帳號>@<主機IP>，登入畫面伺服器填 localhost"
        ;;
    stop)
        need_root stop
        systemctl stop "$SERVICE"
        if ufw_active; then
            ufw delete allow "$WEB_PORT/tcp" >/dev/null 2>&1 || true
            echo "ufw：已關閉手機埠號 $WEB_PORT"
        fi
        echo "伺服器已停止。"
        ;;
    restart)
        need_root restart
        systemctl restart "$SERVICE"
        wait_for_port "$WEB_PORT" || die "伺服器沒有成功啟動，請執行 sudo exam-battle logs"
        echo "伺服器已重新啟動。手機加入網址：$PUBLIC_URL"
        ;;
    status)
        systemctl status "$SERVICE" --no-pager -n 5 || true
        echo
        echo "監聽中的埠號："
        ss -ltn | awk 'NR == 1 || $4 ~ /[:.]('"$PORT"'|'"$WEB_PORT"')$/' || true
        if ufw_active; then
            echo
            echo "ufw 規則："
            ufw status | grep -E "^($PORT|$WEB_PORT)/tcp" || echo "  （沒有 $PORT／$WEB_PORT 的規則）"
        else
            echo
            echo "ufw 沒有啟用：伺服器執行時兩個埠號都直接對外開放。"
        fi
        echo
        echo "手機加入網址：$PUBLIC_URL"
        ;;
    logs)
        journalctl -u "$SERVICE" -n 100 -f
        ;;
    url)
        echo "$PUBLIC_URL"
        ;;
    *)
        sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
        exit 1
        ;;
esac
