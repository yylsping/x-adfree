package io.github.yylsping.xadfree;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * UI and Compose-layer ad filtering hooks:
 * <ol>
 *   <li>PostDetail state transform: strips promoted posts and promoted
 *       conversation modules from {@code Success.timelineItems}, preserving the
 *       focal post and recording its identifiers for downstream Compose hooks.</li>
 *   <li>Compose URT timeline: strips promoted entries and modules from the
 *       {@code PersistentList} before LazyColumn item emission, respecting
 *       active focal-post protection on {@code CONVERSATION} timelines.</li>
 *   <li>Compose post renderer: skips rendering any {@code AvailablePost}
 *       carrying promoted metadata unless it matches an active focal post.</li>
 * </ol>
 *
 * <p>All hooks are fail-open: reflection errors or unexpected shapes pass
 * content through untouched.
 */
final class UiComposeHooks {
    private static final int MAX_REMEMBERED_FOCAL_KEYS = 16;
    private static final String TIMELINE_TYPE_CONVERSATION = "CONVERSATION";

    private final HookFramework framework;
    private final ModuleLog log;
    private final AdDetector detector;
    private final UrtListFilter filter;
    private final Set<String> installedKeys = ConcurrentHashMap.newKeySet();
    private final AtomicLong uiRemovals = new AtomicLong();
    private final Object focalLock = new Object();
    private final LinkedHashSet<Object> rememberedFocalKeys = new LinkedHashSet<>();
    private volatile boolean uiRemovalLogged;
    private volatile Class<?> availablePostClass;

    UiComposeHooks(HookFramework framework, ModuleLog log, AdDetector detector,
                   UrtListFilter filter) {
        this.framework = framework;
        this.log = log;
        this.detector = detector;
        this.filter = filter;
    }

    int installFromTargets(Map<String, ResolvedTarget> targets, ClassLoader loader) {
        return installFromTargets(targets, loader, null);
    }

    int installFromTargets(Map<String, ResolvedTarget> targets, ClassLoader loader,
                           Consumer<String> onInvalidTarget) {
        if (targets == null || targets.isEmpty()) {
            return 0;
        }
        ResolvedTarget availTarget = targets.get(XTargetResolver.KEY_UI_AVAILABLE_POST);
        if (availTarget != null) {
            try {
                availablePostClass = DescriptorUtils.classForName(
                        availTarget.classDescriptor, loader);
            } catch (Throwable ignored) {
                notifyInvalid(onInvalidTarget, availTarget.key);
            }
        }
        int newlyInstalled = 0;

        ResolvedTarget postDetail = targets.get(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM);
        if (postDetail != null && installPostDetailTransform(postDetail, loader, onInvalidTarget)) {
            newlyInstalled++;
        }
        ResolvedTarget timelineD = targets.get(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_D);
        if (timelineD != null && installComposeTimeline(timelineD, loader, onInvalidTarget)) {
            newlyInstalled++;
        }
        ResolvedTarget timelineE = targets.get(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E);
        if (timelineE != null && installComposeTimeline(timelineE, loader, onInvalidTarget)) {
            newlyInstalled++;
        }
        ResolvedTarget composePost = targets.get(XTargetResolver.KEY_UI_COMPOSE_POST);
        if (composePost != null && installComposePost(composePost, loader, onInvalidTarget)) {
            newlyInstalled++;
        }
        return newlyInstalled;
    }

    private static void notifyInvalid(Consumer<String> onInvalidTarget, String key) {
        if (onInvalidTarget != null && key != null) {
            onInvalidTarget.accept(key);
        }
    }

    private boolean installPostDetailTransform(ResolvedTarget target, ClassLoader loader,
                                               Consumer<String> onInvalidTarget) {
        if (!installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
            notifyInvalid(onInvalidTarget, target.key);
            return false;
        }
        try {
            HookFramework.HookHandle handle = framework.hook(
                    method, "xadfree-ui-postdetail-transform",
                    invocation -> {
                        Object result = invocation.proceed();
                        return filterSuccessState(result, invocation.getThisObject());
                    });
            if (handle == null) {
                installedKeys.remove(target.key);
                return false;
            }
            log.info("hook target=" + target.key + " installed=true descriptor="
                    + target.methodDescriptor);
            return true;
        } catch (Throwable throwable) {
            installedKeys.remove(target.key);
            log.error("hook target=" + target.key + " install failed", throwable);
            return false;
        }
    }

