package io.github.yylsping.xadfree;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;

/**
 * Locates the promoted-metadata model class.
 *
 * <p>X 12.17.0 exposed {@code com.x.models.TimelinePromotedMetadata} by name.
 * From 12.48.0 that class descriptor no longer exists, but the data class
 * still builds its {@code toString()} from the original type name, so
 * {@code "TimelinePromotedMetadata(impressionId="} remains a unique dex
 * string. The class owning that string is the promoted-metadata model.
 *
 * <p>The semantic name is tried first; the toString marker is the fallback.
 * A missing result leaves the detector on its other evidence paths
 * (entry-id prefix, nested promoted metadata), never a hard failure.
 */
final class PromotedMetadataResolver {
    static final String SEMANTIC_NAME = "com.x.models.TimelinePromotedMetadata";
    /** Unique toString() prefix of the promoted-metadata data class. */
    static final String TO_STRING_MARKER = "TimelinePromotedMetadata(impressionId=";
    /** Package hosting the model classes. */
    static final String MODEL_PACKAGE = "com.x.models";

    private static final int ACC_INTERFACE = 0x0200;

    private final DexKitBridge bridge;
    private final ClassLoader loader;
    private final ModuleLog log;

    PromotedMetadataResolver(DexKitBridge bridge, ClassLoader loader, ModuleLog log) {
        this.bridge = bridge;
        this.loader = loader;
        this.log = log;
    }

    /** Semantic name first, toString marker second. Null = unresolved. */
    Class<?> resolve() {
        Class<?> semantic = loadSemanticName();
        if (semantic != null) {
            log.info("resolver target=model.promotedMetadata path=semantic_name"
                    + " descriptor=" + DescriptorUtils.classDescriptorOf(semantic));
            return semantic;
        }
        Class<?> byMarker = resolveByToStringMarker();
        if (byMarker != null) {
            log.info("resolver target=model.promotedMetadata path=toStringMarker"
                    + " descriptor=" + DescriptorUtils.classDescriptorOf(byMarker));
            return byMarker;
        }
        log.info("resolver target=model.promotedMetadata path=all unresolved failOpen=true");
        return null;
    }

    private Class<?> loadSemanticName() {
        try {
            return Class.forName(SEMANTIC_NAME, false, loader);
        } catch (Throwable throwable) {
            log.info("resolver target=model.promotedMetadata path=semantic_name"
                    + " unavailable reason=" + throwable.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Finds the class whose toString() carries the promoted-metadata marker.
     * Everything is decided at dex level: loading candidates to inspect them
     * would cost seconds and trip the bootstrap watchdog.
     */
    private Class<?> resolveByToStringMarker() {
        return findNonInterfaceByString(
                bridge, loader, log, MODEL_PACKAGE, TO_STRING_MARKER, "model.promotedMetadata");
    }

    /**
     * Shared dex-level lookup for concrete classes identified by a unique
     * string anchor (such as a Kotlin data class {@code toString()} prefix).
     * When multiple classes match, prefers the concrete class with the most
     * fields. Returns {@code null} on failure or missing match.
     */
    static Class<?> findNonInterfaceByString(DexKitBridge bridge,
                                             ClassLoader loader,
                                             ModuleLog log,
                                             String pkg,
                                             String marker,
                                             String targetKey) {
        try {
            ClassDataList raw = bridge.findClass(FindClass.create()
                    .searchPackages(pkg)
                    .matcher(ClassMatcher.create().usingStrings(marker)));
            ClassData best = null;
            int bestFields = -1;
            boolean tiedBest = false;
            for (ClassData data : raw) {
                try {
                    if ((data.getModifiers() & ACC_INTERFACE) != 0) {
                        continue;
                    }
                    int fields = data.getFields().size();
                    if (fields > bestFields) {
                        bestFields = fields;
                        best = data;
                        tiedBest = false;
                    } else if (fields == bestFields) {
                        tiedBest = true;
                    }
                } catch (Throwable ignored) {
                    // Unreadable candidate: skip.
                }
            }
            if (best == null || tiedBest) {
                log.info("resolver target=" + targetKey + " entry=toStringMarker"
                        + " hits=" + raw.size()
                        + " rejected=" + (best == null ? "noCandidate" : "ambiguous"));
                return null;
            }
            log.info("resolver target=" + targetKey + " entry=toStringMarker"
                    + " descriptor=" + best.getDescriptor() + " fields=" + bestFields);
            return best.getInstance(loader);
        } catch (Throwable throwable) {
            log.error("resolver target=" + targetKey + " entry=toStringMarker"
                    + " queryFailed reason=" + throwable.getClass().getSimpleName()
                    + " message=" + throwable.getMessage(), throwable);
            return null;
        }
    }
}
