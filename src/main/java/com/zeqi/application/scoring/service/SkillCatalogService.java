package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.dto.SkillCatalogModels.*;
import com.zeqi.application.scoring.entity.UserSkillCatalogEntryEntity;
import com.zeqi.application.scoring.mapper.UserSkillCatalogEntryMapper;
import com.zeqi.application.scoring.service.CrossIndustrySkillCatalog.CatalogSnapshot;
import com.zeqi.application.scoring.service.CrossIndustrySkillCatalog.SkillDefinition;
import com.zeqi.application.service.ConfigService;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

/**
 * T-20：跨行业技能词库分层管理与运行时快照服务。
 * <p>
 * 架构分层：
 * 1. 内置基准层（只读 {@code skill-catalog-builtin.json}），随择栖版本更新自动演进；
 * 2. 用户覆盖/增量层（SQLite {@code user_skill_catalog_entry}），保存自定义词条、JD 发现词条及对内置词的微调/停用；
 * 3. 启动与每次变更后合成不可变 {@link CatalogSnapshot} 原子写入 {@link CrossIndustrySkillCatalog}，
 *    使市场行情、10 维初筛、简历本地提取与体检、AI 零编造核验即时共享同一份生效词库。
 */
@Slf4j
@Service
@DependsOn("scoringSchemaInitializer")
public class SkillCatalogService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_CANONICAL_LEN = 48;
    private static final int MAX_ALIAS_LEN = 48;
    private static final int MAX_ALIASES_PER_ENTRY = 60;
    private static final int MAX_IMPORT_ENTRIES = 500;

    private final UserSkillCatalogEntryMapper entryMapper;
    private final PlatformTransactionManager transactionManager;
    private final ConfigService configService;

    @Autowired
    public SkillCatalogService(
            UserSkillCatalogEntryMapper entryMapper,
            @Autowired(required = false) PlatformTransactionManager transactionManager,
            @Autowired(required = false) ConfigService configService
    ) {
        this.entryMapper = entryMapper;
        this.transactionManager = transactionManager;
        this.configService = configService;
    }

    @PostConstruct
    public void initRuntimeSnapshot() {
        try {
            CrossIndustrySkillCatalog.installRuntimeSnapshot(buildSnapshot(buildMergedEntries()));
        } catch (Exception e) {
            log.warn("初始化跨行业技能词库快照失败，继续使用内置基准词库: {}", e.getMessage());
            CrossIndustrySkillCatalog.resetRuntimeSnapshot();
        }
    }

    private static CatalogSnapshot buildSnapshot(List<SkillCatalogEntryDto> entries) {
        List<SkillDefinition> definitions = entries.stream()
                .map(dto -> new SkillDefinition(
                        dto.getSkillKey(),
                        dto.getCanonical(),
                        dto.getCategory(),
                        dto.getAliases(),
                        dto.getSource(),
                        dto.isEnabled()
                ))
                .toList();
        return CatalogSnapshot.of(definitions);
    }

    private record CatalogWrite<T>(T response, CatalogSnapshot snapshot) {}

    private <T> T writeCatalog(Supplier<CatalogWrite<T>> action) {
        return ScoringWriteLock.executeInWriteTransaction(transactionManager, null, action,
                write -> CrossIndustrySkillCatalog.installRuntimeSnapshot(write.snapshot())).response();
    }

    private static <T> CatalogWrite<T> prepareWrite(T response, List<SkillCatalogEntryDto> entries) {
        return new CatalogWrite<>(response, buildSnapshot(entries));
    }

    public boolean isAiConfigured() {
        if (configService == null) return false;
        return isNonBlank(configService.getConfigValue("BASE_URL"))
                && isNonBlank(configService.getConfigValue("API_KEY"))
                && isNonBlank(configService.getConfigValue("MODEL"));
    }

    public SkillCatalogResponse getCatalog(String category, String statusFilter, String query) {
        List<SkillCatalogEntryDto> all = buildMergedEntries();
        SkillCatalogSummaryDto summary = buildSummary(all);

        String catFilter = category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())
                ? category.trim().toUpperCase(Locale.ROOT)
                : null;
        String status = statusFilter != null && !statusFilter.isBlank()
                ? statusFilter.trim().toUpperCase(Locale.ROOT)
                : "ALL";
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";

        List<SkillCatalogEntryDto> filtered = all.stream()
                .filter(e -> catFilter == null || catFilter.equals(e.getCategory()))
                .filter(e -> switch (status) {
                    case "ENABLED" -> e.isEnabled();
                    case "DISABLED" -> !e.isEnabled();
                    case "CUSTOM" -> !e.isBuiltin();
                    case "MODIFIED" -> e.isModified() || !e.isBuiltin();
                    case "BUILTIN" -> e.isBuiltin();
                    default -> true;
                })
                .filter(e -> {
                    if (q.isEmpty()) return true;
                    if (e.getCanonical().toLowerCase(Locale.ROOT).contains(q)) return true;
                    if (e.getCategoryLabel() != null && e.getCategoryLabel().toLowerCase(Locale.ROOT).contains(q)) return true;
                    return e.getAliases().stream().anyMatch(a -> a.contains(q));
                })
                .toList();

        return SkillCatalogResponse.builder()
                .success(true)
                .aiConfigured(isAiConfigured())
                .summary(summary)
                .items(filtered)
                .build();
    }

    public SkillCatalogEntryDto upsertEntry(UpsertSkillRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String canonical = sanitizeTerm(req.getCanonical(), MAX_CANONICAL_LEN);
        if (canonical.isEmpty()) {
            throw new IllegalArgumentException("请填写技能标准名称（1–48 个字符）");
        }
        String category = validateManagedCategory(req.getCategory());
        List<String> aliases = sanitizeAliases(req.getAliases(), canonical);

        return writeCatalog(() -> {
            List<SkillCatalogEntryDto> current = buildMergedEntries();
            String rawKey = req.getSkillKey() != null ? req.getSkillKey().trim() : "";
            boolean isNew = rawKey.isEmpty();

            SkillCatalogEntryDto existing = isNew ? null : current.stream()
                    .filter(e -> rawKey.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("未找到对应的技能词条: " + rawKey));

            // 防止与其他词条重名
            for (SkillCatalogEntryDto item : current) {
                if (!isNew && item.getSkillKey().equals(rawKey)) continue;
                if (item.getCanonical().equalsIgnoreCase(canonical)) {
                    throw new IllegalArgumentException("已存在同名技能「" + item.getCanonical() + "」，请直接编辑该词条或将新词合并为它的别名");
                }
            }

            boolean enabled = req.getEnabled() != null
                    ? req.getEnabled()
                    : (existing == null || existing.isEnabled());

            String now = LocalDateTime.now().format(TS_FMT);
            String targetKey;
            if (isNew) {
                targetKey = "custom:" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                String src = CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED.equals(req.getSource())
                        ? CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED
                        : CrossIndustrySkillCatalog.SOURCE_USER_ADDED;
                UserSkillCatalogEntryEntity entity = new UserSkillCatalogEntryEntity();
                entity.setSkillKey(targetKey);
                entity.setCanonical(canonical);
                entity.setCategory(category);
                entity.setAliasesJson(writeAliasesJson(aliases));
                entity.setSource(src);
                entity.setEnabled(enabled ? 1 : 0);
                entity.setCreatedAt(now);
                entity.setUpdatedAt(now);
                entryMapper.insert(entity);
            } else {
                targetKey = rawKey;
                SkillDefinition builtin = CrossIndustrySkillCatalog.builtinByKey().get(targetKey);
                if (builtin != null && equalsBuiltin(builtin, canonical, category, aliases, enabled)) {
                    // 修改回与内置完全一致时，直接清理覆盖记录还原为纯净 BUILTIN
                    deleteOverrideRow(targetKey);
                } else {
                    String src = builtin != null
                            ? CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE
                            : existing.getSource();
                    upsertOverrideRow(targetKey, canonical, category, aliases, src, enabled, now);
                }
            }

            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            SkillCatalogEntryDto saved = refreshed.stream()
                    .filter(e -> targetKey.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("词条保存后未能读回: " + targetKey));
            return prepareWrite(saved, refreshed);
        });
    }

    public SkillCatalogEntryDto toggleEntry(String skillKey, boolean enabled) {
        String key = skillKey != null ? skillKey.trim() : "";
        if (key.isEmpty()) {
            throw new IllegalArgumentException("词条标识不能为空");
        }
        return writeCatalog(() -> {
            List<SkillCatalogEntryDto> current = buildMergedEntries();
            SkillCatalogEntryDto existing = current.stream()
                    .filter(e -> key.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("未找到技能词条: " + key));

            SkillDefinition builtin = CrossIndustrySkillCatalog.builtinByKey().get(key);
            String now = LocalDateTime.now().format(TS_FMT);
            if (builtin != null) {
                if (equalsBuiltin(builtin, existing.getCanonical(), existing.getCategory(), existing.getAliases(), enabled)) {
                    deleteOverrideRow(key);
                } else {
                    upsertOverrideRow(
                            key,
                            existing.getCanonical(),
                            existing.getCategory(),
                            existing.getAliases(),
                            CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE,
                            enabled,
                            now
                    );
                }
            } else {
                upsertOverrideRow(
                        key,
                        existing.getCanonical(),
                        existing.getCategory(),
                        existing.getAliases(),
                        existing.getSource(),
                        enabled,
                        now
                );
            }

            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            SkillCatalogEntryDto saved = refreshed.stream()
                    .filter(e -> key.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow();
            return prepareWrite(saved, refreshed);
        });
    }

    /**
     * 内置词条：删除用户覆盖记录以恢复官方默认；
     * 用户自定义词条：物理删除。
     */
    public SkillCatalogSummaryDto deleteOrResetEntry(String skillKey) {
        String key = skillKey != null ? skillKey.trim() : "";
        if (key.isEmpty()) {
            throw new IllegalArgumentException("词条标识不能为空");
        }
        return writeCatalog(() -> {
            SkillDefinition builtin = CrossIndustrySkillCatalog.builtinByKey().get(key);
            if (builtin != null) {
                validateUniqueCanonicalNames(buildMergedEntries().stream()
                        .map(entry -> key.equals(entry.getSkillKey()) ? builtin.canonical() : entry.getCanonical())
                        .toList());
            }
            int deleted = deleteOverrideRow(key);
            if (builtin == null && deleted == 0) {
                throw new IllegalArgumentException("未找到对应的自定义词条: " + key);
            }
            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            return prepareWrite(buildSummary(refreshed), refreshed);
        });
    }

    public SkillCatalogSummaryDto resetAll(boolean keepCustom) {
        return writeCatalog(() -> {
            if (keepCustom) {
                List<String> restoredNames = new ArrayList<>();
                CrossIndustrySkillCatalog.builtinSkills().forEach(skill -> restoredNames.add(skill.canonical()));
                buildMergedEntries().stream().filter(entry -> !entry.isBuiltin())
                        .forEach(entry -> restoredNames.add(entry.getCanonical()));
                validateUniqueCanonicalNames(restoredNames);
                entryMapper.delete(new LambdaQueryWrapper<UserSkillCatalogEntryEntity>()
                        .eq(UserSkillCatalogEntryEntity::getSource, CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE)
                        .or()
                        .likeRight(UserSkillCatalogEntryEntity::getSkillKey, "builtin:"));
            } else {
                entryMapper.delete(null);
            }
            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            return prepareWrite(buildSummary(refreshed), refreshed);
        });
    }

    public SkillCatalogEntryDto mergeAliases(MergeAliasesRequest req) {
        if (req == null || req.getTargetSkillKey() == null || req.getTargetSkillKey().isBlank()) {
            throw new IllegalArgumentException("请选择要归并入的目标技能词条");
        }
        List<String> incoming = sanitizeAliasesWithoutFallback(req.getAliases());
        if (incoming.isEmpty()) {
            throw new IllegalArgumentException("请至少提供 1 个有效同义别名");
        }
        String key = req.getTargetSkillKey().trim();

        return writeCatalog(() -> {
            List<SkillCatalogEntryDto> current = buildMergedEntries();
            SkillCatalogEntryDto target = current.stream()
                    .filter(e -> key.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("未找到目标技能词条: " + key));

            LinkedHashSet<String> merged = new LinkedHashSet<>(target.getAliases());
            merged.addAll(incoming);
            List<String> mergedList = merged.stream().limit(MAX_ALIASES_PER_ENTRY).toList();

            SkillDefinition builtin = CrossIndustrySkillCatalog.builtinByKey().get(key);
            String now = LocalDateTime.now().format(TS_FMT);
            if (builtin != null && equalsBuiltin(builtin, target.getCanonical(), target.getCategory(), mergedList, target.isEnabled())) {
                deleteOverrideRow(key);
            } else {
                String src = builtin != null
                        ? CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE
                        : target.getSource();
                upsertOverrideRow(key, target.getCanonical(), target.getCategory(), mergedList, src, target.isEnabled(), now);
            }

            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            SkillCatalogEntryDto saved = refreshed.stream()
                    .filter(e -> key.equals(e.getSkillKey()))
                    .findFirst()
                    .orElseThrow();
            return prepareWrite(saved, refreshed);
        });
    }

    public BatchApplyDiscoveryResponse batchApplyDiscoveries(BatchApplyDiscoveryRequest req) {
        if (req == null || req.getItems() == null || req.getItems().isEmpty()) {
            throw new IllegalArgumentException("请至少勾选 1 个候选技能词");
        }
        if (req.getItems().size() > 100) {
            throw new IllegalArgumentException("单次最多批量收录 100 条候选词");
        }

        return writeCatalog(() -> {
            List<SkillCatalogEntryDto> working = new ArrayList<>(buildMergedEntries());
            Map<String, SkillCatalogEntryDto> byKey = new LinkedHashMap<>();
            Map<String, SkillCatalogEntryDto> byCanonicalLower = new LinkedHashMap<>();
            for (SkillCatalogEntryDto e : working) {
                byKey.put(e.getSkillKey(), e);
                byCanonicalLower.put(e.getCanonical().toLowerCase(Locale.ROOT), e);
            }

            String now = LocalDateTime.now().format(TS_FMT);
            int added = 0;
            int merged = 0;
            int skipped = 0;

            for (BatchApplyDiscoveryItem item : req.getItems()) {
                if (item == null) {
                    skipped++;
                    continue;
                }
                String action = item.getAction() != null ? item.getAction().trim().toUpperCase(Locale.ROOT) : "NEW_SKILL";
                if ("MERGE_ALIAS".equals(action)) {
                    String targetKey = item.getTargetSkillKey() != null ? item.getTargetSkillKey().trim() : "";
                    SkillCatalogEntryDto target = byKey.get(targetKey);
                    if (target == null) {
                        skipped++;
                        continue;
                    }
                    List<String> incoming = new ArrayList<>(sanitizeAliasesWithoutFallback(item.getAliases()));
                    String canonTerm = sanitizeTerm(item.getCanonical(), MAX_ALIAS_LEN);
                    if (!canonTerm.isEmpty()) {
                        incoming.add(canonTerm.toLowerCase(Locale.ROOT));
                    }
                    LinkedHashSet<String> nextAliases = new LinkedHashSet<>(target.getAliases());
                    int before = nextAliases.size();
                    for (String a : incoming) {
                        if (nextAliases.size() >= MAX_ALIASES_PER_ENTRY) break;
                        nextAliases.add(a);
                    }
                    if (nextAliases.size() == before) {
                        skipped++;
                        continue;
                    }
                    List<String> list = List.copyOf(nextAliases);
                    String src = target.isBuiltin()
                            ? CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE
                            : target.getSource();
                    upsertOverrideRow(targetKey, target.getCanonical(), target.getCategory(), list, src, target.isEnabled(), now);
                    target.setAliases(list);
                    merged++;
                } else {
                    String canonical = sanitizeTerm(item.getCanonical(), MAX_CANONICAL_LEN);
                    if (canonical.isEmpty()) {
                        skipped++;
                        continue;
                    }
                    String category = validateManagedCategory(item.getCategory());
                    List<String> aliases = sanitizeAliases(item.getAliases(), canonical);

                    SkillCatalogEntryDto existing = byCanonicalLower.get(canonical.toLowerCase(Locale.ROOT));
                    if (existing != null) {
                        // 重名时转为安全合并新别名
                        LinkedHashSet<String> nextAliases = new LinkedHashSet<>(existing.getAliases());
                        int before = nextAliases.size();
                        for (String a : aliases) {
                            if (nextAliases.size() >= MAX_ALIASES_PER_ENTRY) break;
                            nextAliases.add(a);
                        }
                        if (nextAliases.size() > before) {
                            List<String> list = List.copyOf(nextAliases);
                            String src = existing.isBuiltin()
                                    ? CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE
                                    : existing.getSource();
                            upsertOverrideRow(existing.getSkillKey(), existing.getCanonical(), existing.getCategory(), list, src, existing.isEnabled(), now);
                            existing.setAliases(list);
                            merged++;
                        } else {
                            skipped++;
                        }
                        continue;
                    }

                    String newKey = "custom:" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                    upsertOverrideRow(
                            newKey,
                            canonical,
                            category,
                            aliases,
                            CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED,
                            true,
                            now
                    );
                    SkillCatalogEntryDto created = SkillCatalogEntryDto.builder()
                            .skillKey(newKey)
                            .canonical(canonical)
                            .category(category)
                            .categoryLabel(CrossIndustrySkillCatalog.categoryLabel(category))
                            .aliases(aliases)
                            .source(CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED)
                            .enabled(true)
                            .builtin(false)
                            .modified(false)
                            .updatedAt(now)
                            .build();
                    byKey.put(newKey, created);
                    byCanonicalLower.put(canonical.toLowerCase(Locale.ROOT), created);
                    added++;
                }
            }

            List<SkillCatalogEntryDto> refreshed = buildMergedEntries();
            StringBuilder msg = new StringBuilder();
            if (added > 0) msg.append("新增 ").append(added).append(" 条技能");
            if (merged > 0) {
                if (!msg.isEmpty()) msg.append("，");
                msg.append("合并别名 ").append(merged).append(" 条");
            }
            if (skipped > 0) {
                if (!msg.isEmpty()) msg.append("，");
                msg.append("跳过已存在 ").append(skipped).append(" 条");
            }
            if (msg.isEmpty()) msg.append("未发生词库变更");
            else msg.append("，市场行情与规则匹配已立即生效");

            BatchApplyDiscoveryResponse response = BatchApplyDiscoveryResponse.builder()
                    .success(true)
                    .addedCount(added)
                    .mergedCount(merged)
                    .skippedCount(skipped)
                    .message(msg.toString())
                    .summary(buildSummary(refreshed))
                    .build();
            return prepareWrite(response, refreshed);
        });
    }

    public SkillPackDto exportPack(String scope, String category, String packName) {
        List<SkillCatalogEntryDto> all = buildMergedEntries();
        String normScope = scope != null && !scope.isBlank() ? scope.trim().toLowerCase(Locale.ROOT) : "custom";
        String catFilter = category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())
                ? category.trim().toUpperCase(Locale.ROOT)
                : null;

        List<SkillPackEntryDto> exported = all.stream()
                .filter(e -> switch (normScope) {
                    case "all" -> e.isEnabled();
                    case "category" -> e.isEnabled() && (catFilter == null || catFilter.equals(e.getCategory()));
                    default -> !e.isBuiltin() || e.isModified();
                })
                .map(e -> SkillPackEntryDto.builder()
                        .skillKey(e.isBuiltin() ? e.getSkillKey() : null)
                        .canonical(e.getCanonical())
                        .category(e.getCategory())
                        .aliases(e.getAliases())
                        .enabled(e.isEnabled())
                        .build())
                .toList();

        String resolvedName = packName != null && !packName.isBlank()
                ? packName.trim()
                : switch (normScope) {
                    case "all" -> "择栖全行业技能词包";
                    case "category" -> "择栖「" + CrossIndustrySkillCatalog.categoryLabel(catFilter) + "」行业词包";
                    default -> "择栖个人自定义技能词包";
                };
        String desc = switch (normScope) {
            case "all" -> "包含当前全部已启用的跨行业技能与同义别名（" + exported.size() + " 条）";
            case "category" -> "按行业大类导出的启用技能词条（" + exported.size() + " 条）";
            default -> "仅包含个人新增与微调的技能词条，便于分享和跨设备迁移（" + exported.size() + " 条）";
        };

        return SkillPackDto.builder()
                .schemaVersion(1)
                .exportedAt(LocalDateTime.now().format(TS_FMT))
                .packName(resolvedName)
                .description(desc)
                .scope(normScope)
                .entries(exported)
                .build();
    }

    public SkillPackImportResponse importPack(SkillPackImportRequest req) {
        if (req == null || req.getPack() == null || req.getPack().getEntries() == null || req.getPack().getEntries().isEmpty()) {
            throw new IllegalArgumentException("词包内容为空，请确认上传了有效的择栖技能词包 JSON");
        }
        List<SkillPackEntryDto> rawEntries = req.getPack().getEntries();
        if (rawEntries.size() > MAX_IMPORT_ENTRIES) {
            throw new IllegalArgumentException("单次最多导入 " + MAX_IMPORT_ENTRIES + " 条技能词条，请拆分后导入");
        }
        boolean overwrite = "OVERWRITE_CONFLICT".equalsIgnoreCase(req.getMode());
        if (req.isDryRun()) {
            return planImport(rawEntries, overwrite, true).response();
        }
        return writeCatalog(() -> planImport(rawEntries, overwrite, false));
    }

    private CatalogWrite<SkillPackImportResponse> planImport(
            List<SkillPackEntryDto> rawEntries, boolean overwrite, boolean dryRun
    ) {
        List<SkillCatalogEntryDto> current = buildMergedEntries();
        SkillCatalogSummaryDto summary = dryRun ? buildSummary(current) : null;
        Map<String, SkillCatalogEntryDto> byKey = new LinkedHashMap<>();
        Map<String, SkillCatalogEntryDto> byCanonicalLower = new LinkedHashMap<>();
        for (SkillCatalogEntryDto entry : current) {
            byKey.put(entry.getSkillKey(), entry);
            byCanonicalLower.put(entry.getCanonical().toLowerCase(Locale.ROOT), entry);
        }

        List<SkillPackEntryDto> orderedEntries = new ArrayList<>(rawEntries);
        if (overwrite) {
            // 先应用带稳定标识的内置词改名，再按名称匹配好友词包中的自定义词。
            orderedEntries.sort(Comparator.comparing(entry -> entry == null || entry.getSkillKey() == null
                    || !byKey.containsKey(entry.getSkillKey().trim())));
        }
        List<SkillPackImportItemDto> results = new ArrayList<>();
        Map<String, SkillCatalogEntryDto> changes = new LinkedHashMap<>();
        Set<String> seenInPack = new HashSet<>();
        Set<String> overwrittenKeys = new HashSet<>();
        int added = 0, mergedAlias = 0, updated = 0, skipped = 0, invalid = 0;
        String now = LocalDateTime.now().format(TS_FMT);

        for (SkillPackEntryDto raw : orderedEntries) {
            String canonical = raw != null ? sanitizeTerm(raw.getCanonical(), MAX_CANONICAL_LEN) : "";
            if (canonical.isEmpty()) {
                invalid++;
                results.add(SkillPackImportItemDto.builder()
                        .canonical("(空名称)")
                        .action("INVALID")
                        .note("技能名称为空或含非法字符")
                        .build());
                continue;
            }
            String canonLower = canonical.toLowerCase(Locale.ROOT);
            if (!seenInPack.add(canonLower)) {
                if (overwrite) {
                    throw new IllegalArgumentException("词包中存在重复技能名称「" + canonical + "」，请修改后再导入");
                }
                skipped++;
                continue;
            }

            String category = CrossIndustrySkillCatalog.isManagedCategory(raw.getCategory())
                    ? raw.getCategory().trim().toUpperCase(Locale.ROOT)
                    : CrossIndustrySkillCatalog.CAT_GENERAL;
            List<String> aliases = sanitizeAliases(raw.getAliases(), canonical);
            boolean incomingEnabled = raw.getEnabled() == null || raw.getEnabled();

            SkillCatalogEntryDto existing = raw.getSkillKey() != null ? byKey.get(raw.getSkillKey().trim()) : null;
            if (existing == null) {
                existing = byCanonicalLower.get(canonLower);
            }

            if (existing == null) {
                String newKey = "custom:" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                SkillCatalogEntryDto created = SkillCatalogEntryDto.builder()
                        .skillKey(newKey)
                        .canonical(canonical)
                        .category(category)
                        .categoryLabel(CrossIndustrySkillCatalog.categoryLabel(category))
                        .aliases(aliases)
                        .source(CrossIndustrySkillCatalog.SOURCE_USER_ADDED)
                        .enabled(incomingEnabled)
                        .build();
                byKey.put(newKey, created);
                byCanonicalLower.put(canonLower, created);
                changes.put(newKey, created);
                added++;
                results.add(SkillPackImportItemDto.builder()
                        .canonical(canonical)
                        .category(category)
                        .categoryLabel(created.getCategoryLabel())
                        .action("ADD")
                        .addedAliases(aliases)
                        .note("新增自定义词条")
                        .build());
                continue;
            }

            SkillPackImportItemDto.SkillPackImportItemDtoBuilder item = SkillPackImportItemDto.builder()
                    .canonical(canonical)
                    .category(existing.getCategory())
                    .categoryLabel(existing.getCategoryLabel())
                    .targetSkillKey(existing.getSkillKey())
                    .targetCanonical(existing.getCanonical());
            if (overwrite) {
                if (!overwrittenKeys.add(existing.getSkillKey())) {
                    throw new IllegalArgumentException("词包多次覆盖同一技能「" + existing.getCanonical() + "」，请修改后再导入");
                }
                boolean changed = !existing.getCanonical().equals(canonical)
                        || !existing.getCategory().equals(category)
                        || !existing.getAliases().equals(aliases)
                        || existing.isEnabled() != incomingEnabled;
                if (!changed) {
                    skipped++;
                    results.add(item.action("SKIP").note("与现有词条完全一致").build());
                    continue;
                }
                updated++;
                results.add(item.category(category)
                        .categoryLabel(CrossIndustrySkillCatalog.categoryLabel(category))
                        .action("UPDATE")
                        .addedAliases(diffNewAliases(existing.getAliases(), aliases))
                        .note("覆盖更新已有词条的名称、大类、别名与启停状态")
                        .build());
                byCanonicalLower.remove(existing.getCanonical().toLowerCase(Locale.ROOT), existing);
                existing.setCanonical(canonical);
                existing.setCategory(category);
                existing.setAliases(aliases);
                existing.setEnabled(incomingEnabled);
                byCanonicalLower.put(canonLower, existing);
            } else {
                List<String> newAliases = diffNewAliases(existing.getAliases(), aliases);
                int remaining = Math.max(0, MAX_ALIASES_PER_ENTRY - existing.getAliases().size());
                List<String> accepted = newAliases.stream().limit(remaining).toList();
                if (accepted.isEmpty()) {
                    skipped++;
                    results.add(item.action("SKIP")
                            .note(newAliases.isEmpty() ? "已存在且别名全部覆盖" : "已达 60 个别名上限，未添加新别名")
                            .build());
                    continue;
                }
                mergedAlias++;
                String note = "保留原词条，补充 " + accepted.size() + " 个新别名";
                int excess = newAliases.size() - accepted.size();
                if (excess > 0) {
                    note += "，另有 " + excess + " 个超出上限已跳过";
                }
                results.add(item.action("MERGE_ALIAS").addedAliases(accepted).note(note).build());
                List<String> merged = new ArrayList<>(existing.getAliases());
                merged.addAll(accepted);
                existing.setAliases(merged);
            }
            changes.put(existing.getSkillKey(), existing);
        }

        if (overwrite) {
            validateUniqueCanonicalNames(byKey.values().stream().map(SkillCatalogEntryDto::getCanonical).toList());
        }

        List<SkillCatalogEntryDto> refreshed = List.of();
        if (!dryRun) {
            for (SkillCatalogEntryDto entry : changes.values()) {
                String key = entry.getSkillKey();
                SkillDefinition builtin = CrossIndustrySkillCatalog.builtinByKey().get(key);
                if (builtin != null && equalsBuiltin(builtin, entry.getCanonical(), entry.getCategory(), entry.getAliases(), entry.isEnabled())) {
                    deleteOverrideRow(key);
                } else {
                    String source = builtin != null ? CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE : entry.getSource();
                    upsertOverrideRow(key, entry.getCanonical(), entry.getCategory(), entry.getAliases(), source, entry.isEnabled(), now);
                }
            }
            refreshed = buildMergedEntries();
            summary = buildSummary(refreshed);
        }
        String message = dryRun
                ? String.format("预览完成：预计新增 %d 条、合并别名 %d 条、更新 %d 条、跳过 %d 条", added, mergedAlias, updated, skipped)
                : String.format("导入完成：新增 %d 条、合并别名 %d 条、更新 %d 条、跳过 %d 条，已立即生效", added, mergedAlias, updated, skipped);
        SkillPackImportResponse response = SkillPackImportResponse.builder()
                .success(true)
                .dryRun(dryRun)
                .mode(overwrite ? "OVERWRITE_CONFLICT" : "MERGE")
                .totalEntries(rawEntries.size())
                .addedCount(added)
                .mergedAliasCount(mergedAlias)
                .updatedCount(updated)
                .skippedCount(skipped)
                .invalidCount(invalid)
                .message(message)
                .items(results)
                .summary(summary)
                .build();
        return dryRun ? new CatalogWrite<>(response, null) : prepareWrite(response, refreshed);
    }

    private static void validateUniqueCanonicalNames(List<String> canonicalNames) {
        Set<String> names = new HashSet<>();
        for (String canonical : canonicalNames) {
            if (!names.add(canonical.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("技能名称「" + canonical + "」发生冲突，请调整重名词条后再试");
            }
        }
    }

    // ==================== 内部工具方法 ====================

    List<SkillCatalogEntryDto> buildMergedEntries() {
        List<UserSkillCatalogEntryEntity> rows = entryMapper != null
                ? entryMapper.selectList(new LambdaQueryWrapper<UserSkillCatalogEntryEntity>()
                        .orderByAsc(UserSkillCatalogEntryEntity::getId))
                : List.of();
        Map<String, UserSkillCatalogEntryEntity> overridesByKey = new LinkedHashMap<>();
        for (UserSkillCatalogEntryEntity row : rows) {
            if (row.getSkillKey() != null && !row.getSkillKey().isBlank()) {
                overridesByKey.put(row.getSkillKey().trim(), row);
            }
        }

        List<SkillCatalogEntryDto> result = new ArrayList<>();
        Set<String> handledKeys = new HashSet<>();

        // 1. 内置基准层 + 覆盖层合成
        for (SkillDefinition builtin : CrossIndustrySkillCatalog.builtinSkills()) {
            String key = builtin.skillKey();
            handledKeys.add(key);
            UserSkillCatalogEntryEntity override = overridesByKey.get(key);
            if (override != null) {
                String canonical = sanitizeTerm(override.getCanonical(), MAX_CANONICAL_LEN);
                if (canonical.isEmpty()) canonical = builtin.canonical();
                String cat = CrossIndustrySkillCatalog.isManagedCategory(override.getCategory())
                        ? override.getCategory().trim().toUpperCase(Locale.ROOT)
                        : builtin.category();
                List<String> aliases = CrossIndustrySkillCatalog.normalizeAliases(parseAliasesJson(override.getAliasesJson()), canonical);
                boolean enabled = override.getEnabled() == null || override.getEnabled() != 0;
                result.add(SkillCatalogEntryDto.builder()
                        .skillKey(key)
                        .canonical(canonical)
                        .category(cat)
                        .categoryLabel(CrossIndustrySkillCatalog.categoryLabel(cat))
                        .aliases(aliases)
                        .source(CrossIndustrySkillCatalog.SOURCE_BUILTIN_OVERRIDE)
                        .enabled(enabled)
                        .builtin(true)
                        .modified(true)
                        .builtinCanonical(builtin.canonical())
                        .builtinCategory(builtin.category())
                        .builtinAliases(builtin.aliases())
                        .updatedAt(override.getUpdatedAt())
                        .build());
            } else {
                result.add(SkillCatalogEntryDto.builder()
                        .skillKey(key)
                        .canonical(builtin.canonical())
                        .category(builtin.category())
                        .categoryLabel(builtin.categoryLabel())
                        .aliases(builtin.aliases())
                        .source(CrossIndustrySkillCatalog.SOURCE_BUILTIN)
                        .enabled(true)
                        .builtin(true)
                        .modified(false)
                        .builtinCanonical(builtin.canonical())
                        .builtinCategory(builtin.category())
                        .builtinAliases(builtin.aliases())
                        .build());
            }
        }

        // 2. 用户新增与 JD 发现词条（放在前面或尾部均可，前端默认可优先置顶或按分类浏览）
        List<SkillCatalogEntryDto> customItems = new ArrayList<>();
        for (UserSkillCatalogEntryEntity row : rows) {
            String key = row.getSkillKey() != null ? row.getSkillKey().trim() : "";
            if (key.isEmpty() || handledKeys.contains(key)) continue;
            String canonical = sanitizeTerm(row.getCanonical(), MAX_CANONICAL_LEN);
            if (canonical.isEmpty()) continue;
            String cat = CrossIndustrySkillCatalog.isManagedCategory(row.getCategory())
                    ? row.getCategory().trim().toUpperCase(Locale.ROOT)
                    : CrossIndustrySkillCatalog.CAT_GENERAL;
            List<String> aliases = CrossIndustrySkillCatalog.normalizeAliases(parseAliasesJson(row.getAliasesJson()), canonical);
            boolean enabled = row.getEnabled() == null || row.getEnabled() != 0;
            String src = CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED.equals(row.getSource())
                    ? CrossIndustrySkillCatalog.SOURCE_JD_DISCOVERED
                    : CrossIndustrySkillCatalog.SOURCE_USER_ADDED;
            customItems.add(SkillCatalogEntryDto.builder()
                    .skillKey(key)
                    .canonical(canonical)
                    .category(cat)
                    .categoryLabel(CrossIndustrySkillCatalog.categoryLabel(cat))
                    .aliases(aliases)
                    .source(src)
                    .enabled(enabled)
                    .builtin(false)
                    .modified(false)
                    .updatedAt(row.getUpdatedAt())
                    .build());
        }

        // 自定义词条放在最前面（最新创建的优先），便于用户一眼看到自己的定制
        Collections.reverse(customItems);
        List<SkillCatalogEntryDto> merged = new ArrayList<>(customItems.size() + result.size());
        merged.addAll(customItems);
        merged.addAll(result);
        return merged;
    }

    public SkillCatalogSummaryDto buildSummary(List<SkillCatalogEntryDto> entries) {
        Map<String, int[]> catCounters = new LinkedHashMap<>();
        for (String code : CrossIndustrySkillCatalog.managedCategories()) {
            // [total, enabled, custom, disabled]
            catCounters.put(code, new int[4]);
        }

        int total = 0, enabled = 0, disabled = 0, builtin = 0, modifiedBuiltin = 0, custom = 0;
        for (SkillCatalogEntryDto e : entries) {
            total++;
            if (e.isEnabled()) enabled++;
            else disabled++;
            if (e.isBuiltin()) {
                builtin++;
                if (e.isModified()) modifiedBuiltin++;
            } else {
                custom++;
            }
            int[] arr = catCounters.computeIfAbsent(e.getCategory(), k -> new int[4]);
            arr[0]++;
            if (e.isEnabled()) arr[1]++;
            else arr[3]++;
            if (!e.isBuiltin()) arr[2]++;
        }

        List<SkillCategoryMetaDto> catMetas = new ArrayList<>();
        for (Map.Entry<String, int[]> kv : catCounters.entrySet()) {
            int[] c = kv.getValue();
            catMetas.add(SkillCategoryMetaDto.builder()
                    .code(kv.getKey())
                    .label(CrossIndustrySkillCatalog.categoryLabel(kv.getKey()))
                    .totalCount(c[0])
                    .enabledCount(c[1])
                    .customCount(c[2])
                    .disabledCount(c[3])
                    .build());
        }

        return SkillCatalogSummaryDto.builder()
                .totalCount(total)
                .enabledCount(enabled)
                .disabledCount(disabled)
                .builtinCount(builtin)
                .modifiedBuiltinCount(modifiedBuiltin)
                .customCount(custom)
                .categories(catMetas)
                .build();
    }

    private void upsertOverrideRow(
            String skillKey,
            String canonical,
            String category,
            List<String> aliases,
            String source,
            boolean enabled,
            String now
    ) {
        UserSkillCatalogEntryEntity existing = entryMapper.selectOne(
                new LambdaQueryWrapper<UserSkillCatalogEntryEntity>()
                        .eq(UserSkillCatalogEntryEntity::getSkillKey, skillKey));
        if (existing == null) {
            UserSkillCatalogEntryEntity entity = new UserSkillCatalogEntryEntity();
            entity.setSkillKey(skillKey);
            entity.setCanonical(canonical);
            entity.setCategory(category);
            entity.setAliasesJson(writeAliasesJson(aliases));
            entity.setSource(source);
            entity.setEnabled(enabled ? 1 : 0);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            entryMapper.insert(entity);
        } else {
            existing.setCanonical(canonical);
            existing.setCategory(category);
            existing.setAliasesJson(writeAliasesJson(aliases));
            existing.setSource(source);
            existing.setEnabled(enabled ? 1 : 0);
            existing.setUpdatedAt(now);
            entryMapper.updateById(existing);
        }
    }

    private int deleteOverrideRow(String skillKey) {
        return entryMapper.delete(new LambdaQueryWrapper<UserSkillCatalogEntryEntity>()
                .eq(UserSkillCatalogEntryEntity::getSkillKey, skillKey));
    }

    private static boolean equalsBuiltin(
            SkillDefinition builtin,
            String canonical,
            String category,
            List<String> aliases,
            boolean enabled
    ) {
        return enabled
                && builtin.canonical().equals(canonical)
                && builtin.category().equals(category)
                && new LinkedHashSet<>(builtin.aliases()).equals(new LinkedHashSet<>(aliases));
    }

    private static List<String> diffNewAliases(List<String> existingAliases, List<String> incomingAliases) {
        Set<String> have = new HashSet<>(existingAliases);
        List<String> diff = new ArrayList<>();
        for (String a : incomingAliases) {
            if (!have.contains(a)) {
                diff.add(a);
            }
        }
        return diff;
    }

    private static String validateManagedCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return CrossIndustrySkillCatalog.CAT_GENERAL;
        }
        String clean = raw.trim().toUpperCase(Locale.ROOT);
        if (!CrossIndustrySkillCatalog.isManagedCategory(clean)) {
            throw new IllegalArgumentException("无效的行业大类: " + raw);
        }
        return clean;
    }

    public static String sanitizeTerm(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.length() > maxLen) {
            cleaned = cleaned.substring(0, maxLen).trim();
        }
        return cleaned;
    }

    private static List<String> sanitizeAliases(List<String> rawAliases, String canonical) {
        List<String> list = sanitizeAliasesWithoutFallback(rawAliases);
        if (list.isEmpty()) {
            return List.of(canonical.toLowerCase(Locale.ROOT));
        }
        return list;
    }

    private static List<String> sanitizeAliasesWithoutFallback(List<String> rawAliases) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (rawAliases != null) {
            for (String item : rawAliases) {
                if (item == null) continue;
                // 兼容用户一次性粘贴逗号/顿号/换行分隔的多个别名
                for (String piece : item.split("[,，、;；\\r\\n]+")) {
                    String s = sanitizeTerm(piece, MAX_ALIAS_LEN).toLowerCase(Locale.ROOT);
                    if (!s.isEmpty()) {
                        set.add(s);
                        if (set.size() >= MAX_ALIASES_PER_ENTRY) break;
                    }
                }
                if (set.size() >= MAX_ALIASES_PER_ENTRY) break;
            }
        }
        return List.copyOf(set);
    }

    private static String writeAliasesJson(List<String> aliases) {
        try {
            return MAPPER.writeValueAsString(aliases);
        } catch (Exception e) {
            throw new IllegalStateException("序列化别名列表失败", e);
        }
    }

    private static List<String> parseAliasesJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
