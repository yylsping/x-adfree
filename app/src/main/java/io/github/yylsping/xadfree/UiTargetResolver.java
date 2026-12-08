package io.github.yylsping.xadfree;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.luckypray.dexkit.DexKitBridge;

/**
 * Resolves Compose and PostDetail UI-layer hook targets using structural and
 * {@code toString()}/log string fingerprints — zero hardcoded R8-obfuscated
 * class or method names.
 */
final class UiTargetResolver {
    private final DexKitBridge bridge;
    private final ClassLoader loader;
    private final ModuleLog log;

    UiTargetResolver(DexKitBridge bridge, ClassLoader loader, ModuleLog log) {
        this.bridge = bridge;
        this.loader = loader;
        this.log = log;
    }

    Map<String, ResolvedTarget> resolveAll() {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();

        Class<?> availablePost = resolveClassByString(
                "com.x.urt.items.post", "AvailablePost(entryId=",
                XTargetResolver.KEY_UI_AVAILABLE_POST);
        if (availablePost != null) {
            targets.put(XTargetResolver.KEY_UI_AVAILABLE_POST,
                    new ResolvedTarget(XTargetResolver.KEY_UI_AVAILABLE_POST,
                            XTargetResolver.TIER_STRONG,
                            DescriptorUtils.classDescriptorOf(availablePost), "", 0, false));
            Method composePost = resolveComposePost(availablePost);
            if (composePost != null) {
                targets.put(XTargetResolver.KEY_UI_COMPOSE_POST,
                        methodTarget(XTargetResolver.KEY_UI_COMPOSE_POST, composePost));
            }
        }

        Class<?> successState = resolveClassByString(
                "com.x.urt", "Success(timelineType=",
                "ui.successState");
        if (successState != null) {
            Method postDetailTransform = resolvePostDetailTransform(successState);
            if (postDetailTransform != null) {
                targets.put(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                        methodTarget(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                                postDetailTransform));
            }
        }

        resolveComposeTimelines(targets);
        return targets;
    }

    private Class<?> resolveClassByString(String pkg, String needle, String key) {
        return PromotedMetadataResolver.findNonInterfaceByString(
                bridge, loader, log, pkg, needle, key);
    }

    private Method resolveComposePost(Class<?> availablePost) {
        Class<?> postRenderer = resolveClassByString(
                "com.x.urt.items.post", "PostDismissalTransition",
                "ui.postRendererClass");
        if (postRenderer == null) {
            return null;
        }
        Method match = null;
        for (Method m : postRenderer.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length < 8 || params.length > 10) {
                continue;
            }
            if (params[0] == Object.class || !params[0].isInterface()
                    || !params[0].isAssignableFrom(availablePost)) {
                continue;
            }
            if (!"androidx.compose.ui.Modifier".equals(params[1].getName())) {
                continue;
            }
            if (!"androidx.compose.runtime.Composer".equals(params[params.length - 3].getName())
                    || params[params.length - 2] != int.class
                    || params[params.length - 1] != int.class) {
                continue;
            }
            if (match != null) {
                log.info("resolver target=ui.composePost ambiguous=true");
                return null;
            }
            match = m;
        }
        if (match != null) {
            log.info("resolver target=ui.composePost method="
                    + UrtEmitResolver.dexDescriptorOf(match));
        }
        return match;
    }

    private Method resolvePostDetailTransform(Class<?> successState) {
        Class<?> component = resolveClassByString(
                "com.x.postdetail", "Focal post id read before the timeline exists",
                "ui.postDetailComponent");
        if (component == null) {
            return null;
        }
        Method match = null;
        for (Method m : component.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1 && params[0] == successState
                    && m.getReturnType() == successState) {
                if (match != null) {
                    log.info("resolver target=ui.postDetailTransform ambiguous=true");
                    return null;
                }
                match = m;
            }
        }
        if (match != null) {
            log.info("resolver target=ui.postDetailTransform method="
                    + UrtEmitResolver.dexDescriptorOf(match));
        }
        return match;
    }

    private void resolveComposeTimelines(Map<String, ResolvedTarget> out) {
        Class<?> urtUi = resolveClassByString(
                "com.x.urt.ui", "PagingIndicator",
                "ui.composeTimelineClass");
        if (urtUi == null) {
            return;
        }
        Method methodD = null;
        Method methodE = null;
        boolean ambiguousD = false;
        boolean ambiguousE = false;
        for (Method m : urtUi.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length < 25) {
                continue;
            }
            if (!"kotlin.Lazy".equals(params[0].getName())
                    || !List.class.isAssignableFrom(params[1])
                    || !params[2].isEnum()) {
                continue;
            }
            int n = params.length;
            if (n >= 4
                    && "androidx.compose.runtime.Composer".equals(params[n - 4].getName())
                    && params[n - 3] == int.class
                    && params[n - 2] == int.class
                    && params[n - 1] == int.class) {
                if (methodD != null) {
                    ambiguousD = true;
                } else {
                    methodD = m;
                }
            } else if (n >= 2
                    && "androidx.compose.runtime.Composer".equals(params[n - 2].getName())
                    && params[n - 1] == int.class) {
                if (methodE != null) {
                    ambiguousE = true;
                } else {
                    methodE = m;
                }
            }
        }
        if (ambiguousD) {
            log.info("resolver target=ui.composeTimelineD ambiguous=true");
        } else if (methodD != null) {
            out.put(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_D,
                    methodTarget(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_D, methodD));
            log.info("resolver target=ui.composeTimelineD method="
                    + UrtEmitResolver.dexDescriptorOf(methodD));
        }
        if (ambiguousE) {
            log.info("resolver target=ui.composeTimelineE ambiguous=true");
        } else if (methodE != null) {
            out.put(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                    methodTarget(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E, methodE));
            log.info("resolver target=ui.composeTimelineE method="
                    + UrtEmitResolver.dexDescriptorOf(methodE));
        }
    }

    private static ResolvedTarget methodTarget(String key, Method method) {
        return new ResolvedTarget(key, XTargetResolver.TIER_STRONG,
                DescriptorUtils.classDescriptorOf(method.getDeclaringClass()),
                UrtEmitResolver.dexDescriptorOf(method), 0, false);
    }
}
