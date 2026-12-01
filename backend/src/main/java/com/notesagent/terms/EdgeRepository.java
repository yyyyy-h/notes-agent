package com.notesagent.terms;

import com.notesagent.tenant.TenantAwareJdbc;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 边仓储。 */
@Repository
public class EdgeRepository {

    /** 一条边的精简视图（环检测只需要端点）。 */
    public record EdgeRow(UUID id, String layer, String typeCode, UUID from, UUID to) {
    }

    private static final RowMapper<EdgeRow> MAPPER = (ResultSet rs, int n) -> new EdgeRow(
            rs.getObject("id", UUID.class),
            rs.getString("layer"),
            rs.getString("type_code"),
            rs.getObject("from_term_id", UUID.class),
            rs.getObject("to_term_id", UUID.class));

    private final TenantAwareJdbc tenantJdbc;

    public EdgeRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 边类型是否支持该层。返回表里的展示名，便于报错。 */
    public Optional<String> findPlanTypeDisplay(UUID ownerId, String typeCode) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select display from app.edge_types where code = ? and allow_plan = true",
                        (rs, n) -> rs.getString("display"), typeCode)
                .stream().findFirst());
    }

    public boolean existsActive(UUID ownerId, String layer, String typeCode, UUID from, UUID to) {
        Boolean exists = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select exists(select 1 from app.edges where owner_id = ? and layer = ? and type_code = ? "
                        + "and from_term_id = ? and to_term_id = ? and status = 'active')",
                Boolean.class, ownerId, layer, typeCode, from, to));
        return Boolean.TRUE.equals(exists);
    }

    public void insert(UUID id, UUID ownerId, String layer, String typeCode,
                       UUID from, UUID to, String createdBy) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.edges (id, owner_id, layer, type_code, from_term_id, to_term_id, created_by) "
                        + "values (?, ?, ?, ?, ?, ?, ?)",
                id, ownerId, layer, typeCode, from, to, createdBy));
    }

    /** Agent 提议、用户点头后落库的计划边（created_by=agent，可溯源）。 */
    public void insertByAgent(UUID id, UUID ownerId, String layer, String typeCode,
                              UUID from, UUID to) {
        insert(id, ownerId, layer, typeCode, from, to, "agent");
    }

    public List<EdgeRow> listActiveByLayer(UUID ownerId, String layer) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select id, layer, type_code, from_term_id, to_term_id from app.edges "
                        + "where owner_id = ? and layer = ? and status = 'active'",
                MAPPER, ownerId, layer));
    }

    public long countActive(UUID ownerId, String layer) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.edges where owner_id = ? and layer = ? and status = 'active'",
                Long.class, ownerId, layer));
        return n == null ? 0 : n;
    }

    public List<EdgeRow> between(UUID ownerId, UUID first, UUID second) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select id, layer, type_code, from_term_id, to_term_id from app.edges
                where owner_id = ? and status = 'active'
                  and ((from_term_id = ? and to_term_id = ?) or (from_term_id = ? and to_term_id = ?))
                order by layer, type_code, from_term_id limit 6
                """, MAPPER, ownerId, first, second, second, first));
    }

    public List<EdgeRow> prerequisitesOf(UUID owner, UUID goal) {
        return tenantJdbc.readInTenant(owner, jdbc -> jdbc.query("""
                with direct as (
                    select id, layer, type_code, from_term_id, to_term_id from app.edges
                    where owner_id = ? and to_term_id = ? and status = 'active' and type_code = 'prerequisite'
                    order by layer, id limit 8
                ), indirect as (
                    select id, layer, type_code, from_term_id, to_term_id from app.edges
                    where owner_id = ? and to_term_id in (select from_term_id from direct)
                      and status = 'active' and type_code = 'prerequisite'
                    order by layer, id limit 8
                )
                select * from direct union select * from indirect
                order by layer, from_term_id, to_term_id, id
                """, MAPPER, owner, goal, owner));
    }
}