    private boolean installComposeTimeline(ResolvedTarget target, ClassLoader loader,
                                           Consumer<String> onInvalidTarget) {
        if (!installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
            notifyInvalid(onInvalidTarget, target.key);
            return false;
        }
        try {
            HookFramework.HookHandle handle = framework.hook(
                    method, "xadfree-ui-compose-timeline",
                    invocation -> {
                        Object listArg = invocation.getArg(1);
                        if (listArg instanceof List<?>) {
                            List<?> incoming = (List<?>) listArg;
                            Set<Object> focalIds = isConversationTimeline(invocation)
                                    ? snapshotRememberedFocalKeys()
                                    : null;
                            List<?> filtered = filterPersistentList(
                                    incoming, focalIds, target.key);
                            if (filtered != incoming) {
                                Object[] args = copyArgs(invocation, method.getParameterCount());
                                args[1] = filtered;
                                return invocation.proceed(args);
                            }
                        }
                        return invocation.proceed();
                    });
            if (handle == null) {
                installedKeys.remove(target.key);
                return false;
            }
            log.info("hook target=" + target.key + " installed=true descriptor="
                    + target.methodDescriptor);
            return true;
        } catch (Throwable throwable) {
            installedKeys.remove(target.key);
            log.error("hook target=" + target.key + " install failed", throwable);
            return false;
        }
    }

    private boolean installComposePost(ResolvedTarget target, ClassLoader loader,
                                       Consumer<String> onInvalidTarget) {
        if (availablePostClass == null) {
            return false;
        }
        if (!installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
            notifyInvalid(onInvalidTarget, target.key);
            return false;
        }
        try {
            HookFramework.HookHandle handle = framework.hook(
                    method, "xadfree-ui-compose-post",
                    invocation -> {
                        Object post = invocation.getArg(0);
                        Class<?> avail = availablePostClass;
                        if (post != null && avail != null && avail.isInstance(post)
                                && detector.hasPromotedMetadata(post)
                                && !isRememberedFocalPost(post)) {
                            recordRemoval(target.key, 1);
                            return null;
                        }
                        return invocation.proceed();
                    });
            if (handle == null) {
                installedKeys.remove(target.key);
                return false;
            }
            log.info("hook target=" + target.key + " installed=true descriptor="
                    + target.methodDescriptor);
            return true;
        } catch (Throwable throwable) {
            installedKeys.remove(target.key);
            log.error("hook target=" + target.key + " install failed", throwable);
            return false;
        }
    }

