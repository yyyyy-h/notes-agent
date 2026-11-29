package com.notesagent.terms;

import com.notesagent.tenant.TenantAwareJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 术语仓储。
 *
 * <p>与笔记同样的两层纪律：SQL 显式带 owner_id + 全部走 {@link TenantAwareJdbc}。
 */
@Repository
public class TermRepository {

    private static final RowMapper<Term> TERM_MAPPER = TermRepository::mapTerm;

    private final TenantAwareJdbc tenantJdbc;

    public TermRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public void insertTerm(UUID id, UUID ownerId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.terms (id, owner_id) values (?, ?)", id, ownerId));
    }

    public void insertName(UUID id, UUID ownerId, UUID termId, String nameKey,
                           String display, String kind) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.term_names (id, owner_id, term_id, name_key, display, kind, normalizer_version) "
                        + "values (?, ?, ?, ?, ?, ?, ?)",
                id, ownerId, termId, nameKey, display, kind, TermNameNormalizer.VERSION));
    }

    /** 该 name_key 是否已被占用（规范名或别名都算）。 */
    public Optional<String> findNameOwnerDisplay(UUID ownerId, String nameKey) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select display from app.term_names where owner_id = ? and name_key = ?",
                        (rs, n) -> rs.getString("display"), ownerId, nameKey)
                .stream().findFirst());
    }

    /** 由 name_key 反查术语 id。 */
    public Optional<UUID> findTermIdByNameKey(UUID ownerId, String nameKey) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select term_id from app.term_names where owner_id = ? and name_key = ?",
                        (rs, n) -> rs.getObject("term_id", UUID.class), ownerId, nameKey)
                .stream().findFirst());
    }

    public Optional<String> findStatus(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select status from app.terms where id = ? and owner_id = ?",
                        (rs, n) -> rs.getString("status"), termId, ownerId)
                .stream().findFirst());
    }

    public void setDefinition(UUID ownerId, UUID termId, String definition) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.terms set definition = ?, updated_at = now() where id = ? and owner_id = ?",
                definition, termId, ownerId));
    }

    /**
     * 列出该用户所有"尚未确认"的名称（规范名与别名），用于讲解文本的未定义词扫描。
     *
     * <p>这是规则 3 的**确定性兜底**：不需要模型判断，直接做子串匹配。
     * 代价是召回率有上限（同义改写扫不到）——这一点已在 1D 文档中声明为已知限制。
     */
    public List<UnconfirmedName> listUnconfirmedNames(UUID ownerId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select n.display, n.name_key, n.term_id, t.status "
                        + "from app.term_names n join app.terms t on t.id = n.term_id "
                        + "where n.owner_id = ? and t.archived_at is null "
                        + "and t.status not in ('confirmed', 'declared_known')",
                (rs, n) -> new UnconfirmedName(
                        rs.getString("display"),
                        rs.getString("name_key"),
                        rs.getObject("term_id", UUID.class),
                        rs.getString("status")),
                ownerId));
    }

    /** 该用户全部名称（含已确认），用于"最长匹配"消歧。 */
    /**
     * 按"查重键"（繁转简后）找同一个概念的名称。
     *
     * <p>规模是"该用户的术语数"（几百级），在内存里比即可，不需要索引。
     */
    public java.util.Optional<UnconfirmedName> findByLookupKey(UUID ownerId, String lookupKey) {
        for (UnconfirmedName n : listAllNames(ownerId)) {
            if (TermNameNormalizer.lookupKey(n.display()).equals(lookupKey)) {
                return java.util.Optional.of(n);
            }
        }
        return java.util.Optional.empty();
    }

    public List<UnconfirmedName> listAllNames(UUID ownerId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select n.display, n.name_key, n.term_id, t.status "
                        + "from app.term_names n join app.terms t on t.id = n.term_id "
                        + "where n.owner_id = ? and t.archived_at is null",
                (rs, n) -> new UnconfirmedName(
                        rs.getString("display"),
                        rs.getString("name_key"),
                        rs.getObject("term_id", UUID.class),
                        rs.getString("status")),
                ownerId));
    }

    /** 未确认名称视图。 */
    public record UnconfirmedName(String display, String nameKey, UUID termId, String status) {
    }

    public Optional<Term> findById(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id, owner_id, definition, status, version, confirmed_at, created_at, updated_at "
                                + "from app.terms where id = ? and owner_id = ? and archived_at is null",
                        TERM_MAPPER, termId, ownerId)
                .stream().findFirst()
                .map(t -> withNames(jdbc, t)));
    }

    public record CanonicalTerm(UUID id, String name, String status) {}

    public List<CanonicalTerm> listCanonicalTerms(UUID ownerId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select t.id, n.display, t.status from app.terms t "
                        + "join app.term_names n on n.term_id = t.id and n.owner_id = t.owner_id "
                        + "where t.owner_id = ? and t.archived_at is null and n.kind = 'canonical' "
                        + "order by t.created_at desc, t.id",
                (rs, i) -> new CanonicalTerm(rs.getObject("id", UUID.class),
                        rs.getString("display"), rs.getString("status")),
                ownerId));
    }

    public List<Term> list(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id, owner_id, definition, status, version, confirmed_at, created_at, updated_at "
                                + "from app.terms where owner_id = ? and archived_at is null "
                                + "order by created_at desc limit ?",
                        TERM_MAPPER, ownerId, limit)
                .stream().map(t -> withNames(jdbc, t)).toList());
    }

    /** 已有术语数量（用于测试与容量判断）。 */
    /** 把某个名称搬到另一个术语（合并用）。唯一索引不允许重复插入，只能整行搬。 */
    public void moveName(UUID ownerId, UUID fromTermId, UUID toTermId, String nameKey) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.term_names set term_id = ?, kind = 'alias' "
                        + "where owner_id = ? and term_id = ? and name_key = ?",
                toTermId, ownerId, fromTermId, nameKey));
    }

    /** 软删除（合并时把来源术语归档，不物理删除，保留可追溯性）。 */
    public void archive(UUID ownerId, UUID termId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.terms set archived_at = now(), updated_at = now() "
                        + "where id = ? and owner_id = ?", termId, ownerId));
    }

    /** 该术语参与的活跃边数量（计划层+知识层）。 */
    public long countActiveEdges(UUID ownerId, UUID termId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.edges where owner_id = ? and status = 'active' "
                        + "and (from_term_id = ? or to_term_id = ?)",
                Long.class, ownerId, termId, termId));
        return n == null ? 0 : n;
    }

    /** 该术语的复述记录数量（有学习痕迹的词不允许自动合并）。 */
    public long countRecitations(UUID ownerId, UUID termId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from teaching_workflow.recitations where owner_id = ? and term_id = ?",
                Long.class, ownerId, termId));
        return n == null ? 0 : n;
    }

    public long count(UUID ownerId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.terms where owner_id = ? and archived_at is null",
                Long.class, ownerId));
        return n == null ? 0 : n;
    }

    private Term withNames(JdbcTemplate jdbc, Term t) {
        List<Term.Name> names = jdbc.query(
                "select id, display, name_key, kind from app.term_names "
                        + "where owner_id = ? and term_id = ? order by kind, created_at",
                (rs, n) -> new Term.Name(
                        rs.getObject("id", UUID.class),
                        rs.getString("display"),
                        rs.getString("name_key"),
                        rs.getString("kind")),
                t.ownerId(), t.id());
        return new Term(t.id(), t.ownerId(), t.definition(), t.status(), t.version(),
                t.confirmedAt(), t.createdAt(), t.updatedAt(), names);
    }

    private static Term mapTerm(ResultSet rs, int rowNum) throws SQLException {
        return new Term(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("definition"),
                rs.getString("status"),
                rs.getInt("version"),
                rs.getTimestamp("confirmed_at") == null
                        ? null : rs.getTimestamp("confirmed_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                List.of());
    }

    /** 便于测试断言时间戳。 */
    static Instant at(ResultSet rs, String column) throws SQLException {
        java.sql.Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
