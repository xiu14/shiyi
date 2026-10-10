cd /root/workspace/memory-assistant || exit 1
START=$(date +%s)
codex exec -m gpt-6.1-sol --skip-git-repo-check \
  -c 'sandbox_mode="workspace-write"' -c 'sandbox_workspace_write.network_access=true' \
  "你负责一项独立的评测任务。完整阅读 eval/local/TASK.md 并严格按其执行，最终产出 eval/local/REPORT.md。" \
  < /dev/null > eval/local/codex.log 2>&1
echo "exit=$? seconds=$(( $(date +%s) - START ))" >> eval/local/codex.log
