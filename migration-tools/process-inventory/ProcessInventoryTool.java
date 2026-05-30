package com.poc.migration.tools;

import java.sql.*;
import java.util.*;

/**
 * ProcessInventoryTool — Inventaire et scoring des processus Camunda 7
 *
 * Epic 1.1 — Inventorier les assets Camunda 7
 * Epic 1.2 — Évaluer la complexité de migration par processus
 *
 * Produit :
 * - Liste de tous les processus déployés
 * - Scoring de complexité (0-100)
 * - Heatmap textuelle de migration
 * - Recommandation : PILOT / MEDIUM / COMPLEX / BLOCKER
 *
 * Usage :
 *   java -jar process-inventory-tool.jar \
 *     --db jdbc:postgresql://localhost:5432/camunda7 \
 *     --output inventory-report.md
 */
public class ProcessInventoryTool {

    private final String dbUrl;
    private final String dbUser;
    private final String dbPass;
    private final String outputPath;

    public ProcessInventoryTool(String dbUrl, String dbUser, String dbPass, String outputPath) {
        this.dbUrl      = dbUrl;
        this.dbUser     = dbUser;
        this.dbPass     = dbPass;
        this.outputPath = outputPath;
    }

    public void analyze() throws Exception {
        System.out.println("=== Analyse des processus Camunda 7 ===");

        try (Connection conn = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
            List<ProcessScore> scores = new ArrayList<>();

            // Récupérer tous les process definitions déployés
            List<Map<String, Object>> processes = loadProcessDefinitions(conn);

            for (Map<String, Object> proc : processes) {
                ProcessScore score = analyzeProcess(conn, proc);
                scores.add(score);
                System.out.println("  Analyzed: " + score.key + " → score=" + score.score + " (" + score.recommendation + ")");
            }

            // Trier par score (plus complexe en premier)
            scores.sort((a, b) -> b.score - a.score);

            generateReport(scores);
        }
    }

