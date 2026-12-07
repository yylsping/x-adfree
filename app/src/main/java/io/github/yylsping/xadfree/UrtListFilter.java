package io.github.yylsping.xadfree;

import java.util.ArrayList;
import java.util.List;

/**
 * Filters promoted URT entries and allocates a replacement only after the
 * first confirmed match. UNKNOWN verdicts always pass through (fail-open);
 * only AD verdicts are removed.
 */
final class UrtListFilter {
    private final AdDetector detector;
    private volatile ModuleLog log;

    UrtListFilter(AdDetector detector) {
        this(detector, null);
    }

    UrtListFilter(AdDetector detector, ModuleLog log) {
        this.detector = detector;
        this.log = log;
    }

    void setLog(ModuleLog log) {
        this.log = log;
    }

    List<?> filter(List<?> incoming) {
        ArrayList<Object> filtered = null;
        int size = incoming.size();
        for (int index = 0; index < size; index++) {
            Object entry = incoming.get(index);
            if (detector.isModule(entry)) {
                List<?> nested = detector.moduleItemsOf(entry);
                if (nested != null && !nested.isEmpty()) {
                    ModuleFilterOutcome modOutcome = filterModuleItems(entry, nested);
                    if (modOutcome.dropEntireModule) {
                        if (filtered == null) {
                            filtered = copyPrefix(incoming, index, size - 1);
                        }
                        continue;
                    }
                    if (modOutcome.replacement != null) {
                        if (filtered == null) {
                            filtered = copyPrefix(incoming, index, size);
                        }
                        filtered.add(modOutcome.replacement);
                        continue;
                    }
                    if (filtered != null) {
                        filtered.add(entry);
                    }
                    continue;
                }
            }
            AdDetector.DetectionResult result = detector.detect(entry);
            if (result.verdict == AdDetector.Verdict.AD) {
                if (filtered == null) {
                    filtered = copyPrefix(incoming, index, size - 1);
                }
            } else {
                if (filtered != null) {
                    filtered.add(entry);
                }
                traceKept(entry, result);
            }
        }
        return filtered == null ? incoming : filtered;
    }

    private static ArrayList<Object> copyPrefix(List<?> incoming, int endExclusive, int capacity) {
        ArrayList<Object> out = new ArrayList<>(Math.max(0, capacity));
        for (int prefix = 0; prefix < endExclusive; prefix++) {
            out.add(incoming.get(prefix));
        }
        return out;
    }

    private ModuleFilterOutcome filterModuleItems(Object module, List<?> nested) {
        ArrayList<Object> kept = null;
        int nestedSize = nested.size();
        for (int i = 0; i < nestedSize; i++) {
            Object modItem = nested.get(i);
            Object inner = detector.moduleInnerItemOf(modItem);
            boolean isAd = inner != null && detector.detect(inner).verdict == AdDetector.Verdict.AD;
            if (isAd) {
                if (kept == null) {
                    kept = copyPrefix(nested, i, nestedSize - 1);
                }
            } else if (kept != null) {
                kept.add(modItem);
            }
        }
        if (kept == null) {
            return ModuleFilterOutcome.UNCHANGED;
        }
        if (kept.isEmpty()) {
            return ModuleFilterOutcome.DROP;
        }
        Object rebuilt = detector.rebuildModuleWithoutAds(module, kept);
        return rebuilt != null
                ? new ModuleFilterOutcome(false, rebuilt)
                : ModuleFilterOutcome.UNCHANGED;
    }

    private static final class ModuleFilterOutcome {
        static final ModuleFilterOutcome UNCHANGED = new ModuleFilterOutcome(false, null);
        static final ModuleFilterOutcome DROP = new ModuleFilterOutcome(true, null);

        final boolean dropEntireModule;
        final Object replacement;

        ModuleFilterOutcome(boolean dropEntireModule, Object replacement) {
            this.dropEntireModule = dropEntireModule;
            this.replacement = replacement;
        }
    }

    /**
     * Logs entries that were kept although they carry ad-related evidence.
     * A single line per suspicious entry is cheap and is exactly what is
     * needed to diagnose an ad that slipped through.
     */
    private void traceKept(Object entry, AdDetector.DetectionResult result) {
        if (log == null || entry == null) {
            return;
        }
        try {
            Class<?> type = entry.getClass();
            boolean promotedCarrier = false;
            Class<?> promotedType = detector.promotedMetadataType();
            if (promotedType != null) {
                for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                    if (promotedType.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        if (field.get(entry) != null) {
                            promotedCarrier = true;
                            break;
                        }
                    }
                }
            }
            boolean promotedEntryId = false;
            Object id = detector.entryIdOf(entry);
            if (id != null && AdDetector.isPromotedEntryId(id.toString())) {
                promotedEntryId = true;
            }
            if (!promotedCarrier && !promotedEntryId) {
                return;
            }
            log.info("detector keptSuspicious class=" + type.getName()
                    + " verdict=" + result.verdict
                    + " score=" + result.score
                    + " evidence=" + result.evidence
                    + " promotedCarrier=" + promotedCarrier
                    + " promotedEntryId=" + promotedEntryId
                    + " entryId=" + describeEntryId(entry)
                    + " fields=" + describeFields(entry));
        } catch (Throwable ignored) {
            // Diagnostics must never affect filtering.
        }
    }

    private String describeEntryId(Object entry) {
        Object id = detector.entryIdOf(entry);
        if (id == null) {
            AdDetector.InspectionPlan plan = detector.planOf(entry.getClass());
            if (plan != null && plan.entryId != null
                    && plan.entryId.getDeclaringClass().isInstance(entry)) {
                try {
                    id = plan.entryId.invoke(entry);
                } catch (Throwable ignored) {
                    id = null;
                }
            }
        }
        return String.valueOf(id);
    }

    /** Field type summary, to spot an unknown promoted-metadata carrier. */
    private String describeFields(Object entry) {
        StringBuilder out = new StringBuilder();
        try {
            for (java.lang.reflect.Field field : entry.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (out.length() > 0) {
                    out.append(',');
                }
                out.append(field.getName()).append(':')
                        .append(field.getType().getSimpleName());
            }
        } catch (Throwable ignored) {
            return "unreadable";
        }
        return out.toString();
    }
}
