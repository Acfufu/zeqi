import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 从现有开发数据库生成 100% 脱敏的纯净模板库（供便携分发包首次启动自动初始化使用）。
 * 仅保留全部表结构、索引和 4 张静态下拉字典表（boss_option / liepin_option / job51_option / zhilian_option），
 * 强制清空其余所有个人数据表并执行 VACUUM 与零行断言，杜绝泄露简历、API Key、Cookie 或投递记录。
 */
public class BuildCleanTemplateDb {

    private static final Set<String> PRESERVED_DICTIONARY_TABLES = Set.of(
            "boss_option",
            "liepin_option",
            "job51_option",
            "zhilian_option"
    );

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: BuildCleanTemplateDb <sourceDb> <targetTemplateDb>");
            System.exit(1);
        }
        Path source = Path.of(args[0]).toAbsolutePath().normalize();
        Path target = Path.of(args[1]).toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("源数据库不存在: " + source);
        }
        Files.createDirectories(target.getParent());
        Files.deleteIfExists(target);
        Files.deleteIfExists(Path.of(target + "-wal"));
        Files.deleteIfExists(Path.of(target + "-shm"));
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);

        String url = "jdbc:sqlite:" + target.toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url);
             Statement stmt = conn.createStatement()) {
            // 先切换回 DELETE 日志模式，避免模板库附带 -wal / -shm 伴生文件
            stmt.execute("PRAGMA journal_mode = DELETE");

            List<String> tables = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }

            int clearedTables = 0;
            for (String table : tables) {
                if (PRESERVED_DICTIONARY_TABLES.contains(table)) {
                    continue;
                }
                stmt.executeUpdate("DELETE FROM \"" + table + "\"");
                clearedTables++;
            }

            // 重置被清空表的自增序列
            boolean hasSeq = false;
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence'")) {
                hasSeq = rs.next();
            }
            if (hasSeq) {
                for (String table : tables) {
                    if (!PRESERVED_DICTIONARY_TABLES.contains(table)) {
                        stmt.executeUpdate("DELETE FROM sqlite_sequence WHERE name = '" + table.replace("'", "''") + "'");
                    }
                }
            }

            // 严格断言：每张非字典表均必须为 0 行
            for (String table : tables) {
                if (PRESERVED_DICTIONARY_TABLES.contains(table)) {
                    continue;
                }
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
                    if (rs.next() && rs.getInt(1) != 0) {
                        throw new IllegalStateException("脱敏断言失败，表仍存在数据: " + table);
                    }
                }
            }

            stmt.execute("VACUUM");
            System.out.printf("✓ 已生成脱敏纯净模板库: %s（保留 %d 张字典表，清空 %d 张个人数据表，大小 %.1f KB）%n",
                    target, PRESERVED_DICTIONARY_TABLES.size(), clearedTables, Files.size(target) / 1024.0);
        }
        Files.deleteIfExists(Path.of(target + "-wal"));
        Files.deleteIfExists(Path.of(target + "-shm"));
    }
}
