package io.github.yylsping.xadfree;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Filters promoted URT entries and allocates a replacement only after the
 * first confirmed match. UNKNOWN verdicts always pass through (fail-open);
 * only AD verdicts are removed.
 */
final class UrtListFilter {
    private final AdDetector detector;

    UrtListFilter(AdDetector detector) {
        this.detector = detector;
    }

    List<?> filter(List<?> incoming) {
        return filter(incoming, null);
    }

    List<?> filter(List<?> incoming, Predicate<Object> keepPredicate) {
        ArrayList<Object> filtered = null;
        int size = incoming.size();
        for (int index = 0; index < size; index++) {
            Object entry = incoming.get(index);
            if (keepPredicate != null && keepPredicate.test(entry)) {
                if (filtered != null) {
                    filtered.add(entry);
                }
                continue;
            }
            if (detector.isModule(entry)) {
                boolean moduleOwnAd = detector.detectOwn(entry).verdict == AdDetector.Verdict.AD;
                List<?> nested = detector.moduleItemsOf(entry);
                if (moduleOwnAd) {
                    if (nested != null && !nested.isEmpty() && keepPredicate != null) {
                        ModuleFilterOutcome focalOnly = retainProtectedItemsOnly(entry, nested, keepPredicate);
                        if (focalOnly.replacement != null) {
                            if (filtered == null) {
                                filtered = copyPrefix(incoming, index, size);
                            }
                            filtered.add(focalOnly.replacement);
                            continue;
                        }
                        if (!focalOnly.dropEntireModule) {
                            if (filtered != null) {
                                filtered.add(entry);
                            }
                            continue;
                        }
                    }
                    if (filtered == null) {
                        filtered = copyPrefix(incoming, index, size - 1);
                    }
                    continue;
                }
                if (nested != null && !nested.isEmpty()) {
                    ModuleFilterOutcome modOutcome = filterModuleItems(entry, nested, keepPredicate);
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
                }
                if (filtered != null) {
                    filtered.add(entry);
                }
                continue;
            }
            AdDetector.DetectionResult result = detector.detect(entry);
            if (result.verdict == AdDetector.Verdict.AD) {
                if (filtered == null) {
                    filtered = copyPrefix(incoming, index, size - 1);
                }
            } else if (filtered != null) {
                filtered.add(entry);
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

    private ModuleFilterOutcome filterModuleItems(Object module, List<?> nested,
                                                  Predicate<Object> keepPredicate) {
        ArrayList<Object> kept = null;
        int nestedSize = nested.size();
        for (int i = 0; i < nestedSize; i++) {
            Object modItem = nested.get(i);
            Object inner = detector.moduleInnerItemOf(modItem);
            boolean protectedItem = inner != null && keepPredicate != null
                    && keepPredicate.test(inner);
            boolean isAd = !protectedItem && inner != null
                    && detector.detect(inner).verdict == AdDetector.Verdict.AD;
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

    private ModuleFilterOutcome retainProtectedItemsOnly(Object module, List<?> nested,
                                                         Predicate<Object> keepPredicate) {
        ArrayList<Object> kept = new ArrayList<>(1);
        for (Object modItem : nested) {
            Object inner = detector.moduleInnerItemOf(modItem);
            if (inner != null && keepPredicate.test(inner)) {
                kept.add(modItem);
            }
        }
        if (kept.isEmpty()) {
            return ModuleFilterOutcome.DROP;
        }
        if (kept.size() == nested.size()) {
            return ModuleFilterOutcome.UNCHANGED;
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
}
