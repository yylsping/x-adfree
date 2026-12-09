package io.github.yylsping.xadfree;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tri-state advertisement detection for URT entry objects.
 *
 * <p>Detection is semantic, never name-based alone: promoted metadata accessors,
 * promoted entry-id prefixes, nested event-summary/trend/module promoted
 * metadata, and (when resolved) the app's own isAd predicate all contribute
 * score. Class-name tokens only ever add a bonus that cannot reach the AD
 * threshold by itself. Reflection failures on expected accessors yield
 * UNKNOWN, and UNKNOWN content is always passed through (fail-open).
 *
 * <p>The app's own boolean helper is never trusted blindly (P0-3): until a
 * runtime semantic witness correlates it with independent evidence on real
 * items it only contributes a supporting weight below the AD threshold, and a
 * contradicting helper is disabled entirely. Correlation uses verdicts only —
 * no tweet content is recorded.
 */
final class AdDetector {
    enum Verdict { AD, NOT_AD, UNKNOWN }

    static final class DetectionResult {
        final Verdict verdict;
        final int score;
        final String evidence;

        DetectionResult(Verdict verdict, int score, String evidence) {
            this.verdict = verdict;
            this.score = score;
            this.evidence = evidence;
        }
    }

    interface ErrorReporter {
        void report(Class<?> modelClass, Throwable error);
    }

    /** Lifecycle notifications for the app-helper semantic witness (P0-3). */
    interface AdHelperWitnessListener {
        void onAdHelperVerified(String evidenceSummary);

        void onAdHelperDisabled(String reason);
    }

    /** Semantic-witness lifecycle of the injected app helper. */
    enum HelperWitnessState { ABSENT, UNVERIFIED, VERIFIED, DISABLED }

    private static final int MAX_NESTING_DEPTH = 8;
    private static final int AD_THRESHOLD = 40;
    /** Below the threshold: an unverified helper can never delete alone (P0-3). */
    static final int APP_HELPER_WEIGHT_UNVERIFIED = 20;
    /** Full strong weight, unlocked only after semantic verification. */
    static final int APP_HELPER_WEIGHT_VERIFIED = 45;
    /** Samples needed before the semantic witness may verify the helper. */
    static final int HELPER_MIN_SAMPLES = 12;
    /** Contradictions tolerated before the helper is disabled. */
    static final int HELPER_MAX_CONTRADICTIONS = 1;
    private static final Boolean PRESENT = Boolean.TRUE;

    private final ConcurrentMap<Class<?>, InspectionPlan> plans = new ConcurrentHashMap<>();
    private final ErrorReporter errorReporter;
    private final AtomicLong inspectedCount = new AtomicLong();
    private final AtomicLong adCount = new AtomicLong();

    /** The app's own static isAd(modelInterface) predicate, when resolved. */
    private volatile Method appIsAd;

    /** Optional shape check: elements may implement the model interface. */
    private volatile Class<?> modelInterface;

    /**
     * Accessors of the resolved model interface, discovered by shape. Lets
     * the detector read entryId on obfuscated model layers where the semantic
     * accessor name no longer exists.
     */
    private volatile Method shapeEntryId;
    private volatile Method shapeSortIndex;
    private volatile Method shapeClientEventInfo;

    /** Promoted-metadata value type, located by its toString() marker. */
    private volatile Class<?> promotedMetadataType;
    /** Module container & item wrapper classes, located by their toString() markers. */
    private volatile Class<?> moduleClass;
    private volatile Class<?> moduleItemClass;

    private final AdHelperWitnessListener helperListener;
    private final Object helperLock = new Object();
    private HelperWitnessState helperState = HelperWitnessState.ABSENT;
    private int helperAgreePositive;
    private int helperAgreeNegative;
    private int helperContradictions;
    private int helperSamples;

    AdDetector(ErrorReporter errorReporter) {
        this(errorReporter, null);
    }

