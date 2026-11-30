package com.zeqi.application.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * M2-A：跨行业岗位技能与能力要求统一词库（Single Source of Truth）。
 * <p>
 * 同时服务于：
 * 1. {@link MarketInsightService} 的 JD 高频技能需求与薪资溢价统计（支持按行业大类分组与个人技能缺口对比）；
 * 2. {@link PreferenceProfileService} 与 {@link ResumeParserService} 的 0-Key 本地简历技能提取。
 * <p>
 * 词条匹配严格复用 {@link PreScreenScoringService#matchesTerm(String, String)} 词边界规则，
 * 避免 "AI" 误命中 "email/detail"、"Go" 误命中 "good"、"PS" 误命中 "https" 等跨语言误匹配。
 */
public final class CrossIndustrySkillCatalog {

    private CrossIndustrySkillCatalog() {}

    public static final String CAT_TECH_AI = "TECH_AI";
    public static final String CAT_PRODUCT_OPS = "PRODUCT_OPS";
    public static final String CAT_DESIGN_MEDIA = "DESIGN_MEDIA";
    public static final String CAT_MARKETING_SALES = "MARKETING_SALES";
    public static final String CAT_FINANCE_LEGAL = "FINANCE_LEGAL";
    public static final String CAT_HR_ADMIN = "HR_ADMIN";
    public static final String CAT_ENGINEERING_SUPPLY = "ENGINEERING_SUPPLY";
    public static final String CAT_GENERAL = "GENERAL";
    public static final String CAT_USER_CUSTOM = "USER_CUSTOM";

    public static final Map<String, String> CATEGORY_LABELS;

    static {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(CAT_GENERAL, "通用职场");
        labels.put(CAT_PRODUCT_OPS, "产品 / 运营 / 电商");
        labels.put(CAT_DESIGN_MEDIA, "设计 / 视觉 / 传媒");
        labels.put(CAT_MARKETING_SALES, "市场 / 品牌 / 商务");
        labels.put(CAT_FINANCE_LEGAL, "财务 / 金融 / 法务");
        labels.put(CAT_HR_ADMIN, "人力 / 行政");
        labels.put(CAT_ENGINEERING_SUPPLY, "制造 / 供应链 / 硬件");
        labels.put(CAT_TECH_AI, "技术研发 / AI");
        labels.put(CAT_USER_CUSTOM, "个人自填技能");
        CATEGORY_LABELS = Map.copyOf(labels);
    }

    public record SkillDefinition(
            String canonical,
            String category,
            List<String> aliases
    ) {
        public String categoryLabel() {
            return CATEGORY_LABELS.getOrDefault(category, "综合能力");
        }
    }

    private static SkillDefinition def(String canonical, String category, String... aliases) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String a : aliases) {
            if (a != null && !a.isBlank()) {
                normalized.add(a.trim().toLowerCase(Locale.ROOT));
            }
        }
        if (normalized.isEmpty() && canonical != null && !canonical.isBlank()) {
            normalized.add(canonical.trim().toLowerCase(Locale.ROOT));
        }
        return new SkillDefinition(canonical, category, List.copyOf(normalized));
    }

    /**
     * 全行业标准技能与能力词条（保留技术研发全量兼容词条，同时深度覆盖非技术行业与通用职场能力）。
     */
    public static final List<SkillDefinition> ALL_SKILLS = List.of(
            // ==================== 1. 技术研发 / 数据 / AI ====================
            def("Java", CAT_TECH_AI, "java"),
            def("Spring Boot", CAT_TECH_AI, "spring boot", "springboot"),
            def("Spring Cloud", CAT_TECH_AI, "spring cloud", "springcloud"),
            def("Python", CAT_TECH_AI, "python"),
            def("Golang", CAT_TECH_AI, "golang", "go"),
            def("C++", CAT_TECH_AI, "c++"),
            def("C#", CAT_TECH_AI, "c#", ".net", "dotnet"),
            def("Rust", CAT_TECH_AI, "rust"),
            def("JavaScript", CAT_TECH_AI, "javascript"),
            def("TypeScript", CAT_TECH_AI, "typescript"),
            def("Node.js", CAT_TECH_AI, "node.js", "nodejs"),
            def("React", CAT_TECH_AI, "react"),
            def("Vue", CAT_TECH_AI, "vue", "vue3", "vue2"),
            def("Next.js", CAT_TECH_AI, "next.js", "nextjs"),
            def("Flutter", CAT_TECH_AI, "flutter"),
            def("uni-app/小程序", CAT_TECH_AI, "uni-app", "uniapp", "微信小程序", "小程序"),
            def("Android/Kotlin", CAT_TECH_AI, "android", "kotlin"),
            def("iOS/Swift", CAT_TECH_AI, "ios", "swift", "objective-c"),
            def("PHP", CAT_TECH_AI, "php"),
            def("MySQL", CAT_TECH_AI, "mysql"),
            def("PostgreSQL", CAT_TECH_AI, "postgresql", "postgres"),
            def("Oracle", CAT_TECH_AI, "oracle"),
            def("MongoDB", CAT_TECH_AI, "mongodb"),
            def("Redis", CAT_TECH_AI, "redis"),
            def("Elasticsearch", CAT_TECH_AI, "elasticsearch"),
            def("Kafka", CAT_TECH_AI, "kafka"),
            def("RabbitMQ", CAT_TECH_AI, "rabbitmq"),
            def("RocketMQ", CAT_TECH_AI, "rocketmq"),
            def("Docker", CAT_TECH_AI, "docker"),
            def("Kubernetes", CAT_TECH_AI, "kubernetes", "k8s"),
            def("Linux", CAT_TECH_AI, "linux"),
            def("Nginx", CAT_TECH_AI, "nginx"),
            def("CI/CD", CAT_TECH_AI, "ci/cd", "jenkins", "gitlab ci", "devops"),
            def("微服务", CAT_TECH_AI, "微服务"),
            def("分布式", CAT_TECH_AI, "分布式"),
            def("高并发", CAT_TECH_AI, "高并发"),
            def("Netty", CAT_TECH_AI, "netty"),
            def("WebSocket", CAT_TECH_AI, "websocket"),
            def("自动化测试", CAT_TECH_AI, "自动化测试", "性能测试", "selenium", "playwright", "jmeter", "pytest"),
            def("网络安全", CAT_TECH_AI, "网络安全", "渗透测试", "信息安全", "等保", "安全审计"),
            def("大模型/LLM", CAT_TECH_AI, "大模型", "llm", "大语言模型", "aigc"),
            def("Agent/智能体", CAT_TECH_AI, "agent", "智能体", "multi-agent"),
            def("RAG", CAT_TECH_AI, "rag", "检索增强"),
            def("Prompt工程", CAT_TECH_AI, "prompt", "提示词"),
            def("LangChain", CAT_TECH_AI, "langchain", "langgraph"),
            def("Dify/Coze", CAT_TECH_AI, "dify", "coze", "扣子"),
            def("PyTorch", CAT_TECH_AI, "pytorch"),
            def("TensorFlow", CAT_TECH_AI, "tensorflow"),
            def("模型微调/SFT", CAT_TECH_AI, "微调", "lora", "sft", "fine-tuning", "vllm"),
            def("机器学习", CAT_TECH_AI, "机器学习"),
            def("深度学习", CAT_TECH_AI, "深度学习"),
            def("NLP", CAT_TECH_AI, "nlp", "自然语言处理"),
            def("CV/视觉", CAT_TECH_AI, "计算机视觉", "opencv", "yolo"),
            def("AI应用", CAT_TECH_AI, "ai", "人工智能"),
            def("FastAPI", CAT_TECH_AI, "fastapi"),
            def("Django", CAT_TECH_AI, "django"),
            def("SQL/数仓", CAT_TECH_AI, "sql", "hive", "数据仓库", "etl"),
            def("Spark/Flink", CAT_TECH_AI, "spark", "flink", "hadoop"),
            def("ClickHouse", CAT_TECH_AI, "clickhouse"),
            def("云原生/云平台", CAT_TECH_AI, "云原生", "aws", "阿里云", "腾讯云", "华为云"),

            // ==================== 2. 产品 / 运营 / 电商 ====================
            def("产品规划/PRD", CAT_PRODUCT_OPS, "产品规划", "prd", "需求分析", "原型设计", "axure", "产品设计", "产品迭代"),
            def("B端/SaaS产品", CAT_PRODUCT_OPS, "b端产品", "saas产品", "中台产品", "erp产品", "crm产品", "工作流设计"),
            def("AI产品/大模型应用", CAT_PRODUCT_OPS, "ai产品", "大模型产品", "aigc产品", "智能体产品", "prompt设计"),
            def("用户增长/留存", CAT_PRODUCT_OPS, "用户增长", "拉新", "留存", "促活", "裂变", "转化率", "转化漏斗", "a/b测试", "ab测试"),
            def("电商运营/投流", CAT_PRODUCT_OPS, "电商运营", "店铺运营", "千川", "巨量", "直通车", "万相台", "roi", "gmv", "淘宝", "天猫", "京东", "抖音电商", "拼多多", "小红书电商"),
            def("跨境电商/独立站", CAT_PRODUCT_OPS, "跨境电商", "亚马逊", "amazon", "tiktok shop", "shopify", "独立站", "temu", "shein", "shopee"),
            def("直播/短视频运营", CAT_PRODUCT_OPS, "直播运营", "直播带货", "短视频", "抖音", "小红书", "视频号", "内容运营", "达人合作", "达人投放"),
            def("私域/社群运营", CAT_PRODUCT_OPS, "私域", "企微", "企业微信", "社群运营", "会员运营", "用户运营", "复购"),
            def("活动策划/执行", CAT_PRODUCT_OPS, "活动策划", "营销活动", "大促", "品牌活动", "节点营销", "落地执行"),
            def("商品企划/选品", CAT_PRODUCT_OPS, "选品", "商品企划", "货盘", "品类管理", "爆品打造", "定价策略"),
            def("客户成功/体验管理", CAT_PRODUCT_OPS, "客户成功", "续费", "客情维护", "客户满意度", "nps", "售后体系"),

            // ==================== 3. 设计 / 视觉 / 传媒 ====================
            def("UI/UX设计", CAT_DESIGN_MEDIA, "figma", "sketch", "ui设计", "ux", "交互设计", "视觉设计", "设计规范", "设计系统"),
            def("平面/品牌设计", CAT_DESIGN_MEDIA, "photoshop", "illustrator", "品牌视觉", "vi设计", "包装设计", "海报设计", "平面设计", "版式设计"),
            def("电商视觉/详情页", CAT_DESIGN_MEDIA, "详情页", "主图设计", "电商设计", "店铺装修", "视觉营销"),
            def("视频剪辑/后期", CAT_DESIGN_MEDIA, "剪映", "premiere", "after effects", "视频剪辑", "后期制作", "达芬奇", "动效设计"),
            def("三维/C4D/建模", CAT_DESIGN_MEDIA, "c4d", "blender", "3dmax", "maya", "三维设计", "渲染", "ue5"),
            def("AIGC视觉/绘图", CAT_DESIGN_MEDIA, "midjourney", "stable diffusion", "comfyui", "ai绘图", "aigc设计", "ai生图"),
            def("编导脚本/文案", CAT_DESIGN_MEDIA, "编导", "脚本撰写", "分镜", "文案策划", "内容创作", "爆款文案"),

            // ==================== 4. 市场 / 品牌 / 商务销售 ====================
            def("市场推广/投放", CAT_MARKETING_SALES, "市场推广", "信息流", "sem", "seo", "投放优化", "新媒体矩阵", "获客成本", "cac"),
            def("品牌公关/传播", CAT_MARKETING_SALES, "品牌策划", "品牌公关", "媒介投放", "pr", "舆情管理", "kol", "koc", "种草"),
            def("商务拓展/B端销售", CAT_MARKETING_SALES, "商务拓展", "大客户销售", "b端销售", "saas销售", "商务谈判", "大客户开发", "ka客户"),
            def("渠道拓展/招商", CAT_MARKETING_SALES, "渠道拓展", "渠道管理", "代理商", "经销商", "招商加盟", "生态合作"),
            def("解决方案/售前支持", CAT_MARKETING_SALES, "售前支持", "解决方案", "方案宣讲", "招投标", "标书撰写", "政企项目", "poc"),
            def("CRM/销售管理", CAT_MARKETING_SALES, "crm", "salesforce", "纷享销客", "销售漏斗", "业绩达成", "商机管理"),

            // ==================== 5. 财务 / 金融 / 法务风控 ====================
            def("财务核算/总账", CAT_FINANCE_LEGAL, "总账", "财务核算", "全盘账务", "成本核算", "往来核算", "应收应付", "账务处理"),
            def("财务分析/预算", CAT_FINANCE_LEGAL, "财务分析", "预算管理", "经营分析", "业财融合", "现金流管理", "资金管理", "降本增效"),
            def("税务筹划/合并报表", CAT_FINANCE_LEGAL, "税务筹划", "纳税申报", "合并报表", "出口退税", "高新审计", "财税合规"),
            def("审计/CPA/会计职称", CAT_FINANCE_LEGAL, "cpa", "注册会计师", "中级会计", "acca", "内审", "审计", "财务尽调"),
            def("ERP/SAP/金蝶用友", CAT_FINANCE_LEGAL, "sap", "用友", "金蝶", "erp", "财务软件", "nc系统"),
            def("金融风控/投研", CAT_FINANCE_LEGAL, "风控", "信用风险", "投研", "行业研究", "估值建模", "尽职调查", "cfa", "资产管理"),
            def("法务合规/合同审查", CAT_FINANCE_LEGAL, "法务合规", "合同审查", "法律职业资格", "知识产权", "争议解决", "合规管理", "诉讼仲裁"),

            // ==================== 6. 人力 / 行政 ====================
            def("HRBP/组织发展", CAT_HR_ADMIN, "hrbp", "组织发展", "人才盘点", "干部培养", "组织诊断", "人力规划"),
            def("招聘配置/雇主品牌", CAT_HR_ADMIN, "招聘配置", "猎头渠道", "校招", "社招", "人才寻访", "雇主品牌", "面试评估"),
            def("薪酬绩效", CAT_HR_ADMIN, "薪酬绩效", "薪酬体系", "绩效考核", "kpi", "okr", "股权激励", "薪资核算"),
            def("员工关系/劳动法", CAT_HR_ADMIN, "员工关系", "劳动法", "社保公积金", "入离职", "劳资纠纷", "劳动仲裁"),
            def("培训体系/企业文化", CAT_HR_ADMIN, "培训体系", "课程开发", "新人培训", "企业文化", "学习发展"),
            def("行政统筹/资产管理", CAT_HR_ADMIN, "行政统筹", "行政管理", "资产管理", "固定资产", "采购行政", "会务接待", "资质申报"),

            // ==================== 7. 制造 / 供应链 / 硬件工程 ====================
            def("供应链/采购管理", CAT_ENGINEERING_SUPPLY, "供应链", "采购管理", "供应商管理", "供应商开发", "srm", "询比价", "降本采购"),
            def("仓储物流/计划排产", CAT_ENGINEERING_SUPPLY, "仓储物流", "wms", "库存管理", "pmc", "生产计划", "排产", "交期管理", "进出口报关"),
            def("质量管理/ISO体系", CAT_ENGINEERING_SUPPLY, "质量管理", "iso9001", "iatf16949", "qc", "qa体系", "六西格玛", "8d报告", "品控"),
            def("精益生产/工艺工程", CAT_ENGINEERING_SUPPLY, "精益生产", "工业工程", "工艺优化", "产线改善", "mes", "sop工艺"),
            def("机械/CAD/结构设计", CAT_ENGINEERING_SUPPLY, "autocad", "solidworks", "proe", "catia", "ug", "结构设计", "机械设计", "制图"),
            def("嵌入式/硬件/自动化", CAT_ENGINEERING_SUPPLY, "嵌入式", "单片机", "stm32", "rtos", "fpga", "pcb", "plc", "电气自动化", "硬件设计"),

            // ==================== 8. 通用职场能力 ====================
            def("数据分析/BI", CAT_GENERAL, "数据分析", "tableau", "powerbi", "power bi", "数据复盘", "指标体系", "商业分析", "bi看板"),
            def("Excel/Office办公", CAT_GENERAL, "excel", "数据透视表", "vlookup", "vba", "ppt", "office", "wps", "演示汇报"),
            def("项目管理/跨部门协作", CAT_GENERAL, "项目管理", "pmp", "跨部门协作", "跨部门沟通", "项目推进", "里程碑管理", "敏捷管理", "scrum"),
            def("SOP/流程体系搭建", CAT_GENERAL, "sop", "流程搭建", "流程优化", "制度建设", "标准化管理", "体系搭建"),
            def("方案撰写/汇报表达", CAT_GENERAL, "方案撰写", "汇报能力", "逻辑清晰", "文档撰写", "商业计划书", "调研报告"),
            def("AI工具提效", CAT_GENERAL, "ai工具", "chatgpt", "deepseek", "ai提效", "ai办公", "自动化工作流"),
            def("英语/外语能力", CAT_GENERAL, "英语六级", "cet-6", "cet6", "英语四级", "雅思", "托福", "英语读写", "英语流利", "日语", "小语种")
    );

    public static String categoryLabel(String categoryCode) {
        return CATEGORY_LABELS.getOrDefault(categoryCode, "综合能力");
    }

    private static final Map<String, List<String>> ALIASES_BY_NAME = buildAliasesByName();

    private static Map<String, List<String>> buildAliasesByName() {
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        for (SkillDefinition skill : ALL_SKILLS) {
            aliases.put(skill.canonical().toLowerCase(Locale.ROOT), skill.aliases());
        }
        return Map.copyOf(aliases);
    }

    static boolean matchesProfileSkill(String textLower, String skill) {
        if (PreScreenScoringService.matchesTerm(textLower, skill)) return true;
        if (skill == null) return false;
        return ALIASES_BY_NAME.getOrDefault(skill.trim().toLowerCase(Locale.ROOT), List.of()).stream()
                .anyMatch(alias -> PreScreenScoringService.matchesTerm(textLower, alias));
    }

    /**
     * 从简历或个人简介正文按词边界提取跨行业技能（0-Key 本地兜底用）。
     */
    public static List<String> extractSkillsFromText(String text, int limit) {
        if (text == null || text.isBlank() || limit <= 0) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (SkillDefinition def : ALL_SKILLS) {
            for (String alias : def.aliases()) {
                if (PreScreenScoringService.matchesTerm(lower, alias)) {
                    found.add(def.canonical());
                    break;
                }
            }
            if (found.size() >= limit) {
                break;
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * 供前端或测试查询词库覆盖的行业大类顺序。
     */
    public static List<String> orderedCategories() {
        return List.of(
                CAT_GENERAL,
                CAT_PRODUCT_OPS,
                CAT_DESIGN_MEDIA,
                CAT_MARKETING_SALES,
                CAT_FINANCE_LEGAL,
                CAT_HR_ADMIN,
                CAT_ENGINEERING_SUPPLY,
                CAT_TECH_AI,
                CAT_USER_CUSTOM
        );
    }

    public static Set<String> allCategoryCodes() {
        return CATEGORY_LABELS.keySet();
    }
}
