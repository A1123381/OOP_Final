#!/usr/bin/env bash
# 在筆電（Git Bash）打包要放到 Ubuntu 主機的伺服器檔案（見 deploy/README.md）
#
#   bash deploy/package.sh [--skip-build]
#
# 產生 dist/exam-battle-server.tar.gz，內容：
#   exam-battle-server.jar（含所有套件）、db/、install.sh、exam-battle.sh、README.md
# 不包含 config/db.properties、config/web.properties（主機上由 install.sh 產生）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/dist/exam-battle-server"
TARBALL="$ROOT/dist/exam-battle-server.tar.gz"
SKIP_BUILD=false
[[ "${1:-}" == "--skip-build" ]] && SKIP_BUILD=true

cd "$ROOT"
if ! $SKIP_BUILD; then
    if ! command -v mvn >/dev/null; then
        echo "找不到 mvn。請把 Maven 加進 PATH，或先自行執行 mvn -q package 後加上 --skip-build" >&2
        exit 1
    fi
    echo "==> 建置（mvn -q -DskipTests package）"
    mvn -q -DskipTests package
fi

JAR="$(ls server/target/server-*.jar 2>/dev/null | grep -v -e original- -e -tests | head -1 || true)"
[[ -n "$JAR" ]] || { echo "找不到 server/target/server-*.jar，請先建置" >&2; exit 1; }

echo "==> 整理到 $OUT"
rm -rf "$OUT" "$TARBALL"
mkdir -p "$OUT/db/migrations"
cp "$JAR" "$OUT/exam-battle-server.jar"
cp db/schema.sql db/seed_subjects.sql "$OUT/db/"
cp db/migrations/*.sql "$OUT/db/migrations/"
cp deploy/ubuntu/install.sh deploy/ubuntu/exam-battle.sh deploy/README.md "$OUT/"
# Windows 可能把換行轉成 CRLF，Ubuntu 的 bash 會執行失敗
sed -i 's/\r$//' "$OUT"/*.sh "$OUT"/db/*.sql "$OUT"/db/migrations/*.sql

echo "==> 壓縮成 $TARBALL"
tar -C "$ROOT/dist" --owner=0 --group=0 --mode='u+rwX,go+rX,go-w' -czf "$TARBALL" exam-battle-server

SIZE="$(du -h "$TARBALL" | cut -f1)"
cat <<EOF

完成：dist/exam-battle-server.tar.gz（$SIZE）

上傳並安裝（把 <帳號>、<主機IP> 換成你的）：
  scp dist/exam-battle-server.tar.gz <帳號>@<主機IP>:~
  ssh <帳號>@<主機IP>
  rm -rf exam-battle-server && tar xzf exam-battle-server.tar.gz && cd exam-battle-server
  sudo bash install.sh --public-url http://<主機IP>:8080   （第一次安裝）
  sudo bash install.sh                                      （更新版本：沿用上次的網址與埠號）
EOF
