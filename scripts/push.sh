#!/usr/bin/env bash
#
# 一键推送。把中文路径 / 443 端口 / 密钥位置这些坑封装掉。
#
# 用法：  bash scripts/push.sh [git push 的其它参数]
# 依赖：  私钥在 E:\_tools\ssh\id_rsa（可用 SSH_KEY 覆盖）；VPN 需开启

set -euo pipefail

SSH_KEY="${SSH_KEY:-/e/_tools/ssh/id_rsa}"
SSH_KNOWN_HOSTS="${SSH_KNOWN_HOSTS:-/e/_tools/ssh/known_hosts}"

if [ ! -f "$SSH_KEY" ]; then
  echo "错误：找不到私钥 $SSH_KEY" >&2
  echo "提示： cp ~/.ssh/id_rsa /e/_tools/ssh/id_rsa && chmod 600 /e/_tools/ssh/id_rsa" >&2
  exit 1
fi

export GIT_SSH_COMMAND="ssh -i $SSH_KEY -o IdentitiesOnly=yes -o UserKnownHostsFile=$SSH_KNOWN_HOSTS -o StrictHostKeyChecking=accept-new"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "== 远程 =="
git remote -v | head -2
echo "== 待推送 =="
git log --oneline @{u}..HEAD 2>/dev/null || echo "（首次推送或尚无上游）"
echo

git push "$@"
