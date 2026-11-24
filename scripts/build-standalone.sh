#!/usr/bin/env bash
# 单端口部署：构建前端 → 打进 Java jar → 一个地址访问。
#
#   http://<host>:8080/        前端
#   http://<host>:8080/api/…   后端
#
# Python agent-service 另起（规划用），Java 通过 AGENT_BASE_URL 访问它。
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME_21:-$HOME/.jdks/jdk-21.0.13.1}"
export PATH="$JAVA_HOME/bin:$PATH"

STATIC="backend/src/main/resources/static"

echo "=============================================="
echo "[1/4] 前端类型检查 + 单测"
echo "=============================================="
(cd frontend && npm run typecheck && npm run test --silent)

echo "=============================================="
echo "[2/4] 前端构建"
echo "=============================================="
(cd frontend && npm run build)

echo "=============================================="
echo "[3/4] 拷贝构建产物到 Java 静态目录"
echo "=============================================="
rm -rf "$STATIC"
mkdir -p "$STATIC"
cp -r frontend/dist/. "$STATIC/"
echo "已拷贝: $(find "$STATIC" -type f | wc -l) 个文件"

echo "=============================================="
echo "[4/4] 打包 jar（跳过测试：测试已在 verify.sh 跑过）"
echo "=============================================="
(cd backend && mvn -B -q clean package -DskipTests)

JAR=$(ls backend/target/notes-agent-backend-*.jar | head -1)
echo
echo "构建完成：$JAR"
echo "启动："
echo "  AGENT_ENABLED=true LLM_ENABLED=true LLM_API_KEY=... \\"
echo "  java -jar $JAR --server.port=8080"
