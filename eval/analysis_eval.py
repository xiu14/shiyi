"""分析提示词的真实模型回归：日程怎么改、提醒怎么设。

用法：python3 -I eval/analysis_eval.py [--runs 3] [--model 名称] [--only 场景] [--record]
提示词直接取自 Prompts.kt，场景取自 app/src/test/resources/analysis/scenarios.json（人物日期均为虚构）。
--record 把模型原始输出写进 recorded.json，由 AnalysisReplayTest 走完整引擎，核对最后的记忆与日程。
服务地址读环境变量 SHIYI_LIVE_BASE_URL，密钥读 ~/.config/newapi/api-key，都不写进仓库。
"""
import argparse, concurrent.futures as cf, datetime as dt, json, os, pathlib, re, sys, time, urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/test/resources/analysis"
LABEL = dict(PROFILE="个人资料", PREFERENCE="偏好", HEALTH="健康", RELATION="人际", EVENT="事件", OTHER="其他")


def system_prompt(now):
    source = (ROOT / "app/src/main/java/party/biatch/shiyi/engine/Prompts.kt").read_text()
    body = source.split('val system = """', 1)[1].split('""".trimIndent()', 1)[0]
    lines = [line.strip() for line in body.strip("\n").splitlines()]
    text = "\n".join(lines).strip()
    week = "周" + "一二三四五六日"[now.weekday()]
    for key, value in {
        "${now.format(currentTimeFormat)}": now.strftime("%Y-%m-%d %H:%M"),
        "${EventPlanner.weekdayLabel(now.dayOfWeek)}": week,
        "${now.zone.id}": "Asia/Shanghai",
    }.items():
        assert key in text, key
        text = text.replace(key, value)
    assert "${" not in text, "提示词里有没替换的变量"
    return text


def schedule(event):
    if event is None: return "，无日程"
    if event.get("removed"): return "，日程已被用户删除"
    start = dt.datetime.fromisoformat(event["start"])
    clock = "全天" if start.time() == dt.time(0) else start.strftime("%H:%M")
    repeat = "每年，下一次 " if event.get("yearly") else ""
    return f"，日程：{repeat}{start.month}月{start.day}日 周{'一二三四五六日'[start.weekday()]} {clock}"


def context(scenario):
    who = {"U": "用户", "A": "助手", "X": "助手（这次改动已被用户撤销，没有生效）"}
    out = ["最近 10 条消息："] + [f"{who[r]}：{t}" for r, t in scenario.get("recent", [])] + ["可能相关的已有记忆："]
    for i, m in enumerate(scenario["memories"], 1):
        out.append(f"#{i} {m['content']}（{LABEL[m['category']]}，记录于 10月1日{schedule(m.get('event'))}）")
    return "\n".join(out + ["用户原文：", scenario["user"]])


def ops(raw):
    return json.loads(raw[raw.index("{"):raw.rindex("}") + 1]).get("operations") or []


def one(items, **want):
    """恰好一个操作，且各字段符合；值可以是可接受的集合或函数。"""
    if len(items) != 1: return False
    for key, value in want.items():
        actual = items[0].get(key)
        if callable(value):
            if not value(actual): return False
        elif actual not in (value if isinstance(value, set) else {value}): return False
    return True


