package io.github.yylsping.xadfree;

import org.luckypray.dexkit.DexKitBridge;

/**
 * Locates {@code UrtTimelineModule} and {@code UrtTimelineModuleItem} across
 * obfuscated model layers using their {@code toString()} markers, with semantic
 * class names tried first.
 */
final class TimelineModuleResolver {
    static final String SEMANTIC_MODULE = "com.x.models.timelines.items.UrtTimelineModule";
    static final String SEMANTIC_MODULE_ITEM = "com.x.models.timelines.items.UrtTimelineModuleItem";
    static final String TO_STRING_MODULE = "UrtTimelineModule(innerContent=";
    static final String TO_STRING_MODULE_ITEM = "UrtTimelineModuleItem(item=";
    static final String ITEMS_PACKAGE = "com.x.models.timelines.items";

    private final DexKitBridge bridge;
    private final ClassLoader loader;
    private final ModuleLog log;

    TimelineModuleResolver(DexKitBridge bridge, ClassLoader loader, ModuleLog log) {
        this.bridge = bridge;
        this.loader = loader;
        this.log = log;
    }

    Class<?> resolveModule() {
        return resolveModelClass("model.urtTimelineModule", SEMANTIC_MODULE, TO_STRING_MODULE);
    }

    Class<?> resolveModuleItem() {
        return resolveModelClass("model.urtTimelineModuleItem",
                SEMANTIC_MODULE_ITEM, TO_STRING_MODULE_ITEM);
    }

    private Class<?> resolveModelClass(String targetKey, String semanticName, String marker) {
        try {
            Class<?> semantic = Class.forName(semanticName, false, loader);
            log.info("resolver target=" + targetKey + " path=semantic_name"
                    + " descriptor=" + DescriptorUtils.classDescriptorOf(semantic));
            return semantic;
        } catch (Throwable ignored) {
        }
        return PromotedMetadataResolver.findNonInterfaceByString(
                bridge, loader, log, ITEMS_PACKAGE, marker, targetKey);
    }
}
