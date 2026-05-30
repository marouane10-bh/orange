package com.poc.migration.tools;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.logging.*;

/**
 * DataMigrationTool — Migre les données historiques Camunda 7 → Kogito
 *
 * Epic 3.3 — Stratégie de persistance et de données
 * Epic 1.3 — Stratégie de coexistence
 *
 * Ce programme :
 * 1. Lit les instances terminées dans ACT_HI_PROCINST (Camunda 7)
 * 2. Transforme les variables ACT_HI_VARINST en JSON
 * 3. Insère dans loan_audit_trail (Kogito PostgreSQL)
 * 4. Produit un rapport de migration
 *
 * Usage :
 *   java -jar data-migration-tool.jar \
 *     --source jdbc:postgresql://localhost:5432/camunda7 \
 *     --target jdbc:postgresql://localhost:5433/kogito \
 *     --dry-run      (simulation sans écriture)
 *     --process-key  loan-approval
 */
public class DataMigrationTool {

    private static final Logger LOG = Logger.getLogger(DataMigrationTool.class.getName());

    // ── Configuration ─────────────────────────────────────────
    private final String sourceUrl;
    private final String targetUrl;
    private final String sourceUser;
    private final String sourcePass;
    private final String targetUser;
    private final String targetPass;
    private final String processKey;
    private final boolean dryRun;

    // ── Statistiques ──────────────────────────────────────────
    private int totalProcessed = 0;
    private int totalMigrated  = 0;
    private int totalSkipped   = 0;
    private int totalErrors    = 0;
    private final List<String> errorLog = new ArrayList<>();

    public DataMigrationTool(String sourceUrl, String targetUrl,
                             String sourceUser, String sourcePass,
                             String targetUser, String targetPass,
                             String processKey, boolean dryRun) {
        this.sourceUrl  = sourceUrl;
        this.targetUrl  = targetUrl;
        this.sourceUser = sourceUser;
        this.sourcePass = sourcePass;
        this.targetUser = targetUser;
        this.targetPass = targetPass;
        this.processKey = processKey;
        this.dryRun     = dryRun;
    }

    public void migrate() throws Exception {
        LOG.info("=== Démarrage migration Camunda 7 → Kogito ===");
        LOG.info("  Source      : " + sourceUrl);
        LOG.info("  Target      : " + targetUrl);
        LOG.info("  Process key : " + processKey);
        LOG.info("  Dry run     : " + dryRun);

        try (Connection src = DriverManager.getConnection(sourceUrl, sourceUser, sourcePass);
             Connection tgt = DriverManager.getConnection(targetUrl, targetUser, targetPass)) {

            src.setAutoCommit(false);
            tgt.setAutoCommit(false);

            // Récupérer les instances historiques Camunda 7
            List<CamundaProcessInstance> instances = loadCamundaInstances(src);
            LOG.info("  Instances trouvées : " + instances.size());

            for (CamundaProcessInstance inst : instances) {
                try {
                    migrateInstance(src, tgt, inst);
                    totalMigrated++;
                } catch (Exception e) {
                    totalErrors++;
                    String err = "Erreur instance " + inst.id + " : " + e.getMessage();
                    errorLog.add(err);
                    LOG.warning(err);
                } finally {
                    totalProcessed++;
                }

                if (totalProcessed % 100 == 0) {
                    LOG.info("  Progression : " + totalProcessed + "/" + instances.size());
                    if (!dryRun) tgt.commit();
                }
            }

            if (!dryRun) tgt.commit();
        }

        printReport();
    }

    private List<CamundaProcessInstance> loadCamundaInstances(Connection src) throws SQLException {
        List<CamundaProcessInstance> list = new ArrayList<>();
        String sql = """
            SELECT
                HPI.ID_          AS proc_id,
                HPI.PROC_INST_ID_ AS instance_id,
                HPI.BUSINESS_KEY_ AS business_key,
                HPI.START_TIME_   AS start_time,
                HPI.END_TIME_     AS end_time,
                HPI.DURATION_     AS duration_ms,
                HVI.NAME_         AS var_name,
                HVI.TEXT_         AS var_text,
                HVI.LONG_         AS var_long,
                HVI.DOUBLE_       AS var_double
            FROM ACT_HI_PROCINST HPI
            LEFT JOIN ACT_HI_VARINST HVI ON HVI.PROC_INST_ID_ = HPI.PROC_INST_ID_
            WHERE HPI.PROC_DEF_ID_ LIKE ?
              AND HPI.END_TIME_ IS NOT NULL
            ORDER BY HPI.END_TIME_ DESC
            """;

        try (PreparedStatement ps = src.prepareStatement(sql)) {
            ps.setString(1, processKey + "%");
            ResultSet rs = ps.executeQuery();

            Map<String, CamundaProcessInstance> map = new LinkedHashMap<>();
            while (rs.next()) {
                String instanceId = rs.getString("instance_id");
                CamundaProcessInstance inst = map.computeIfAbsent(instanceId, id -> {
                    CamundaProcessInstance i = new CamundaProcessInstance();
                    try {
                        i.id          = rs.getString("proc_id");
                        i.instanceId  = id;
                        i.businessKey = rs.getString("business_key");
                        i.startTime   = rs.getTimestamp("start_time");
                        i.endTime     = rs.getTimestamp("end_time");
                        i.durationMs  = rs.getLong("duration_ms");
                    } catch (SQLException e) {
                        throw new RuntimeException(e);
                    }
                    return i;
                });

                String varName = rs.getString("var_name");
                if (varName != null) {
                    String value = rs.getString("var_text");
                    if (value == null && rs.getObject("var_long") != null) value = rs.getLong("var_long") + "";
                    if (value == null && rs.getObject("var_double") != null) value = rs.getDouble("var_double") + "";
                    inst.variables.put(varName, value);
                }
            }
            list.addAll(map.values());
        }
        return list;
    }

