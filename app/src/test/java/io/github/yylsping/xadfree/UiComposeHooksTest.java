package io.github.yylsping.xadfree;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;

public final class UiComposeHooksTest {
    private FakeHookFramework framework;
    private AdDetector detector;
    private UiComposeHooks hooks;

    @Before
    public void setUp() {
        framework = new FakeHookFramework();
        detector = new AdDetector((cls, err) -> { });
        detector.setModelInterface(UrtListFilterTest.ObfItem.class);
        detector.setPromotedMetadataType(UrtListFilterTest.ObfPromoted.class);
        detector.setModuleTypes(
                UrtListFilterTest.ObfModule.class,
                UrtListFilterTest.ObfModuleItem.class);
        UrtListFilter filter = new UrtListFilter(detector);
        hooks = new UiComposeHooks(framework, ModuleLog.silent(), detector, filter);
    }

    @Test
    public void composePostSkipsPromotedAndAllowsOrganic() throws Exception {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();
        targets.put(XTargetResolver.KEY_UI_AVAILABLE_POST,
                new ResolvedTarget(XTargetResolver.KEY_UI_AVAILABLE_POST,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeAvailablePost.class),
                        "", 0, true));
        String composePostDesc = DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class)
                + "->r(" + DescriptorUtils.classDescriptorOf(FakeAvailablePost.class) + ")V";
        targets.put(XTargetResolver.KEY_UI_COMPOSE_POST,
                new ResolvedTarget(XTargetResolver.KEY_UI_COMPOSE_POST,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class),
                        composePostDesc, 0, true));

        assertEquals(1, hooks.installFromTargets(targets, getClass().getClassLoader()));
        FakeHookFramework.Install install = framework.findById("xadfree-ui-compose-post");
        assertNotNull(install);

        FakeHookFramework.Chain adChain = install.fire(
                new FakeAvailablePost("ad-1", new UrtListFilterTest.ObfPromoted()));
        assertNull(adChain.result());

        FakeHookFramework.Chain organicChain = install.fire(
                new FakeAvailablePost("organic-1", null));
        assertSame(FakeHookFramework.ORIGINAL, organicChain.result());
    }

    @Test
    public void composeTimelineFiltersPersistentListWithoutMutation() {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();
        String timelineDesc = DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class)
                + "->e(Ljava/lang/Object;Ljava/util/List;Ljava/lang/Object;)V";
        targets.put(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                new ResolvedTarget(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class),
                        timelineDesc, 0, true));

        assertEquals(1, hooks.installFromTargets(targets, getClass().getClassLoader()));
        FakeHookFramework.Install install = framework.findById("xadfree-ui-compose-timeline");
        assertNotNull(install);

        UrtListFilterTest.ObfPost organic = new UrtListFilterTest.ObfPost("t-1", null);
        UrtListFilterTest.ObfPost ad = new UrtListFilterTest.ObfPost(
                "t-ad", new UrtListFilterTest.ObfPromoted());
        UrtListFilterTest.ObfModule adModule = new UrtListFilterTest.ObfModule(
                Collections.singletonList(new UrtListFilterTest.ObfModuleItem(ad)),
                "conv-ad");
        UrtListFilterTest.ObfModule mixedModule = new UrtListFilterTest.ObfModule(
                Arrays.asList(
                        new UrtListFilterTest.ObfModuleItem(organic),
                        new UrtListFilterTest.ObfModuleItem(ad)),
                "conv-mixed");

        FakePersistentList<Object> input = new FakePersistentList<>(
                Arrays.asList(organic, adModule, mixedModule));
        FakeHookFramework.Chain chain = install.fire(new Object(), input, "CONVERSATION");

        assertEquals(1, chain.replacements.size());
        @SuppressWarnings("unchecked")
        List<Object> filtered = (List<Object>) chain.replacements.get(0)[1];
        assertEquals(2, filtered.size());
        assertSame(organic, filtered.get(0));
        UrtListFilterTest.ObfModule rebuilt = (UrtListFilterTest.ObfModule) filtered.get(1);
        assertEquals(1, rebuilt.c().size());
        assertSame(organic, rebuilt.c().get(0).a);
    }

    @Test
    public void postDetailTransformFiltersPromotedModules() {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();
        String transformDesc = DescriptorUtils.classDescriptorOf(FakePostDetailComponent.class)
                + "->T(" + DescriptorUtils.classDescriptorOf(FakeSuccessState.class) + ")"
                + DescriptorUtils.classDescriptorOf(FakeSuccessState.class);
        targets.put(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                new ResolvedTarget(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakePostDetailComponent.class),
                        transformDesc, 0, true));

        assertEquals(1, hooks.installFromTargets(targets, getClass().getClassLoader()));
        FakeHookFramework.Install install = framework.findById("xadfree-ui-postdetail-transform");
        assertNotNull(install);

        UrtListFilterTest.ObfPost organic = new UrtListFilterTest.ObfPost("t-1", null);
        UrtListFilterTest.ObfPost ad = new UrtListFilterTest.ObfPost(
                "t-ad", new UrtListFilterTest.ObfPromoted());
        UrtListFilterTest.ObfModule adModule = new UrtListFilterTest.ObfModule(
                Collections.singletonList(new UrtListFilterTest.ObfModuleItem(ad)),
                "conv-ad");
        FakeSuccessState input = new FakeSuccessState(
                "CONVERSATION", new FakePersistentList<>(Arrays.asList(organic, adModule)));

        HookFramework.HookInvocation invocation = new HookFramework.HookInvocation() {
            @Override
            public Object getArg(int index) {
                return input;
            }

            @Override
            public int argCount() {
                return 1;
            }

            @Override
            public Object proceed() {
                return input;
            }

            @Override
            public Object proceed(Object[] args) {
                return input;
            }
        };

        FakeSuccessState out = null;
        try {
            out = (FakeSuccessState) install.callback.intercept(invocation);
        } catch (Throwable error) {
            throw new AssertionError(error);
        }
        assertNotNull(out);
        assertEquals(1, out.b.size());
        assertSame(organic, out.b.get(0));
    }

    public static final class FakeAvailablePost {
        public final String a;
        public final UrtListFilterTest.ObfPromoted r;

        public FakeAvailablePost(String a, UrtListFilterTest.ObfPromoted r) {
            this.a = a;
            this.r = r;
        }
    }

    public static final class FakeComposeRenderer {
        public static void r(FakeAvailablePost post) {
        }

        public static void e(Object lazy, List<?> list, Object timelineType) {
        }
    }

    public static final class FakePostDetailComponent {
        public FakeSuccessState T(FakeSuccessState state) {
            return state;
        }
    }

    public static final class FakeSuccessState {
        public final String a;
        public final FakePersistentList<?> b;

        public FakeSuccessState(String a, FakePersistentList<?> b) {
            this.a = a;
            this.b = b;
        }
    }

    /** Mimics kotlinx.collections.immutable.implementations.immutableList.a (f=removeAt, h=set). */
    public static final class FakePersistentList<E> extends AbstractList<E> {
        private final List<E> backing;

        public FakePersistentList(List<E> backing) {
            this.backing = new ArrayList<>(backing);
        }

        @Override
        public E get(int index) {
            return backing.get(index);
        }

        @Override
        public int size() {
            return backing.size();
        }

        public FakePersistentList<E> f(int index) {
            List<E> copy = new ArrayList<>(backing);
            copy.remove(index);
            return new FakePersistentList<>(copy);
        }

        public FakePersistentList<E> h(int index, E element) {
            List<E> copy = new ArrayList<>(backing);
            copy.set(index, element);
            return new FakePersistentList<>(copy);
        }
    }
}
