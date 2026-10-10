#!/usr/bin/env bash
# 用法: tools/codex-task.sh T1            派发任务卡 docs/tasks/T1-*.md
#       tools/codex-task.sh T1 --resume   让同一 Codex 会话按 docs/tasks/T1-REVIEW.md 返工
set -euo pipefail

TASK="$1"; MODE="${2:-}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
WT_ROOT="$(dirname "$REPO")/shiyi-wt"
WT="$WT_ROOT/$TASK"
LOGS="$WT_ROOT/logs"
MODEL="${CODEX_MODEL:-gpt-6.1-sol}"
mkdir -p "$LOGS"

CARD="$(ls "$REPO"/docs/tasks/"$TASK"-*.md | grep -v -E 'REPORT|REVIEW' | head -1)"
CARD_REL="${CARD#"$REPO"/}"

# resume 子命令不接受 -C/-s/--add-dir，统一用 -c 覆盖配置并在 worktree 目录内启动
common=(-m "$MODEL" --skip-git-repo-check
  -c 'sandbox_mode="workspace-write"'
  -c "sandbox_workspace_write.writable_roots=[\"/root/.gradle\",\"/root/.android\",\"$REPO/.git\"]")

if [[ "$MODE" == "--resume" ]]; then
  SID="$(cat "$LOGS/$TASK.session")"
  prompt="审阅意见在 docs/tasks/$TASK-REVIEW.md（已同步到你的 worktree）。逐条修改，重新跑任务卡里的验收命令全部通过后提交，并在 docs/tasks/$TASK-REPORT.md 末尾追加「返工记录」。"
  cp "$REPO/docs/tasks/$TASK-REVIEW.md" "$WT/docs/tasks/"
  ( cd "$WT" && nohup codex exec resume "${common[@]}" "$SID" "$prompt" < /dev/null >> "$LOGS/$TASK.log" 2>&1 & )
  echo "resumed $TASK ($SID)"
  exit 0
fi

if [[ ! -d "$WT" ]]; then
  git -C "$REPO" worktree add -q "$WT" -b "task/$TASK" main
  cp "$REPO/local.properties" "$WT/"
fi
# 设计图不进 git，复制给 worktree 作参考
( cd "$REPO" && find design -name '*.png' -exec cp --parents {} "$WT/" \; )

prompt="你是本项目的子代理，负责实现一张任务卡。先完整阅读 docs/ARCHITECTURE.md、docs/WORKFLOW.md 和任务卡 $CARD_REL，以及 app/src/main/java/party/biatch/shiyi/domain/ 下全部文件。
严格遵守任务卡的「可修改路径」；不得修改 domain/、构建脚本、其他任务的目录。若契约确实无法满足，写进报告，不要擅自改契约。
构建一律使用: flock /root/.gradle/shiyi-build.lock ./gradlew --offline <任务>（没有网络，依赖已在缓存）。
完成后: 跑通任务卡的验收命令 → git add/commit（中文提交信息，结尾加一行 'Co-Authored-By: Codex <noreply@openai.com>'）→ 写 docs/tasks/$TASK-REPORT.md 并一起提交。"

START=$(date +%s)
( cd "$WT" && codex exec "${common[@]}" "$prompt" < /dev/null > "$LOGS/$TASK.log" 2>&1; echo "exit=$? seconds=$(( $(date +%s) - START ))" >> "$LOGS/$TASK.log" ) &
# 会话 id 出现在日志头部
for _ in $(seq 1 60); do
  SID="$(grep -m1 -oE 'session id: [0-9a-f-]+' "$LOGS/$TASK.log" 2>/dev/null | awk '{print $3}')" || true
  [[ -n "${SID:-}" ]] && { echo "$SID" > "$LOGS/$TASK.session"; break; }
  sleep 1
done
echo "dispatched $TASK -> $WT (session ${SID:-unknown})"
