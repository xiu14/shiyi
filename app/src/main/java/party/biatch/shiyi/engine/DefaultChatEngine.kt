package party.biatch.shiyi.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.activeRejectThreshold
import party.biatch.shiyi.domain.activeRelevanceThreshold
import party.biatch.shiyi.domain.ChatEngine
import party.biatch.shiyi.domain.ChatProvider
import party.biatch.shiyi.domain.ChatRequest
import party.biatch.shiyi.domain.DeletedItem
import party.biatch.shiyi.domain.EmbeddingProvider
import party.biatch.shiyi.domain.EngineEvent
import party.biatch.shiyi.domain.EngineStage
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.Memory
import party.biatch.shiyi.domain.MemoryCategory
import party.biatch.shiyi.domain.MemoryStore
import party.biatch.shiyi.domain.MessageMeta
import party.biatch.shiyi.domain.MessageStore
import party.biatch.shiyi.domain.ProviderException
import party.biatch.shiyi.domain.RememberedItem
import party.biatch.shiyi.domain.ReminderScheduler
import party.biatch.shiyi.domain.RerankProvider
import party.biatch.shiyi.domain.RetrievedMemory
import party.biatch.shiyi.domain.Role
import party.biatch.shiyi.domain.SettingsRepository
import party.biatch.shiyi.domain.TimeSource