    AdDetector(ErrorReporter errorReporter, AdHelperWitnessListener helperListener) {
        this.errorReporter = errorReporter;
        this.helperListener = helperListener;
    }

    void setAppIsAd(Method method) {
        this.appIsAd = method;
        synchronized (helperLock) {
            helperState = method == null
                    ? HelperWitnessState.ABSENT : HelperWitnessState.UNVERIFIED;
            helperAgreePositive = 0;
            helperAgreeNegative = 0;
            helperContradictions = 0;
            helperSamples = 0;
        }
    }

    void setModelInterface(Class<?> type) {
        this.modelInterface = type;
        ModelInterfaceResolver.Accessors accessors =
                ModelInterfaceResolver.accessorsOf(type);
        this.shapeEntryId = accessors.entryId;
        this.shapeSortIndex = accessors.sortIndex;
        this.shapeClientEventInfo = accessors.clientEventInfo;
        // Same reason as the promoted type: stale plans would keep using the
        // name-based accessors that no longer exist.
        plans.clear();
    }

    /** The promoted-metadata value type, resolved from the app's own model. */
    void setPromotedMetadataType(Class<?> type) {
        this.promotedMetadataType = type;
        // Plans built before the type was known carry no type-based accessor,
        // so they must be rebuilt or every entry keeps scoring zero.
        plans.clear();
    }

    /** True when the given type is the app's promoted-metadata model. */
    boolean isPromotedMetadataType(Class<?> type) {
        Class<?> promoted = promotedMetadataType;
        return promoted != null && promoted.isAssignableFrom(type);
    }

    /** The resolved promoted-metadata type, or null when unresolved. */
    Class<?> promotedMetadataType() {
        return promotedMetadataType;
    }

