package party.biatch.shiyi.engine

import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.*

class DefaultChatEngineTest {
    private val messages = InMemoryMessageStore()
    private val memories = InMemoryMemoryStore()
    private val chat = FakeChatProvider()
    private val embedding = FakeEmbedding()
    private val rerank = FakeRerank()
    private val settings = FakeSettings()
    private val reminders = FakeReminders()
    private val now = ZonedDateTime.parse("2026-10-10T19:30:00+08:00[Asia/Shanghai]")
    private fun engine(provider: ChatProvider = chat) = DefaultChatEngine(
        messages, memories, provider, { embedding }, { rerank }, settings, TimeSource { now }, reminders,
    )
    private fun error(kind: ProviderException.Kind = ProviderException.Kind.NETWORK) = ProviderException("测试失败", kind)

    @Test fun localRetrievalUsesLocalThresholds() = runTest {
        settings.settings.value = settings.settings.value.copy(retrieval = Retrieval.LOCAL)
        memories.seed()
        // 0.019 在硅基流动阈值（0.02）下会直接拒答，本地阈值（0.002）下仍交给对话模型
        rerank.hits = listOf(RerankHit(0, 0.019))
        engine().handle("我能喝酒吗？").toList()
        assertEquals(1, chat.streamRequests.size)
        assertFalse(messages.assistant().meta.noRecord)
    }

    @Test fun localRetrievalRejectsBelowLocalThreshold() = runTest {
        settings.settings.value = settings.settings.value.copy(retrieval = Retrieval.LOCAL)
        memories.seed()
        rerank.hits = listOf(RerankHit(0, 0.001))
        engine().handle("我能喝酒吗？").toList()
        assertTrue(chat.streamRequests.isEmpty())
        assertTrue(messages.assistant().meta.noRecord)
    }

    @Test fun lowRerankScoreRejectsWithoutStreamingAndPersistsModel() = runTest {
        memories.seed()
        rerank.hits = listOf(RerankHit(0, 0.019))
        val events = engine().handle("我能喝酒吗？").toList()
        assertTrue(chat.streamRequests.isEmpty())
        assertEquals(1, chat.completeRequests.size)
        val assistant = messages.assistant()
        assertEquals("我没有关于这个的记录。要现在告诉我吗？", assistant.content)
        assertTrue(assistant.meta.noRecord)
        assertEquals("测试模型", assistant.meta.model)
        assertEquals(EngineEvent.UserSaved(1), events.first())
        assertEquals(EngineEvent.Done(assistant.id), events.last())
        assertEquals(listOf(EngineStage.ANALYZING, EngineStage.SAVING, EngineStage.RECALLING), events.filterIsInstance<EngineEvent.Stage>().map { it.stage })
    }

    @Test fun emptyRecallRejectsWithoutCallingRerankOrStream() = runTest {
        engine().handle("我喜欢什么？").toList()
        assertTrue(rerank.calls.isEmpty())
        assertTrue(chat.streamRequests.isEmpty())
        assertTrue(messages.assistant().meta.noRecord)
    }

    @Test fun thresholdEqualityStreamsAndPersistsValidatedCitations() = runTest {
        val memory = memories.seed()
        rerank.hits = listOf(RerankHit(0, settings.current().rejectThreshold))
        chat.chunks = listOf("用户", "对青霉素过敏[1,9]。")
        val events = engine().handle("我过敏吗？").toList()
        val assistant = messages.assistant()
        assertEquals("用户对青霉素过敏[1]。", assistant.content)
        assertEquals(memory.id, assistant.meta.citations.single().memoryId)
        assertFalse(assistant.meta.noRecord)
        assertEquals(chat.chunks, events.filterIsInstance<EngineEvent.AnswerDelta>().map { it.text })
        assertTrue(events.filterIsInstance<EngineEvent.AnswerDelta>().all { it.assistantMessageId == assistant.id })
        assertEquals(0.2, chat.streamRequests.single().temperature, 0.0)
        assertTrue(chat.streamRequests.single().messages.last().content.contains("弱相关"))
    }

