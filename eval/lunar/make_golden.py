"""农历标准答案：1900–2099 每个农历月的公历首日、天数、是否闰月。

三个独立来源逐日比对：sxtwl（寿星天文历，按天文算法编算）、lunardate、lunarcalendar（均为查表）。
实测两查表库各有整月错误（lunardate：1954-11、1978-09；lunarcalendar：2057-09、2089-09、2097-08，
后三者是合朔接近午夜的争议月），但从来没有两个同时与 sxtwl 不一致，所以逐日取多数即等于 sxtwl。
输出 app/src/test/resources/lunar/months.json：
{"months": [[农历年, 月, 闰月0/1, "公历首日", 天数], ...], "disputed": ["公历首日", ...]}
"""
import datetime, json, sys
from pathlib import Path
import sxtwl
from lunardate import LunarDate
from lunarcalendar import Converter, Solar

OUT = Path(__file__).resolve().parents[2] / 'app/src/test/resources/lunar/months.json'
day, end = datetime.date(1900, 1, 31), datetime.date(2099, 12, 31)  # 1900-01-31 = 农历 1900 正月初一
months, disputed, current = [], set(), None
while day <= end:
    d = sxtwl.fromSolar(day.year, day.month, day.day)
    ref = (d.getLunarYear(), d.getLunarMonth(), d.getLunarDay(), int(d.isLunarLeap()))
    ld = LunarDate.fromSolarDate(day.year, day.month, day.day)
    lc = Converter.Solar2Lunar(Solar(day.year, day.month, day.day))
    votes = [ref, (ld.year, ld.month, ld.day, int(ld.isLeapMonth)), (lc.year, lc.month, lc.day, int(lc.isleap))]
    if votes.count(ref) < 2: sys.exit(f'{day} 三方都不一致：{votes}')
    if ref[2] == 1:
        if current: months.append(current)
        current = [ref[0], ref[1], ref[3], day.isoformat(), 0]
    current[4] += 1
    if votes.count(ref) == 2: disputed.add(current[3])
    day += datetime.timedelta(days=1)
# 最后一个月被 2099-12-31 截断，丢弃
# App 内置表 LunarTable.kt：每个农历年一项 [正月初一的 epochDay, 闰月(0=无), 各月大小位图]
# 位图按月份顺序（闰月紧跟在它的正常月之后）从低位起，1 = 30 天，0 = 29 天。
years = {}
for y, m, leap, first, length in months:
    years.setdefault(y, []).append((m, leap, first, length))
rows = []
for y in sorted(years):
    ms = years[y]
    if len(ms) < 12 or ms[0][:2] != (1, 0): continue  # 只收完整的农历年
    leap_month = next((m for m, l, _, _ in ms if l), 0)
    bits = sum(1 << i for i, (_, _, _, n) in enumerate(ms) if n == 30)
    rows.append((y, datetime.date.fromisoformat(ms[0][2]).toordinal() - datetime.date(1970, 1, 1).toordinal(), leap_month, bits))
assert [r[0] for r in rows] == list(range(rows[0][0], rows[-1][0] + 1))
kt = Path(__file__).resolve().parents[2] / 'app/src/main/java/party/biatch/shiyi/engine/LunarTable.kt'
kt.write_text('package party.biatch.shiyi.engine\n\n'
    '// 由 eval/lunar/make_golden.py 生成，不要手改。来源：sxtwl、lunardate、lunarcalendar 逐日取多数（1900–2099）。\n'
    f'internal object LunarTable {{\n    const val FIRST_YEAR = {rows[0][0]}\n'
    '    /** 每年三个数：正月初一的 epochDay、闰月（0 表示无）、各月大小位图（1 = 30 天）。 */\n'
    '    val DATA = intArrayOf(\n' + ''.join(f'        {d}, {l}, {b}, // {y}\n' for y, d, l, b in rows) + '    )\n}\n')
print('内置表', rows[0][0], '–', rows[-1][0], '年，共', len(rows), '年')
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text(json.dumps({'months': months, 'disputed': sorted(disputed)}, separators=(',', ':')))
print('农历月数', len(months), '闰月', sum(m[2] for m in months), '有一方不同意的月', sorted(disputed), '写出', OUT.stat().st_size, '字节')
