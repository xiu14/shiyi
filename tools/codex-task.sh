#!/usr/bin/env bash
# 用法: tools/codex-task.sh T1              派发任务卡 docs/tasks/T1-*.md
#       tools/codex-task.sh T1 --resume     让同一 Codex 会话按 docs/tasks/T1-REVIEW.md 返工
#       tools/codex-task.sh T1 --continue   会话进程意外中断后，让同一会话从断点继续
# 每次运行结束会在 ../shiyi-wt/logs/T1.log 追加一行 "exit=<code> seconds=<n> (<mode>)"，供监视脚本判断完成。
set -euo pipefail

TASK="$1"; MODE="${2:-}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
WT_ROOT="$(dirname "$REPO")/shiyi-wt"
WT="$WT_ROOT/$TASK"
LOGS="$WT_ROOT/logs"
LOG="$LOGS/$TASK.log"
MODEL="${CODEX_MODEL:-gpt-6.1-sol}"
mkdir -p "$LOGS"

CARD="$(ls "$REPO"/docs/tasks/"$TASK"-*.md | grep -v -E 'REPORT|REVIEW' | head -1)"
CARD_REL="${CARD#"$REPO"/}"

# resume 子命令不接受 -C/-s/--add-dir，统一用 -c 覆盖配置并在 worktree 目录内启动。
# network_access：Gradle 需要本地 socket（守护进程、文件锁通信），关掉网络时沙箱会禁止 socket。
# .git 在沙箱里总是只读，所以 Codex 不提交，由 Claude 审阅后提交。
common=(-m "$MODEL" --skip-git-repo-check
  -c 'sandbox_mode="workspace-write"'
  -c 'sandbox_workspace_write.network_access=true'
  -c "sandbox_workspace_write.writable_roots=[\"/root/.gradle\",\"/root/.android\",\"$REPO/.git\"]")

# 用 setsid 完全脱离调用者的会话：Claude 会话断线重启时，子代理不能跟着被杀。
run_detached() {  # run_detached <mode> <codex 参数...>
  local mode="$1"; shift
  local runner="$LOGS/$TASK.$mode.sh"
  {
    echo "cd $(printf %q "$WT") || exit 1"
    echo "START=\$(date +%s)"
    printf 'codex'; printf ' %q' "$@"; echo " < /dev/null >> $(printf %q "$LOG") 2>&1"
    echo "echo \"exit=\$? seconds=\$(( \$(date +%s) - START )) ($mode)\" >> $(printf %q "$LOG")"
  } > "$runner"
  setsid nohup bash "$runner" > /dev/null 2>&1 < /dev/null &
}

no_commit="不要 git commit（.git 在沙箱中只读，由 Claude 审阅后提交）。"

case "$MODE" in
  --resume|--continue)
    SID="$(cat "$LOGS/$TASK.session")"
    if [[ "$MODE" == "--resume" ]]; then
      cp "$REPO/docs/tasks/$TASK-REVIEW.md" "$WT/docs/tasks/"
      prompt="审阅意见在 docs/tasks/$TASK-REVIEW.md（已同步到你的 worktree）。逐条修改，重新跑任务卡里的验收命令直到全部通过（沙箱允许 socket，Gradle 可以运行），然后在 docs/tasks/$TASK-REPORT.md 末尾追加「返工记录」。$no_commit"
    else
      prompt="你上一次运行被意外中断了。先检查 worktree 当前状态（git status、已写的文件），从中断处继续完成当前目标（任务卡或 docs/tasks/$TASK-REVIEW.md 里的审阅意见），验收命令必须真正跑通，最后更新 docs/tasks/$TASK-REPORT.md。$no_commit"
    fi
    echo "=== ${MODE#--} $(date +%H:%M) ===" >> "$LOG"
    run_detached "${MODE#--}" exec resume "${common[@]}" "$SID" "$prompt"
    echo "${MODE#--} $TASK ($SID)"
    exit 0
    ;;
esac

if [[ ! -d "$WT" ]]; then
  git -C "$REPO" worktree add -q "$WT" -b "task/$TASK" main
  cp "$REPO/local.properties" "$WT/"
fi
# 设计图不进 git，复制给 worktree 作参考
( cd "$REPO" && find design -name '*.png' -exec cp --parents {} "$WT/" \; )

prompt="你是本项目的子代理，负责实现一张任务卡。先完整阅读 docs/ARCHITECTURE.md、docs/WORKFLOW.md 和任务卡 $CARD_REL，以及 app/src/main/java/party/biatch/shiyi/domain/ 下全部文件。
严格遵守任务卡的「可修改路径」；不得修改 domain/、构建脚本、其他任务的目录。若契约确实无法满足，写进报告，不要擅自改契约。
构建一律使用: flock /root/.gradle/shiyi-build.lock ./gradlew --offline <任务>（依赖已在缓存）。
完成后: 跑通任务卡的验收命令（必须真正运行并全部通过）→ 写 docs/tasks/$TASK-REPORT.md（做了什么、测试结果、偏离、风险）。$no_commit"

: > "$LOG"
run_detached "dispatch" exec "${common[@]}" "$prompt"
# 会话 id 出现在日志头部
for _ in $(seq 1 60); do
  SID="$(grep -m1 -oE 'session id: [0-9a-f-]+' "$LOG" 2>/dev/null | awk '{print $3}')" || true
  [[ -n "${SID:-}" ]] && { echo "$SID" > "$LOGS/$TASK.session"; break; }
  sleep 1
done
echo "dispatched $TASK -> $WT (session ${SID:-unknown})"
