#!/usr/bin/env bash
#
# 前端门禁：类型检查 + 单测 + 构建。
# 与 backend 的 verify.sh 分开，避免每次改后端都要装 node 依赖。
#
# 用法：  bash scripts/verify-frontend.sh
# 依赖：  Node 20.19+ / 22.12+（本机 24）、npm

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/frontend"

echo "=============================================="
echo "[1/3] 依赖"
echo "=============================================="
node -v
npm -v
if [ ! -d node_modules ]; then
  echo "node_modules 不存在，按 package-lock.json 安装（npm ci）"
  npm ci --no-audit --no-fund
else
  echo "node_modules 已存在，跳过安装"
fi

echo
echo "=============================================="
echo "[2/3] 类型检查 + 单测"
echo "=============================================="
npm run typecheck
npm run test

echo
echo "=============================================="
echo "[3/3] 构建"
echo "=============================================="
npm run build
ls -lh dist/assets 2>/dev/null | awk 'NR>1 {print $5"  "$9}'

echo
echo "verify-frontend: OK"
