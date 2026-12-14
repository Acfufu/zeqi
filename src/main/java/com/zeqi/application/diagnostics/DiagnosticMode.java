package com.zeqi.application.diagnostics;

/** 只有明确的 Beta 构建默认启用详细采样。版本缺失或格式未知时按正式版处理。 */
public enum DiagnosticMode {
    OFF, BASIC, DETAILED;

    public static DiagnosticMode defaultForVersion(String version) {
        return version != null && version.matches("\\d+\\.\\d+\\.\\d+-beta(?:\\.\\d+)?(?:\\+[\\w.-]+)?")
                ? DETAILED : BASIC;
    }
}
