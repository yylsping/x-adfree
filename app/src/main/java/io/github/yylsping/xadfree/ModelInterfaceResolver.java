package io.github.yylsping.xadfree;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.MethodData;

/**
 * Locates the polymorphic URT timeline-item root interface by structural
 * fingerprint instead of by semantic class name.
 *
 * <p>X 12.17.0 shipped the model layer unobfuscated, so the semantic name
 * {@code com.x.models.timelines.items.UrtTimelineItem} was a usable anchor.
 * From 12.48.0 the whole model package is obfuscated and that name no longer
 * resolves, which silently disabled every name-based accessor lookup.
 *
 * <p>This resolver keeps the semantic name as the first (cheapest) path and
 * falls back to a structural fingerprint that survives renaming:
 *
 * <pre>
 *   - interface in the model items package
 *   - exactly three abstract methods
 *   - return shapes: String / long / a single model reference type
 *   - implemented by many concrete entries
 * </pre>
 *
 * <p>Several candidate interfaces can satisfy the shape, so candidates are
 * ranked by implementation count and the winner is only returned when it is
 * unambiguous. An ambiguous or empty result yields {@code null}, which the
 * caller treats as fail-open.
 */
final class ModelInterfaceResolver {
    /** Package that hosts the timeline item model hierarchy. */
    static final String ITEMS_PACKAGE = "com.x.models.timelines.items";
    /** Legacy unobfuscated name; still tried first because it is exact. */
    static final String SEMANTIC_NAME = ITEMS_PACKAGE + ".UrtTimelineItem";

    /** A real timeline hierarchy has many concrete entry types. */
    static final int MIN_IMPLEMENTATIONS = 6;
    /** Minimum gap between the top two candidates to accept without a probe. */
    static final int MIN_IMPLEMENTATION_GAP = 3;

    private static final int ACC_STATIC = 0x0008;
    private static final int ACC_INTERFACE = 0x0200;
    private static final int ACC_ABSTRACT = 0x0400;

    private final DexKitBridge bridge;
    private final ClassLoader loader;
    private final ModuleLog log;

    ModelInterfaceResolver(DexKitBridge bridge, ClassLoader loader, ModuleLog log) {
        this.bridge = bridge;
        this.loader = loader;
        this.log = log;
    }

    /** Semantic name first, structural fingerprint second. Null = unresolved. */
    Class<?> resolve() {
        Class<?> semantic = loadSemanticName();
        if (semantic != null) {
            log.info("resolver target=model.urtItemInterface path=semantic_name"
                    + " descriptor=" + DescriptorUtils.classDescriptorOf(semantic));
            return semantic;
        }
        Class<?> structural = resolveStructural();
        if (structural != null) {
            log.info("resolver target=model.urtItemInterface path=structural_fingerprint"
                    + " descriptor=" + DescriptorUtils.classDescriptorOf(structural));
            return structural;
        }
        log.info("resolver target=model.urtItemInterface path=all unresolved failOpen=true");
        return null;
    }

    private Class<?> loadSemanticName() {
        try {
            Class<?> type = Class.forName(SEMANTIC_NAME, false, loader);
            if (type.isInterface() && accessorShapeAcceptable(type)) {
                return type;
            }
            log.info("resolver target=model.urtItemInterface path=semantic_name"
                    + " rejected=shape");
            return null;
        } catch (Throwable throwable) {
            log.info("resolver target=model.urtItemInterface path=semantic_name"
                    + " unavailable reason=" + throwable.getClass().getSimpleName());
            return null;
        }
    }

