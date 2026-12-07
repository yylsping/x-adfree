package io.github.yylsping.xadfree;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * UI and Compose-layer ad filtering hooks:
 * <ol>
 *   <li>PostDetail state transform: strips promoted posts and promoted
 *       conversation modules from {@code Success.timelineItems}, preserving the
 *       focal post.</li>
 *   <li>Compose URT timeline: strips promoted entries and modules from the
 *       {@code PersistentList} before LazyColumn item emission.</li>
 *   <li>Compose post renderer: skips rendering any {@code AvailablePost}
 *       carrying promoted metadata.</li>
 * </ol>
 *
 * <p>All hooks are fail-open: reflection errors or unexpected shapes pass
 * content through untouched.
 */
final class UiComposeHooks {
    private final HookFramework framework;
    private final ModuleLog log;
    private final AdDetector detector;
    private final UrtListFilter filter;
    private final Set<String> installedKeys = ConcurrentHashMap.newKeySet();
    private final AtomicLong uiRemovals = new AtomicLong();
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
        if (targets == null || targets.isEmpty()) {
            return 0;
        }
        ResolvedTarget availTarget = targets.get(XTargetResolver.KEY_UI_AVAILABLE_POST);
        if (availTarget != null) {
            try {
                availablePostClass = DescriptorUtils.classForName(
                        availTarget.classDescriptor, loader);
            } catch (Throwable ignored) {
            }
        }
        int newlyInstalled = 0;

        ResolvedTarget postDetail = targets.get(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM);
        if (postDetail != null && installPostDetailTransform(postDetail, loader)) {
            newlyInstalled++;
        }
        ResolvedTarget timelineD = targets.get(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_D);
        if (timelineD != null && installComposeTimeline(timelineD, loader)) {
            newlyInstalled++;
        }
        ResolvedTarget timelineE = targets.get(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E);
        if (timelineE != null && installComposeTimeline(timelineE, loader)) {
            newlyInstalled++;
        }
        ResolvedTarget composePost = targets.get(XTargetResolver.KEY_UI_COMPOSE_POST);
        if (composePost != null && installComposePost(composePost, loader)) {
            newlyInstalled++;
        }
        return newlyInstalled;
    }

    private boolean installPostDetailTransform(ResolvedTarget target, ClassLoader loader) {
        if (!installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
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

    private boolean installComposeTimeline(ResolvedTarget target, ClassLoader loader) {
        if (!installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
            return false;
        }
        try {
            HookFramework.HookHandle handle = framework.hook(
                    method, "xadfree-ui-compose-timeline",
                    invocation -> {
                        Object listArg = invocation.getArg(1);
                        if (listArg instanceof List<?>) {
                            List<?> incoming = (List<?>) listArg;
                            List<?> filtered = filterPersistentList(
                                    incoming, null, target.key);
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

    private boolean installComposePost(ResolvedTarget target, ClassLoader loader) {
        if (availablePostClass == null || !installedKeys.add(target.key)) {
            return false;
        }
        Method method = DescriptorUtils.methodForDescriptor(target.methodDescriptor, loader);
        if (method == null) {
            installedKeys.remove(target.key);
            return false;
        }
        try {
            HookFramework.HookHandle handle = framework.hook(
                    method, "xadfree-ui-compose-post",
                    invocation -> {
                        Object post = invocation.getArg(0);
                        Class<?> avail = availablePostClass;
                        if (post != null && avail != null && avail.isInstance(post)
                                && detector.hasPromotedMetadata(post)) {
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
            List<Field> fields = new ArrayList<>();
            for (Field f : type.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    fields.add(f);
                }
            }
            for (Constructor<?> ctor : type.getConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length != fields.size()) {
                    continue;
                }
                boolean compatible = true;
                Object[] args = new Object[params.length];
                for (int i = 0; i < params.length; i++) {
                    Field f = fields.get(i);
                    if (!params[i].isAssignableFrom(f.getType())) {
                        compatible = false;
                        break;
                    }
                    args[i] = f.equals(listField) ? newList : f.get(success);
                }
                if (compatible) {
                    ctor.setAccessible(true);
                    return ctor.newInstance(args);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private List<?> filterPersistentList(List<?> incoming, Set<Object> focalIds, String tag) {
        if (incoming.isEmpty()) {
            return incoming;
        }
        List<?> filtered = filter.filter(incoming);
        if (filtered == incoming) {
            return incoming;
        }
        // Re-check focal protection: if the focal post itself were somehow flagged,
        // keep it in PostDetail. Since focal posts are direct entries, we can
        // build the diff directly against incoming indices.
        int size = incoming.size();
        List<Integer> removeIndices = new ArrayList<>();
        List<Integer> replaceIndices = new ArrayList<>();
        List<Object> replaceValues = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Object entry = incoming.get(i);
            if (isFocalEntry(entry, focalIds)) {
                continue;
            }
            if (detector.isModule(entry)) {
                List<?> single = java.util.Collections.singletonList(entry);
                List<?> singleFiltered = filter.filter(single);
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
            Method setMethod = findPersistentSetMethod(persistentList.getClass());
            Method removeAtMethod = findPersistentRemoveAtMethod(persistentList.getClass());
            if ((!replaceIndices.isEmpty() && setMethod == null)
                    || (!removeIndices.isEmpty() && removeAtMethod == null)) {
                return null;
            }
            Object current = persistentList;
            for (int i = 0; i < replaceIndices.size(); i++) {
                current = setMethod.invoke(current, replaceIndices.get(i), replaceValues.get(i));
            }
            for (int i = removeIndices.size() - 1; i >= 0; i--) {
                current = removeAtMethod.invoke(current, removeIndices.get(i));
            }
            return current instanceof List<?> ? (List<?>) current : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findPersistentRemoveAtMethod(Class<?> listClass) {
        for (Class<?> c = listClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] == int.class && List.class.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static Method findPersistentSetMethod(Class<?> listClass) {
        for (Class<?> c = listClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 2) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] == int.class && params[1] == Object.class
                        && List.class.isAssignableFrom(m.getReturnType())
                        && !"set".equals(m.getName())) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static Set<Object> collectFocalIdCandidates(Object component) {
        if (component == null) {
            return null;
        }
        Set<Object> set = new HashSet<>();
        for (Field field : component.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object v = field.get(component);
                if (v != null) {
                    set.add(v);
                }
            } catch (Throwable ignored) {
            }
        }
        return set;
    }

    private static boolean isFocalEntry(Object entry, Set<Object> focalIds) {
        if (entry == null || focalIds == null || focalIds.isEmpty()) {
            return false;
        }
        try {
            // PostEntity exposes getId() -> PostIdentifier.
            for (Field f : entry.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                f.setAccessible(true);
                Object post = f.get(entry);
                if (post == null) {
                    continue;
                }
                Method getId = post.getClass().getMethod("getId");
                Object id = getId.invoke(post);
                if (id != null && focalIds.contains(id)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
