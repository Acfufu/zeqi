package com.zeqi.worker.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.DetectedExpectation;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.PlatformFavoriteItem;
import com.zeqi.worker.utils.PlatformWebReadUtils.CapturedJson;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.zeqi.worker.utils.PlatformWebReadUtils.firstArray;
import static com.zeqi.worker.utils.PlatformWebReadUtils.firstObject;
import static com.zeqi.worker.utils.PlatformWebReadUtils.getFieldIgnoreCase;
import static com.zeqi.worker.utils.PlatformWebReadUtils.platformPath;

/** 区分可增量同步的片段与足以对账移除的完整清单。 */
public final class PlatformFeedSnapshots {
    private static final Pattern EXPECTATION_LIST_PATH = Pattern.compile(
            "(?:expect(?:ation)?|intention|jobintent)s?(?:[-_/]?(?:job|position))?[-_/]?(?:list|query)|/(?:expectations|intentions)(?:\\.json)?$");
    private static final Pattern FAVORITE_ACTION_PATH = Pattern.compile(
            "(?:/|[-_])(?:add|remove|delete|cancel|toggle|check|status|recommend|search)(?:[/_.-]|$)"
                    + "|(?:add|remove|delete|cancel|toggle|check)(?:job)?(?:collect|favorite|favor)");

    private PlatformFeedSnapshots() {}

    public static boolean isExpectationListUrl(String url, String domain) {
        return EXPECTATION_LIST_PATH.matcher(platformPath(url, domain)).find();
    }

    public static boolean isFavoriteListUrl(String url, String domain) {
        String path = platformPath(url, domain);
        return (path.contains("collect") || path.contains("favor")) && !FAVORITE_ACTION_PATH.matcher(path).find();
    }

    public record ExpectationSnapshot(List<DetectedExpectation> items, boolean authoritativeComplete) {
        public boolean isEmpty() {
            return items.isEmpty();
        }
    }

    public static ExpectationSnapshot parseExpectationLists(JsonNode payload, List<JsonNode> explicitArrays,
                                                            boolean dedicatedEndpoint,
                                                            Function<JsonNode, DetectedExpectation> parseRow) {
        List<JsonNode> arrays = explicitArrays;
        if (arrays.isEmpty() && dedicatedEndpoint) {
            JsonNode array = payload.isArray() ? payload : firstArray(payload, "list", "items", "records");
            if (array != null) arrays = List.of(array);
        }
        List<ExpectationSnapshot> snapshots = new ArrayList<>();
        for (JsonNode array : arrays) {
            Map<String, DetectedExpectation> items = new LinkedHashMap<>();
            for (JsonNode row : array) {
                DetectedExpectation item = parseRow.apply(row);
                if (item != null) items.putIfAbsent(item.expectId(), item);
            }
            Integer total = readTotal(payload);
            boolean complete = items.size() == array.size() && !Boolean.TRUE.equals(readHasNext(payload))
                    && (total == null || total == items.size());
            snapshots.add(new ExpectationSnapshot(List.copyOf(items.values()), complete));
        }
        return bestExpectation(snapshots, Function.identity());
    }

    public static <T> ExpectationSnapshot bestExpectation(List<T> captures, Function<T, ExpectationSnapshot> parser) {
        ExpectationSnapshot best = null;
        Set<String> firstKeys = null;
        boolean sameKeys = true;
        boolean complete = true;
        for (T capture : captures) {
            ExpectationSnapshot candidate = parser.apply(capture);
            if (candidate == null) continue;
            Set<String> keys = new LinkedHashSet<>();
            candidate.items().forEach(item -> keys.add(item.expectId()));
            if (firstKeys == null) firstKeys = keys;
            else if (!firstKeys.equals(keys)) sameKeys = false;
            complete &= candidate.authoritativeComplete();
            if (best == null || candidate.items().size() > best.items().size()) best = candidate;
        }
        if (best == null) return null;
        return new ExpectationSnapshot(best.items(), sameKeys && complete);
    }

    public record FavoriteApiPage(List<PlatformFavoriteItem> items, boolean allRowsParsed,
                                  Integer total, Boolean hasNext) {
        public boolean confirmsEnd(int rowsRead, boolean knownStart) {
            if (!allRowsParsed || Boolean.TRUE.equals(hasNext)) return false;
            return total != null ? total == rowsRead : knownStart && Boolean.FALSE.equals(hasNext);
        }

        public boolean hasMoreThan(int rowsRead) {
            return Boolean.TRUE.equals(hasNext) || (total != null && total > rowsRead);
        }
    }

    public record FavoriteSnapshot(List<PlatformFavoriteItem> items, boolean truncated, boolean confirmedApiOk) {}

    public static FavoriteApiPage favoritePage(JsonNode envelope, JsonNode payload, JsonNode rows,
                                               List<PlatformFavoriteItem> items) {
        Integer total = readTotal(payload);
        Boolean hasNext = readHasNext(payload);
        long keys = items.stream().map(PlatformFavoriteItem::externalJobKey).distinct().count();
        return new FavoriteApiPage(items, keys == rows.size(),
                total != null ? total : readTotal(envelope), hasNext != null ? hasNext : readHasNext(envelope));
    }

    public static FavoriteSnapshot readCapturedFavorites(List<CapturedJson> captures,
                                                         Function<CapturedJson, FavoriteApiPage> parser) {
        Map<String, PlatformFavoriteItem> items = new LinkedHashMap<>();
        Set<String> completeKeys = null;
        boolean consistent = true;
        boolean truncated = false;
        for (CapturedJson capture : captures) {
            FavoriteApiPage page = parser.apply(capture);
            if (page == null) continue;
            Set<String> pageKeys = new LinkedHashSet<>();
            for (PlatformFavoriteItem item : page.items()) {
                items.putIfAbsent(item.externalJobKey(), item);
                pageKeys.add(item.externalJobKey());
            }
            truncated |= page.hasMoreThan(pageKeys.size());
            String query = URI.create(capture.url()).getQuery();
            boolean first = query != null && Pattern.compile("(?i)(?:^|&)(?:page(?:index|no|num)?=1|offset=0)(?:&|$)").matcher(query).find();
            boolean later = query != null && Pattern.compile("(?i)(?:^|&)(?:page(?:index|no|num)?=(?:[2-9]|\\d{2,})|offset=[1-9]\\d*|cursor=[^&]+)(?:&|$)").matcher(query).find();
            if (later || !page.confirmsEnd(pageKeys.size(), first)) {
                consistent = false;
            } else if (completeKeys == null) {
                completeKeys = pageKeys;
            } else if (!completeKeys.equals(pageKeys)) {
                consistent = false;
            }
        }
        return new FavoriteSnapshot(List.copyOf(items.values()), truncated,
                consistent && !truncated && Objects.equals(completeKeys, items.keySet()));
    }

    private static Integer readTotal(JsonNode node) {
        JsonNode value = paginationField(node, "totalCount", "total", "totalcount");
        if (value == null || !value.asText().matches("\\d{1,9}")) return null;
        return Integer.valueOf(value.asText());
    }

    private static Boolean readHasNext(JsonNode node) {
        return PlatformWebReadUtils.explicitBoolean(paginationField(node, "hasMore", "hasNextPage", "hasNext"));
    }

    private static JsonNode paginationField(JsonNode node, String... keys) {
        JsonNode pagination = firstObject(node, "pagination", "pageInfo", "page");
        for (String key : keys) {
            JsonNode hit = getFieldIgnoreCase(node, key);
            if (hit == null) hit = getFieldIgnoreCase(pagination, key);
            if (hit != null) return hit;
        }
        return null;
    }
}