    /** True when {@code obj} exposes non-null promoted metadata via getter or field. */
    boolean hasPromotedMetadata(Object obj) {
        if (obj == null) {
            return false;
        }
        InspectionPlan plan = planFor(obj.getClass());
        try {
            if (invoke(plan.promotedMetadata, obj) != null) {
                return true;
            }
            if (invoke(plan.promotedByType, obj) != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return plan.readPromotedField(obj) != null;
    }

    /** Configures module container & item types for nested timeline module inspection. */
    void setModuleTypes(Class<?> moduleClass, Class<?> moduleItemClass) {
        this.moduleClass = moduleClass;
        this.moduleItemClass = moduleItemClass;
        plans.clear();
    }

    boolean isModule(Object entry) {
        if (entry == null) {
            return false;
        }
        Class<?> mod = moduleClass;
        if (mod != null && mod.isInstance(entry)) {
            return true;
        }
        InspectionPlan plan = planFor(entry.getClass());
        return plan.items != null || plan.itemsByType != null || plan.itemsField != null;
    }

    List<?> moduleItemsOf(Object module) {
        if (module == null) {
            return null;
        }
        InspectionPlan plan = planFor(module.getClass());
        try {
            Object items = invoke(plan.items, module);
            if (items == null) {
                items = invoke(plan.itemsByType, module);
            }
            if (items == null && plan.itemsField != null) {
                items = plan.itemsField.get(module);
            }
            return items instanceof List<?> ? (List<?>) items : null;
        } catch (Throwable error) {
            reportOnce(module.getClass(), error);
            return null;
        }
    }

    Object moduleInnerItemOf(Object moduleItem) {
        if (moduleItem == null) {
            return null;
        }
        InspectionPlan plan = planFor(moduleItem.getClass());
        try {
            Object nested = invoke(plan.item, moduleItem);
            if (nested == null && plan.itemField != null) {
                nested = plan.itemField.get(moduleItem);
            }
            return nested;
        } catch (Throwable error) {
            reportOnce(moduleItem.getClass(), error);
            return null;
        }
    }

    /**
     * Rebuilds a mixed module containing only {@code keptItems}. Excludes
     * synthetic and Kotlin/serialization marker constructors, orders remaining
     * public constructors by parameter count descending, and tries each
     * candidate until one can be completely populated (caller fails open on null).
     */
    Object rebuildModuleWithoutAds(Object module, java.util.List<?> keptItems) {
        if (module == null || keptItems == null) {
            return null;
        }
        try {
            Class<?> type = module.getClass();
            java.util.List<java.lang.reflect.Constructor<?>> candidates = new java.util.ArrayList<>();
            for (java.lang.reflect.Constructor<?> ctor : type.getConstructors()) {
                if (isCompilerGeneratedConstructor(ctor)) {
                    continue;
                }
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length >= 2 && java.util.List.class.isAssignableFrom(params[0])) {
                    candidates.add(ctor);
                }
            }
            if (candidates.isEmpty()) {
                return null;
            }
            candidates.sort((left, right) ->
                    Integer.compare(right.getParameterCount(), left.getParameterCount()));

            java.util.List<java.lang.reflect.Field> instanceFields = null;
            for (java.lang.reflect.Constructor<?> ctor : candidates) {
                Class<?>[] params = ctor.getParameterTypes();
                Object[] componentArgs = readDataClassComponents(module, params, keptItems);
                if (componentArgs != null) {
                    try {
                        ctor.setAccessible(true);
                        return ctor.newInstance(componentArgs);
                    } catch (Throwable ignored) {
                    }
                }
                if (instanceFields == null) {
                    instanceFields = new java.util.ArrayList<>();
                    for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                        if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                            field.setAccessible(true);
                            instanceFields.add(field);
                        }
                    }
                }
                if (instanceFields.size() < params.length) {
                    continue;
                }
                Object[] args = new Object[params.length];
                args[0] = new java.util.ArrayList<>(keptItems);
                boolean compatible = true;
                for (int index = 1; index < params.length; index++) {
                    java.lang.reflect.Field field = instanceFields.get(index);
                    if (!params[index].isAssignableFrom(field.getType())) {
                        compatible = false;
                        break;
                    }
                    args[index] = field.get(module);
                }
                if (!compatible) {
                    continue;
                }
                try {
                    ctor.setAccessible(true);
                    return ctor.newInstance(args);
                } catch (Throwable ignored) {
                    // Try next compatible constructor candidate.
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isCompilerGeneratedConstructor(java.lang.reflect.Constructor<?> ctor) {
        if (ctor.isSynthetic()) {
            return true;
        }
        for (Class<?> param : ctor.getParameterTypes()) {
            String name = param.getName();
            if (name.endsWith("DefaultConstructorMarker")
                    || name.endsWith("SerializationConstructorMarker")) {
                return true;
            }
        }
        return false;
    }

    private static Object[] readDataClassComponents(Object instance,
                                                    Class<?>[] params,
                                                    java.util.List<?> keptItems) {
        try {
            Class<?> type = instance.getClass();
            Object[] args = new Object[params.length];
            args[0] = new java.util.ArrayList<>(keptItems);
            // Verify component1() exists and returns a List so we know the
            // Kotlin data-class component order matches this constructor.
            Method comp1 = type.getMethod("component1");
            if (!java.util.List.class.isAssignableFrom(comp1.getReturnType())) {
                return null;
            }
            for (int index = 1; index < params.length; index++) {
                Method comp = type.getMethod("component" + (index + 1));
                if (!params[index].isAssignableFrom(comp.getReturnType())) {
                    return null;
                }
                comp.setAccessible(true);
                args[index] = comp.invoke(instance);
            }
            return args;
        } catch (Throwable ignored) {
            return null;
        }
    }

    HelperWitnessState helperWitnessState() {
        synchronized (helperLock) {
            return helperState;
        }
    }

    String describeHelperWitness() {
        synchronized (helperLock) {
            return "state=" + helperState + " samples=" + helperSamples
                    + " agreePositive=" + helperAgreePositive
                    + " agreeNegative=" + helperAgreeNegative
                    + " contradictions=" + helperContradictions;
        }
    }

    DetectionResult detect(Object entry) {
        DetectionResult result = inspect(entry, 0, null, true);
        if (result.verdict == Verdict.AD) {
            adCount.incrementAndGet();
        }
        return result;
    }

    /**
     * Evaluates an entry's own ad signals without traversing nested module
     * items. Used by {@link UrtListFilter} so a module carrying outer ad
     * metadata is dropped whole without collapsing mixed organic/ad threads.
     */
    DetectionResult detectOwn(Object entry) {
        DetectionResult result = inspect(entry, 0, null, false);
        if (result.verdict == Verdict.AD) {
            adCount.incrementAndGet();
        }
        return result;
    }

    long inspectedCount() {
        return inspectedCount.get();
    }

    long adCount() {
        return adCount.get();
    }

    int cachedPlanCount() {
        return plans.size();
    }

    /** Shared plan lookup for witnesses that need accessor shapes. */
    InspectionPlan planOf(Class<?> type) {
        return planFor(type);
    }

    /**
     * Reads the entry id through the shape-discovered interface accessor.
     * Returns null when no accessor is known, the element does not implement
     * the interface, or the read fails.
     */
    Object entryIdOf(Object entry) {
        Method accessor = shapeEntryId;
        if (accessor == null || entry == null) {
            return null;
        }
        // The accessor is declared on the model interface; invoking it on an
        // object that does not implement that interface throws instead of
        // returning a value.
        if (!accessor.getDeclaringClass().isInstance(entry)) {
            return null;
        }
        try {
            return accessor.invoke(entry);
        } catch (Throwable ignored) {
            return null;
        }
    }

    boolean looksLikeModelType(Class<?> type) {
        Class<?> model = modelInterface;
        return model != null && model.isAssignableFrom(type);
    }

    /**
     * Shared URT-entry shape check for runtime witnesses: accepts objects
     * implementing the model interface, exposing a String entryId (semantic or
     * shape-discovered), or carrying the resolved promoted-metadata type.
     */
    boolean isShapedEntry(Object element) {
        if (element == null) {
            return false;
        }
        Class<?> type = element.getClass();
        if (looksLikeModelType(type)) {
            return true;
        }
        InspectionPlan plan = planOf(type);
        if (plan == null) {
            return false;
        }
        if (plan.entryId != null
                && plan.entryId.getDeclaringClass().isInstance(element)) {
            try {
                if (plan.entryId.invoke(element) instanceof String) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (entryIdOf(element) instanceof String) {
            return true;
        }
        return plan.promotedByType != null || plan.readPromotedField(element) != null;
    }

    private DetectionResult inspect(Object entry, int depth,
                                    IdentityHashMap<Object, Boolean> ancestors,
                                    boolean includeModuleItems) {
        if (entry == null || depth > MAX_NESTING_DEPTH) {
            return new DetectionResult(Verdict.NOT_AD, 0, "nullOrTooDeep");
        }
        inspectedCount.incrementAndGet();

        InspectionPlan plan = planFor(entry.getClass());
        int independentScore = 0;
        StringBuilder evidence = new StringBuilder();
        boolean reflectionFailed = false;

        // Strong: direct promoted metadata (semantic accessor, then type-based
        // accessor, then the field itself for obfuscated model layers).
        try {
            Object promoted = invoke(plan.promotedMetadata, entry);
            String source = "promotedMetadata";
            if (promoted == null) {
                promoted = invoke(plan.promotedByType, entry);
                source = "promotedByType";
            }
            if (promoted == null) {
                promoted = plan.readPromotedField(entry);
                source = "promotedField";
            }
            if (promoted != null) {
                independentScore += 45;
                evidence.append("|").append(source);
            }
        } catch (Throwable error) {
            reflectionFailed = true;
            reportOnce(entry.getClass(), error);
        }

        // Strong: nested event summary / trend / 1-hop payload promoted metadata.
        try {
            Object eventSummary = invoke(plan.eventSummary, entry);
            if (eventSummary != null && hasPromotedMetadata(eventSummary)) {
                independentScore += 45;
                evidence.append("|eventSummaryPromoted");
            }
        } catch (Throwable error) {
            reflectionFailed = true;
            reportOnce(entry.getClass(), error);
        }
        try {
            Object trend = invoke(plan.timelineTrend, entry);
            if (trend != null && hasPromotedMetadata(trend)) {
                independentScore += 45;
                evidence.append("|timelineTrendPromoted");
            }
        } catch (Throwable error) {
            reflectionFailed = true;
            reportOnce(entry.getClass(), error);
        }
        if (plan.nestedPromotedCarriers.length > 0 && independentScore < AD_THRESHOLD) {
            try {
                for (java.lang.reflect.Field carrierField : plan.nestedPromotedCarriers) {
                    Object carrier = carrierField.get(entry);
                    if (carrier != null && hasPromotedMetadata(carrier)) {
                        independentScore += 45;
                        evidence.append("|nestedPromotedField");
                        break;
                    }
                }
            } catch (Throwable error) {
                reflectionFailed = true;
                reportOnce(entry.getClass(), error);
            }
        }

        // Strong: promoted item nested inside a module (obfuscated or named).
        if (includeModuleItems) {
            try {
                Object items = invoke(plan.items, entry);
                if (items == null) {
                    items = invoke(plan.itemsByType, entry);
                }
                if (items == null && plan.itemsField != null) {
                    items = plan.itemsField.get(entry);
                }
                if (items instanceof Iterable<?>) {
                    IdentityHashMap<Object, Boolean> visited = ancestors;
                    if (visited == null) {
                        visited = new IdentityHashMap<>();
                    }
                    if (visited.put(entry, PRESENT) != null) {
                        return new DetectionResult(Verdict.NOT_AD, 0, "cycleGuard");
                    }
                    try {
                        for (Object moduleItem : (Iterable<?>) items) {
                            if (moduleItem == null) {
                                continue;
                            }
                            InspectionPlan itemPlan = planFor(moduleItem.getClass());
                            Object nested = invoke(itemPlan.item, moduleItem);
                            if (nested == null && itemPlan.itemField != null) {
                                nested = itemPlan.itemField.get(moduleItem);
                            }
                            if (nested != null) {
                                DetectionResult nestedResult = inspect(
                                        nested, depth + 1, visited, true);
                                if (nestedResult.verdict == Verdict.AD) {
                                    independentScore += 45;
                                    evidence.append("|moduleItemPromoted");
                                    break;
                                }
                            }
                        }
                    } finally {
                        visited.remove(entry);
                    }
                }
            } catch (Throwable error) {
                reflectionFailed = true;
                reportOnce(entry.getClass(), error);
            }
        }

        // Weak bonus only: promoted-flavored type name. Never decisive alone.
        if (plan.promotedTypeName) {
            independentScore += 15;
            evidence.append("|classNameToken");
        }

        // Strong: promoted entry-id prefix (semantic accessor, then the
        // shape-discovered interface accessor).
        try {
            Object entryId = invoke(plan.entryId, entry);
            if (entryId == null) {
                entryId = entryIdOf(entry);
            }
            if (entryId != null && isPromotedEntryId(entryId.toString())) {
                independentScore += 40;
                evidence.append("|entryIdPromoted");
            }
        } catch (Throwable error) {
            reflectionFailed = true;
            reportOnce(entry.getClass(), error);
        }

        // The app's own predicate: supporting evidence until semantically
        // verified; a single wrong boolean can never delete alone (P0-3).
        Method isAd = appIsAd;
        if (isAd != null) {
            try {
                Object verdict = isAd.invoke(null, entry);
                if (Boolean.TRUE.equals(verdict)) {
                    sampleHelperSemantics(plan, true, independentScore, reflectionFailed);
                    int weight = helperWeight();
                    if (weight > 0) {
                        evidence.append(weight == APP_HELPER_WEIGHT_VERIFIED
                                ? "|appIsAdVerified" : "|appIsAdUnverified");
                        independentScore += weight;
                    }
                } else if (verdict != null) {
                    sampleHelperSemantics(plan, false, independentScore, reflectionFailed);
                }
            } catch (Throwable error) {
                reflectionFailed = true;
                reportOnce(entry.getClass(), error);
            }
        }

        int score = independentScore;
        if (score >= AD_THRESHOLD) {
            return new DetectionResult(Verdict.AD, score, trim(evidence));
        }
        if (reflectionFailed && plan.hasAccessor) {
            return new DetectionResult(Verdict.UNKNOWN, score, trim(evidence) + "|reflectionFailed");
        }
        return new DetectionResult(Verdict.NOT_AD, score, trim(evidence));
    }

    /**
     * Correlates the helper verdict with the independent evidence for real
     * timeline-model objects only. Verdict booleans are counted, never
     * content. Transitions notify the (worker-side) listener exactly once.
     */
    private void sampleHelperSemantics(InspectionPlan plan, boolean helperSaysAd,
                                       int independentScore, boolean reflectionFailed) {
        if (!plan.hasAccessor || reflectionFailed) {
            return; // Not a decidable timeline model, or evidence unreliable.
        }
        boolean independentAd = independentScore >= AD_THRESHOLD;
        String disabledReason = null;
        String verifiedSummary = null;
        synchronized (helperLock) {
            if (helperState != HelperWitnessState.UNVERIFIED) {
                return;
            }
            helperSamples++;
            if (helperSaysAd == independentAd) {
                if (helperSaysAd) {
                    helperAgreePositive++;
                } else {
                    helperAgreeNegative++;
                }
            } else {
                helperContradictions++;
            }
            if (helperContradictions > HELPER_MAX_CONTRADICTIONS) {
                helperState = HelperWitnessState.DISABLED;
                appIsAd = null;
                disabledReason = "contradictions=" + helperContradictions
                        + " samples=" + helperSamples;
            } else if (helperSamples >= HELPER_MIN_SAMPLES
                    && helperContradictions == 0
                    && helperAgreePositive >= 1) {
                helperState = HelperWitnessState.VERIFIED;
                verifiedSummary = describeHelperWitnessLocked();
            }
        }
        if (disabledReason != null && helperListener != null) {
            helperListener.onAdHelperDisabled(disabledReason);
        }
        if (verifiedSummary != null && helperListener != null) {
            helperListener.onAdHelperVerified(verifiedSummary);
        }
    }

    private int helperWeight() {
        synchronized (helperLock) {
            if (helperState == HelperWitnessState.VERIFIED) {
                return APP_HELPER_WEIGHT_VERIFIED;
            }
            if (helperState == HelperWitnessState.UNVERIFIED) {
                return APP_HELPER_WEIGHT_UNVERIFIED;
            }
            return 0;
        }
    }

    private String describeHelperWitnessLocked() {
        return "state=" + helperState + " samples=" + helperSamples
                + " agreePositive=" + helperAgreePositive
                + " agreeNegative=" + helperAgreeNegative
                + " contradictions=" + helperContradictions;
    }

    private void reportOnce(Class<?> modelClass, Throwable error) {
        if (errorReporter != null) {
            errorReporter.report(modelClass, unwrap(error));
        }
    }

    private InspectionPlan planFor(Class<?> type) {
        InspectionPlan existing = plans.get(type);
        if (existing != null) {
            return existing;
        }
        InspectionPlan created = new InspectionPlan(type, promotedMetadataType,
                shapeEntryId, shapeSortIndex, modelInterface, moduleClass, moduleItemClass);
        InspectionPlan raced = plans.putIfAbsent(type, created);
        return raced != null ? raced : created;
    }

    private static String trim(StringBuilder evidence) {
        return evidence.length() == 0 ? "none" : evidence.substring(1);
    }

    private static Object invoke(Method method, Object target) throws ReflectiveOperationException {
        if (method == null) {
            return null;
        }
        // An accessor declared on an interface cannot be invoked on an object
        // that does not implement it; that is a type mismatch, not a failure.
        if (!method.getDeclaringClass().isInstance(target)) {
            return null;
        }
        return method.invoke(target);
    }

    private static Throwable unwrap(Throwable error) {
        if (error instanceof InvocationTargetException
                && ((InvocationTargetException) error).getTargetException() != null) {
            return ((InvocationTargetException) error).getTargetException();
        }
        return error;
    }

    static boolean isPromotedEntryId(String id) {
        return containsIgnoreCase(id, "promoted-")
                || containsIgnoreCase(id, "promoted_tweet")
                || containsIgnoreCase(id, "promotedtweet")
                || startsWithIgnoreCase(id, "ad-")
                || startsWithIgnoreCase(id, "ads-");
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        int last = value.length() - needle.length();
        for (int index = 0; index <= last; index++) {
            if (value.regionMatches(true, index, needle, 0, needle.length())) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.length() >= prefix.length()
                && value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /** Cached reflective accessors per runtime model class. */
    static final class InspectionPlan {
        final Method promotedMetadata;
        final Method eventSummary;
        final Method timelineTrend;
        final Method items;
        final Method item;
        final Method entryId;
        /** Any no-arg accessor returning the promoted-metadata type. */
        final Method promotedByType;
        final Method itemsByType;
        final java.lang.reflect.Field itemsField;
        final java.lang.reflect.Field itemField;
        final java.lang.reflect.Field[] promotedFields;
        final java.lang.reflect.Field[] nestedPromotedCarriers;
        final boolean promotedTypeName;
        final boolean hasAccessor;

        InspectionPlan(Class<?> type) {
            this(type, null, null, null, null, null, null);
        }

        InspectionPlan(Class<?> type, Class<?> promotedType, Method shapeEntryId,
                       Method shapeSortIndex) {
            this(type, promotedType, shapeEntryId, shapeSortIndex, null, null, null);
        }

        InspectionPlan(Class<?> type, Class<?> promotedType, Method shapeEntryId,
                       Method shapeSortIndex, Class<?> modelInterface,
                       Class<?> moduleClass, Class<?> moduleItemClass) {
            promotedMetadata = findPublicNoArg(type, "getPromotedMetadata");
            eventSummary = findPublicNoArg(type, "getEventSummary");
            timelineTrend = findPublicNoArg(type, "getTimelineTrend");
            items = findPublicNoArg(type, "getItems");
            item = findPublicNoArg(type, "getItem");
            entryId = findPublicNoArg(type, "getEntryId");
            promotedByType = promotedType == null
                    ? null : findNoArgReturning(type, promotedType);
            itemsByType = (items == null && moduleClass != null && moduleClass.isAssignableFrom(type))
                    ? findUniqueListNoArg(type) : null;
            itemsField = (items == null && itemsByType == null
                    && moduleClass != null && moduleClass.isAssignableFrom(type))
                    ? findFirstListField(type) : null;
            itemField = (item == null && modelInterface != null
                    && (moduleItemClass == null || moduleItemClass.isAssignableFrom(type)))
                    ? findFieldOfType(type, modelInterface) : null;
            promotedFields = findPromotedFields(type, promotedType);
            nestedPromotedCarriers = (eventSummary == null && timelineTrend == null)
                    ? findNestedPromotedCarriers(type, promotedType)
                    : new java.lang.reflect.Field[0];
            String className = type.getName().toLowerCase(Locale.ROOT);
            promotedTypeName = className.contains("rtbimagead")
                    || className.contains("promotedcontent");
            boolean implementsModelShape = (modelInterface != null
                    && modelInterface.isAssignableFrom(type))
                    || (shapeEntryId != null
                    && shapeEntryId.getDeclaringClass().isAssignableFrom(type));
            hasAccessor = promotedMetadata != null || eventSummary != null
                    || timelineTrend != null || items != null || item != null
                    || entryId != null || promotedByType != null
                    || itemsByType != null || itemsField != null || itemField != null
                    || promotedFields.length > 0 || nestedPromotedCarriers.length > 0
                    || implementsModelShape;
        }

        private static Method findUniqueListNoArg(Class<?> type) {
            Method found = null;
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() != 0
                        || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                if (java.util.List.class.isAssignableFrom(method.getReturnType())) {
                    if (found != null) {
                        return null;
                    }
                    try {
                        method.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    found = method;
                }
            }
            return found;
        }

        private static java.lang.reflect.Field findFirstListField(Class<?> type) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (java.util.List.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
            return null;
        }

        private static java.lang.reflect.Field findFieldOfType(Class<?> type, Class<?> fieldType) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (fieldType.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
            return null;
        }

        /**
         * Reads the pre-indexed promoted-metadata field(s) directly. Kotlin data
         * classes expose their properties as public final fields, so the field is
         * reachable without per-invocation {@code getDeclaredFields()} scans.
         */
        Object readPromotedField(Object entry) {
            if (entry == null || promotedFields.length == 0) {
                return null;
            }
            for (java.lang.reflect.Field field : promotedFields) {
                try {
                    Object value = field.get(entry);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                    // Unreadable field: try the next one.
                }
            }
            return null;
        }

        private static java.lang.reflect.Field[] findPromotedFields(Class<?> type,
                                                                    Class<?> promotedType) {
            if (type == null || promotedType == null) {
                return new java.lang.reflect.Field[0];
            }
            java.util.ArrayList<java.lang.reflect.Field> matches = new java.util.ArrayList<>(1);
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())
                        || !promotedType.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    matches.add(field);
                } catch (Throwable ignored) {
                }
            }
            return matches.toArray(new java.lang.reflect.Field[0]);
        }

        /**
         * Finds 1-hop value fields (such as obfuscated {@code EventSummary} or
         * {@code TimelineTrend} inside a timeline item) whose declared type
         * directly carries {@code promotedType}.
         */
        private static java.lang.reflect.Field[] findNestedPromotedCarriers(Class<?> type,
                                                                            Class<?> promotedType) {
            if (type == null || promotedType == null) {
                return new java.lang.reflect.Field[0];
            }
            java.util.ArrayList<java.lang.reflect.Field> carriers = new java.util.ArrayList<>(1);
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Class<?> ft = field.getType();
                if (ft.isPrimitive() || ft.isArray() || ft.isInterface() || ft.isEnum()
                        || promotedType.isAssignableFrom(ft)
                        || Iterable.class.isAssignableFrom(ft)
                        || java.util.Map.class.isAssignableFrom(ft)) {
                    continue;
                }
                String name = ft.getName();
                if (name.startsWith("java.") || name.startsWith("kotlin.")
                        || name.startsWith("android.") || name.startsWith("androidx.")) {
                    continue;
                }
                if (findPromotedFields(ft, promotedType).length > 0
                        || findNoArgReturning(ft, promotedType) != null
                        || findPublicNoArg(ft, "getPromotedMetadata") != null) {
                    try {
                        field.setAccessible(true);
                        carriers.add(field);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return carriers.toArray(new java.lang.reflect.Field[0]);
        }

        static Method findPublicNoArg(Class<?> type, String name) {
            try {
                Method method = type.getMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }

        /**
         * Finds a no-arg accessor returning the given type. Used when the
         * model layer is obfuscated and semantic accessor names are gone:
         * the promoted-metadata field type still identifies the accessor.
         */
        static Method findNoArgReturning(Class<?> type, Class<?> returnType) {
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() != 0
                        || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                if (returnType.isAssignableFrom(method.getReturnType())) {
                    try {
                        method.setAccessible(true);
                    } catch (Throwable ignored) {
                        // Accessible flag is best-effort; invocation still works.
                    }
                    return method;
                }
            }
            return null;
        }
    }
}
