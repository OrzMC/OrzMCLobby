#!/usr/bin/env bash
# 部署 OrzMCLobby 到测试服的 Velocity 实例，并验证插件真的被加载。
#
# 全部参数可用环境变量覆盖（默认值是当前测试服）：
#   MCSM_BASE             面板地址，默认 http://127.0.0.1:23333
#   MCSM_DAEMON_ID        节点 id
#   MCSM_VELOCITY_UUID    Velocity 实例 uuid
#   MCSM_APIKEY_FILE      面板 apikey 文件（**工程外**，不入库、不打印）
#   MCSM_VELOCITY_CONTAINER 容器名（只用于读日志）
#   PLUGIN_DIR            Velocity 实例的 plugins 目录（缺省由实例数据根 + uuid 推导）
#   JAR                   要部署的 jar（缺省 build/libs/OrzMCLobby-*.jar）
#
# 铁律：**不要 `docker restart`** 面板管理的实例容器（容器先停后删，restart 等于持久停服）。
# 一律走面板 stop → 轮询 status==0 → open。docker 命令在宿主上一律 `wsl.exe -e docker …`。
set -euo pipefail

MCSM_BASE="${MCSM_BASE:-http://127.0.0.1:23333}"
MCSM_DAEMON_ID="${MCSM_DAEMON_ID:-fbb3492c9622482f8465f2a77bbaa6d5}"
MCSM_VELOCITY_UUID="${MCSM_VELOCITY_UUID:-e09d92431092412b940e1e77f307e946}"
MCSM_VELOCITY_CONTAINER="${MCSM_VELOCITY_CONTAINER:-orzmc-velocity}"
MCSM_APIKEY_FILE="${MCSM_APIKEY_FILE:-$HOME/AppData/Local/hermes/cache/scratch/mc_api_key.txt}"
# 面板返回的 JSON 用一个 python 解析；Windows 上 `python3` 可能是商店占位符，可用 PYTHON_BIN 覆盖
PYTHON_BIN="${PYTHON_BIN:-python3}"
INSTANCE_ROOT="${INSTANCE_ROOT:-/e/orzmc/mcsmanager/daemon/data/InstanceData}"
PLUGIN_DIR="${PLUGIN_DIR:-$INSTANCE_ROOT/$MCSM_VELOCITY_UUID/plugins}"

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

jar="${JAR:-}"
if [[ -z "$jar" ]]; then
  jar="$(find build/libs -maxdepth 1 -name 'OrzMCLobby-*.jar' ! -name '*-sources.jar' -print -quit 2>/dev/null || true)"
fi
[[ -f "$jar" ]] || { echo "找不到 jar，请先 ./gradlew --no-daemon build（或设 JAR=…）" >&2; exit 1; }
[[ -f "$MCSM_APIKEY_FILE" ]] || { echo "找不到面板 apikey 文件: $MCSM_APIKEY_FILE" >&2; exit 1; }
KEY="$(cat "$MCSM_APIKEY_FILE")"

status() {
  curl -s "$MCSM_BASE/api/instance?apikey=$KEY&daemonId=$MCSM_DAEMON_ID&uuid=$MCSM_VELOCITY_UUID" \
    | "$PYTHON_BIN" -c "import sys,json;print(json.load(sys.stdin)['data']['status'])"
}

echo "== 1/5 拷 jar → $PLUGIN_DIR"
mkdir -p "$PLUGIN_DIR"
# 保留旧版本一份便于回滚（只留最近一个 .bak）；同时清掉**旧构建名**的 jar，
# 否则同一个 @Plugin(id=orzmclobby) 会在 plugins/ 里出现两份，Velocity 两份都不加载。
find "$PLUGIN_DIR" -maxdepth 1 -name '*.jar.bak' -delete
for old in "$PLUGIN_DIR"/OrzMCLobby-*.jar "$PLUGIN_DIR"/orzmclobby-*.jar; do
  [[ -e "$old" ]] || continue
  cp -f "$old" "$old.bak"
  [[ "$(basename "$old")" == "$(basename "$jar")" ]] || {
    echo "   移除旧构建名同名插件: $(basename "$old")（备份为 .bak）"
    rm -f "$old"
  }
done
cp -f "$jar" "$PLUGIN_DIR/$(basename "$jar")"
echo "   $(basename "$jar") ← $(du -h "$jar" | cut -f1)"

echo "== 2/5 面板 stop"
curl -s -X POST "$MCSM_BASE/api/protected_instance/stop?apikey=$KEY&uuid=$MCSM_VELOCITY_UUID&daemonId=$MCSM_DAEMON_ID" >/dev/null

echo "== 3/5 等 status==0"
for i in $(seq 1 60); do
  [[ "$(status)" == "0" ]] && { echo "   stopped after ${i}s"; break; }
  sleep 1
done
[[ "$(status)" == "0" ]] || { echo "停止超时（仍非 0），中止" >&2; exit 1; }

echo "== 4/5 面板 open + 等监听"
curl -s -X POST "$MCSM_BASE/api/protected_instance/open?apikey=$KEY&uuid=$MCSM_VELOCITY_UUID&daemonId=$MCSM_DAEMON_ID" >/dev/null
# 启动耗时波动很大（实测 14s 与 119s 都出现过：EaglerXServer 会拉证书/皮肤库），给足窗口
listening=0
for i in $(seq 1 240); do
  if wsl.exe -e docker logs --since 120s "$MCSM_VELOCITY_CONTAINER" 2>&1 | grep -q "Listening on /0.0.0.0:25565"; then
    echo "   listening after ${i}s"; listening=1; break
  fi
  sleep 1
done
[[ "$listening" == "1" ]] || { echo "90s 内没等到 Listening on，去看容器日志" >&2; exit 1; }
sleep 6

echo "== 5/5 插件加载行"
wsl.exe -e docker logs --since 60s "$MCSM_VELOCITY_CONTAINER" 2>&1 \
  | grep -Ei "orzmclobby|limboapi" | tail -8
wsl.exe -e docker logs --since 60s "$MCSM_VELOCITY_CONTAINER" 2>&1 \
  | grep -q "orzmclobby" || { echo "日志里没有 orzmclobby 行 —— 插件可能没加载" >&2; exit 1; }
echo "部署完成 ✅"
