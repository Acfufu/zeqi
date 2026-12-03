package com.zeqi.application.scoring.platform;

import java.util.ArrayList;
import java.util.List;

/** 猎聘接口岗位 ID 与 PC 详情页中的两位类型前缀。 */
public final class LiepinJobKey {
    private LiepinJobKey() {}

    public static boolean matches(String first, String second) {
        if (first == null || second == null) return false;
        String a = first.trim();
        String b = second.trim();
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        if (!a.matches("[1-9]\\d{0,17}") || !b.matches("[1-9]\\d{0,17}")) return false;
        return (a.length() == b.length() + 2 && a.endsWith(b))
                || (b.length() == a.length() + 2 && b.endsWith(a));
    }

    /** 用主键索引查询可能的别名，只有候选唯一时才匹配。 */
    public static List<Long> aliasesOf(long jobId) {
        String key = Long.toString(jobId);
        List<Long> aliases = new ArrayList<>();
        if (key.length() > 2 && key.charAt(2) != '0') {
            aliases.add(Long.valueOf(key.substring(2)));
        }
        if (key.length() <= 16) {
            for (int prefix = 10; prefix < 100; prefix++) {
                aliases.add(Long.valueOf(prefix + key));
            }
        }
        return aliases;
    }
}
