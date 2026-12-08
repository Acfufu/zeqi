package com.zeqi.application.scoring.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M5：0-Key 驻外/出国求职防坑红线检测引擎。
 * 扫描岗位标题、JD 与公司描述，识别高风险出海招聘陷阱并给出克制、可核实的提醒。
 */
public final class OverseasRiskTagDetector {

    private OverseasRiskTagDetector() {}

    public static final String TAG_FEE_OR_DEPOSIT = "FEE_OR_DEPOSIT";
    public static final String TAG_PASSPORT_HOLD = "PASSPORT_HOLD";
    public static final String TAG_HIGH_PAY_NO_BARRIER = "HIGH_PAY_NO_BARRIER";
    public static final String TAG_VERIFY_COMPLIANCE = "VERIFY_COMPLIANCE";

    public record OverseasRiskTag(String code, String label, String severity, String tip) {}

    private static final Pattern FEE_DEPOSIT_PATTERN = Pattern.compile(
            "办签.{0,8}费|签证费.{0,6}自理|自费办签|交押金|缴纳押金|押金\\d+|保证金|培训费|中介费|服务费.{0,6}元|先交.{0,8}费|费用自理"
    );
    private static final Pattern PASSPORT_HOLD_PATTERN = Pattern.compile(
            "扣押.{0,6}(?:护照|证件|身份证)|统一保管护照|上交护照|代管护照|暂扣护照|护照.{0,6}(?:由公司保管|集中管理)"
    );
    private static final Pattern HIGH_PAY_NO_BARRIER_PATTERN = Pattern.compile(
            "(?:高薪|月入[3-9]万|月薪[3-9]万|年薪百万).{0,16}(?:无门槛|不限学历|不限经验|零基础|小白可做)"
                    + "|(?:不限经验|零基础|无门槛).{0,16}(?:月入[3-9]万|月薪[3-9]万|高薪出国)"
                    + "|电诈|杀猪盘|菠菜|盘口|灰产"
    );
    private static final Pattern RISK_NEGATION_PREFIX = Pattern.compile(
            "(?:绝不|不(?:会|得|需要|需|用)?|从不|没有|无(?:需|须)?|免|零|严禁|禁止|拒绝|承担|报销)"
                    + "(?:由公司|公司|任何|个人|员工|应聘者|垫付|收取|收|支付|交纳|缴纳|缴|交|向|需){0,4}\\s*$");
    private static final Pattern EMPLOYER_PAYS_SUFFIX = Pattern.compile("^\\s*(?:全额)?(?:由公司|公司)(?:全额)?(?:承担|支付|报销)");
    private static final Pattern CLAUSE_SEPARATOR = Pattern.compile("[，,。；;！？!?、\\n]");

    private static final Pattern COMPLIANCE_MENTION_PATTERN = Pattern.compile(
            "正规工签|工作签证|境外保险|意外险|商业保险|五险一金|国内社保|劳动合同"
    );

    public static List<OverseasRiskTag> detect(
            String jobName,
            String companyName,
            String jobDescription,
            String welfareText,
            boolean isOverseasJob
    ) {
        String combined = joinNonBlank(jobName, companyName, jobDescription, welfareText);
        List<OverseasRiskTag> out = new ArrayList<>();
        if (combined.isEmpty()) {
            if (isOverseasJob) {
                out.add(complianceReminder());
            }
            return out;
        }
        if (hasAssertedRisk(FEE_DEPOSIT_PATTERN, combined)) {
            out.add(new OverseasRiskTag(
                    TAG_FEE_OR_DEPOSIT,
                    "警惕收费办签/押金",
                    "HIGH",
                    "正规外派企业一般承担工作签证与合规手续费用，凡要求个人预交办签费、押金、中介费或保证金务必高度警惕。"
            ));
        }
        if (hasAssertedRisk(PASSPORT_HOLD_PATTERN, combined)) {
            out.add(new OverseasRiskTag(
                    TAG_PASSPORT_HOLD,
                    "警惕扣押证件/护照",
                    "HIGH",
                    "任何用人单位不得以任何理由扣押个人护照或身份证件，遇到此类要求建议直接放弃。"
            ));
        }
        if (HIGH_PAY_NO_BARRIER_PATTERN.matcher(combined).find()) {
            out.add(new OverseasRiskTag(
                    TAG_HIGH_PAY_NO_BARRIER,
                    "警惕无明确主体高薪无门槛",
                    "HIGH",
                    "对明显脱离市场常理的“高薪+零门槛/不限经验+包机票”描述务必核查国内签约主体工商资质与真实项目背景。"
            ));
        }
        if (isOverseasJob && !COMPLIANCE_MENTION_PATTERN.matcher(combined).find()) {
            out.add(complianceReminder());
        }
        return out;
    }

    private static boolean hasAssertedRisk(Pattern pattern, String text) {
        for (String clause : CLAUSE_SEPARATOR.split(text)) {
            Matcher matches = pattern.matcher(clause);
            while (matches.find()) {
                String prefix = clause.substring(Math.max(0, matches.start() - 8), matches.start());
                if (RISK_NEGATION_PREFIX.matcher(prefix).find()) continue;
                if (pattern == FEE_DEPOSIT_PATTERN && EMPLOYER_PAYS_SUFFIX.matcher(clause.substring(matches.end())).find()) continue;
                return true;
            }
        }
        return false;
    }

    public static List<String> extractLabels(List<OverseasRiskTag> tags) {
        if (tags == null || tags.isEmpty()) return List.of();
        return tags.stream().map(OverseasRiskTag::label).toList();
    }

    private static OverseasRiskTag complianceReminder() {
        return new OverseasRiskTag(
                TAG_VERIFY_COMPLIANCE,
                "需核实境外用工合规与保险",
                "WARN",
                "出境工作前请确认正规工作签证类型（切勿持旅游签务工）、国内/境外签约主体、境外医疗意外险及回国休假机制。"
        );
    }

    private static String joinNonBlank(String... parts) {
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (String p : parts) {
                if (p != null && !p.isBlank()) {
                    if (!sb.isEmpty()) sb.append('\n');
                    sb.append(p.trim());
                }
            }
        }
        return sb.toString();
    }
}
