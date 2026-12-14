#!/usr/bin/env bash
# 择栖（ZeQi）macOS / Linux 本地源码一键启动脚本（对标 Windows 的 start-local.ps1）
# 功能：自动定位 JDK 21、检查初始数据库、防多开冲突、端口自动避让并拉起 ./gradlew bootRun。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

jdk_major_version() {
  local home="$1"
  if [ -f "$home/release" ]; then
    local rel=""
    rel="$(grep -E '^JAVA_VERSION=' "$home/release" 2>/dev/null | head -n 1 | sed -E 's/^JAVA_VERSION="([0-9]+).*/\1/' || true)"
    if [ -n "$rel" ]; then
      printf '%s\n' "$rel"
      return 0
    fi
  fi
  if [ -x "$home/bin/java" ]; then
    "$home/bin/java" -version 2>&1 | head -n 1 | sed -E 's/.*version "([0-9]+).*/\1/' || true
    return 0
  fi
  return 1
}

is_jdk21_home() {
  local cand="${1:-}"
  [ -n "$cand" ] && [ -x "$cand/bin/java" ] || return 1
  local major=""
  major="$(jdk_major_version "$cand" || true)"
  [ "$major" = "21" ]
}

find_jdk21_home() {
  local cand=""

  for cand in "${ZEQI_JDK_HOME:-}" "${JAVA_HOME:-}"; do
    if is_jdk21_home "$cand"; then
      printf '%s\n' "$cand"
      return 0
    fi
  done

  for cand in \
    "$REPO_ROOT"/../.tools/jdk21/* \
    "$REPO_ROOT"/../.tools/jdk21/*/Contents/Home \
    "$HOME"/.gradle/jdks/* \
    "$HOME"/.gradle/jdks/*/Contents/Home \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /Library/Java/JavaVirtualMachines/*/Contents/Home \
    "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home \
    /usr/lib/jvm/java-21-* \
    /usr/lib/jvm/temurin-21-* \
    /usr/lib/jvm/jdk-21* \
    "$HOME"/.sdkman/candidates/java/21*; do
    if is_jdk21_home "$cand"; then
      printf '%s\n' "$cand"
      return 0
    fi
  done

  if [ -x /usr/libexec/java_home ]; then
    cand="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    if is_jdk21_home "$cand"; then
      printf '%s\n' "$cand"
      return 0
    fi
  fi

  if command -v java >/dev/null 2>&1; then
    local path_java=""
    path_java="$(command -v java)"
    # macOS 缺失 JDK 时 /usr/bin/java 是系统占位桩，避免触发系统弹窗；macOS 场景已由上方 java_home 覆盖。
    if [ "$path_java" != "/usr/bin/java" ] || [ ! -x /usr/libexec/java_home ]; then
      cand="$("$path_java" -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java\.home =/{print $2; exit}' || true)"
      if is_jdk21_home "$cand"; then
        printf '%s\n' "$cand"
        return 0
      fi
    fi
  fi

  return 1
}

is_valid_port() {
  case "${1:-}" in
    ''|*[!0-9]*) return 1 ;;
  esac
  [ "$1" -ge 1 ] && [ "$1" -le 65535 ]
}

is_loopback_port_free() {
  local port="$1"

  if command -v lsof >/dev/null 2>&1; then
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
      return 1
    fi
  elif command -v ss >/dev/null 2>&1; then
    if ss -ltn "sport = :$port" 2>/dev/null | awk 'NR > 1 { found = 1 } END { exit(found ? 0 : 1) }'; then
      return 1
    fi
  fi

  if command -v curl >/dev/null 2>&1; then
    local rc=0
    curl -sS --noproxy '*' --connect-timeout 1 --max-time 1 -o /dev/null "http://127.0.0.1:${port}/" >/dev/null 2>&1 || rc=$?
    if [ "$rc" -ne 7 ]; then
      return 1
    fi
  fi

  return 0
}

is_zeqi_running_on_port() {
  local port="$1"
  command -v curl >/dev/null 2>&1 || return 1
  local resp=""
  resp="$(curl -fsS --noproxy '*' --connect-timeout 1 --max-time 2 "http://127.0.0.1:${port}/api/health" 2>/dev/null || true)"
  [ -n "$resp" ] || return 1
  printf '%s' "$resp" | grep -Eq '"service"[[:space:]]*:[[:space:]]*"ZeQi"' \
    && printf '%s' "$resp" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"(UP|DEGRADED|HEALTHY)"'
}

stop_if_existing_zeqi_on_port() {
  local port="$1"
  if is_zeqi_running_on_port "$port"; then
    printf '\n'
    printf '[择栖] 检测到 127.0.0.1:%s 上已有择栖实例正在运行（可能最小化在菜单栏/托盘，或已启动桌面端）。\n' "$port"
    printf '[择栖] 为避免多个实例同时写入同一个 SQLite 数据库，已中止本次重复启动。\n'
    printf '[择栖] 请直接使用现有窗口 / 访问 http://127.0.0.1:%s/ ，或先退出已有择栖实例后再启动。\n' "$port"
    exit 1
  fi
}

pick_ephemeral_port() {
  if command -v node >/dev/null 2>&1; then
    local port=""
    port="$(node -e "const s=require('net').createServer();s.listen(0,'127.0.0.1',()=>{console.log(s.address().port);s.close();});" 2>/dev/null || true)"
    if is_valid_port "$port"; then
      printf '%s\n' "$port"
      return 0
    fi
  fi

  local tmp_base="${TMPDIR:-/tmp}"
  tmp_base="${tmp_base%/}"
  local tmp_dir=""
  tmp_dir="$(mktemp -d "${tmp_base}/zeqi-port.XXXXXX")"
  local tmp_java="${tmp_dir}/ZeQiPortProbe.java"
  cat > "$tmp_java" <<'JAVA'
import java.net.InetAddress;
import java.net.ServerSocket;

public class ZeQiPortProbe {
    public static void main(String[] args) throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            System.out.println(socket.getLocalPort());
        }
    }
}
JAVA
  local port=""
  port="$("$JAVA_HOME/bin/java" "$tmp_java" 2>/dev/null || true)"
  rm -rf "$tmp_dir"
  if is_valid_port "$port"; then
    printf '%s\n' "$port"
    return 0
  fi
  return 1
}

# 1. 自动定位 JDK 21（避免系统默认 JDK 25/27 导致 Gradle 编译报错）
if ! JDK21_HOME="$(find_jdk21_home)"; then
  printf '[择栖] 未找到 JDK 21。\n' >&2
  printf '[择栖] macOS 可执行：brew install openjdk@21，并设置 JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home\n' >&2
  printf '[择栖] Linux 请安装 Temurin / OpenJDK 21 并导出 JAVA_HOME 后重试（详见 doc/macOS-本地运行.md）。\n' >&2
  exit 1
fi

export JAVA_HOME="$JDK21_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
export SERVER_ADDRESS="127.0.0.1"

printf '[择栖] 使用 JDK 21: %s\n' "$JAVA_HOME"

# 2. 检查初始数据库（支持通过 ZEQI_DB_URL / ZEQI_DATA_DIR 自定义路径）
if [ -z "${ZEQI_DB_URL:-}" ] && [ -z "${ZEQI_DATA_DIR:-}" ] && [ ! -f "$REPO_ROOT/db/zeqi.db" ]; then
  printf '[择栖] 未找到初始数据库 db/zeqi.db。\n' >&2
  printf '[择栖] 请从 GitHub Releases 下载便携包，取出 app/template/zeqi.db 放入 %s/db/zeqi.db（老用户升级请勿覆盖）。\n' "$REPO_ROOT" >&2
  exit 1
fi

# 3. 提示 Node.js 依赖（首次构建前端与 Patchright 驱动需要）
if [ ! -f "$REPO_ROOT/build/patchright-driver/package/cli.js" ] && ! command -v node >/dev/null 2>&1; then
  printf '[择栖] 提示：当前 PATH 未检测到 node，若首次运行需自动安装 Patchright 驱动或构建前端，请先安装 Node.js 20.9+。\n' >&2
fi

# 4. 端口防冲突与防多开（与 start-local.ps1 保持一致）
preferred_port=9527
if is_valid_port "${SERVER_PORT:-}"; then
  preferred_port="$SERVER_PORT"
fi

if ! is_loopback_port_free "$preferred_port"; then
  stop_if_existing_zeqi_on_port "$preferred_port"

  selected_port=""
  for candidate in 9527 19527 29527 39527; do
    [ "$candidate" -eq "$preferred_port" ] && continue
    if is_loopback_port_free "$candidate"; then
      if [ -z "$selected_port" ]; then
        selected_port="$candidate"
      fi
    else
      stop_if_existing_zeqi_on_port "$candidate"
    fi
  done

  if [ -z "$selected_port" ]; then
    selected_port="$(pick_ephemeral_port || true)"
  fi
  if ! is_valid_port "$selected_port"; then
    printf '[择栖] 无法分配可用的本地空闲端口，请手动指定 SERVER_PORT 后重试。\n' >&2
    exit 1
  fi

  export SERVER_PORT="$selected_port"
  printf '[择栖] 首选端口 %s 已被其他程序占用，已自动切换至空闲端口 %s 启动。\n' "$preferred_port" "$selected_port"
else
  for candidate in 9527 19527 29527 39527; do
    if [ "$candidate" -ne "$preferred_port" ] && ! is_loopback_port_free "$candidate"; then
      stop_if_existing_zeqi_on_port "$candidate"
    fi
  done
  export SERVER_PORT="$preferred_port"
fi

if [ ! -x "$REPO_ROOT/gradlew" ]; then
  chmod +x "$REPO_ROOT/gradlew"
fi

printf '[择栖] 正在启动本地服务：http://127.0.0.1:%s/\n' "$SERVER_PORT"
if [ "$#" -gt 0 ]; then
  exec "$REPO_ROOT/gradlew" bootRun "$@"
else
  exec "$REPO_ROOT/gradlew" bootRun
fi