    private static boolean isConversationTimeline(HookFramework.HookInvocation invocation) {
        try {
            if (invocation.argCount() <= 2) {
                return false;
            }
            Object timelineType = invocation.getArg(2);
            if (timelineType == null) {
                return false;
            }
            if (timelineType instanceof Enum<?>) {
                return TIMELINE_TYPE_CONVERSATION.equals(((Enum<?>) timelineType).name());
            }
            return TIMELINE_TYPE_CONVERSATION.equals(timelineType.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object filterSuccessState(Object success, Object component) {
        if (success == null) {
            return null;
        }
        try {
            Field listField = null;
            List<?> currentList = null;
            for (Field field : success.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())
                        && List.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    Object value = field.get(success);
                    if (value instanceof List<?>) {
                        listField = field;
                        currentList = (List<?>) value;
                        break;
                    }
                }
            }
            if (listField == null || currentList == null || currentList.isEmpty()) {
                return success;
            }
            Set<Object> focalCandidates = collectFocalIdCandidates(component);
            rememberMatchedFocalEntries(currentList, focalCandidates);
            List<?> filtered = filterPersistentList(
                    currentList, focalCandidates, XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM);
            if (filtered == currentList) {
                return success;
            }
            Object rebuilt = rebuildSuccessState(success, listField, filtered);
            return rebuilt != null ? rebuilt : success;
        } catch (Throwable throwable) {
            return success;
        }
    }

    private Object rebuildSuccessState(Object success, Field listField, List<?> newList) {
        try {
            Class<?> type = success.getClass();
            Object originalList = listField.get(success);
            List<Field> fields = new ArrayList<>();
            for (Field f : type.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    fields.add(f);
                }
            }
            List<Constructor<?>> candidates = new ArrayList<>();
            for (Constructor<?> ctor : type.getConstructors()) {
                if (!AdDetector.isCompilerGeneratedConstructor(ctor)) {
                    candidates.add(ctor);
                }
            }
            candidates.sort((left, right) ->
                    Integer.compare(right.getParameterCount(), left.getParameterCount()));
            for (Constructor<?> ctor : candidates) {
                Class<?>[] params = ctor.getParameterTypes();
                Object[] componentArgs = readSuccessComponents(
                        success, params, originalList, newList);
                if (componentArgs != null) {
                    try {
                        ctor.setAccessible(true);
                        return ctor.newInstance(componentArgs);
                    } catch (Throwable ignored) {
                    }
                }
                if (params.length > fields.size()) {
                    continue;
                }
                boolean compatible = true;
                boolean replacedList = false;
                Object[] args = new Object[params.length];
                for (int i = 0; i < params.length; i++) {
                    Field f = fields.get(i);
                    if (!params[i].isAssignableFrom(f.getType())) {
                        compatible = false;
                        break;
                    }
                    if (f.equals(listField)) {
                        args[i] = newList;
                        replacedList = true;
                    } else {
                        args[i] = f.get(success);
                    }
                }
                if (compatible && replacedList) {
                    try {
                        ctor.setAccessible(true);
                        return ctor.newInstance(args);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object[] readSuccessComponents(Object success, Class<?>[] params,
                                                  Object originalList, List<?> newList) {
        try {
            Class<?> type = success.getClass();
            Object[] args = new Object[params.length];
            boolean replaced = false;
            for (int i = 0; i < params.length; i++) {
                Method comp = type.getMethod("component" + (i + 1));
                if (!params[i].isAssignableFrom(comp.getReturnType())) {
                    return null;
                }
                comp.setAccessible(true);
                Object val = comp.invoke(success);
                if (!replaced && val == originalList && params[i].isInstance(newList)) {
                    args[i] = newList;
                    replaced = true;
                } else {
                    args[i] = val;
                }
            }
            return replaced ? args : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private List<?> filterPersistentList(List<?> incoming, Set<Object> focalIds, String tag) {
        if (incoming.isEmpty()) {
            return incoming;
        }
        Predicate<Object> keepFocal = (focalIds == null || focalIds.isEmpty())
                ? null
                : entry -> isFocalEntry(entry, focalIds);
        List<?> filtered = filter.filter(incoming, keepFocal);
        if (filtered == incoming) {
            return incoming;
        }
        int size = incoming.size();
        List<Integer> removeIndices = new ArrayList<>();
        List<Integer> replaceIndices = new ArrayList<>();
        List<Object> replaceValues = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Object entry = incoming.get(i);
            if (keepFocal != null && keepFocal.test(entry)) {
                continue;
            }
            if (detector.isModule(entry)) {
                List<?> single = Collections.singletonList(entry);
                List<?> singleFiltered = filter.filter(single, keepFocal);
                if (singleFiltered.isEmpty()) {
                    removeIndices.add(i);
                } else if (singleFiltered != single && singleFiltered.get(0) != entry) {
                    replaceIndices.add(i);
                    replaceValues.add(singleFiltered.get(0));
                }
            } else if (detector.detect(entry).verdict == AdDetector.Verdict.AD) {
                removeIndices.add(i);
            }
        }
        if (removeIndices.isEmpty() && replaceIndices.isEmpty()) {
            return incoming;
        }
        List<?> updated = applyPersistentEdits(
                incoming, replaceIndices, replaceValues, removeIndices);
        if (updated == null || updated == incoming) {
            return incoming;
        }
        recordRemoval(tag, removeIndices.size() + replaceIndices.size());
        return updated;
    }

    private List<?> applyPersistentEdits(List<?> persistentList,
                                         List<Integer> replaceIndices,
                                         List<Object> replaceValues,
                                         List<Integer> removeIndices) {
        try {
            List<?> current = persistentList;
            for (int i = 0; i < replaceIndices.size(); i++) {
                current = invokePersistentSet(
                        current, replaceIndices.get(i), replaceValues.get(i));
                if (current == null) {
                    return null;
                }
            }
            for (int i = removeIndices.size() - 1; i >= 0; i--) {
                current = invokePersistentRemoveAt(current, removeIndices.get(i));
                if (current == null) {
                    return null;
                }
            }
            return current;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Resolves and invokes the persistent {@code removeAt(int) -> PersistentList}
     * operation against {@code current.getClass()} on every step, because
     * {@code kotlinx.collections.immutable} swaps concrete implementations when
     * shrinking across the 33 -> 32 trie/tail boundary.
     */
    private static List<?> invokePersistentRemoveAt(List<?> current, int index) {
        int expectedSize = current.size() - 1;
        for (Class<?> c = current.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())
                        || m.getParameterCount() != 1) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] != int.class
                        || !List.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object next = m.invoke(current, index);
                    if (next instanceof List<?> && ((List<?>) next).size() == expectedSize) {
                        return (List<?>) next;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /**
     * Resolves and invokes the persistent {@code set(int, E) -> PersistentList}
     * operation against {@code current.getClass()}, verifying the returned list
     * keeps the same size so {@code add(int, E)} is never mistaken for {@code set}.
     */
    private static List<?> invokePersistentSet(List<?> current, int index, Object value) {
        int expectedSize = current.size();
        for (Class<?> c = current.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())
                        || m.getParameterCount() != 2 || "add".equals(m.getName())) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] != int.class || params[1].isPrimitive()
                        || (value != null && !params[1].isInstance(value))
                        || !List.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object next = m.invoke(current, index, value);
                    if (next instanceof List<?> && ((List<?>) next).size() == expectedSize) {
                        return (List<?>) next;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private Set<Object> collectFocalIdCandidates(Object component) {
        if (component == null) {
            return null;
        }
        Set<Object> set = new HashSet<>();
        for (Field field : component.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object v = field.get(component);
                addUsableFocalToken(set, v);
                if (v != null && !field.getType().isPrimitive()) {
                    addUsableFocalToken(set, invokeGetId(v));
                }
            } catch (Throwable ignored) {
            }
        }
        return set.isEmpty() ? null : set;
    }

    private void addUsableFocalToken(Set<Object> out, Object token) {
        if (token == null || token instanceof Boolean || token instanceof Enum<?>
                || token instanceof Collection<?> || token instanceof Map<?, ?>) {
            return;
        }
        if (detector.isPromotedMetadataType(token.getClass())) {
            return;
        }
        if (token instanceof Number) {
            long num = ((Number) token).longValue();
            if (num <= 0L) {
                return;
            }
            out.add(num);
            out.add(String.valueOf(num));
            return;
        }
        if (token instanceof String) {
            String s = (String) token;
            if (!s.isEmpty()) {
                out.add(s);
            }
            return;
        }
        out.add(token);
    }

    private void rememberMatchedFocalEntries(List<?> entries, Set<Object> componentCandidates) {
        if (entries == null || componentCandidates == null || componentCandidates.isEmpty()) {
            return;
        }
        Set<Object> matchedKeys = new LinkedHashSet<>();
        for (Object entry : entries) {
            collectMatchedFocalKeysFromEntry(entry, componentCandidates, matchedKeys);
            if (detector.isModule(entry)) {
                List<?> nested = detector.moduleItemsOf(entry);
                if (nested != null) {
                    for (Object modItem : nested) {
                        Object inner = detector.moduleInnerItemOf(modItem);
                        collectMatchedFocalKeysFromEntry(inner, componentCandidates, matchedKeys);
                    }
                }
            }
        }
        if (matchedKeys.isEmpty()) {
            return;
        }
        synchronized (focalLock) {
            for (Object key : matchedKeys) {
                rememberedFocalKeys.remove(key);
                rememberedFocalKeys.add(key);
                while (rememberedFocalKeys.size() > MAX_REMEMBERED_FOCAL_KEYS) {
                    Object oldest = rememberedFocalKeys.iterator().next();
                    rememberedFocalKeys.remove(oldest);
                }
            }
        }
    }

    private void collectMatchedFocalKeysFromEntry(Object entry, Set<Object> componentCandidates,
                                                  Set<Object> out) {
        if (entry == null || !isFocalEntry(entry, componentCandidates)) {
            return;
        }
        out.addAll(extractEntryIdTokens(entry));
    }

    private Set<Object> snapshotRememberedFocalKeys() {
        synchronized (focalLock) {
            if (rememberedFocalKeys.isEmpty()) {
                return null;
            }
            return new HashSet<>(rememberedFocalKeys);
        }
    }

    private boolean isRememberedFocalPost(Object availablePost) {
        Set<Object> snapshot = snapshotRememberedFocalKeys();
        if (snapshot == null || availablePost == null) {
            return false;
        }
        if (isFocalEntry(availablePost, snapshot)) {
            return true;
        }
        // AvailablePost holds postId (PostIdentifier) and entryId (String) as fields.
        for (Field f : availablePost.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object value = f.get(availablePost);
                if (value == null || detector.isPromotedMetadataType(value.getClass())) {
                    continue;
                }
                if (snapshot.contains(value)) {
                    return true;
                }
                Object subId = invokeGetId(value);
                if (subId != null && snapshot.contains(subId)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private boolean isFocalEntry(Object entry, Set<Object> focalIds) {
        if (entry == null || focalIds == null || focalIds.isEmpty()) {
            return false;
        }
        for (Object token : extractEntryIdTokens(entry)) {
            if (focalIds.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extracts authoritative post/entry ID tokens ({@code getId()}, nested
     * entity {@code getId()}, and URT {@code entryId}) from a timeline entry.
     * Each reflective probe is guarded independently so a non-entity field
     * never aborts scanning subsequent fields.
     */
    private Set<Object> extractEntryIdTokens(Object entry) {
        if (entry == null) {
            return Collections.emptySet();
        }
        Set<Object> tokens = new HashSet<>();
        addUsableFocalToken(tokens, invokeGetId(entry));
        addUsableFocalToken(tokens, detector.entryIdOf(entry));
        addUsableFocalToken(tokens, invokeNoArgString(entry, "getEntryId"));
        for (Field f : entry.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object value = f.get(entry);
                if (value == null || detector.isPromotedMetadataType(value.getClass())) {
                    continue;
                }
                addUsableFocalToken(tokens, invokeGetId(value));
            } catch (Throwable ignored) {
            }
        }
        return tokens;
    }

    private static Object invokeGetId(Object target) {
        if (target == null) {
            return null;
        }
        try {
            Method getId = target.getClass().getMethod("getId");
            if (getId.getParameterCount() == 0 && !Modifier.isStatic(getId.getModifiers())) {
                getId.setAccessible(true);
                return getId.invoke(target);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String invokeNoArgString(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(methodName);
            if (m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                m.setAccessible(true);
                return (String) m.invoke(target);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object[] copyArgs(HookFramework.HookInvocation invocation, int count) {
        Object[] args = new Object[count];
        for (int i = 0; i < count; i++) {
            args[i] = invocation.getArg(i);
        }
        return args;
    }

    private void recordRemoval(String tag, int removed) {
        long sum = uiRemovals.addAndGet(removed);
        if (!uiRemovalLogged || sum % 20L == 0L) {
            uiRemovalLogged = true;
            log.info("hook target=" + tag + " filtered=true removed=" + removed
                    + " uiRemovedSum=" + sum);
        }
    }
}
