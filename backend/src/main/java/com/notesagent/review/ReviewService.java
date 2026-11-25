package com.notesagent.review;

import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 复盘周报（确定性统计，不调模型）。
 *
 * <p>为什么先做确定性版本：
 * · 数字必须可信——学习进度不能被模型"编"出来；
 * · 同一份数据任何人算都是同一个结果，便于对照；
 * · 需要"评语"时再叠加 LLM，那是锦上添花，不是地基。
 *
 * <p>统计口径：
 * · **本周新学**：created_at 在最近 7 天内；
 * · **本周掌握**：confirmed_at 在最近 7 天内；
 * · **卡住的**：状态为 blocked / parked；
 * · **下一步建议**：待解释（queued）里最早入队的几个。
 */
@Service
public class ReviewService {

    private static final int DAYS = 7;

    private final TermRepository terms;
    private final ReviewRepository repo;

    public ReviewService(TermRepository terms, ReviewRepository repo) {
        this.terms = terms;
        this.repo = repo;
    }

    public Map<String, Object> weekly() {
        var ownerId = TenantContext.require();
        Instant since = Instant.now().minus(DAYS, ChronoUnit.DAYS);

        List<Term> all = terms.list(ownerId, 500);
        Map<String, String> display = new LinkedHashMap<>();
        for (Term t : all) {
            t.names().stream().filter(Term.Name::canonical).findFirst()
                    .ifPresent(n -> display.put(t.id().toString(), n.display()));
        }

        List<String> newThisWeek = new ArrayList<>();
        List<String> masteredThisWeek = new ArrayList<>();
        List<String> stuck = new ArrayList<>();
        int masteredTotal = 0;

        for (Term t : all) {
            String name = display.getOrDefault(t.id().toString(), t.id().toString());
            if (t.createdAt() != null && t.createdAt().isAfter(since)) {
                newThisWeek.add(name);
            }
            if ("confirmed".equals(t.status())) {
                masteredTotal++;
                if (t.confirmedAt() != null && t.confirmedAt().isAfter(since)) {
                    masteredThisWeek.add(name);
                }
            }
            if ("blocked".equals(t.status()) || "parked".equals(t.status())) {
                stuck.add(name + "（" + t.status() + "）");
            }
        }

        ReviewRepository.Counts counts = repo.counts(ownerId, since);
        List<String> nextUp = repo.queuedNames(ownerId, 5).stream()
                .map(r -> r.split("\\|", 2))
                .map(parts -> parts.length > 1 ? parts[1] : parts[0])
                .toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("since", since.toString());
        body.put("days", DAYS);
        body.put("newTerms", newThisWeek);
        body.put("masteredThisWeek", masteredThisWeek);
        body.put("masteredTotal", masteredTotal);
        body.put("stuck", stuck);
        body.put("nextUp", nextUp);
        body.put("stats", Map.of(
                "explanations", counts.explanations(),
                "restatements", counts.restatements(),
                "judgements", counts.judgements(),
                "judgementsPassed", counts.judgementsPassed(),
                "notesAdded", counts.notesAdded()));
        body.put("headline", headline(newThisWeek.size(), masteredThisWeek.size(),
                counts.restatements(), nextUp.size()));
        return body;
    }

    /** 一句话结论（确定性模板，不是模型生成）。 */
    private static String headline(int newCount, int masteredCount, int restatements, int nextUp) {
        if (newCount == 0 && masteredCount == 0) {
            return "这周还没开始学——挑一个待解释的节点继续？";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("这周新接触 ").append(newCount).append(" 个概念");
        sb.append("，掌握 ").append(masteredCount).append(" 个");
        sb.append("，复述 ").append(restatements).append(" 次");
        if (nextUp > 0) {
            sb.append("；队列里还有 ").append(nextUp).append(" 个等着你");
        }
        sb.append("。");
        return sb.toString();
    }

    /** 卡住节点按名称排序，输出稳定（便于前后对比）。 */
    public List<String> sortedStuck(List<String> stuck) {
        List<String> copy = new ArrayList<>(stuck);
        copy.sort(Comparator.naturalOrder());
        return copy;
    }
}