    @Test fun ranksFiltersAndNumbersAtMostFiveMemories() = runTest {
        repeat(8) { memories.seed("用户的第${it + 1}条事实。") }
        rerank.hits = listOf(RerankHit(0, 0.001), RerankHit(7, 0.7), RerankHit(6, 0.6),
            RerankHit(5, 0.5), RerankHit(4, 0.4), RerankHit(3, 0.3), RerankHit(2, 0.2), RerankHit(1, 0.1))
        chat.chunks = listOf("事实[1][5][6]。")
        engine().handle("问题").toList()
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt.contains("[1]（相关）用户的第8条事实。"))
        assertTrue(prompt.contains("[5]（弱相关）用户的第4条事实。"))
        assertFalse(prompt.contains("第3条事实"))
        assertEquals("事实[1][2]。", messages.assistant().content)
        assertEquals(listOf(8L, 4L), messages.assistant().meta.citations.map { it.memoryId })
        assertEquals(listOf(8, 20), memories.vectorSearches.map { it.second })
    }

    @Test fun malformedAnalysisFallsBackToAskWithoutWriting() = runTest {
        memories.seed()
        chat.analysis = "坏 JSON"
        engine().handle("原文").toList()
        assertEquals(listOf("原文", "原文"), embedding.queries)
        assertTrue(embedding.documents.isEmpty())
        assertEquals(1, memories.rows.size)
        assertEquals(1, chat.streamRequests.size)
    }

    @Test fun analysisPromptContainsComputedTimeRecentTenAndCandidates() = runTest {
        repeat(13) { messages.add(Role.USER, "历史消息${it + 1}") }
        val memory = memories.seed()
        chat.analysis = """{"intent":"chat","reply":"你好。"}"""
        engine().handle("新消息").toList()
        val request = chat.completeRequests.single()
        assertTrue(request.jsonMode)
        assertEquals(0.0, request.temperature, 0.0)
        assertTrue(request.messages.first().content.contains("2026-10-10 19:30 周六（Asia/Shanghai）"))
        val prompt = request.messages.last().content
        assertTrue(prompt.contains("最近 10 条消息"))
        assertFalse(prompt.contains("历史消息3\n"))
        assertTrue(prompt.contains("历史消息4\n"))
        assertTrue(prompt.contains("历史消息13\n"))
        assertTrue(prompt.contains("#${memory.id} 用户对青霉素过敏。（健康，记录于 1月1日，无日程）"))
        assertTrue(prompt.endsWith("新消息"))
        assertEquals("你好。", messages.assistant().content)
        assertTrue(chat.streamRequests.isEmpty())
    }

    @Test fun updateSupersedesAndUndoRestoresOldMemoryIdempotently() = runTest {
        val old = memories.seed("用户喜欢咖啡。", MemoryCategory.PREFERENCE)
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${old.id},"content":"用户现在喜欢茶。","category":"PREFERENCE"}],"reply":"已更新。"}"""
        val engine = engine()
        engine.handle("现在喜欢茶").toList()
        val assistant = messages.assistant()
        val item = assistant.meta.remembered.single()
        assertEquals(listOf(old.id to item.memoryId), memories.superseded)
        assertFalse(memories.rows.getValue(old.id).active)
        assertEquals(old.id, item.replacedMemoryId)
        assertEquals(1L, memories.rows.getValue(item.memoryId).sourceMessageId)
        assertEquals(embedding.modelId, memories.vectors.getValue(item.memoryId).first)
        engine.undo(assistant.id)
        engine.undo(assistant.id)
        assertEquals(listOf(item.memoryId), memories.hardDeleted)
        assertEquals(listOf(old.id), memories.restored)
        assertTrue(memories.rows.getValue(old.id).active)
        assertNull(memories.rows.getValue(old.id).supersededBy)
        assertTrue(messages.assistant().meta.undone)
        assertEquals("已更新。", messages.assistant().content)
    }

    private fun birthday(memoryId: Long, startAt: Long = now.plusDays(10).toInstant().toEpochMilli(),
        repeat: EventRepeat = EventRepeat.LUNAR_YEARLY) = MemoryEvent(
        0, memoryId, "妈妈生日", null, startAt, "Asia/Shanghai", true, emptyList(), EventStatus.UPCOMING,
        repeat = repeat, lunarMonth = 11, lunarDay = 3, remindMuted = true,
    )

    @Test fun updateWithoutEventCarriesOverUpcomingEventsAndUndoKeepsOriginal() = runTest {
        val old = memories.seed("用户妈妈的生日是农历十一月初三。", MemoryCategory.RELATION)
        val original = memories.addEvent(birthday(old.id))
        // 已过去的一次性事件不沿用
        memories.addEvent(birthday(old.id, now.minusDays(1).toInstant().toEpochMilli(), EventRepeat.NONE))
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${old.id},"content":"用户妈妈的生日是农历十一月初三，喜欢吃长寿面。","category":"RELATION"}],"reply":"已更新。"}"""
        val engine = engine()
        engine.handle("妈妈生日喜欢吃长寿面").toList()
        val item = messages.assistant().meta.remembered.single()
        val copy = memories.eventsOf(item.memoryId).single()
        assertEquals(birthday(item.memoryId).copy(id = copy.id), copy)
        assertEquals(copy.id, item.eventId)
        assertEquals("农历冬月初三", item.eventLunar)
        assertEquals(EventRepeat.LUNAR_YEARLY, item.eventRepeat)
        assertEquals(listOf(copy), reminders.scheduled)
        assertEquals(2, memories.eventsOf(old.id).size)

        engine.undo(messages.assistant().id)
        assertTrue(memories.eventsOf(item.memoryId).isEmpty())
        assertTrue(memories.rows.getValue(old.id).active)
        assertEquals(original, memories.eventsOf(old.id).first().id)
    }

    @Test fun updateWithNewEventDoesNotCarryOldOnes() = runTest {
        val old = memories.seed("用户10月17日15点去徐汇复诊。", MemoryCategory.EVENT)
        memories.addEvent(birthday(old.id).copy(title = "牙医复诊", repeat = EventRepeat.NONE, lunarMonth = null, lunarDay = null))
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${old.id},"content":"用户10月18日15点去徐汇复诊。","category":"EVENT","event":{"title":"牙医复诊","location":"徐汇","start":"2026-10-18T15:00","all_day":false}}],"reply":"已改好。"}"""
        engine().handle("复诊改到18号").toList()
        val item = messages.assistant().meta.remembered.single()
        val event = memories.eventsOf(item.memoryId).single()
        assertEquals(ZonedDateTime.parse("2026-10-18T15:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli(), event.startAt)
        // 单独设过的「不提醒」跟着走
        assertTrue(event.remindMuted)
        assertTrue(event.remindAt.isEmpty())
        assertEquals("已更新，日程：10月18日 周日 15:00。", messages.assistant().content)
    }

    @Test fun updateWithUnrecognizedEventDoesNotReuseOldDate() = runTest {
        // 表弟生日从 6 号改成 5 号，新日期没认出来时不能把旧的 6 号套上
        val old = memories.seed("用户表弟的生日是12月6日。", MemoryCategory.RELATION)
        memories.addEvent(birthday(old.id))
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${old.id},"content":"用户表弟的生日是12月5日。","category":"RELATION","event":{"title":"表弟生日","start":"不知道","repeat":"yearly"}}],"reply":"已更新。"}"""
        engine().handle("把表弟的生日改成12月5，不是6号").toList()
        val item = messages.assistant().meta.remembered.single()
        assertEquals("事件时间无法识别（不知道），没有加入日程，请确认", item.warning)
        assertNull(item.eventId)
        assertTrue(memories.eventsOf(item.memoryId).isEmpty())
        assertEquals("已更新，但日程里没有这件事，请看下面的提示。", messages.assistant().content)
    }

    @Test fun analysisShowsWhetherCandidatesHaveSchedule() = runTest {
        val cousin = memories.seed("用户表弟的生日是12月5日。", MemoryCategory.RELATION)
        val mom = memories.seed("用户妈妈的生日是农历十一月初三。", MemoryCategory.RELATION)
        memories.addEvent(birthday(mom.id))
        // 记忆已在但没有日程：模型用 update 原样内容并带上 event，补上日程
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${cousin.id},"content":"用户表弟的生日是12月5日。","category":"RELATION","event":{"title":"表弟生日","start":"12-05","repeat":"yearly"}}],"reply":"已加入日程。"}"""
        engine().handle("把表弟生日加进日程").toList()
        val prompt = chat.completeRequests.first().messages.last().content
        assertTrue(prompt, prompt.contains("#${cousin.id} 用户表弟的生日是12月5日。（人际，记录于 1月1日，无日程）"))
        assertTrue(prompt, prompt.contains("#${mom.id} 用户妈妈的生日是农历十一月初三。（人际，记录于 1月1日，日程：农历冬月初三，每年，下一次 10月20日 周二 全天）"))
        val item = messages.assistant().meta.remembered.single()
        val event = memories.eventsOf(item.memoryId).single()
        assertEquals(ZonedDateTime.parse("2026-12-05T00:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli(), event.startAt)
        assertEquals(EventRepeat.YEARLY, event.repeat)
        assertTrue(event.allDay)
        assertNull(item.warning)
    }

    @Test fun allDayEventIsStillTodaysScheduleUntilMidnight() = runTest {
        val birthday = memories.seed("用户表弟的生日是10月10日。", MemoryCategory.RELATION)
        val meeting = memories.seed("用户10月10日9点开会。", MemoryCategory.EVENT)
        memories.vectorResults = emptyList()
        val midnight = now.toLocalDate().atStartOfDay(now.zone)
        memories.addEvent(birthday(birthday.id, midnight.toInstant().toEpochMilli()))
        memories.addEvent(birthday(meeting.id, midnight.plusHours(9).toInstant().toEpochMilli(), EventRepeat.NONE).copy(allDay = false))
        engine().handle("今天有什么安排？").toList()
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt, prompt.contains(birthday.content))
        assertFalse(prompt, prompt.contains(meeting.content))
    }

    @Test fun removedScheduleIsNotRevivedByLaterUpdatesUnlessAsked() = runTest {
        val old = memories.seed("用户表弟的生日是12月5日。", MemoryCategory.RELATION)
        val event = """"event":{"title":"表弟生日","start":"2026-12-05","all_day":true,"repeat":"yearly"}"""
        memories.deleteEvent(memories.addEvent(birthday(old.id).copy(lunarMonth = null, lunarDay = null,
            repeat = EventRepeat.YEARLY, repeatMonthDay = "--12-05")))
        fun update(target: Long, content: String) =
            """{"intent":"remember","operations":[{"op":"update","target_id":$target,"content":"$content","category":"RELATION",$event}]}"""
        chat.analysis = update(old.id, "用户表弟的生日是12月5日，喜欢乐高。")
        val engine = engine()
        engine.handle("表弟喜欢乐高").toList()
        assertTrue(chat.completeRequests.last().messages.last().content.contains("日程已被用户删除"))
        val first = messages.assistant().meta.remembered.single()
        assertNull(first.eventId)
        assertNull(first.warning)
        assertEquals("已更新。", messages.assistant().content)
        assertTrue(memories.activeUpcomingEvents().isEmpty())

        // 标记跟着记忆走，再更新一次仍然记得；明确要求时才加回来
        chat.analysis = update(first.memoryId, "用户表弟的生日是12月5日，喜欢乐高。")
        engine.handle("把表弟生日加进日程").toList()
        assertTrue(chat.completeRequests.last().messages.last().content.contains("日程已被用户删除"))
        assertEquals("--12-05", memories.activeUpcomingEvents().single().repeatMonthDay)
        assertEquals("已更新，日程：每年，下一次 12月5日 周六 全天。", messages.assistant().content)
    }

    @Test fun removedScheduleIsNotDescribedAsCancelledInAnswers() = runTest {
        val memory = memories.seed("用户表弟的生日是12月5日。", MemoryCategory.RELATION)
        memories.deleteEvent(memories.addEvent(birthday(memory.id)))
        engine().handle("表弟多大了？").toList()
        assertFalse(chat.streamRequests.single().messages.last().content.contains("已取消"))
    }

    @Test fun replyReflectsWhatWasActuallyWritten() = runTest {
        val memory = memories.seed("用户表弟的生日是12月5日。", MemoryCategory.RELATION)
        val unchanged = "这次没有改动记忆和日程，可能之前已经记过了。"
        val engine = engine()
        suspend fun reply(analysis: String): String {
            chat.analysis = analysis
            engine.handle("重新记一遍").toList()
            return messages.assistant().content
        }
        assertEquals(unchanged, reply("""{"intent":"remember","operations":[],"reply":"已为你记下。"}"""))
        assertEquals(unchanged, reply("""{"intent":"remember","operations":[],"reply":"已经记过了。"}"""))
        assertEquals("你想记哪一天？", reply("""{"intent":"remember","operations":[],"reply":"你想记哪一天？"}"""))
        assertEquals("没有找到要修改的记忆，这次没有改动。", reply("""{"intent":"remember","operations":[{"op":"delete","target_id":999}],"reply":"已删除。"}"""))
        assertEquals("已删除「${memory.content}」。\n另有 1 处没有找到对应的记忆，没有改动。",
            reply("""{"intent":"remember","operations":[{"op":"delete","target_id":999},{"op":"delete","target_id":${memory.id}}],"reply":"好。"}"""))
    }

    @Test fun deletionIsRecordedAndCanBeUndone() = runTest {
        val memory = memories.seed("用户喜欢喝冰美式。", MemoryCategory.PREFERENCE)
        chat.analysis = """{"intent":"remember","operations":[{"op":"delete","target_id":${memory.id}}]}"""
        val engine = engine()
        engine.handle("忘掉我喜欢冰美式").toList()
        assertEquals(listOf(DeletedItem(memory.id, memory.content, memory.category)), messages.assistant().meta.deleted)
        assertFalse(memories.rows.getValue(memory.id).active)
        assertNull(engine.undo(messages.assistant().id))
        assertTrue(memories.rows.getValue(memory.id).active)
        assertTrue(messages.assistant().meta.undone)
    }

    @Test fun undoRefusesWhenMemoryWasUpdatedAgain() = runTest {
        val old = memories.seed("用户喜欢咖啡。", MemoryCategory.PREFERENCE)
        val engine = engine()
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${old.id},"content":"用户喜欢茶。"}]}"""
        engine.handle("喜欢茶").toList()
        val first = messages.assistant()
        val tea = first.meta.remembered.single().memoryId
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":$tea,"content":"用户喜欢可可。"}]}"""
        engine.handle("喜欢可可").toList()
        val second = messages.assistant()
        assertEquals("这条记忆后来又更新过，请先撤销后面那次", engine.undo(first.id))
        assertEquals(listOf("用户喜欢可可。"), memories.rows.values.filter { it.active }.map { it.content })
        assertNull(engine.undo(second.id))
        assertNull(engine.undo(first.id))
        assertEquals(listOf("用户喜欢咖啡。"), memories.rows.values.filter { it.active }.map { it.content })
    }

    @Test fun missingScheduleIsAddedEvenIfModelWritesNothing() = runTest {
        memories.seed("用户表弟的生日是12月5日。", MemoryCategory.RELATION)
        chat.analysis = """{"intent":"remember","operations":[],"reply":"已经记过了。"}"""
        engine().handle("重新记一遍，表弟生日是12月5日").toList()
        assertEquals("--12-05", memories.activeUpcomingEvents().single().repeatMonthDay)
        assertEquals("已更新，日程：每年，下一次 12月5日 周六 全天。", messages.assistant().content)
        // 有日程之后再说一遍，不重复写
        engine().handle("表弟生日是12月5日").toList()
        assertEquals(1, memories.activeUpcomingEvents().size)
        assertEquals("这次没有改动记忆和日程，可能之前已经记过了。", messages.assistant().content)
    }

    @Test fun undoneChangesAreMarkedInHistory() = runTest {
        chat.analysis = """{"intent":"remember","operations":[{"op":"add","content":"用户喜欢茶。"}]}"""
        val engine = engine()
        engine.handle("我喜欢茶").toList()
        engine.undo(messages.assistant().id)
        engine.handle("再说一遍").toList()
        val prompt = chat.completeRequests.last().messages.last().content
        assertTrue(prompt, prompt.contains("助手（这次改动已被用户撤销，没有生效）：已记下。"))
    }

    @Test fun ignoresUnknownTargetsAndDeletesOnlyCandidateWithoutEmbeddingDocuments() = runTest {
        val old = memories.seed()
        val other = memories.seed("用户喜欢茶。")
        memories.vectorResults = listOf(RetrievedMemory(old, 0.9))
        chat.analysis = """{"intent":"remember","operations":[{"op":"update","target_id":${other.id},"content":"用户喜欢咖啡。"},{"op":"delete","target_id":999},{"op":"delete","target_id":${old.id}}],"reply":"已删除。"}"""
        engine().handle("删除过敏的记录").toList()
        assertFalse(memories.rows.getValue(old.id).active)
        assertTrue(memories.rows.getValue(other.id).active)
        assertTrue(memories.superseded.isEmpty())
        assertTrue(embedding.documents.isEmpty())
        assertTrue(messages.assistant().meta.remembered.isEmpty())
    }

    @Test fun rememberEventSchedulesAndPersistsWarningAndUndoCancels() = runTest {
        chat.analysis = """{"intent":"remember","operations":[{"op":"add","content":"用户10月17日15点去徐汇复诊。","category":"EVENT","event":{"title":"牙医复诊","location":"徐汇","start":"2026-10-17T15:00","all_day":false,"weekday":"周五"}}],"reply":"已记下。"}"""
        val engine = engine()
        engine.handle("周五看牙医").toList()
        val item = messages.assistant().meta.remembered.single()
        val scheduled = reminders.scheduled.single()
        assertEquals("10月17日是周六，不是周五，请确认", item.warning)
        assertEquals(item.memoryId, scheduled.memoryId)
        assertEquals(item.eventId, scheduled.id)
        assertEquals(item.eventStartAt, scheduled.startAt)
        assertEquals("徐汇", item.eventLocation)
        assertEquals(2, item.remindAt.size)
        assertEquals(item.remindAt, scheduled.remindAt)
        engine.undo(messages.assistant().id)
        engine.undo(messages.assistant().id)
        assertEquals(listOf(item.eventId), reminders.cancelled)
        assertTrue(memories.events.isEmpty())
        assertTrue(memories.rows.isEmpty())
    }

    @Test fun bothSavesThenRecallsNewMemory() = runTest {
        chat.analysis = """{"intent":"both","search_query":"用户能否喝酒","operations":[{"op":"add","content":"用户正在吃抗生素。","category":"HEALTH"}]}"""
        engine().handle("我在吃抗生素，我能喝酒吗？").toList()
        assertEquals(listOf("我在吃抗生素，我能喝酒吗？", "用户能否喝酒"), embedding.queries)
        assertEquals("用户正在吃抗生素。", rerank.calls.single().second.single())
        assertEquals(messages.assistant().meta.remembered.single().memoryId, messages.assistant().meta.citations.single().memoryId)
    }

    @Test fun vectorFailureUsesKeywordForBothAnalysisAndRecall() = runTest {
        val memory = memories.seed()
        embedding.queryError = error()
        engine().handle("我过敏吗？").toList()
        assertEquals(listOf(8, 20), memories.keywordSearches.map { it.second })
        assertTrue(memories.vectorSearches.isEmpty())
        assertEquals("检索服务不可用，结果可能不完整", messages.assistant().meta.error)
        assertEquals(memory.id, messages.assistant().meta.citations.single().memoryId)
        assertFalse(messages.assistant().content.contains("检索服务不可用"))
    }

    @Test fun rerankFailureUsesVectorScoresAndShowsErrorOnlyInMeta() = runTest {
        memories.seed()
        rerank.error = error()
        engine().handle("问题").toList()
        assertEquals(1, chat.streamRequests.size)
        assertEquals("重排服务不可用，已使用检索结果", messages.assistant().meta.error)
        assertEquals("用户的记录[1]。", messages.assistant().content)
    }

    @Test fun rerankFailureStillRejectsLowVectorScore() = runTest {
        val memory = memories.seed()
        memories.vectorResults = listOf(RetrievedMemory(memory, 0.01))
        rerank.error = error()
        engine().handle("问题").toList()
        assertTrue(chat.streamRequests.isEmpty())
        assertTrue(messages.assistant().meta.noRecord)
    }

    @Test fun vectorAndRerankFailureStillUsesKeywordResults() = runTest {
        memories.seed()
        embedding.queryError = error()
        rerank.error = error()
        engine().handle("问题").toList()
        assertEquals(1, chat.streamRequests.size)
        assertEquals("检索服务不可用，结果可能不完整", messages.assistant().meta.error)
    }

    @Test fun scheduleQuestionsProvideEventsEvenWhenVectorRecallIsEmpty() = runTest {
        val memory = memories.seed("用户10月17日15点牙医复诊。", MemoryCategory.EVENT)
        memories.vectorResults = emptyList()
        memories.addEvent(MemoryEvent(0, memory.id, "牙医复诊", null,
            now.plusDays(7).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        engine().handle("下周有什么安排？").toList()
        assertTrue(rerank.calls.isEmpty())
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt.contains("未来 60 天的日程（按时间排序）：\n[1]${memory.content}"))
        assertFalse(prompt.contains("弱相关"))
        assertFalse(messages.assistant().meta.noRecord)
        assertEquals(now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli() to now.plusDays(60).toInstant().toEpochMilli(), memories.eventRanges.single())
        assertEquals(memory.id, messages.assistant().meta.citations.single().memoryId)
    }

    @Test fun scheduleSectionDeduplicatesRecallAndExcludesInactiveMemory() = runTest {
        val active = memories.seed("用户看牙医。", MemoryCategory.EVENT)
        val inactive = memories.seed("用户旧的日程。", MemoryCategory.EVENT)
        memories.deactivate(inactive.id)
        for (memory in listOf(active, inactive)) {
            memories.addEvent(MemoryEvent(0, memory.id, "复诊", null,
                now.plusDays(1).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        }
        engine().handle("明天的日程？").toList()
        assertTrue(rerank.calls.isEmpty())
        val prompt = chat.streamRequests.single().messages.last().content
        assertEquals(1, Regex(Regex.escape(active.content)).findAll(prompt).count())
        assertFalse(prompt.contains(inactive.content))
        assertEquals(active.id, messages.assistant().meta.citations.single().memoryId)
    }

    @Test fun scheduleBypassesLowScoresAndRelevanceLabels() = runTest {
        val memory = memories.seed("用户10月17日15点牙医复诊。", MemoryCategory.EVENT)
        memories.vectorResults = listOf(RetrievedMemory(memory, 0.001))
        rerank.hits = listOf(RerankHit(0, 0.001))
        memories.addEvent(MemoryEvent(0, memory.id, "牙医复诊", null,
            now.plusDays(7).withHour(15).withMinute(0).toInstant().toEpochMilli(), now.zone.id,
            false, emptyList(), EventStatus.UPCOMING))
        val events = engine().handle("我接下来有哪些安排？").toList()
        assertTrue(rerank.calls.isEmpty())
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt.contains("[1]${memory.content}（事件，记录于 1月1日）（事件时间：10月17日 周六 15:00）"))
        assertFalse(prompt.contains("（弱相关）"))
        assertFalse(messages.assistant().meta.noRecord)
        assertEquals(memory.id, messages.assistant().meta.citations.single().memoryId)
        assertTrue(events.any { it == EngineEvent.Stage(EngineStage.ANSWERING) })
        assertTrue(events.last() is EngineEvent.Done)
    }

    @Test fun lowOrdinaryScoresCannotBlockScheduleSection() = runTest {
        val ordinary = memories.seed()
        val scheduled = memories.seed("用户明天复诊。", MemoryCategory.EVENT)
        memories.vectorResults = listOf(RetrievedMemory(ordinary, 0.8), RetrievedMemory(scheduled, 0.001))
        rerank.hits = listOf(RerankHit(0, 0.001))
        memories.addEvent(MemoryEvent(0, scheduled.id, "复诊", null,
            now.plusDays(1).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        engine().handle("明天的安排？").toList()
        assertEquals(listOf(ordinary.content), rerank.calls.single().second)
        val prompt = chat.streamRequests.single().messages.last().content
        assertFalse(prompt.contains(ordinary.content))
        assertTrue(prompt.contains("未来 60 天的日程（按时间排序）：\n[1]${scheduled.content}"))
        assertFalse(messages.assistant().meta.noRecord)
        assertEquals(scheduled.id, messages.assistant().meta.citations.single().memoryId)
    }

    @Test fun ordinaryAndScheduleSectionsUseContinuousCitableNumbersInTimeOrder() = runTest {
        val ordinary = memories.seed()
        val later = memories.seed("用户下周看牙医。", MemoryCategory.EVENT)
        val earlier = memories.seed("用户明天体检。", MemoryCategory.EVENT)
        memories.vectorResults = listOf(RetrievedMemory(later, 0.8), RetrievedMemory(ordinary, 0.7))
        // 故意先写较晚的事件，验证独立日程按时间排列。
        memories.addEvent(MemoryEvent(0, later.id, "牙医", null,
            now.plusDays(7).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        memories.addEvent(MemoryEvent(0, earlier.id, "体检", null,
            now.plusDays(1).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        chat.chunks = listOf("体检[2]，牙医[3,1,4]，又提到牙医[3]。")
        engine().handle("我的健康记录和接下来的安排？").toList()
        assertEquals(listOf(ordinary.content), rerank.calls.single().second)
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt.contains("[1]（相关）${ordinary.content}"))
        assertTrue(prompt.contains("[2]${earlier.content}"))
        assertTrue(prompt.contains("[3]${later.content}"))
        assertTrue(prompt.indexOf("[2]") < prompt.indexOf("[3]"))
        assertEquals(1, Regex(Regex.escape(later.content)).findAll(prompt).count())
        assertEquals("体检[1]，牙医[2][3]，又提到牙医[2]。", messages.assistant().content)
        assertEquals(listOf(1, 2, 3), messages.assistant().meta.citations.map { it.index })
        assertEquals(listOf(earlier.id, later.id, ordinary.id), messages.assistant().meta.citations.map { it.memoryId })
    }

    @Test fun scheduleWithoutUpcomingEventsStillUsesOrdinaryGate() = runTest {
        val memory = memories.seed("用户取消了复诊。", MemoryCategory.EVENT)
        memories.vectorResults = listOf(RetrievedMemory(memory, 0.7))
        rerank.hits = listOf(RerankHit(0, 0.001))
        memories.addEvent(MemoryEvent(0, memory.id, "复诊", null,
            now.plusDays(1).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.CANCELLED))
        engine().handle("明天有什么安排？").toList()
        assertEquals(listOf(memory.content), rerank.calls.single().second)
        assertTrue(chat.streamRequests.isEmpty())
        assertTrue(messages.assistant().meta.noRecord)
    }

    @Test fun ordinaryEventRecallIncludesCurrentRecordedAndPastEventTimes() = runTest {
        val original = memories.seed("用户10月3日牙医复诊。", MemoryCategory.EVENT)
        val memory = original.copy(createdAt = now.withMonth(3).withDayOfMonth(2).toInstant().toEpochMilli())
        memories.rows[memory.id] = memory
        memories.addEvent(MemoryEvent(0, memory.id, "牙医复诊", null,
            now.minusDays(7).withHour(15).withMinute(0).toInstant().toEpochMilli(), now.zone.id,
            false, emptyList(), EventStatus.DONE))
        engine().handle("牙医复诊过了几天？").toList()
        val request = chat.streamRequests.single()
        assertTrue(request.messages.first().content.contains("当前时间：2026-10-10 19:30 周六（Asia/Shanghai）"))
        assertTrue(request.messages.first().content.contains("回答涉及时间时以当前时间为准，说明是过去还是未来、还有几天"))
        assertTrue(request.messages.last().content.contains("[1]（相关）${memory.content}（事件，记录于 3月2日）"))
        assertTrue(request.messages.last().content.contains("（事件时间：10月3日 周六 15:00，已完成）"))
        assertTrue(memories.eventRanges.isEmpty())
        assertEquals(memory.id, messages.assistant().meta.citations.single().memoryId)
    }

    @Test fun answerReadsCurrentTimeAgainAfterAnalysis() = runTest {
        memories.seed()
        var current = now
        val provider = object : ChatProvider by chat {
            override suspend fun complete(request: ChatRequest): String {
                val result = chat.complete(request)
                current = now.plusDays(1)
                return result
            }
        }
        DefaultChatEngine(messages, memories, provider, { embedding }, { rerank }, settings,
            TimeSource { current }, reminders).handle("问题").toList()
        assertTrue(chat.completeRequests.single().messages.first().content.contains("2026-10-10 19:30 周六"))
        assertTrue(chat.streamRequests.single().messages.first().content.contains("2026-10-11 19:30 周日"))
    }

    @Test fun scheduleSurvivesRerankFailureForOrdinaryResults() = runTest {
        val ordinary = memories.seed()
        val scheduled = memories.seed("用户明天复诊。", MemoryCategory.EVENT)
        memories.vectorResults = listOf(RetrievedMemory(ordinary, 0.001))
        memories.addEvent(MemoryEvent(0, scheduled.id, "复诊", null,
            now.plusDays(1).toInstant().toEpochMilli(), now.zone.id, false, emptyList(), EventStatus.UPCOMING))
        rerank.error = error()
        engine().handle("明天的安排？").toList()
        assertEquals(scheduled.id, messages.assistant().meta.citations.single().memoryId)
        assertFalse(messages.assistant().meta.noRecord)
        assertNotNull(messages.assistant().meta.error)
    }

    @Test fun invalidRerankIndexesAndNonFiniteScoresCannotCreateCitations() = runTest {
        memories.seed()
        rerank.hits = listOf(RerankHit(-1, 1.0), RerankHit(88, 1.0), RerankHit(0, Double.NaN), RerankHit(0, 0.1), RerankHit(0, 0.9))
        engine().handle("问题").toList()
        assertEquals(1, messages.assistant().meta.citations.size)
        assertTrue(chat.streamRequests.single().messages.last().content.contains("[1]（相关）"))
    }

    @Test fun providerErrorUpdatesExistingAssistantAndEmitsFailed() = runTest {
        for (kind in ProviderException.Kind.entries) {
            chat.completeError = error(kind)
            val events = engine().handle("消息").toList()
            val assistant = messages.assistant()
            assertTrue(assistant.content.startsWith("出错了："))
            assertNotNull(assistant.meta.error)
            assertEquals("测试模型", assistant.meta.model)
            assertEquals(EngineEvent.Failed(assistant.id, assistant.meta.error!!), events.last())
            assertFalse(events.any { it is EngineEvent.Done })
        }
    }

    @Test fun streamFailureRetainsRememberedMetadataForUndo() = runTest {
        chat.analysis = """{"intent":"both","operations":[{"op":"add","content":"用户喜欢茶。","category":"PREFERENCE"}]}"""
        chat.streamError = error(ProviderException.Kind.SERVER)
        val engine = engine()
        val events = engine.handle("喜欢茶，记住了吗？").toList()
        assertTrue(events.last() is EngineEvent.Failed)
        assertEquals(1, messages.assistant().meta.remembered.size)
        assertTrue(messages.assistant().content.startsWith("出错了："))
        engine.undo(messages.assistant().id)
        assertTrue(memories.rows.isEmpty())
    }

    @Test fun embeddingDocumentFailureDoesNotCreateMemory() = runTest {
        chat.analysis = """{"intent":"remember","operations":[{"op":"add","content":"用户喜欢茶。"}]}"""
        embedding.documentError = error()
        val events = engine().handle("喜欢茶").toList()
        assertTrue(events.last() is EngineEvent.Failed)
        assertTrue(memories.rows.isEmpty())
        assertTrue(messages.assistant().meta.remembered.isEmpty())
    }

    @Test fun cancellationPropagatesAndSavedMemoryRemainsUndoable() = runTest {
        chat.analysis = """{"intent":"both","operations":[{"op":"add","content":"用户喜欢茶。"}]}"""
        val provider = object : ChatProvider by chat {
            override fun stream(request: ChatRequest) = flow<String> { throw CancellationException("测试取消") }
        }
        val engine = engine(provider)
        try {
            engine.handle("喜欢茶，记住了吗？").toList()
            fail("取消应该继续传播")
        } catch (_: CancellationException) {
            assertEquals(1, messages.assistant().meta.remembered.size)
            assertNull(messages.assistant().meta.error)
        }
        engine.undo(messages.assistant().id)
        assertTrue(memories.rows.isEmpty())
    }

    @Test fun undoDeletesInReverseOrderAndIgnoresUserAndMissingMessage() = runTest {
        chat.analysis = """{"intent":"remember","operations":[{"op":"add","content":"用户喜欢茶。"},{"op":"add","content":"用户喜欢咖啡。"}]}"""
        val engine = engine()
        engine.handle("喜欢茶和咖啡").toList()
        val ids = messages.assistant().meta.remembered.map { it.memoryId }
        engine.undo(1)
        engine.undo(999)
        assertTrue(memories.hardDeleted.isEmpty())
        engine.undo(messages.assistant().id)
        assertEquals(ids.reversed(), memories.hardDeleted)
    }

    @Test fun uncitedRefusalIsPersistedAsNoRecord() = runTest {
        memories.seed()
        chat.chunks = listOf("没有关于奶奶的记录。[8]")
        engine().handle("奶奶吃什么药？").toList()
        assertEquals("没有关于奶奶的记录。", messages.assistant().content)
        assertTrue(messages.assistant().meta.noRecord)
        assertTrue(messages.assistant().meta.citations.isEmpty())
    }

    @Test fun uncitedFactualAnswerIsFlagged() = runTest {
        memories.seed()
        chat.chunks = listOf("房东姓赵，电话尾号是6688。")
        engine().handle("房东怎么联系？").toList()
        assertEquals("房东姓赵，电话尾号是6688。", messages.assistant().content)
        assertFalse(messages.assistant().meta.noRecord)
        assertEquals("这条回答没有标注出处，请核对", messages.assistant().meta.error)
    }

    @Test fun birthdayFiledUnderRelationStillGetsItsDateInAnswer() = runTest {
        val memory = memories.seed("用户妈妈的生日是农历九月廿一。", MemoryCategory.RELATION)
        memories.addEvent(MemoryEvent(0, memory.id, "妈妈生日", null,
            java.time.ZonedDateTime.parse("2026-10-30T00:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli(), now.zone.id,
            true, emptyList(), EventStatus.UPCOMING, EventRepeat.LUNAR_YEARLY, 9, 21, false))
        engine().handle("我妈生日还有几天？").toList()
        val prompt = chat.streamRequests.single().messages.last().content
        assertTrue(prompt, prompt.contains("${memory.content}（人际，记录于 1月1日）（事件时间：农历九月廿一，每年，下一次 10月30日 周五 全天）"))
    }
}
