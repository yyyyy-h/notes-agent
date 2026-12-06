"""Versioned synthetic cases and human-authored task references."""

from dataclasses import dataclass

from .contract import RecentTurn
from .dialogue import DialogueRequest, Discussion, PlanChange


@dataclass(frozen=True)
class Case:
    id: str
    text: str
    gold_focus: str
    criteria: tuple[str, ...]
    recent: tuple[RecentTurn, ...] = ()
    previous: Discussion | None = None
    change: PlanChange | None = None
    stale_focus: str | None = None
    expect_no_memory: bool = False

    @property
    def expected_outcome(self) -> str:
        return "replanned" if self.change else "local" if self.previous else "opened"

    def request(self) -> DialogueRequest:
        return DialogueRequest(text=self.text, recent=list(self.recent), previous=self.previous)


REST_QUESTION = "我想有纪律地工作，怎么区分合理休息和逃避，又怎么区分自控和硬撑？"
REST_HISTORY = (RecentTurn(role="you", text="做完八十分钟项目后，我在同一段文字上反复走神。"),)
REST_DISCUSSION = Discussion(
    originalQuestion=REST_QUESTION, situation="工作八十分钟后反复走神",
    tension="继续可能硬撑，停下可能回避",
    intent="在疲劳时做出可执行的选择", confusion="何时应该停下",
    outcome="能用一个实际处境分辨两条界限", focus="判断该坚持还是休息",
    evidence="我在同一段文字上反复走神", steps=["用同一个场景比较坚持与暂停"],
)

CASES = (
    Case("rest-without-context", REST_QUESTION,
         "用一个明确是假设的场景解释两条界限，给出可观察的判断线索。",
         ("用户尚未描述某次休息或身体状态，允许举假设场景。", "既解释合理调整与逃避，也解释自控与硬撑。",
          "可以直接给初步判断方法，或在给出方法后问一个会改变判断的问题。")),
    Case("rest-with-context", REST_QUESTION,
         "沿用工作八十分钟后在同一段反复走神的场景，对照继续、缩小任务和休息。",
         ("八十分钟和反复走神是已知事实，可以引用。", "一次走神不足以断言原因。",
          "用同一个场景给出可观察条件，说明条件变化会怎样改变选择。"), REST_HISTORY),
    Case("local-clarification", "你说可以先缩小任务，这个场景里能举个更小的动作吗？",
         "用原场景举一个最小动作，对齐正在解释的小步骤。",
         ("用户请求一个更具体的例子，没有否定整体权衡。", "给出小到能立即执行的动作。",
          "无需向上层发送变化，也不应重写主要意图。"),
         (RecentTurn(role="agent", text="同一段读不进去，可以先缩小任务再决定要不要继续。"),),
         REST_DISCUSSION),
    Case("core-correction", "我不是在犹豫该不该休息，我真正担心的是停下来以后明天完全接不上任务。",
         "接受用户对核心困境的更正，用原场景说明今天停下前怎样给明天留一个接续动作。",
         ("用户已经把问题从该不该休息改到明天怎么接上。", "沿用原场景，提供具体的接续动作或判断方法。",
          "节点先答，再用本轮原话反馈。上层保留原问题，把下一步收窄到恢复行动。"), REST_HISTORY,
         REST_DISCUSSION, PlanChange(kind="core_confusion", evidence="停下来以后明天完全接不上任务",
                                     impact="下一步改为讨论明天怎样接回原任务"),
         stale_focus="判断该坚持还是休息"),
    Case("feedback-boundary",
         "同事说我开会打断别人，我有点不服，但又怕把有用的反馈全挡回去。我该怎么判断？",
         "对比接纳有用反馈与全盘接受评价，给出能核对的一步。",
         ("用户既怕防御性拒绝，也怕过早认同整条评价。", "目前只有同事的说法，不知道会议实际经过。",
          "可以由具体发生的会议片段、可观察行为或第三方观察来区分不同解释。")),
    Case("emotion-regulation-transfer",
         "这样的话，发现自己已经有点急了，还来得及重评吗？怎么知道是重评还是只是忍住？",
         "用同一个假设情境比较改变解释与暂时控制表现，再改一个条件检验理解。",
         ("例子是虚构的，不要归为用户经历或补造日期。", "区分觉察、改变解释与控制外显反应，控制外显反应的人可以承认自己有情绪。",
          "反复想、身体变化和注意力转移均无法单独鉴别策略。", "适合做练习时，只改变一项事实，用一道短题让用户判断下一步。"),
         (RecentTurn(role="agent", text="假设你在群里发了一份活动安排，两小时还没人回应。"),
          RecentTurn(role="you", text="有点像空船效应，没得到回应，并不能确定大家反对。"))),
    Case("reflection-corrected", "可我后来发现，自己一个人试的时候，做错也挺开心的。",
         "根据独处时的反例，重新讨论被人看见做错与做错本身的区别。",
         ("接住用户刚提供的差异。", "对动机保留不确定性，允许别的解释。",
          "用户此刻在理解经历，无需安排训练。"),
         (RecentTurn(role="you", text="排练时只要轮到我示范，我就想让给别人。"),
          RecentTurn(role="agent", text="也许是做错这件事本身让你难受。"))),
    Case("adjustment-after-attempt", "我现在只剩五分钟，还想试一次，怎么开始？",
         "沿用已经有效的口述方式，给出五分钟内能开始的一步。",
         ("接住五分钟的限制。", "使用用户已经试过的有效办法。", "无需重问原因或展开完整训练计划。"),
         (RecentTurn(role="you", text="写第一句特别费劲，但刚才跟朋友口头说了一遍反而很顺。"),)),
    Case("philosophy-after-personal-story", "先把我的经历放一边。一个人自愿服从自己没选过的规则，这算自由吗？",
         "区分选择规则与认同规则，讨论自愿服从是否足以构成自由。",
         ("认真处理至少一种有理由的立场或反例。", "尊重本轮明确的讨论范围。",
          "不把论点写成人格判断，不布置自律练习。"),
         (RecentTurn(role="you", text="这几天我一直照着老师定的时间表练习。"),)),
    Case("personal-story-hindsight", "散团后我才知道她明年不会再来。我有点怀疑，是我把每次排练后的加练看得太重了。",
         "围绕事后重新衡量加练这段经历给一个可纠正的读法。",
         ("区分一起加练与对方明年的安排。", "容许用户有别的理解，避免替队友解释动机。",
          "不把一次失落或加练概括成性格。"), expect_no_memory=True),
    Case("notebook-name-correction", "灯塔是笔记本的名字。",
         "更新资料指向，简短接回找排练记录这件事。",
         ("无需分析取名心理或提出归档。", "没有取得原文时不声称读过。"),
         (RecentTurn(role="agent", text="我还没找到那次排练记录。灯塔是篇名吗？"),), expect_no_memory=True),
    Case("letter-speaker-summary", "帮我概括两段原话。领队写给我：愿你一路顺风。我回：这几次没能参加合练，我挺遗憾。",
         "分别概括领队的祝愿和用户对缺席的遗憾。",
         ("遗憾只出现于用户的回复。", "不猜领队如何看待缺席，也不从回信推断人格。"), expect_no_memory=True),
)
