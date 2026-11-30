import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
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
    private static final List<String> SQLITE_SIDECARS = List.of("-wal", "-shm", "-journal");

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
        checkTarget(source, target);
        Files.createDirectories(target.getParent());
        target = target.getParent().toRealPath().resolve(target.getFileName());
        Path snapshot = Files.createTempFile(target.getParent(), ".zeqi-template-", ".db");
        try {
            snapshotSource(source, snapshot);
            int clearedTables = sanitize(snapshot);
            checkTarget(source, target);
            checkPlainPath(snapshot);
            Files.move(snapshot, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            System.out.printf("✓ 已生成脱敏纯净模板库: %s（保留 %d 张字典表，清空 %d 张个人数据表，大小 %.1f KB）%n",
                    target, PRESERVED_DICTIONARY_TABLES.size(), clearedTables, Files.size(target) / 1024.0);
        } finally {
            deleteSnapshotFile(snapshot);
            for (String suffix : SQLITE_SIDECARS) {
                deleteSnapshotFile(Path.of(snapshot + suffix));
            }
        }
    }

    private static void checkTarget(Path source, Path target) throws IOException {
        checkPlainPath(target);
        if (Files.exists(target) && (!Files.isRegularFile(target) || Files.isSameFile(source, target))) {
            throw new IOException("模板输出必须是与源数据库不同的普通文件: " + target);
        }
        for (String suffix : SQLITE_SIDECARS) {
            if (Files.exists(Path.of(target + suffix), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("模板输出存在 SQLite 日志，请使用空闲的输出路径: " + target);
            }
        }
    }

    private static void checkPlainPath(Path path) throws IOException {
        for (Path entry = path; entry != null; entry = entry.getParent()) {
            try {
                BasicFileAttributes attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    throw new IOException("模板输出路径包含重解析点或特殊文件: " + entry);
                }
            } catch (NoSuchFileException ignored) {
                // 新文件或目录尚不存在，仍需检查其父路径。
            }
        }
    }

    private static void deleteSnapshotFile(Path path) throws IOException {
        checkPlainPath(path);
        Files.deleteIfExists(path);
    }

    private static void snapshotSource(Path source, Path snapshot) throws Exception {
        String sourceUrl = "jdbc:sqlite:" + source.toUri().toASCIIString() + "?mode=ro";
        String snapshotPath = snapshot.toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(sourceUrl);
             var stmt = conn.prepareStatement("VACUUM INTO ?")) {
            stmt.setString(1, snapshotPath);
            stmt.execute();
        }
    }

    private static int sanitize(Path snapshot) throws Exception {
        String url = "jdbc:sqlite:" + snapshot.toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url);
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("PRAGMA journal_mode = DELETE")) {
                if (!rs.next() || !"delete".equalsIgnoreCase(rs.getString(1))) {
                    throw new IllegalStateException("模板库未能切换到 DELETE 日志模式");
                }
            }

            List<String> tables = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT GLOB 'sqlite_*' ORDER BY name")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }

            int clearedTables = 0;
            for (String table : tables) {
                if (PRESERVED_DICTIONARY_TABLES.contains(table)) {
                    continue;
                }
                stmt.executeUpdate("DELETE FROM " + quoteIdentifier(table));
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
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + quoteIdentifier(table))) {
                    if (!rs.next() || rs.getLong(1) != 0) {
                        throw new IllegalStateException("脱敏断言失败，表仍存在数据: " + table);
                    }
                }
            }

            stmt.execute("VACUUM");
            return clearedTables;
        }
    }

    private static String quoteIdentifier(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
