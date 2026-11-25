#!/usr/bin/env bash
# 一条命令起全套：数据库 + 思考层 + 后端（含前端）。
#
#   bash scripts/docker-up.sh          # 构建并启动
#   bash scripts/docker-up.sh --no-build   # 不重建镜像，只启动
#
# 密钥从 .env.docker 读取（不存在就用空值，功能自动降级为 fail-closed）。
set -euo pipefail
cd "$(dirname "$0")/.."

if [ ! -f .env.docker ]; then
  echo "[提示] 没有 .env.docker，将从模板复制一份（密钥留空 → LLM/向量功能自动关闭）"
  cp .env.docker.example .env.docker
fi

BUILD_FLAG="--build"
if [ "${1:-}" = "--no-build" ]; then
  BUILD_FLAG=""
fi

echo "[1/3] 构建并启动容器…"
docker compose --env-file .env.docker up -d ${BUILD_FLAG}

echo "[2/3] 等待后端健康检查（最多 180 秒）…"
for i in $(seq 1 60); do
  status=$(docker inspect --format='{{.State.Health.Status}}' notes-agent-backend 2>/dev/null || echo "starting")
  if [ "$status" = "healthy" ]; then
    echo "      后端已就绪"
    break
  fi
  if [ "$i" = "60" ]; then
    echo "[失败] 后端 180 秒内没有变健康，下面是最后 50 行日志："
    docker compose logs --tail=50 backend
    exit 1
  fi
  sleep 3
done

echo "[3/3] 验证接口…"
curl -fsS "http://localhost:${APP_PORT:-8080}/api/health" >/dev/null && echo "      /api/health OK"

cat <<EOF

全套已启动：
  网页      http://localhost:${APP_PORT:-8080}
  数据库    localhost:${DB_PORT:-5432}（仅在 .env.docker 里配置端口时暴露）
  思考层    容器内 agent:8001（不对外）

常用命令：
  docker compose logs -f backend
  docker compose down          # 停止（数据保留在卷 dbdata）
  docker compose down -v       # 停止并删除数据（危险）
EOF
