import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** 在验签和哈希校验之后检查实际发布产物。只读压缩包，不解压或执行包内代码。 */
class CheckReleaseDiagnostics {
    public static void main(String[] args) throws IOException {
        if (args.length != 3) throw new IllegalArgumentException("需要版本号、便携包、热更新包");
        checkPackage(Path.of(args[1]), args[0], "ZeQi-Portable-Full/");
        checkPackage(Path.of(args[2]), args[0], "");
        System.out.println("DIAGNOSTICS_CHECK_OK " + args[0]);
    }

    private static void checkPackage(Path path, String version, String prefix) throws IOException {
        String allowedTemplate = prefix + "app/template/zeqi.db";
        try (ZipFile zip = new ZipFile(path.toFile())) {
            ZipEntry app = null;
            for (var entries = zip.entries(); entries.hasMoreElements();) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                checkName(name, allowedTemplate);
                if (name.equals(prefix + "app/zeqi.jar")) {
                    if (app != null) throw new IOException("应用 JAR 重复");
                    app = entry;
                }
            }
            if (app == null) throw new IOException("缺少应用 JAR " + path.getFileName());
            try (ZipInputStream jar = new ZipInputStream(zip.getInputStream(app))) {
                boolean hasPolicy = false;
                boolean hasBuild = false;
                for (ZipEntry entry; (entry = jar.getNextEntry()) != null;) {
                    String name = entry.getName().replace('\\', '/');
                    checkName(name, null);
                    if (name.equals("BOOT-INF/classes/com/zeqi/application/diagnostics/DiagnosticMode.class")) {
                        hasPolicy = true;
                    }
                    if (name.equals("META-INF/build-info.properties") ||
                            name.equals("BOOT-INF/classes/META-INF/build-info.properties")) {
                        var build = new Properties();
                        build.load(jar);
                        if (hasBuild || !version.equals(build.getProperty("build.version"))) {
                            throw new IOException("诊断模式依赖的构建版本重复或与发布版本不一致");
                        }
                        hasBuild = true;
                    }
                }
                if (!hasBuild || !hasPolicy) throw new IOException("应用缺少构建版本或诊断分级逻辑");
            }
        }
    }

    static void checkName(String name, String allowedTemplatePath) throws IOException {
        String normalized = name.replace('\\', '/');
        String lower = "/" + normalized.toLowerCase(Locale.ROOT);
        boolean isAllowedTemplate = allowedTemplatePath != null
                && normalized.equalsIgnoreCase(allowedTemplatePath);
        boolean isDatabaseArtifact = lower.matches(".*\\.(?:db|db-wal|db-shm|db-journal|sqlite|sqlite3)$");
        if (lower.matches(".*/(?:tests?|fixtures?|test-data|testdata|qa|__tests__)/.*")
                || lower.matches(".*/(?:delivery-history\\.json|zeqi-diagnostics-.*\\.zip|zeqipatch\\.ps1|\\.env(?:\\.[^/]+)?|.*\\.log)$")
                || lower.endsWith("/diagnostics/mode.txt")
                || (isDatabaseArtifact && !isAllowedTemplate)
                || lower.matches(".*/[^/]*(?:tests?|testcase)(?:\\$[^/]*)?\\.class$")
                || lower.matches(".*/[^/]+\\.(?:test|spec)\\.[jt]sx?$")) {
            throw new IOException("发布包混入测试或本机诊断文件 " + name);
        }
    }
}
