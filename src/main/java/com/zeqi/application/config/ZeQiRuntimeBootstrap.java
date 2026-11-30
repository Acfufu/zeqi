package com.zeqi.application.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

/**
 * Spring 容器启动前的轻量运行时引导器。
 * <p>
 * 当外部传入 {@code ZEQI_DATA_DIR}（桌面壳或 NAS Docker 挂载卷）且未单独覆盖数据库/日志路径时，
 * 自动把 {@code ZEQI_DB_URL} 与 {@code ZEQI_LOG_FILE} 收口到 {@code <ZEQI_DATA_DIR>/db} 和 {@code <ZEQI_DATA_DIR>/logs}，
 * 并提前建好父目录，避免 SQLite 首次打开因目录不存在报错。
 */
public final class ZeQiRuntimeBootstrap {

    private static final String SQLITE_OPTIONS = "?busy_timeout=5000&journal_mode=WAL";

    private ZeQiRuntimeBootstrap() {
    }

    public static void applyDefaults(String[] args) {
        applyDefaults(args, System.getenv(), System.getProperties());
    }

    static void applyDefaults(String[] args, Map<String, String> env, java.util.Properties systemProps) {
        String rawDataDir = firstNonBlank(
                extractArgValue(args, "--zeqi.data-dir="),
                systemProps.getProperty("zeqi.data-dir"),
                systemProps.getProperty("ZEQI_DATA_DIR"),
                env.get("ZEQI_DATA_DIR")
        );
        if (rawDataDir == null) {
            return;
        }

        Path dataRoot = Paths.get(rawDataDir.trim()).toAbsolutePath().normalize();
        Path dbDir = dataRoot.resolve("db");
        Path logDir = dataRoot.resolve("logs");
        try {
            Files.createDirectories(dbDir);
            Files.createDirectories(logDir);
        } catch (IOException ignored) {
            // 后续由 Spring 启动期日志暴露具体权限错误
        }

        // 若目标数据目录下尚无数据库文件，自动从便携包内置的纯净模板库初始化（避免朋友首次启动手动拷贝 DB）
        Path targetDb = dbDir.resolve("zeqi.db").toAbsolutePath().normalize();
        seedDatabaseFromTemplateIfMissing(targetDb, env, systemProps);

        boolean dbOverridden = hasAnyNonBlank(
                extractArgValue(args, "--spring.datasource.url="),
                extractArgValue(args, "--ZEQI_DB_URL="),
                systemProps.getProperty("spring.datasource.url"),
                systemProps.getProperty("ZEQI_DB_URL"),
                env.get("ZEQI_DB_URL")
        );
        if (!dbOverridden) {
            String dbPath = targetDb.toString().replace('\\', '/');
            systemProps.setProperty("ZEQI_DB_URL", "jdbc:sqlite:" + dbPath + SQLITE_OPTIONS);
        }

        boolean logOverridden = hasAnyNonBlank(
                extractArgValue(args, "--logging.file.name="),
                extractArgValue(args, "--ZEQI_LOG_FILE="),
                systemProps.getProperty("logging.file.name"),
                systemProps.getProperty("ZEQI_LOG_FILE"),
                env.get("ZEQI_LOG_FILE")
        );
        if (!logOverridden) {
            String logPath = logDir.resolve("zeqi.log").toAbsolutePath().normalize()
                    .toString().replace('\\', '/');
            systemProps.setProperty("ZEQI_LOG_FILE", logPath);
        }
    }

    private static String extractArgValue(String[] args, String prefix) {
        if (args == null) {
            return null;
        }
        for (String arg : args) {
            if (arg != null && arg.startsWith(prefix)) {
                String value = arg.substring(prefix.length()).trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return null;
    }

    private static boolean hasAnyNonBlank(String... values) {
        return firstNonBlank(values) != null;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    static boolean seedDatabaseFromTemplateIfMissing(
            Path targetDb,
            Map<String, String> env,
            java.util.Properties systemProps
    ) {
        try {
            if (Files.isRegularFile(targetDb) && Files.size(targetDb) > 0) {
                return false;
            }
            java.util.List<Path> candidates = new java.util.ArrayList<>();
            String explicit = firstNonBlank(
                    systemProps.getProperty("zeqi.db-template"),
                    systemProps.getProperty("ZEQI_DB_TEMPLATE"),
                    env.get("ZEQI_DB_TEMPLATE")
            );
            if (explicit != null) {
                candidates.add(Paths.get(explicit).toAbsolutePath().normalize());
            }
            Path workDir = Paths.get(systemProps.getProperty("user.dir", ".")).toAbsolutePath().normalize();
            candidates.add(workDir.resolve("app").resolve("template").resolve("zeqi.db"));
            candidates.add(workDir.resolve("template").resolve("zeqi.db"));
            if (workDir.getParent() != null) {
                candidates.add(workDir.getParent().resolve("app").resolve("template").resolve("zeqi.db"));
            }
            for (Path candidate : candidates) {
                if (Files.isRegularFile(candidate) && Files.size(candidate) > 0) {
                    Files.createDirectories(targetDb.getParent());
                    Files.copy(candidate, targetDb, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    return true;
                }
            }
        } catch (IOException ignored) {
        }
        return false;
    }
}