class DefaultChatEngine(
    private val messages: MessageStore,
    private val memories: MemoryStore,
    private val chat: ChatProvider,
    private val embedding: () -> EmbeddingProvider,
    private val rerank: () -> RerankProvider,
    private val settings: SettingsRepository,
    private val time: TimeSource,
    private val reminders: ReminderScheduler,
) : ChatEngine {
    // 串行化写入和撤销，避免连续发送或双击撤销时使用过期的 active 状态。
    private val operationMutex = Mutex()

    override fun handle(userText: String): Flow<EngineEvent> = flow {
        operationMutex.withLock {
            // 每次收集有独立状态，handle 返回的冷流可以安全地重新收集。
            val state = RoundState()
            emitAll(processRound(userText, state).catch { error ->
                if (error !is ProviderException) throw error
                val reason = providerReason(error)
                val content = "出错了：$reason"
                state.meta = state.meta.copy(error = reason)
                state.assistantId?.let { messages.update(it, content, state.meta) }
                emit(EngineEvent.Failed(state.assistantId, reason))
            })
        }
    }

    private fun processRound(userText: String, state: RoundState): Flow<EngineEvent> = flow {
        val userId = messages.add(Role.USER, userText)
        emit(EngineEvent.UserSaved(userId))
        val assistantId = messages.add(Role.ASSISTANT, "")
        state.assistantId = assistantId
        val config = settings.current()
        state.meta = state.meta.copy(model = config.chatModel)
        val now = time.now()

        emit(EngineEvent.Stage(EngineStage.ANALYZING))
        val candidates = retrieve(userText, 8, state).map { it.memory }
        val recent = messages.recent(Prompts.RECENT_MESSAGES + 2).filter { it.id != userId && it.id != assistantId }
            .sortedWith(compareBy({ it.createdAt }, { it.id })).takeLast(Prompts.RECENT_MESSAGES)
        // 让模型知道候选记忆有没有日程：内容有日期却没日程时，用户再提起就能用 update 补上
        val candidateEvents = candidates.associate { it.id to memories.eventsOf(it.id) }
        val parsed = AnalysisParser.parse(
            chat.complete(ChatRequest(
                config.chatModel, Prompts.analysis(now, recent, candidates, userText, candidateEvents),
                temperature = 0.0, jsonMode = true,
            )), userText,
        )
        val analysis = if (parsed.intent != Intent.REMEMBER || parsed.operations.isNotEmpty()) parsed else {
            parsed.copy(operations = listOfNotNull(SchedulePlanner.missingSchedule(candidates, candidateEvents, userText, now)))
        }

        emit(EngineEvent.Stage(EngineStage.SAVING))
        saveOperations(analysis.operations, candidates, userId, userText, config, state)

        var content: String
        if (analysis.intent == Intent.ASK || analysis.intent == Intent.BOTH) {
            emit(EngineEvent.Stage(EngineStage.RECALLING))
            val query = analysis.searchQuery.ifBlank { userText }
            val recalled = retrieve(query, 20, state)
            val recallNow = time.now()
            val scheduleRequested = scheduleQuestion.containsMatchIn(userText) || scheduleQuestion.containsMatchIn(query)
            // 从今天零点查起：全天日程的 startAt 是零点，当天也要算进来
            val from = recallNow.toLocalDate().atStartOfDay(recallNow.zone).toInstant().toEpochMilli()
            val to = recallNow.plusDays(60).toInstant().toEpochMilli()
            val upcoming = if (scheduleRequested) {
                memories.eventsBetween(from, to).filter {
                    it.status == EventStatus.UPCOMING && it.startAt < to && EventSchedule.isPending(it, recallNow)
                }.sortedWith(compareBy({ it.startAt }, { it.id }))
            } else emptyList()
            val scheduled = upcoming.mapNotNull { event ->
                memories.get(event.memoryId)?.takeIf { it.active }
            }.distinctBy { it.id }
            val scheduledIds = scheduled.map { it.id }.toSet()
            // 确认存在的未来日程独立提供，不让语义相关性分数将其过滤或降为弱相关。
            val ranked = rank(query, recalled.filterNot { it.memory.id in scheduledIds }, state)
            val selected = ranked.filter { it.score.isFinite() && it.score >= config.activeRejectThreshold }.take(5)
            if (selected.isEmpty() && scheduled.isEmpty()) {
                content = NO_RECORD
                state.meta = state.meta.copy(noRecord = true)
            } else {
                // 带日程的记忆不一定归在「事件」：生日归「人际」，同样要把日期带给模型
                val eventMemoryIds = selected.map { it.memory.id }.toSet()
                // 保留过去事件的时间；用户删掉的日程不带，否则会被说成「已取消」
                val recalledEvents = eventMemoryIds.flatMap { memories.eventsOf(it) }
                    .filter { it.status != EventStatus.CANCELLED }
                val eventsByMemory = (upcoming.filter { it.memoryId in scheduledIds } + recalledEvents)
                    .distinctBy { it.id }.sortedWith(compareBy({ it.startAt }, { it.id })).groupBy { it.memoryId }
                val answerMemories = selected.map { it.memory } + scheduled
                emit(EngineEvent.Stage(EngineStage.ANSWERING))
                val answer = StringBuilder()
                chat.stream(ChatRequest(
                    config.chatModel, Prompts.answer(
                        userText, selected, config.activeRelevanceThreshold, time.now(), scheduled, eventsByMemory,
                        resolvedQuery = query,
                    ),
                    temperature = 0.2,
                )).collect { delta ->
                    answer.append(delta)
                    emit(EngineEvent.AnswerDelta(assistantId, delta))
                }
                val validated = CitationValidator.validate(answer.toString(), answerMemories)
                content = validated.content
                state.meta = state.meta.copy(citations = validated.citations, noRecord = validated.noRecord)
                // 既不是拒答又没有任何有效引用：内容无法追溯到记忆，明确提示用户核对
                if (validated.citations.isEmpty() && !validated.noRecord) {
                    state.meta = state.meta.copy(error = state.meta.error ?: UNCITED_WARNING)
                }
            }
        } else {
            content = writeReply(analysis, state)
        }
        messages.update(assistantId, content, state.meta)
        emit(EngineEvent.Done(assistantId))
    }

    private suspend fun saveOperations(
        operations: List<MemoryOperation>,
        candidates: List<Memory>,
        userId: Long,
        userText: String,
        config: AppSettings,
        state: RoundState,
    ) {
        val candidateIds = candidates.map { it.id }.toSet()
        val allowed = operations.filter { it.kind == OperationKind.ADD || it.targetId in candidateIds }
        state.skipped = operations.size - allowed.size
        val writes = allowed.filter { it.kind != OperationKind.DELETE }
        val provider = if (writes.isNotEmpty()) embedding() else null
        val vectors = provider?.embedDocuments(writes.map { it.content }).orEmpty()
        if (vectors.size != writes.size || vectors.any { it.isEmpty() || it.any { value -> !value.isFinite() } }) {
            throw ProviderException("向量服务返回了无效的记忆向量", ProviderException.Kind.BAD_RESPONSE)
        }
        var vectorIndex = 0
        for (operation in allowed) {
            val vector = if (operation.kind != OperationKind.DELETE) vectors[vectorIndex++] else null
            // 同一轮多次命中同一旧 id 时，只执行仍有效的操作。
            if (operation.kind != OperationKind.ADD && memories.get(operation.targetId!!)?.active != true) continue
            if (operation.kind == OperationKind.DELETE) {
                val memory = memories.get(operation.targetId!!) ?: continue
                memories.deactivate(memory.id)
                state.meta = state.meta.copy(deleted = state.meta.deleted + DeletedItem(memory.id, memory.content, memory.category))
                messages.update(state.assistantId!!, "", state.meta)
                continue
            }
            val target = if (operation.kind == OperationKind.UPDATE) memories.get(operation.targetId!!) else null
            val plan = SchedulePlanner.plan(
                operation, target?.content, target?.let { memories.eventsOf(it.id) }.orEmpty(), userText, time.now(), config,
            )
            val memoryId = if (operation.kind == OperationKind.UPDATE) {
                memories.supersede(operation.targetId!!, operation.content, operation.category, userId, vector!!, provider!!.modelId)
            } else {
                memories.add(operation.content, operation.category, userId, vector!!, provider!!.modelId)
            }
            var remembered = RememberedItem(
                memoryId, operation.content, operation.category,
                replacedMemoryId = operation.targetId.takeIf { operation.kind == OperationKind.UPDATE },
                warning = plan.warning,
            )
            state.meta = state.meta.copy(remembered = state.meta.remembered + remembered)
            // 保存已完成的变更，后续回答服务失败或在回答阶段取消时仍能从消息撤销。
            messages.update(state.assistantId!!, "", state.meta)
            // 复制而不是改挂，撤销时删掉新记忆（级联删副本）、恢复旧记忆，原日程原样回来
            plan.removed.forEach { memories.addEvent(it.copy(id = 0, memoryId = memoryId)) }
            plan.events.forEachIndexed { index, event ->
                val savedEvent = event.copy(id = 0, memoryId = memoryId)
                val eventId = memories.addEvent(savedEvent)
                reminders.schedule(savedEvent.copy(id = eventId))
                // 一条记录只展示一个日程；沿用多个时其余的照样写入
                if (index > 0) return@forEachIndexed
                remembered = remembered.copy(
                    eventId = eventId, eventStartAt = savedEvent.startAt,
                    eventLocation = savedEvent.location, remindAt = savedEvent.remindAt,
                    eventLunar = savedEvent.lunarMonth?.let { m -> savedEvent.lunarDay?.let { d -> Lunar.label(m, d, savedEvent.lunarLeap) } },
                    eventRepeat = savedEvent.repeat,
                    eventAllDay = savedEvent.allDay,
                )
                state.meta = state.meta.copy(remembered = state.meta.remembered.dropLast(1) + remembered)
                messages.update(state.assistantId!!, "", state.meta)
            }
            val verb = if (operation.kind == OperationKind.UPDATE) "已更新" else "已记下"
            state.saved += when {
                plan.events.isNotEmpty() -> plan.events.first().let { event ->
                    val remind = if (!plan.remindSet) "" else if (event.remindMuted) "，不提醒" else
                        event.remindAt.firstOrNull()?.let { "，${Prompts.remindTime(it, event, time.now())} 提醒" }.orEmpty()
                    "$verb，日程：${Prompts.eventTime(event, time.now())}$remind。"
                }
                plan.dropped -> "日程已去掉，记忆还在。"
                plan.warning != null -> "$verb，但日程里没有这件事，请看下面的提示。"
                else -> "$verb。"
            }
        }
    }

    /**
     * 写入类消息的回复按实际写入结果生成：模型的 reply 是写入之前编的，没写成时也会说「已改好」。
     */
    private fun writeReply(analysis: Analysis, state: RoundState): String {
        val done = (state.saved + state.meta.deleted.map { "已删除「${it.content}」。" }).distinct()
        if (done.isNotEmpty()) {
            val skipped = if (state.skipped > 0) listOf("另有 ${state.skipped} 处没有找到对应的记忆，没有改动。") else emptyList()
            return (done + skipped).joinToString("\n")
        }
        val reply = analysis.reply.trim()
        return when {
            analysis.operations.isNotEmpty() -> "没有找到要修改的记忆，这次没有改动。"
            reply.isEmpty() -> if (analysis.intent == Intent.REMEMBER) NOTHING_CHANGED else "好的。"
            claimsWrite.containsMatchIn(reply) -> NOTHING_CHANGED
            // 模型在追问或说明原因，保留原话
            else -> reply
        }
    }

    private suspend fun retrieve(query: String, limit: Int, state: RoundState): List<RetrievedMemory> = try {
        val provider = embedding()
        memories.searchByVector(provider.embedQuery(query), provider.modelId, limit)
            .filter { it.memory.active }.distinctBy { it.memory.id }.take(limit)
    } catch (_: ProviderException) {
        state.meta = state.meta.copy(error = RETRIEVAL_ERROR)
        // 关键词接口只有排序，没有数值分数；用倒数排名供重排失败时兜底。
        memories.searchByKeyword(query, limit).filter { it.active }.distinctBy { it.id }.take(limit)
            .mapIndexed { index, memory -> RetrievedMemory(memory, 1.0 / (index + 1)) }
    }

    private suspend fun rank(query: String, candidates: List<RetrievedMemory>, state: RoundState): List<RetrievedMemory> {
        if (candidates.isEmpty()) return emptyList()
        return try {
            val hits = rerank().rerank(query, candidates.map { it.memory.content })
            val valid = hits.filter { it.index in candidates.indices && it.score.isFinite() }
                .sortedByDescending { it.score }.distinctBy { it.index }
            if (valid.isEmpty()) throw ProviderException("重排服务未返回有效结果", ProviderException.Kind.BAD_RESPONSE)
            valid.map { RetrievedMemory(candidates[it.index].memory, it.score) }
        } catch (_: ProviderException) {
            state.meta = state.meta.copy(error = state.meta.error ?: "重排服务不可用，已使用检索结果")
            candidates.filter { it.score.isFinite() }.sortedByDescending { it.score }
        }
    }

    override suspend fun undo(assistantMessageId: Long): String? = operationMutex.withLock {
        val message = messages.get(assistantMessageId)
        if (message == null || message.role != Role.ASSISTANT || message.meta.undone) return@withLock null
        // 后来又更新过：恢复更早的版本会和现在这条同时有效、互相矛盾
        if (message.meta.remembered.any { memories.get(it.memoryId)?.supersededBy != null }) return@withLock UNDO_SUPERSEDED
        for (item in message.meta.remembered.asReversed()) {
            item.eventId?.let { reminders.cancel(it) }
            memories.hardDelete(item.memoryId)
            item.replacedMemoryId?.let { memories.restore(it) }
        }
        message.meta.deleted.forEach { memories.restore(it.memoryId) }
        messages.update(message.id, message.content, message.meta.copy(undone = true))
        null
    }

    private class RoundState {
        var assistantId: Long? = null
        var meta = MessageMeta()
        /** 实际写入的结果，用来生成回复。 */
        val saved = mutableListOf<String>()
        var skipped = 0
    }

    private fun providerReason(error: ProviderException): String = when (error.kind) {
        ProviderException.Kind.NETWORK -> "网络连接失败，请稍后重试"
        ProviderException.Kind.AUTH -> "服务认证失败，请检查密钥"
        ProviderException.Kind.QUOTA -> "服务余额不足或额度已用完，请充值或换一个模型"
        ProviderException.Kind.RATE_LIMIT -> "请求过于频繁，请稍后重试"
        ProviderException.Kind.SERVER -> "服务暂时不可用，请稍后重试"
        ProviderException.Kind.BAD_RESPONSE -> "服务返回的数据无法识别，请重试"
        ProviderException.Kind.NOT_CONFIGURED -> "请先在设置中配置服务地址、模型和密钥"
    }

    private companion object {
        const val NO_RECORD = "我没有关于这个的记录。要现在告诉我吗？"
        const val UNDO_SUPERSEDED = "这条记忆后来又更新过，请先撤销后面那次"
        const val NOTHING_CHANGED = "这次没有改动记忆和日程，可能之前已经记过了。"
        /** 声称写入成功的说法；没有任何写入时不能照搬。 */
        val claimsWrite = Regex("已经?(?:为你|帮你|给你)?(?:记[下录过住好]|更新|修?改|加入|加进|加到|添加|删除|补上|设置)|记下了|记住了|改好了|加好了")
        const val RETRIEVAL_ERROR = "检索服务不可用，结果可能不完整"
        const val UNCITED_WARNING = "这条回答没有标注出处，请核对"
        val scheduleQuestion = Regex("安排|日程|计划|哪天|什么时候|几号|下周|明天|这周|下个月|何时|今天|后天|本周|本月")
    }
}
