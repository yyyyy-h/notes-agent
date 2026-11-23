#!/usr/bin/env bash
#
# 一键门禁：本切片为「骨架可构建可启动」。
# 后续切片会在这里追加：lint、架构测试、Testcontainers 集成测试、迁移 up/down 演练、前端构建。
#
# 用法：  bash scripts/verify.sh
# 依赖：  JDK 21（可用 JAVA_HOME_21 覆盖）、Maven、bash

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

echo
echo "=============================================="
echo "[2/3] 构建 + 单元测试"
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
