package com.jokkorm.adapter.out.persistence.physical;

import com.jokkorm.commons.tenancy.TenantId;
import com.jokkorm.domain.physical.BoxStage;
import com.jokkorm.domain.physical.ContainerState;
import com.jokkorm.domain.physical.MagasinFollowUpQueries;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Suivi du magasin en SQL : l'état de chaque boîte est calculé ici, en un seul endroit
 * ({@link #BOXES}), pour les compteurs, la liste « à terminer » et l'état d'une boîte.
 */
@Repository
public class JdbcMagasinFollowUpQueries implements MagasinFollowUpQueries {

    /**
     * Les boîtes d'un espace avec leur état. Ordre des tests = ordre de {@link BoxStage} : le premier
     * qui convient l'emporte. Une simple demande de prêt (REQUESTED) laisse la boîte rangée.
     * Paramètre 1 : l'espace ; {@code %s} : filtre supplémentaire sur {@code c}.
     */
    private static final String BOXES = """
        WITH b AS (
          SELECT c.id, c.barcode, c.label, c.state, c.position_id, c.received_by, pos.path AS position_path,
                 GREATEST(c.created_at, c.received_at, c.last_moved_at) AS buffer_since,
                 rc.n AS record_count,
                 loan.borrower_name, loan.expected_return_at, loan.status AS loan_status,
                 CASE
                   WHEN c.state = 'DESTROYED' THEN 'DESTROYED'
                   WHEN loan.status IS NOT NULL THEN 'ON_LOAN'
                   WHEN c.position_id IS NOT NULL THEN 'SHELVED'
                   WHEN c.last_moved_at IS NOT NULL
                        AND (c.received_at IS NULL OR c.last_moved_at > c.received_at) THEN 'REMOVED'
                   WHEN c.received_at IS NOT NULL THEN 'ARRIVED'
                   WHEN c.state <> 'EMPTY' OR rc.n > 0 THEN 'IN_PREPARATION'
                   ELSE 'LABELLED'
                 END AS stage
          FROM physical_container c
          LEFT JOIN storage_location pos ON pos.id = c.position_id AND pos.tenant_id = c.tenant_id
          LEFT JOIN LATERAL (
            SELECT l.borrower_name, l.expected_return_at, l.status FROM physical_loan l
            WHERE l.tenant_id = c.tenant_id AND l.container_id = c.id AND l.status IN ('OUT', 'OVERDUE')
            ORDER BY l.out_at DESC NULLS LAST LIMIT 1) loan ON TRUE
          LEFT JOIN LATERAL (
            SELECT count(*) AS n FROM physical_archive_record r
            WHERE r.tenant_id = c.tenant_id AND r.container_id = c.id) rc ON TRUE
          WHERE c.tenant_id = ? %s
        )
        """;

    /**
     * Qui a mis la boîte dans son état, et d'où vient une boîte retirée. {@code %s} : la source des
     * boîtes (« b », ou une page déjà découpée), lue sous l'alias {@code b}. Paramètres : espace ×3.
     */
    private static final String DETAILS = """
        SELECT b.*, rm.actor AS removed_by, rm.metadata AS removed_meta, fill.actor AS filled_by,
               pl.actor AS placed_by
        FROM %s b
        LEFT JOIN LATERAL (
          SELECT a.actor, a.metadata FROM audit_event a
          WHERE a.tenant_id = ? AND a.target_type = 'CONTAINER' AND a.target_id = b.id
            AND a.action = 'CONTAINER_REMOVED'
          ORDER BY a.ts DESC LIMIT 1) rm ON b.stage = 'REMOVED'
        LEFT JOIN LATERAL (
          SELECT m.actor FROM physical_movement m
          WHERE m.tenant_id = ? AND m.container_id = b.id
          ORDER BY m.occurred_at DESC LIMIT 1) fill ON b.stage = 'IN_PREPARATION'
        LEFT JOIN LATERAL (
          SELECT a.actor FROM audit_event a
          WHERE a.tenant_id = ? AND a.target_type = 'CONTAINER' AND a.target_id = b.id
            AND a.action IN ('CONTAINER_PLACED', 'CONTAINER_MOVED')
          ORDER BY a.ts DESC LIMIT 1) pl ON b.stage = 'SHELVED'
        """;

    private static final String OVERDUE_LOAN = "(b.loan_status = 'OVERDUE' OR b.expected_return_at < ?)";

    private final JdbcTemplate jdbc;

    public JdbcMagasinFollowUpQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<BoxStage, StageCount> countByStage(TenantId tenant, Instant bufferThreshold, Instant now) {
        Map<BoxStage, StageCount> out = new EnumMap<>(BoxStage.class);
        for (BoxStage s : BoxStage.values()) out.put(s, new StageCount(s, 0, 0));
        jdbc.query(BOXES.formatted("") + """
                SELECT b.stage, count(*) AS n,
                       count(*) FILTER (WHERE (b.stage IN ('REMOVED', 'ARRIVED', 'IN_PREPARATION') AND b.buffer_since < ?)
                                          OR (b.stage = 'ON_LOAN' AND %s)) AS late
                FROM b GROUP BY b.stage
                """.formatted(OVERDUE_LOAN),
            rs -> {
                BoxStage s = BoxStage.valueOf(rs.getString("stage"));
                out.put(s, new StageCount(s, rs.getLong("n"), rs.getLong("late")));
            },
            tenant.value(), Timestamp.from(bufferThreshold), Timestamp.from(now));
        return out;
    }

    @Override
    public List<BoxStatus> toFinish(TenantId tenant, Instant now, int limit) {
        // Filtre d'abord les boîtes sans place ou prêtées : le reste du magasin n'est pas lu.
        String filter = "AND ((c.position_id IS NULL AND c.state <> 'DESTROYED') OR EXISTS ("
            + "SELECT 1 FROM physical_loan l2 WHERE l2.tenant_id = c.tenant_id AND l2.container_id = c.id "
            + "AND l2.status IN ('OUT', 'OVERDUE')))";
        return jdbc.query(BOXES.formatted(filter) + DETAILS.formatted("b") + """
                WHERE b.stage IN ('REMOVED', 'ARRIVED', 'IN_PREPARATION') OR (b.stage = 'ON_LOAN' AND %s)
                ORDER BY CASE WHEN b.stage = 'ON_LOAN' THEN b.expected_return_at ELSE b.buffer_since END ASC, b.barcode
                LIMIT ?
                """.formatted(OVERDUE_LOAN),
            JdbcMagasinFollowUpQueries::status,
            tenant.value(), tenant.value(), tenant.value(), tenant.value(), Timestamp.from(now), limit);
    }

    @Override
    public Optional<BoxStatus> status(TenantId tenant, UUID containerId) {
        return jdbc.query(BOXES.formatted("AND c.id = ?") + DETAILS.formatted("b"),
            JdbcMagasinFollowUpQueries::status,
            tenant.value(), containerId, tenant.value(), tenant.value(), tenant.value()).stream().findFirst();
    }

    /**
     * Pour trier et chercher sur toute la liste d'un état (pas seulement la page) : qui a fait le dernier
     * geste et où est la boîte, calculés pour ce seul état, d'une seule lecture par boîte.
     */
    private record StageKeys(String lateral, String by, String where) {}

    private static StageKeys keys(BoxStage stage) {
        String lastAudit = """
            LEFT JOIN LATERAL (
              SELECT a.actor, a.metadata FROM audit_event a
              WHERE a.tenant_id = ? AND a.target_type = 'CONTAINER' AND a.target_id = b.id AND a.action IN (%s)
              ORDER BY a.ts DESC LIMIT 1) x ON TRUE
            """;
        return switch (stage) {
            case SHELVED -> new StageKeys(lastAudit.formatted("'CONTAINER_PLACED', 'CONTAINER_MOVED'"),
                "x.actor", "b.position_path");
            case REMOVED -> new StageKeys(lastAudit.formatted("'CONTAINER_REMOVED'"),
                "x.actor", "substring(x.metadata from 'from=([^ ]+)')");
            case IN_PREPARATION -> new StageKeys("""
                LEFT JOIN LATERAL (
                  SELECT m.actor FROM physical_movement m
                  WHERE m.tenant_id = ? AND m.container_id = b.id
                  ORDER BY m.occurred_at DESC LIMIT 1) x ON TRUE
                """, "x.actor", "NULL::text");
            case ARRIVED -> new StageKeys("", "b.received_by", "NULL::text");
            case ON_LOAN -> new StageKeys("", "NULL::text", "b.borrower_name");
            case LABELLED, DESTROYED -> new StageKeys("", "NULL::text", "b.position_path");
        };
    }

    @Override
    public BoxPage byStage(TenantId tenant, BoxStage stage, String query, BoxSort sort, boolean descending,
                           int offset, int limit) {
        // Ne lit que les boîtes qui peuvent être dans cet état ; l'état exact est ensuite celui de BOXES.
        String filter = switch (stage) {
            case DESTROYED -> "AND c.state = 'DESTROYED'";
            case ON_LOAN -> "AND EXISTS (SELECT 1 FROM physical_loan l2 WHERE l2.tenant_id = c.tenant_id "
                + "AND l2.container_id = c.id AND l2.status IN ('OUT', 'OVERDUE'))";
            case SHELVED -> "AND c.position_id IS NOT NULL AND c.state <> 'DESTROYED'";
            case REMOVED, ARRIVED, IN_PREPARATION, LABELLED -> "AND c.position_id IS NULL AND c.state <> 'DESTROYED'";
        };
        String order;
        if (sort == null) {
            order = switch (stage) {
                case SHELVED -> "b.position_path, b.barcode";
                case ON_LOAN -> "b.expected_return_at, b.barcode";
                case LABELLED -> "b.barcode";
                case DESTROYED -> "b.buffer_since DESC, b.barcode";
                case REMOVED, ARRIVED, IN_PREPARATION -> "b.buffer_since, b.barcode";
            };
        } else {
            String column = switch (sort) {
                case BOX -> "COALESCE(b.label, b.barcode)";
                case SINCE -> stage == BoxStage.ON_LOAN ? "b.expected_return_at" : "b.buffer_since";
                case BY -> "b.by_actor";
                case WHERE -> "b.where_key";
                case RECORDS -> "b.record_count";
            };
            order = column + (descending ? " DESC" : " ASC") + " NULLS LAST, b.barcode";
        }
        StageKeys k = keys(stage);
        List<Object> params = new ArrayList<>();
        params.add(tenant.value());
        StringBuilder sql = new StringBuilder(BOXES.formatted(filter));
        sql.append(", d AS (SELECT b.*, ").append(k.by()).append(" AS by_actor, ").append(k.where())
            .append(" AS where_key FROM b ").append(k.lateral()).append(" WHERE b.stage = ?)\n");
        if (!k.lateral().isEmpty()) params.add(tenant.value());
        params.add(stage.name());
        sql.append(", pg AS (SELECT b.*, count(*) OVER () AS total FROM d b");
        String q = query == null ? "" : query.strip();
        if (!q.isEmpty()) {
            // L'adresse se cherche aussi telle qu'elle s'affiche : « SALLE-A · T04 · 3 · 06 ».
            sql.append(" WHERE concat_ws(' ', b.barcode, b.label, b.position_path, replace(b.position_path, '/', ' · '), "
                + "b.borrower_name, b.by_actor) ILIKE ?");
            params.add("%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append(" ORDER BY ").append(order).append(" LIMIT ? OFFSET ?)\n");
        params.add(limit);
        params.add(offset);
        params.add(tenant.value());
        params.add(tenant.value());
        params.add(tenant.value());

        List<BoxStatus> boxes = new ArrayList<>();
        long[] total = {0};
        jdbc.query(sql + DETAILS.formatted("pg") + " ORDER BY " + order,
            rs -> {
                total[0] = rs.getLong("total");
                boxes.add(status(rs, boxes.size()));
            },
            params.toArray());
        return new BoxPage(total[0], boxes);
    }

    private static BoxStatus status(ResultSet rs, int row) throws SQLException {
        BoxStage stage = BoxStage.valueOf(rs.getString("stage"));
        String by = switch (stage) {
            case ARRIVED -> rs.getString("received_by");
            case REMOVED -> rs.getString("removed_by");
            case IN_PREPARATION -> rs.getString("filled_by");
            case SHELVED -> rs.getString("placed_by");
            default -> null;
        };
        Instant since = stage == BoxStage.ON_LOAN ? instant(rs, "expected_return_at") : instant(rs, "buffer_since");
        return new BoxStatus(
            rs.getObject("id", UUID.class), rs.getString("barcode"), rs.getString("label"),
            ContainerState.valueOf(rs.getString("state")), stage, since, by,
            stage == BoxStage.REMOVED ? meta(rs.getString("removed_meta")).get("from") : null,
            rs.getLong("record_count"), rs.getObject("position_id", UUID.class),
            rs.getString("borrower_name"), instant(rs, "expected_return_at"), rs.getString("position_path"));
    }

    // --- journal ---------------------------------------------------------------------------------

    @Override
    public List<Gesture> gestures(TenantId tenant, Instant since, String actor, UUID containerId, int limit) {
        List<Object> params = new ArrayList<>();
        List<String> parts = new ArrayList<>();

        // 1. Gestes sur la boîte elle-même (chaîne d'audit de la boîte).
        StringBuilder boxes = new StringBuilder("""
            SELECT a.ts, a.actor, a.action AS kind, a.target_id AS container_id, a.metadata AS meta,
                   NULL::int AS n, NULL::text[] AS cotes
            FROM audit_event a
            WHERE a.tenant_id = ? AND a.target_type = 'CONTAINER'
              AND a.action IN ('CONTAINER_RECEIVED', 'CONTAINER_PLACED', 'CONTAINER_MOVED', 'CONTAINER_REMOVED',
                               'CONTAINER_FORMAT_CHANGED')
            """);
        params.add(tenant.value());
        filters(boxes, params, "a.ts", "a.actor", "a.target_id", since, actor, containerId);
        parts.add(boxes.toString());

        // 2. Prêts de la boîte (chaîne d'audit du prêt, rattachée à sa boîte).
        StringBuilder loans = new StringBuilder("""
            SELECT a.ts, a.actor, a.action, l.container_id, l.borrower_name, NULL::int, NULL::text[]
            FROM audit_event a JOIN physical_loan l ON l.id = a.target_id AND l.tenant_id = a.tenant_id
            WHERE a.tenant_id = ? AND a.target_type = 'LOAN'
              AND a.action IN ('LOAN_REQUESTED', 'LOAN_OUT', 'LOAN_RETURNED', 'LOAN_CANCELLED')
            """);
        params.add(tenant.value());
        filters(loans, params, "a.ts", "a.actor", "l.container_id", since, actor, containerId);
        parts.add(loans.toString());

        // 3. Dossiers entrés dans la boîte (journal des mouvements), regroupés : un geste = même boîte,
        //    même personne, même mouvement, même minute.
        StringBuilder fills = new StringBuilder("""
            SELECT max(m.occurred_at), m.actor, 'MOVE_' || m.kind, m.container_id, m.motive, count(*)::int,
                   (array_agg(r.cote::text ORDER BY r.cote))[1:5]
            FROM physical_movement m JOIN physical_archive_record r ON r.id = m.record_id
            WHERE m.tenant_id = ? AND m.kind IN ('INGRESS', 'RELOCATE')
            """);
        params.add(tenant.value());
        filters(fills, params, "m.occurred_at", "m.actor", "m.container_id", since, actor, containerId);
        fills.append(" GROUP BY m.container_id, m.actor, m.kind, m.motive, date_trunc('minute', m.occurred_at)");
        parts.add(fills.toString());

        if (containerId != null) {
            // 4. Dossiers transférés hors de cette boîte (vus depuis la boîte d'origine).
            StringBuilder out = new StringBuilder("""
                SELECT max(m.occurred_at), m.actor, 'MOVE_OUT', ?::uuid, m.motive, count(*)::int,
                       (array_agg(r.cote::text ORDER BY r.cote))[1:5]
                FROM physical_movement m JOIN physical_archive_record r ON r.id = m.record_id
                WHERE m.tenant_id = ? AND m.kind = 'RELOCATE'
                  AND position(' from=' || (SELECT barcode FROM physical_container WHERE id = ?) || ' ' IN m.motive) > 0
                """);
            params.add(containerId);
            params.add(tenant.value());
            params.add(containerId);
            filters(out, params, "m.occurred_at", "m.actor", null, since, actor, null);
            out.append(" GROUP BY m.actor, m.motive, date_trunc('minute', m.occurred_at)");
            parts.add(out.toString());

            // 5. Son lot : création et impression des étiquettes.
            StringBuilder batch = new StringBuilder("""
                SELECT a.ts, a.actor, a.action, ?::uuid, a.metadata, NULL::int, NULL::text[]
                FROM audit_event a
                WHERE a.tenant_id = ? AND a.target_type = 'CONTAINER_BATCH'
                  AND a.action IN ('CONTAINER_BATCH_CREATED', 'CONTAINER_BATCH_PRINTED')
                  AND a.target_id = (SELECT batch_id FROM physical_container WHERE id = ?)
                """);
            params.add(containerId);
            params.add(tenant.value());
            params.add(containerId);
            filters(batch, params, "a.ts", "a.actor", null, since, actor, null);
            parts.add(batch.toString());
        }

        String sql = "SELECT g.*, c.barcode, c.label FROM (" + String.join(" UNION ALL ", parts)
            + ") g (ts, actor, kind, container_id, meta, n, cotes) "
            + "LEFT JOIN physical_container c ON c.id = g.container_id ORDER BY g.ts DESC LIMIT ?";
        params.add(limit);
        return jdbc.query(sql, JdbcMagasinFollowUpQueries::gesture, params.toArray());
    }

    @Override
    public Untraced untraced(TenantId tenant, UUID containerId) {
        return jdbc.queryForObject("""
            SELECT count(*)::int AS n, (array_agg(r.cote::text ORDER BY r.cote))[1:5] AS cotes
            FROM physical_archive_record r
            WHERE r.tenant_id = ? AND r.container_id = ?
              AND NOT EXISTS (SELECT 1 FROM physical_movement m
                              WHERE m.tenant_id = r.tenant_id AND m.record_id = r.id AND m.container_id = r.container_id)
            """, (rs, row) -> new Untraced(rs.getInt("n"), cotes(rs.getArray("cotes"))), tenant.value(), containerId);
    }

    private static void filters(StringBuilder sql, List<Object> params, String ts, String actorCol, String containerCol,
                                Instant since, String actor, UUID containerId) {
        if (since != null) {
            sql.append(" AND ").append(ts).append(" >= ?");
            params.add(Timestamp.from(since));
        }
        if (actor != null) {
            sql.append(" AND ").append(actorCol).append(" = ?");
            params.add(actor);
        }
        if (containerId != null && containerCol != null) {
            sql.append(" AND ").append(containerCol).append(" = ?");
            params.add(containerId);
        }
    }

    private static Gesture gesture(ResultSet rs, int row) throws SQLException {
        String raw = rs.getString("kind");
        String metaText = rs.getString("meta");
        Map<String, String> meta = meta(metaText);
        int n = rs.getInt("n");
        List<String> cotes = cotes(rs.getArray("cotes"));
        GestureKind kind;
        String from = null;
        String to = null;
        String detail = null;
        switch (raw) {
            case "CONTAINER_RECEIVED" -> kind = GestureKind.RECEIVED;
            case "CONTAINER_PLACED" -> { kind = GestureKind.PLACED; to = meta.get("to"); }
            case "CONTAINER_MOVED" -> { kind = GestureKind.MOVED; from = meta.get("from"); to = meta.get("to"); }
            case "CONTAINER_REMOVED" -> { kind = GestureKind.REMOVED; from = meta.get("from"); }
            case "CONTAINER_FORMAT_CHANGED" -> {
                kind = GestureKind.FORMAT_CHANGED;
                detail = meta.get("from") + " → " + meta.get("to");
            }
            case "LOAN_REQUESTED" -> { kind = GestureKind.LOAN_REQUESTED; detail = metaText; }
            case "LOAN_OUT" -> { kind = GestureKind.LOAN_OUT; detail = metaText; }
            case "LOAN_RETURNED" -> { kind = GestureKind.LOAN_RETURNED; detail = metaText; }
            case "LOAN_CANCELLED" -> { kind = GestureKind.LOAN_CANCELLED; detail = metaText; }
            case "MOVE_INGRESS" -> { kind = GestureKind.FILLED; to = place(meta.get("path")); }
            case "MOVE_RELOCATE" -> { kind = GestureKind.TRANSFERRED_IN; detail = meta.get("from"); }
            case "MOVE_OUT" -> { kind = GestureKind.TRANSFERRED_OUT; detail = meta.get("container"); }
            case "CONTAINER_BATCH_CREATED" -> { kind = GestureKind.CREATED; detail = meta.get("reference"); }
            case "CONTAINER_BATCH_PRINTED" -> {
                kind = GestureKind.BATCH_PRINTED;
                String size = meta.get("containers");
                detail = size == null ? "Toutes les boîtes du lot" : "Les " + size + " boîtes du lot";
            }
            default -> throw new IllegalStateException("Geste inattendu : " + raw);
        }
        return new Gesture(instant(rs, "ts"), rs.getString("actor"), kind, rs.getObject("container_id", UUID.class),
            rs.getString("barcode"), rs.getString("label"), from, to, n, cotes, detail);
    }

    /** « zone-tampon » n'est pas un emplacement (pattern 06). */
    private static String place(String path) {
        return path == null || "zone-tampon".equals(path) ? null : path;
    }

    /** {@code clé=valeur} séparés par des espaces ; une valeur entre apostrophes peut contenir des espaces. */
    static Map<String, String> meta(String text) {
        Map<String, String> out = new HashMap<>();
        if (text == null) return out;
        int i = 0;
        int len = text.length();
        while (i < len) {
            while (i < len && text.charAt(i) == ' ') i++;
            int eq = text.indexOf('=', i);
            if (eq < 0) break;
            String key = text.substring(i, eq);
            int start = eq + 1;
            int end;
            String value;
            if (start < len && text.charAt(start) == '\'') {
                end = text.indexOf('\'', start + 1);
                if (end < 0) end = len;
                value = text.substring(start + 1, end);
                end = Math.min(end + 1, len);
            } else {
                end = text.indexOf(' ', start);
                if (end < 0) end = len;
                value = text.substring(start, end);
            }
            if (!key.isBlank() && !key.contains(" ")) out.put(key, value);
            i = end;
        }
        return out;
    }

    private static List<String> cotes(Array array) throws SQLException {
        if (array == null) return List.of();
        Object[] values = (Object[]) array.getArray();
        List<String> out = new ArrayList<>(values.length);
        for (Object v : values) if (v != null) out.add(v.toString());
        return out;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
