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
    private static final Pattern FIRST_PAGE_QUERY = Pattern.compile(
            "(?i)(?:^|&)(?:(?:current)?page(?:index|no|num|number)?=0*1|offset=0+)(?:&|$)");
    private static final Pattern LATER_PAGE_QUERY = Pattern.compile(
            "(?i)(?:^|&)(?:(?:current)?page(?:index|no|num|number)?=0*(?:[2-9]|[1-9]\\d+)|offset=0*[1-9]\\d*"
                    + "|(?:cursor|pageToken|nextCursor|nextPageToken)=[^&]+)(?:&|$)");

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

    public static ExpectationSnapshot parseExpectationLists(JsonNode envelope, JsonNode payload,
                                                            String url, List<JsonNode> explicitArrays,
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
            Pagination pagination = paginationOf(envelope, payload, array);
            boolean first = FIRST_PAGE_QUERY.matcher(query(url)).find() || pagination.firstPage();
            boolean complete = items.size() == array.size() && !notFirstPage(url) && pagination.isSinglePage()
                    && (pagination.pageSize() == null || array.size() <= pagination.pageSize())
                    && pagination.confirmsEnd(items.size(), first);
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

    public record FavoriteApiPage(List<PlatformFavoriteItem> items, boolean allRowsParsed, Pagination pagination) {
        public Integer total() {
            return pagination.total();
        }

        public boolean confirmsEnd(int rowsRead, boolean knownStart) {
            return allRowsParsed && pagination.confirmsEnd(rowsRead, knownStart);
        }

        public boolean hasMoreThan(int rowsRead) {
            return pagination.more() || (total() != null && total() > rowsRead);
        }
    }

    public record FavoriteSnapshot(List<PlatformFavoriteItem> items, boolean truncated, boolean confirmedApiOk) {}

    public static FavoriteApiPage favoritePage(JsonNode envelope, JsonNode payload, JsonNode rows,
                                               List<PlatformFavoriteItem> items) {
        long keys = items.stream().map(PlatformFavoriteItem::externalJobKey).distinct().count();
        return new FavoriteApiPage(items, keys == rows.size(), paginationOf(envelope, payload, rows));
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
            boolean singlePage = page.pagination().isSinglePage() && !notFirstPage(capture.url());
            truncated |= !singlePage;
            boolean first = FIRST_PAGE_QUERY.matcher(query(capture.url())).find() || page.pagination().firstPage();
            if (!singlePage || !page.confirmsEnd(pageKeys.size(), first)) {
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

    private static boolean notFirstPage(String url) {
        return LATER_PAGE_QUERY.matcher(query(url)).find();
    }

    private static String query(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            String query = URI.create(url).getQuery();
            return query == null ? "" : query;
        } catch (IllegalArgumentException ignored) {
            int q = url.indexOf('?');
            if (q < 0 || q + 1 >= url.length()) return "";
            int hash = url.indexOf('#', q + 1);
            return hash >= 0 ? url.substring(q + 1, hash) : url.substring(q + 1);
        }
    }

    public record Pagination(Integer total, Integer totalPages, Integer pageNumber, Integer pageSize, boolean offset,
                             boolean more, boolean lastPage, boolean consistent) {
        boolean firstPage() {
            return Integer.valueOf(1).equals(pageNumber) && !offset;
        }

        boolean isSinglePage() {
            return !offset && (pageNumber == null || pageNumber <= 1) && (totalPages == null || totalPages <= 1);
        }

        boolean confirmsEnd(int rowsRead, boolean knownStart) {
            if (!consistent || more || (total != null && total != rowsRead)) return false;
            if (total != null) return true;
            // 只有页容量（即使未填满）不能证明服务端给出了整份清单。
            return (knownStart && lastPage) || (totalPages != null && totalPages <= 1
                    && (pageSize == null || rowsRead <= pageSize));
        }
    }

    private static Pagination paginationOf(JsonNode envelope, JsonNode payload, JsonNode rows) {
        List<JsonNode> lineage = new ArrayList<>();
        boolean knownLineage = findLineage(envelope, rows, lineage);
        if (!knownLineage) {
            lineage.add(envelope);
            if (payload != envelope) lineage.add(payload);
        }
        List<JsonNode> metadata = new ArrayList<>(lineage);
        for (JsonNode node : lineage) {
            for (String wrapper : List.of("pagination", "pageInfo", "page", "paging")) {
                JsonNode child = getFieldIgnoreCase(node, wrapper);
                if (child != null && child.isObject()) metadata.add(child);
            }
        }
        Set<Integer> totals = new LinkedHashSet<>();
        Set<Integer> pages = new LinkedHashSet<>();
        Set<Integer> positions = new LinkedHashSet<>();
        Set<Integer> pageSizes = new LinkedHashSet<>();
        Set<Boolean> nextFlags = new LinkedHashSet<>();
        boolean offset = false;
        boolean cursor = false;
        boolean valid = knownLineage;
        for (JsonNode node : metadata) {
            if (node == null || !node.isObject()) continue;
            for (var field : node.properties()) {
                JsonNode value = field.getValue();
                String key = field.getKey().toLowerCase(java.util.Locale.ROOT);
                switch (key) {
                    case "total", "totalcount" -> valid &= collectNumber(value, totals);
                    case "totalpages", "pagecount" -> valid &= collectNumber(value, pages);
                    case "page", "pageno", "pagenum", "pagenumber", "pageindex", "currentpage" -> {
                        if (!value.isObject()) valid &= collectNumber(value, positions);
                    }
                    case "pagesize" -> valid &= collectNumber(value, pageSizes);
                    case "offset" -> {
                        Set<Integer> values = new LinkedHashSet<>();
                        valid &= collectNumber(value, values);
                        offset |= values.stream().anyMatch(n -> n > 0);
                    }
                    case "hasmore", "hasnextpage", "hasnext" -> {
                        Boolean next = PlatformWebReadUtils.explicitBoolean(value);
                        valid &= next != null;
                        if (next != null) nextFlags.add(next);
                    }
                    case "nextcursor", "nextpagetoken" -> cursor |= !value.isNull()
                            && (!value.isValueNode() || !value.asText().isBlank());
                    default -> {}
                }
            }
        }
        Integer position = first(positions);
        Integer count = first(pages);
        boolean more = cursor || nextFlags.contains(true)
                || (position != null && position > 0 && count != null && position < count);
        boolean last = nextFlags.contains(false) || (position != null && position > 0 && position.equals(count));
        return new Pagination(first(totals), count, position, first(pageSizes), offset, more, last,
                valid && totals.size() <= 1 && pages.size() <= 1 && positions.size() <= 1
                        && pageSizes.size() <= 1 && nextFlags.size() <= 1);
    }

    private static boolean findLineage(JsonNode node, JsonNode target, List<JsonNode> lineage) {
        if (node == null) return false;
        lineage.add(node);
        if (node == target) return true;
        for (JsonNode child : node) {
            if (findLineage(child, target, lineage)) return true;
        }
        lineage.removeLast();
        return false;
    }

    private static boolean collectNumber(JsonNode value, Set<Integer> out) {
        String text = value.asText();
        if (!text.matches("\\d{1,9}")) return false;
        out.add(Integer.valueOf(text));
        return true;
    }

    private static Integer first(Set<Integer> values) {
        return values.isEmpty() ? null : values.iterator().next();
    }
}
