# Claude × Codex 协作流程（试行）

目标：Claude 负责架构、契约、拆任务、审阅、构建与集成；Codex（`gpt-6.1-sol`）作为子代理实现边界清楚的模块。
本文件随试行结果修订，稳定后作为固定流程。

## 角色

| 角色 | 负责 | 不做 |
|---|---|---|
| Claude | `domain/` 契约、任务卡、派发、审阅 diff、构建与测试、合并、集成（`AppContainer`）、联调 | 不替 Codex 重写整块实现（只做小修或给返工意见） |
| Codex | 按任务卡在独立 worktree 里实现、写单元测试、自测构建、在任务分支提交、写报告 | 不改任务卡范围外的文件，尤其是 `domain/`、构建脚本 |

## 步骤

1. **契约**：Claude 在 `main` 上写好 `domain/` 接口与任务卡 `docs/tasks/Tn-*.md`（目标、可改文件、要实现的接口、验收命令、约束），提交。
2. **派发**：`tools/codex-task.sh Tn`
   - 在 `../shiyi-wt/Tn` 建 worktree，分支 `task/Tn`；
   - `codex exec -m gpt-6.1-sol -s workspace-write --add-dir ~/.gradle`，日志写 `../shiyi-wt/logs/Tn.log`，会话 id 记在 `Tn.session`。
3. **构建互斥**：8GB 内存只允许一个 Gradle 同时跑。所有人（含 Claude）构建都用
   `flock /root/.gradle/shiyi-build.lock ./gradlew --offline ...`。
4. **Codex 自检**：完成后必须跑任务卡里的验收命令（编译 + 单元测试）并全部通过，在分支上提交，写 `docs/tasks/Tn-REPORT.md`（做了什么、偏离、未完成、风险）。
5. **审阅**（Claude）：`git diff main...task/Tn`；检查契约是否被改、范围外文件、正确性、测试是否真测到东西；自己再跑一次验收命令。
6. **返工**：意见写进 `docs/tasks/Tn-REVIEW.md`，用 `tools/codex-task.sh Tn --resume` 让同一会话继续修改。最多两轮，之后 Claude 自己收尾。
7. **合并**：`git merge --no-ff task/Tn`，删除 worktree。多个分支依次合并，每次合并后在 `main` 上构建。
8. **记录**：每个任务在 `docs/WORKFLOW-LOG.md` 记一行：耗时、返工轮数、审阅发现的问题类型。

## 任务卡写法要点

- 列出**可以修改的路径**（白名单），其余只读。
- 给出要实现的接口（引用 `domain/` 文件），以及构造参数。
- 验收命令写死；说明可用的测试替身（假实现、MockWebServer）。
- 写清楚中文文案、阈值、协议细节等容易猜错的地方。
