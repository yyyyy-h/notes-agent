#!/usr/bin/env bash
#
# 一键门禁。当前阶段：阶段 2（数据地基）。
#   [1] 工具链：JDK 21 + Maven + Docker
#   [2] 构建 + 单元/集成测试（集成测试用 Testcontainers 起真 PostgreSQL）
#   [3] 产物
#
# 用法：  bash scripts/verify.sh
# 依赖：  JDK 21（JAVA_HOME_21 可覆盖）、Maven、Docker（daemon 必须在跑）

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME_21:-$HOME/.jdks/jdk-21.0.13.1}"

echo "=============================================="
echo "[1/3] 工具链"
echo "=============================================="
echo "JAVA_HOME = $JAVA_HOME"
if [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "错误：找不到 JDK 21。请安装后设置 JAVA_HOME_21，或确认 $JAVA_HOME 存在。" >&2
  exit 1
fi
"$JAVA_HOME/bin/java" -version 2>&1 | head -3
mvn -v | head -2

if ! docker ps >/dev/null 2>&1; then
  echo
  echo "错误：Docker daemon 未运行，集成测试无法执行（Testcontainers 需要它）。" >&2
  echo "启动方式：" >&2
  echo '  cmd //c start "" "/c/Users/黄粱一梦终须醒/AppData/Local/Programs/DockerDesktop/Docker Desktop.exe"' >&2
  echo "然后等 30–60 秒再重试。" >&2
  exit 1
fi
echo "Docker: $(docker --version)"

# Docker Desktop 的活动 context 用的是 dockerDesktopLinuxEngine 管道，
# 而 docker-java 默认找 docker_engine。这里把当前 context 的 host 导给 Testcontainers。
if [ -z "${DOCKER_HOST:-}" ]; then
  DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}' 2>/dev/null || true)"
  if [ -n "$DOCKER_HOST" ]; then
    export DOCKER_HOST
    echo "DOCKER_HOST = $DOCKER_HOST"
  fi
fi

echo
echo "=============================================="
echo "[2/3] 构建 + 单元/集成测试"
echo "=============================================="
cd "$ROOT/backend"
mvn -B clean verify

echo
echo "=============================================="
echo "[3/3] 产物"
echo "=============================================="
ls -lh "$ROOT"/backend/target/*.jar 2>/dev/null | awk '{print $5"  "$9}'

echo
echo "verify: OK"
