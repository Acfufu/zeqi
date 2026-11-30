package com.zeqi.application.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

final class UpdatePaths {

    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private UpdatePaths() {}

    static Path inside(Path root, Path path) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        Path absolute = path.toAbsolutePath().normalize();
        if (!absolute.startsWith(base) || absolute.equals(base)) {
            throw new IOException("更新路径越出允许目录: " + absolute);
        }
        return checked(absolute);
    }

    static Path checked(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        // 先查父级，防止访问重解析点指向的目录。
        if (absolute.getParent() != null) {
            checked(absolute.getParent());
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(absolute, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || (attrs.isOther() && !isNonRedirectingWindowsReparsePoint(absolute))) {
                throw new IOException("拒绝更新路径中的重解析点: " + absolute);
            }
        } catch (NoSuchFileException ignored) {
            // 新建路径允许尚不存在。
        }
        return absolute;
    }

    /**
     * Windows 11 的 OneDrive 云同步目录（IO_REPARSE_TAG_CLOUD*）与 WOF 压缩文件在 JDK 中表现为 isOther()=true，
     * 但它们不会重定向路径；而 NTFS 目录联接点（mklink /J）、卷挂载点或悬空联接点会解析到不同真实路径或抛异常。
     * 仅当真实规范路径与父目录规范路径拼接结果完全一致时放行，其余一律拒绝。
     */
    static boolean isNonRedirectingWindowsReparsePoint(Path absolute) {
        if (!IS_WINDOWS) {
            return false;
        }
        try {
            Path real = absolute.toRealPath();
            Path parent = absolute.getParent();
            Path expected = parent != null ? parent.toRealPath().resolve(absolute.getFileName()) : absolute;
            return real.toString().equalsIgnoreCase(expected.toString());
        } catch (IOException e) {
            return false;
        }
    }
}