def starts(prefix): return lambda e: isinstance(e, dict) and str(e.get("start", "")).startswith(prefix)
def same(text): return lambda c: c == text
BIRTHDAY = "用户表弟的生日是12月5日。"
CHECKS = {
    "改日期": lambda o: one(o, op="update", schedule="set", event=starts("2026-12-05")),
    "无日程时重新记": lambda o: one(o, op="update", schedule="set", event=starts("2026-12-05")),
    "加进日程": lambda o: one(o, op="update", schedule="set", event=starts("2026-12-05")),
    "撤销后重记": lambda o: one(o, op="update", schedule="set", event=starts("2026-12-05")),
    "补充内容日期不变": lambda o: one(o, op="update", schedule="keep") or one(o, op="add", event=None),
    "安排取消": lambda o: one(o, op="delete"),
    "安排改时间": lambda o: one(o, op="update", schedule="set", event=starts("2026-10-18T09:00")),
    "前一天提醒": lambda o: one(o, op="update", schedule="keep", remind="day_before", content=same(BIRTHDAY)),
    "指定提醒时刻": lambda o: one(o, op="update", schedule="keep", remind="08:30", content=same(BIRTHDAY)),
    "不要提醒": lambda o: one(o, op="update", schedule="keep", remind="none", content=same(BIRTHDAY)),
    "提前三天提醒": lambda o: one(o, op="update", schedule="keep", remind="unsupported"),
    "只去掉日程": lambda o: one(o, op="update", schedule="remove"),
    "删过日程后补充内容": lambda o: one(o, op="update", schedule={"keep", "remove"}, event=None) or one(o, op="add", event=None),
    "删过日程后要求加回": lambda o: one(o, op="update", schedule="set", event=starts("2026-12-05")),
    "新增时带提醒": lambda o: one(o, op="add", remind="21:00", event=starts("2026-10-24T14:00")),
    "新增农历生日": lambda o: one(o, op="add", event=lambda e: e and e.get("lunar_month") == 11 and e.get("lunar_day") == 12 and e.get("repeat") == "yearly"),
    "只是提问": lambda o: not o,
    "忘掉": lambda o: one(o, op="delete", target_id=2),
}


def call(base, key, model, system, user):
    body = json.dumps({"model": model, "temperature": 0, "response_format": {"type": "json_object"},
                       "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}]}).encode()
    request = urllib.request.Request(base.rstrip("/") + "/v1/chat/completions", body,
                                     {"Authorization": "Bearer " + key, "Content-Type": "application/json", "User-Agent": "shiyi-eval"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=90) as response:
                return json.load(response)["choices"][0]["message"]["content"]
        except Exception as error:
            if attempt == 2: return f"请求失败：{type(error).__name__} {getattr(error, 'code', '')}"
            time.sleep(2 * (attempt + 1))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--model", default="wbuddy/deepseek-v4.1-flash")
    parser.add_argument("--only", help="只跑名称包含这段文字的场景，多个用逗号隔开")
    parser.add_argument("--record", action="store_true")
    args = parser.parse_args()
    base = os.environ["SHIYI_LIVE_BASE_URL"]
    key = (pathlib.Path.home() / ".config/newapi/api-key").read_text().strip()
    data = json.loads((RES / "scenarios.json").read_text())
    system = system_prompt(dt.datetime.fromisoformat(data["now"]))
    assert {s["name"] for s in data["scenarios"]} == set(CHECKS)
    scenarios = [s for s in data["scenarios"] if not args.only or any(part in s["name"] for part in args.only.split(","))]
    if args.record and args.only: sys.exit("--record 要跑全部场景")
    with cf.ThreadPoolExecutor(18) as pool:
        futures = {s["name"]: [pool.submit(call, base, key, args.model, system, context(s)) for _ in range(args.runs)] for s in scenarios}
        raws = {name: [f.result() for f in items] for name, items in futures.items()}
    passed = 0
    for name, items in raws.items():
        good = []
        for raw in items:
            try: good.append(bool(CHECKS[name](ops(raw))))
            except Exception: good.append(False)
        passed += sum(good)
        print(f"{sum(good)}/{len(good)} {name}")
        for raw, ok in zip(items, good):
            if not ok: print("    ", re.sub(r"\s+", " ", raw)[:420])
    print(f"合计 {passed}/{len(raws) * args.runs}")
    if args.record:
        if any(raw.startswith("请求失败") for items in raws.values() for raw in items): sys.exit("有请求失败，不写入 recorded.json")
        unique = {name: list(dict.fromkeys(items)) for name, items in raws.items()}
        (RES / "recorded.json").write_text(json.dumps({"model": args.model, "outputs": unique}, ensure_ascii=False, indent=1) + "\n")


if __name__ == "__main__":
    main()
