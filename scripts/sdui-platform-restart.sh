#!/usr/bin/env bash
# 重启本地平台（LCD_085 开发用），供端到端对拍脚本调用。
#
# 为什么要有这个脚本，而不是让每个脚本自己写启动命令：
#
#   1. **端口必须显式钉住**。本机实测不指定 --server.port 时会随机绑定（例如 57356），
#      对拍脚本连的却是 18080，表现为"平台没起来"。这个坑踩过一次就够了。
#   2. **进程必须真正脱离调用方**。`mvnw spring-boot:run` 是以调用方的子进程身份跑的；
#      调用方（脚本 / 工具 shell）一退出，它常常连带被杀，于是紧接着的"重启后校验"
#      看到的是一个刚死掉的平台。这里用 nohup + setsid(若可用) + disown 三层脱离。
#   3. **MCP 客户端要关掉**。本机连不上外部 MCP 时 Spring 上下文启动会卡 20s 超时，
#      与本次要验的东西无关，却会让"就绪轮询"超时。
#
# 用法：
#   ./scripts/sdui-platform-restart.sh                 # 默认 18080
#   PORT=18081 ./scripts/sdui-platform-restart.sh
#
# 本脚本**只负责把进程拉起来**，"等就绪"交给调用方轮询（对拍脚本自己会轮询）。
# 这样脚本本身保持无状态，失败也不会被误判成"平台已就绪"。

set -u

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PORT="${PORT:-18080}"
PROFILE="${PROFILE:-macos}"
CONSOLE_LOG="${CONSOLE_LOG:-$REPO_ROOT/logs/platform-console.log}"
APP_MAIN_CLASS="com.zwbd.agentnexus.DbCrawlerV4Application"

if ! [[ "$PORT" =~ ^[0-9]+$ ]] || [ "${#PORT}" -gt 5 ]; then
  echo "无效 PORT（要求 1–65535 的数字）: $PORT" >&2
  exit 2
fi
PORT="$((10#$PORT))"
if [ "$PORT" -lt 1 ] || [ "$PORT" -gt 65535 ]; then
  echo "无效 PORT（要求 1–65535 的数字）: $PORT" >&2
  exit 2
fi

listeners_on_port() {
  lsof -tiTCP:"$PORT" -sTCP:LISTEN 2>/dev/null || true
}

is_agentnexus_listener() {
  local pid="$1"
  local command
  command="$(ps -p "$pid" -o command= 2>/dev/null || true)"
  [[ "$command" == *"$APP_MAIN_CLASS"* ]]
}

stop_agentnexus_listeners() {
  local pids pid remaining
  pids="$(listeners_on_port)"
  [ -z "$pids" ] && return 0

  for pid in $pids; do
    if ! is_agentnexus_listener "$pid"; then
      echo "拒绝重启：端口 $PORT 的监听进程无法确认为 AgentNexus（pid=$pid）" >&2
      ps -p "$pid" -o command= >&2 || true
      return 2
    fi
  done

  echo "停止 AgentNexus 监听进程: $pids"
  for pid in $pids; do
    kill "$pid" 2>/dev/null || true
  done
  for _ in $(seq 1 20); do
    [ -z "$(listeners_on_port)" ] && return 0
    sleep 0.5
  done

  remaining="$(listeners_on_port)"
  for pid in $remaining; do
    if ! is_agentnexus_listener "$pid"; then
      echo "拒绝强制结束端口 $PORT 上无法确认归属的监听进程（pid=$pid）" >&2
      ps -p "$pid" -o command= >&2 || true
      return 2
    fi
  done
  if [ -n "$remaining" ]; then
    echo "AgentNexus 未响应 TERM，强制结束: $remaining"
    for pid in $remaining; do
      kill -9 "$pid" 2>/dev/null || true
    done
    sleep 1
  fi

  remaining="$(listeners_on_port)"
  if [ -n "$remaining" ]; then
    echo "端口 $PORT 仍被占用，取消启动新实例: $remaining" >&2
    return 1
  fi
}

cd "$REPO_ROOT" || exit 1

# maven-status 用改名而不是 rm：该目录文件数会触发批量删除保护，rm 被拒后
# `&&` 链会短路，构建会在 1 秒内"成功"结束 —— 一次静默的假成功。
if [ -d target/maven-status ]; then
  mv target/maven-status "target/maven-status.bak.$(date +%s)" 2>/dev/null || true
fi

# 只停止可验证属于 AgentNexus 的监听 socket；不按端口盲杀其他应用。
stop_agentnexus_listeners || exit $?

mkdir -p "$REPO_ROOT/logs"
: > "$CONSOLE_LOG"

echo "启动平台: port=$PORT profile=$PROFILE 控制台日志=$CONSOLE_LOG"
# 使用新 session 启动，避免验收脚本/工具 shell 结束时连带终止 Spring 进程。
# Python 的 start_new_session 在 macOS 与 Linux 均可用，不依赖 macOS 缺省未安装的 setsid。
python3 -c 'import os, subprocess, sys
root, log_path, port, profile = sys.argv[1:]
env = os.environ.copy()
env["MAVEN_HOME"] = ""
args = [os.path.join(root, "mvnw"), "spring-boot:run",
        f"-Dspring-boot.run.profiles={profile}",
        f"-Dspring-boot.run.arguments=--server.port={port} --spring.ai.mcp.client.enabled=false",
        "-DskipTests"]
log = open(log_path, "ab", buffering=0)
process = subprocess.Popen(args, cwd=root, env=env, stdin=subprocess.DEVNULL,
                           stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
                           close_fds=True)
print(f"已拉起脱离调用会话的 mvnw 进程 pid={process.pid}")' \
  "$REPO_ROOT" "$CONSOLE_LOG" "$PORT" "$PROFILE"
exit 0