    private Class<?> resolveStructural() {
        List<Candidate> candidates = new ArrayList<>();
        try {
            // Query interfaces only, and require the three abstract accessors
            // in the query itself: asking DexKit for each candidate's methods
            // separately means a full dex scan per candidate, which is far too
            // slow inside the app process.
            ClassDataList raw = bridge.findClass(FindClass.create()
                    .searchPackages(ITEMS_PACKAGE)
                    .matcher(ClassMatcher.create()
                            .modifiers(ACC_INTERFACE,
                                    org.luckypray.dexkit.query.enums.MatchType.Contains)
                            .methodCount(3, 4)));
            log.info("resolver target=model.urtItemInterface entry=structural hits="
                    + raw.size());

            Map<String, Integer> implementationCounts = buildImplementationIndex();

            for (ClassData data : raw) {
                try {
                    if (!dexShapeAcceptable(data)) {
                        log.info("resolver target=model.urtItemInterface candidate="
                                + data.getDescriptor() + " rejected=shape");
                        continue;
                    }
                    int implementations = implementationCounts.getOrDefault(
                            data.getDescriptor(), 0);
                    if (implementations < MIN_IMPLEMENTATIONS) {
                        log.info("resolver target=model.urtItemInterface candidate="
                                + data.getDescriptor() + " rejected=fewImplementations"
                                + " count=" + implementations);
                        continue;
                    }
                    candidates.add(new Candidate(data, implementations));
                } catch (Throwable ignored) {
                    // Unreadable candidate: skip, never fatal.
                }
            }
        } catch (Throwable throwable) {
            log.error("resolver target=model.urtItemInterface entry=structural"
                    + " queryFailed reason=" + throwable.getClass().getSimpleName()
                    + " message=" + throwable.getMessage(), throwable);
            return null;
        }

        if (candidates.isEmpty()) {
            log.info("resolver target=model.urtItemInterface entry=structural"
                    + " rejected=noShapedCandidate");
            return null;
        }
        candidates.sort(Comparator.comparingInt((Candidate c) -> c.implementations)
                .reversed());
        if (candidates.size() > 1
                && candidates.get(0).implementations
                - candidates.get(1).implementations < MIN_IMPLEMENTATION_GAP) {
            log.info("resolver target=model.urtItemInterface entry=structural"
                    + " rejected=ambiguous top=" + candidates.get(0).implementations
                    + " second=" + candidates.get(1).implementations);
            return null;
        }
        Candidate winner = candidates.get(0);
        try {
            Class<?> type = winner.data.getInstance(loader);
            if (type == null || !type.isInterface()) {
                log.info("resolver target=model.urtItemInterface entry=structural"
                        + " rejected=winnerNotInterface");
                return null;
            }
            log.info("resolver target=model.urtItemInterface entry=structural"
                    + " candidateCount=" + candidates.size()
                    + " implementations=" + winner.implementations);
            return type;
        } catch (Throwable throwable) {
            log.info("resolver target=model.urtItemInterface entry=structural"
                    + " winnerLoadFailed reason=" + throwable.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * The root interface exposes entryId (String), sortIndex (long) and a
     * client-event reference. Obfuscation renames the methods but cannot
     * change these return shapes, so the shape is the fingerprint.
     */
    private boolean dexShapeAcceptable(ClassData data) {
        List<MethodData> abstracts = new ArrayList<>();
        for (MethodData method : data.getMethods()) {
            int modifiers = method.getModifiers();
            boolean isAbstract = (modifiers & ACC_ABSTRACT) != 0;
            boolean isStatic = (modifiers & ACC_STATIC) != 0;
            if (isAbstract && !isStatic && method.getParamCount() == 0) {
                abstracts.add(method);
            }
        }
        if (abstracts.size() != 3) {
            return false;
        }
        boolean hasString = false;
        boolean hasLong = false;
        boolean hasReference = false;
        for (MethodData method : abstracts) {
            String returnType = method.getReturnTypeName();
            if ("java.lang.String".equals(returnType)) {
                hasString = true;
            } else if ("long".equals(returnType)) {
                hasLong = true;
            } else if (!isPrimitiveName(returnType)) {
                hasReference = true;
            }
        }
        return hasString && hasLong && hasReference;
    }

    private static boolean isPrimitiveName(String name) {
        return "void".equals(name) || "boolean".equals(name) || "byte".equals(name)
                || "char".equals(name) || "short".equals(name) || "int".equals(name)
                || "long".equals(name) || "float".equals(name) || "double".equals(name);
    }

    /**
     * The root interface exposes entryId (String), sortIndex (long) and a
     * client-event reference. Obfuscation renames the methods but cannot
     * change these return shapes, so the shape is the fingerprint.
     */
    private boolean accessorShapeAcceptable(Class<?> type) {
        Method[] methods = type.getDeclaredMethods();
        List<Method> abstracts = new ArrayList<>();
        for (Method method : methods) {
            if (Modifier.isAbstract(method.getModifiers())
                    && method.getParameterCount() == 0
                    && !Modifier.isStatic(method.getModifiers())) {
                abstracts.add(method);
            }
        }
        if (abstracts.size() != 3) {
            return false;
        }
        boolean hasString = false;
        boolean hasLong = false;
        boolean hasReference = false;
        for (Method method : abstracts) {
            Class<?> returnType = method.getReturnType();
            if (returnType == String.class) {
                hasString = true;
            } else if (returnType == long.class) {
                hasLong = true;
            } else if (!returnType.isPrimitive()) {
                hasReference = true;
            }
        }
        return hasString && hasLong && hasReference;
    }

    /**
     * Builds an interface-descriptor -> implementor-count index in a single
     * pass over the model package. Purely dex level: nothing is loaded.
     */
    private Map<String, Integer> buildImplementationIndex() {
        Map<String, Integer> counts = new HashMap<>();
        try {
            ClassDataList packageClasses = bridge.findClass(FindClass.create()
                    .searchPackages(ITEMS_PACKAGE)
                    .matcher(ClassMatcher.create()));
            for (ClassData data : packageClasses) {
                try {
                    for (ClassData implemented : data.getInterfaces()) {
                        counts.merge(implemented.getDescriptor(), 1, Integer::sum);
                    }
                } catch (Throwable ignored) {
                    // Unreadable class: skip.
                }
            }
            log.info("resolver target=model.urtItemInterface implementations"
                    + " indexBuilt classes=" + packageClasses.size()
                    + " interfaces=" + counts.size());
        } catch (Throwable throwable) {
            log.info("resolver target=model.urtItemInterface implementations"
                    + " indexFailed reason=" + throwable.getClass().getSimpleName()
                    + " message=" + throwable.getMessage());
        }
        return counts;
    }

    /**
     * Accessor names for the resolved interface, discovered by shape rather
     * than by name. Returned in the fixed order
     * {@code [entryId, sortIndex, clientEventInfo]}; a slot is null when the
     * shape is missing.
     */
    static Accessors accessorsOf(Class<?> modelInterface) {
        if (modelInterface == null) {
            return new Accessors(null, null, null);
        }
        Method entryId = null;
        Method sortIndex = null;
        Method clientEventInfo = null;
        for (Method method : modelInterface.getDeclaredMethods()) {
            if (method.getParameterCount() != 0
                    || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Class<?> returnType = method.getReturnType();
            if (returnType == String.class && entryId == null) {
                entryId = method;
            } else if (returnType == long.class && sortIndex == null) {
                sortIndex = method;
            } else if (!returnType.isPrimitive() && clientEventInfo == null) {
                clientEventInfo = method;
            }
        }
        return new Accessors(entryId, sortIndex, clientEventInfo);
    }

    /** Names of the three accessors, for logging and accessor plans. */
    static final class Accessors {
        final Method entryId;
        final Method sortIndex;
        final Method clientEventInfo;

        Accessors(Method entryId, Method sortIndex, Method clientEventInfo) {
            this.entryId = entryId;
            this.sortIndex = sortIndex;
            this.clientEventInfo = clientEventInfo;
        }

        boolean complete() {
            return entryId != null && sortIndex != null && clientEventInfo != null;
        }

        String describe() {
            return "entryId=" + nameOf(entryId)
                    + " sortIndex=" + nameOf(sortIndex)
                    + " clientEventInfo=" + nameOf(clientEventInfo);
        }

        private static String nameOf(Method method) {
            return method == null ? "none" : method.getName();
        }

        Set<String> names() {
            Set<String> names = new LinkedHashSet<>();
            if (entryId != null) {
                names.add(entryId.getName());
            }
            if (sortIndex != null) {
                names.add(sortIndex.getName());
            }
            if (clientEventInfo != null) {
                names.add(clientEventInfo.getName());
            }
            return names;
        }
    }

    private static final class Candidate {
        final ClassData data;
        final int implementations;

        Candidate(ClassData data, int implementations) {
            this.data = data;
            this.implementations = implementations;
        }
    }
}