    private List<Map<String, Object>> loadProcessDefinitions(Connection conn) throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        String sql = """
            SELECT DISTINCT
                RES.KEY_          AS proc_key,
                RES.NAME_         AS proc_name,
                MAX(RES.VERSION_) AS max_version,
                COUNT(DISTINCT PI.ID_) AS instance_count
            FROM ACT_RE_PROCDEF RES
            LEFT JOIN ACT_HI_PROCINST PI ON PI.PROC_DEF_ID_ LIKE CONCAT(RES.KEY_, '%')
            GROUP BY RES.KEY_, RES.NAME_
            ORDER BY RES.KEY_
            """;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                Map<String, Object> m = new HashMap<>();
                m.put("key",           rs.getString("proc_key"));
                m.put("name",          rs.getString("proc_name"));
                m.put("maxVersion",    rs.getInt("max_version"));
                m.put("instanceCount", rs.getLong("instance_count"));
                list.add(m);
            }
        }
        return list;
    }

    private ProcessScore analyzeProcess(Connection conn, Map<String, Object> proc) throws SQLException {
        String key = (String) proc.get("key");
        ProcessScore score = new ProcessScore();
        score.key          = key;
        score.name         = (String) proc.get("name");
        score.version      = (int) proc.get("maxVersion");
        score.instanceCount = (long) proc.get("instanceCount");

        // ── Critères de scoring ────────────────────────────────

        // 1. Variables Java sérialisées (dangereux)
        score.javaSerializedVars = countJavaSerializedVars(conn, key);
        if (score.javaSerializedVars > 0) score.score += 30;

        // 2. User Tasks avec form key
        score.userTaskCount = countUserTasks(conn, key);
        score.score += Math.min(score.userTaskCount * 5, 20);

        // 3. External Tasks
        score.externalTaskCount = countExternalTasks(conn, key);
        score.score += Math.min(score.externalTaskCount * 8, 24);

        // 4. Scripts JSR-223
        score.scriptCount = countScripts(conn, key);
        score.score += Math.min(score.scriptCount * 10, 20);

        // 5. Timer events
        score.timerCount = countTimers(conn, key);
        score.score += Math.min(score.timerCount * 3, 9);

        // 6. Error events
        score.errorCount = countErrors(conn, key);
        score.score += Math.min(score.errorCount * 2, 8);

        // 7. Volume d'instances (risque de migration)
        if (score.instanceCount > 10000) score.score += 15;
        else if (score.instanceCount > 1000) score.score += 8;
        else if (score.instanceCount > 100)  score.score += 3;

        // Plafonner à 100
        score.score = Math.min(score.score, 100);

        // Recommandation
        if (score.score <= 20)      score.recommendation = "PILOT";
        else if (score.score <= 40) score.recommendation = "MEDIUM";
        else if (score.score <= 70) score.recommendation = "COMPLEX";
        else                        score.recommendation = "BLOCKER";

        return score;
    }

    private long countJavaSerializedVars(Connection conn, String key) throws SQLException {
        String sql = "SELECT COUNT(*) FROM ACT_HI_VARINST WHERE PROC_DEF_ID_ LIKE ? AND TYPE_ = 'serializable'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key + "%");
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    private int countUserTasks(Connection conn, String key) throws SQLException {
        String sql = "SELECT COUNT(*) FROM ACT_HI_TASKINST WHERE PROC_DEF_ID_ LIKE ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key + "%");
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private int countExternalTasks(Connection conn, String key) throws SQLException {
        String sql = "SELECT COUNT(DISTINCT TOPIC_NAME_) FROM ACT_RU_EXT_TASK WHERE PROC_DEF_ID_ LIKE ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key + "%");
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private int countScripts(Connection conn, String key) throws SQLException {
        // Chercher dans les définitions BPMN les scripts JSR-223
        String sql = "SELECT TEXT_FULL_ FROM ACT_GE_BYTEARRAY BA " +
                     "JOIN ACT_RE_PROCDEF PD ON PD.DEPLOYMENT_ID_ = BA.DEPLOYMENT_ID_ " +
                     "WHERE PD.KEY_ = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                String bpmn = new String(rs.getBytes(1));
                int count = 0;
                int idx = 0;
                while ((idx = bpmn.indexOf("scriptFormat", idx)) != -1) { count++; idx++; }
                return count;
            }
        }
        return 0;
    }

    private int countTimers(Connection conn, String key) throws SQLException {
        String sql = "SELECT COUNT(*) FROM ACT_RU_TIMER_JOB WHERE PROC_DEF_ID_ LIKE ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key + "%");
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private int countErrors(Connection conn, String key) throws SQLException {
        String sql = "SELECT COUNT(*) FROM ACT_HI_DETAIL WHERE PROC_DEF_ID_ LIKE ? AND TYPE_ = 'MessageError'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key + "%");
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void generateReport(List<ProcessScore> scores) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("# Rapport d'inventaire — Processus Camunda 7\n\n");
        sb.append("Généré le : ").append(new java.util.Date()).append("\n\n");
        sb.append("## Heatmap de complexité\n\n");
        sb.append("| Processus | Score | Instances | Ext.Tasks | UserTasks | Scripts | Timers | Variables Java | Recommandation |\n");
        sb.append("|-----------|-------|-----------|-----------|-----------|---------|--------|----------------|----------------|\n");

        for (ProcessScore s : scores) {
            String emoji = switch (s.recommendation) {
                case "PILOT"   -> "🟢";
                case "MEDIUM"  -> "🟡";
                case "COMPLEX" -> "🟠";
                case "BLOCKER" -> "🔴";
                default        -> "⚪";
            };
            sb.append("| ").append(s.key)
              .append(" | ").append(s.score)
              .append(" | ").append(s.instanceCount)
              .append(" | ").append(s.externalTaskCount)
              .append(" | ").append(s.userTaskCount)
              .append(" | ").append(s.scriptCount)
              .append(" | ").append(s.timerCount)
              .append(" | ").append(s.javaSerializedVars)
              .append(" | ").append(emoji).append(" ").append(s.recommendation)
              .append(" |\n");
        }

        sb.append("\n## Résumé\n\n");
        long pilot   = scores.stream().filter(s -> "PILOT".equals(s.recommendation)).count();
        long medium  = scores.stream().filter(s -> "MEDIUM".equals(s.recommendation)).count();
        long complex = scores.stream().filter(s -> "COMPLEX".equals(s.recommendation)).count();
        long blocker = scores.stream().filter(s -> "BLOCKER".equals(s.recommendation)).count();
        sb.append("- 🟢 PILOT (score ≤20)   : ").append(pilot).append(" processus\n");
        sb.append("- 🟡 MEDIUM (21-40)      : ").append(medium).append(" processus\n");
        sb.append("- 🟠 COMPLEX (41-70)     : ").append(complex).append(" processus\n");
        sb.append("- 🔴 BLOCKER (>70)       : ").append(blocker).append(" processus\n\n");
        sb.append("## Recommandation de plan de migration\n\n");
        sb.append("1. **Phase Pilote** : migrer les processus PILOT en premier\n");
        sb.append("2. **Phase 2** : traiter les MEDIUM après validation du pilote\n");
        sb.append("3. **Phase 3** : COMPLEX nécessitent une refonte partielle\n");
        sb.append("4. **Blockers** : étudier au cas par cas — refonte ou remplacement fonctionnel\n");

        if (outputPath != null && !outputPath.isEmpty()) {
            java.nio.file.Files.writeString(java.nio.file.Path.of(outputPath), sb.toString());
            System.out.println("\nRapport écrit : " + outputPath);
        } else {
            System.out.println(sb.toString());
        }
    }

    static class ProcessScore {
        String key, name, recommendation;
        int version, score, userTaskCount, externalTaskCount, scriptCount, timerCount, errorCount;
        long instanceCount, javaSerializedVars;
    }

    public static void main(String[] args) throws Exception {
        String db     = "jdbc:postgresql://localhost:5432/camunda7";
        String user   = "camunda";
        String pass   = "camunda123";
        String output = "inventory-report.md";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--db"     -> db     = args[++i];
                case "--user"   -> user   = args[++i];
                case "--pass"   -> pass   = args[++i];
                case "--output" -> output = args[++i];
            }
        }
        new ProcessInventoryTool(db, user, pass, output).analyze();
    }
}