    private void migrateInstance(Connection src, Connection tgt, CamundaProcessInstance inst) throws SQLException {
        // Mapper les variables Camunda → champs Kogito
        String applicantId    = inst.variables.getOrDefault("applicantId", inst.businessKey);
        String decision       = inst.variables.getOrDefault("finalDecision", "UNKNOWN");
        String rejReason      = inst.variables.getOrDefault("rejectionReason", null);
        String creditScoreStr = inst.variables.getOrDefault("creditScore", null);
        String amountStr      = inst.variables.getOrDefault("requestedAmount", null);

        Integer creditScore = (creditScoreStr != null) ? Integer.parseInt(creditScoreStr) : null;
        Double  amount      = (amountStr != null) ? Double.parseDouble(amountStr) : null;

        if (dryRun) {
            LOG.fine("[DRY-RUN] Would migrate: " + applicantId + " → " + decision);
            return;
        }

        // Vérifier si déjà migré (idempotence)
        String checkSql = "SELECT COUNT(*) FROM loan_audit_trail WHERE process_id = ?";
        try (PreparedStatement check = tgt.prepareStatement(checkSql)) {
            check.setString(1, inst.instanceId);
            ResultSet rs = check.executeQuery();
            if (rs.next() && rs.getInt(1) > 0) {
                totalSkipped++;
                return;
            }
        }

        // Insérer dans loan_audit_trail (Kogito)
        String insertSql = """
            INSERT INTO loan_audit_trail
                (applicant_id, process_id, decision, credit_score, amount,
                 rejection_reason, decided_at, source, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'camunda7-migration', NOW())
            """;

        try (PreparedStatement ps = tgt.prepareStatement(insertSql)) {
            ps.setString(1, applicantId);
            ps.setString(2, inst.instanceId);
            ps.setString(3, decision);
            if (creditScore != null) ps.setInt(4, creditScore); else ps.setNull(4, Types.INTEGER);
            if (amount != null) ps.setDouble(5, amount); else ps.setNull(5, Types.DOUBLE);
            ps.setString(6, rejReason);
            ps.setTimestamp(7, inst.endTime);
            ps.executeUpdate();
        }
    }

    private void printReport() {
        LOG.info("");
        LOG.info("═══════════════════════════════════════");
        LOG.info("  RAPPORT DE MIGRATION");
        LOG.info("═══════════════════════════════════════");
        LOG.info("  Total traité  : " + totalProcessed);
        LOG.info("  Migré         : " + totalMigrated);
        LOG.info("  Ignoré (déjà) : " + totalSkipped);
        LOG.info("  Erreurs       : " + totalErrors);
        LOG.info("  Dry run       : " + dryRun);
        if (!errorLog.isEmpty()) {
            LOG.info("  Premières erreurs :");
            errorLog.stream().limit(5).forEach(e -> LOG.info("    - " + e));
        }
        LOG.info("═══════════════════════════════════════");
    }

    // ── Modèle interne ────────────────────────────────────────
    static class CamundaProcessInstance {
        String id, instanceId, businessKey;
        Timestamp startTime, endTime;
        long durationMs;
        Map<String, String> variables = new HashMap<>();
    }

    // ── Main ──────────────────────────────────────────────────
    public static void main(String[] args) throws Exception {
        // Valeurs par défaut (PoC local)
        String sourceUrl  = "jdbc:postgresql://localhost:5432/camunda7";
        String targetUrl  = "jdbc:postgresql://localhost:5433/kogito";
        String sourceUser = "camunda";
        String sourcePass = "camunda123";
        String targetUser = "kogito";
        String targetPass = "kogito123";
        String processKey = "loan-approval";
        boolean dryRun    = false;

        // Parse args simple
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--source"      -> sourceUrl  = args[++i];
                case "--target"      -> targetUrl  = args[++i];
                case "--source-user" -> sourceUser = args[++i];
                case "--source-pass" -> sourcePass = args[++i];
                case "--target-user" -> targetUser = args[++i];
                case "--target-pass" -> targetPass = args[++i];
                case "--process-key" -> processKey = args[++i];
                case "--dry-run"     -> dryRun     = true;
            }
        }

        new DataMigrationTool(sourceUrl, targetUrl,
                              sourceUser, sourcePass,
                              targetUser, targetPass,
                              processKey, dryRun).migrate();
    }
}
