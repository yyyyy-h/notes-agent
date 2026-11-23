#!/usr/bin/env bash
# Python Agent 服务验证门禁：依赖 → 单测 → 契约测试。
set -euo pipefail
cd "$(dirname "$0")/.."

echo "=============================================="
echo "[1/3] Python 环境"
echo "=============================================="
PY="agent-service/.venv/Scripts/python.exe"
[ -f "$PY" ] || PY="agent-service/.venv/bin/python"

if [ ! -x "$PY" ]; then
    echo "创建虚拟环境…"
    python -m venv agent-service/.venv
    [ -f "agent-service/.venv/Scripts/python.exe" ] && PY="agent-service/.venv/Scripts/python.exe" || PY="agent-service/.venv/bin/python"
    "$PY" -m pip install -q --upgrade pip
    "$PY" -m pip install -q -r agent-service/requirements.txt
fi
"$PY" --version

echo "=============================================="
echo "[2/3] 单测 + 契约测试"
echo "=============================================="
cd agent-service
./.venv/Scripts/python.exe -m pytest -q 2>/dev/null || ./.venv/bin/python -m pytest -q

echo
echo "verify-agent: OK"
