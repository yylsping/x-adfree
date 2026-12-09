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

    @Test
    public void persistentListRemovalSurvivesImplementationSwapAcross32Boundary() {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();
        String timelineDesc = DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class)
                + "->e(Ljava/lang/Object;Ljava/util/List;Ljava/lang/Object;)V";
        targets.put(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                new ResolvedTarget(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class),
                        timelineDesc, 0, false));

        assertEquals(1, hooks.installFromTargets(targets, getClass().getClassLoader()));
        FakeHookFramework.Install install = framework.findById("xadfree-ui-compose-timeline");
        assertNotNull(install);

        UrtListFilterTest.ObfPost organic = new UrtListFilterTest.ObfPost("t-ok", null);
        UrtListFilterTest.ObfPost ad1 = new UrtListFilterTest.ObfPost(
                "t-ad-1", new UrtListFilterTest.ObfPromoted());
        UrtListFilterTest.ObfPost ad2 = new UrtListFilterTest.ObfPost(
                "t-ad-2", new UrtListFilterTest.ObfPromoted());
        UrtListFilterTest.ObfModule mixedModule = new UrtListFilterTest.ObfModule(
                Arrays.asList(
                        new UrtListFilterTest.ObfModuleItem(organic),
                        new UrtListFilterTest.ObfModuleItem(ad1)),
                "conv-mixed");

        // 34 items -> first removal shrinks 34->33 (still LargeTrieList),
        // second removal shrinks 33->32 (transitions to SmallTailList!).
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 34; i++) {
            if (i == 4) {
                items.add(ad1);
            } else if (i == 10) {
                items.add(mixedModule);
            } else if (i == 33) {
                items.add(ad2);
            } else {
                items.add(new UrtListFilterTest.ObfPost("t-" + i, null));
            }
        }

        LargeTrieList<Object> input = new LargeTrieList<>(items);
        FakeHookFramework.Chain chain = install.fire(new Object(), input, "FOR_YOU");

        assertEquals(1, chain.replacements.size());
        @SuppressWarnings("unchecked")
        List<Object> filtered = (List<Object>) chain.replacements.get(0)[1];
        assertEquals(SmallTailList.class, filtered.getClass());
        assertEquals(32, filtered.size());
        // Original index 10 shifted to index 9 after index 4 was removed.
        UrtListFilterTest.ObfModule rebuilt = (UrtListFilterTest.ObfModule) filtered.get(9);
        assertEquals(1, rebuilt.c().size());
        assertSame(organic, rebuilt.c().get(0).a);
    }

    @Test
    public void focalPromotedPostSurvivesTransformComposeTimelineAndRenderer() throws Throwable {
        Map<String, ResolvedTarget> targets = new LinkedHashMap<>();
        targets.put(XTargetResolver.KEY_UI_AVAILABLE_POST,
                new ResolvedTarget(XTargetResolver.KEY_UI_AVAILABLE_POST,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeAvailablePostWithId.class),
                        "", 0, false));
        String transformDesc = DescriptorUtils.classDescriptorOf(FakeFocalPostDetailComponent.class)
                + "->T(" + DescriptorUtils.classDescriptorOf(FakeSuccessState.class) + ")"
                + DescriptorUtils.classDescriptorOf(FakeSuccessState.class);
        targets.put(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                new ResolvedTarget(XTargetResolver.KEY_UI_POST_DETAIL_TRANSFORM,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeFocalPostDetailComponent.class),
                        transformDesc, 0, false));
        String timelineDesc = DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class)
                + "->e(Ljava/lang/Object;Ljava/util/List;Ljava/lang/Object;)V";
        targets.put(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                new ResolvedTarget(XTargetResolver.KEY_UI_COMPOSE_TIMELINE_E,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class),
                        timelineDesc, 0, false));
        String composePostDesc = DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class)
                + "->r2(" + DescriptorUtils.classDescriptorOf(FakeAvailablePostWithId.class) + ")V";
        targets.put(XTargetResolver.KEY_UI_COMPOSE_POST,
                new ResolvedTarget(XTargetResolver.KEY_UI_COMPOSE_POST,
                        XTargetResolver.TIER_STRONG,
                        DescriptorUtils.classDescriptorOf(FakeComposeRenderer.class),
                        composePostDesc, 0, false));

        assertEquals(3, hooks.installFromTargets(targets, getClass().getClassLoader()));
        FakeHookFramework.Install transformHook = framework.findById("xadfree-ui-postdetail-transform");
        FakeHookFramework.Install timelineHook = framework.findById("xadfree-ui-compose-timeline");
        FakeHookFramework.Install postHook = framework.findById("xadfree-ui-compose-post");

        FakePostId focalId = new FakePostId(9001L);
        FakePostId adReplyId = new FakePostId(9002L);
        FakeSharedUser currentUser = new FakeSharedUser("viewer-1");
        FakeFocalPostDetailComponent component =
                new FakeFocalPostDetailComponent(currentUser, focalId);

        ObfPostWithEntity focalPromoted = new ObfPostWithEntity(
                "non-entity-first-field",
                new FakePostEntity(focalId),
                "promoted-tweet-9001",
                new UrtListFilterTest.ObfPromoted());
        ObfPostWithEntity adReply = new ObfPostWithEntity(
                "non-entity-first-field",
                new FakePostEntity(adReplyId),
                "promoted-tweet-9002",
                new UrtListFilterTest.ObfPromoted());
        FakePersistentList<Object> rawItems = new FakePersistentList<>(
                Arrays.asList(focalPromoted, adReply));
        FakeSuccessState inputState = new FakeSuccessState("CONVERSATION", rawItems);

        HookFramework.HookInvocation transformInvocation = new HookFramework.HookInvocation() {
            @Override
            public Object getThisObject() {
                return component;
            }

            @Override
            public Object getArg(int index) {
                return inputState;
            }

            @Override
            public int argCount() {
                return 1;
            }

            @Override
            public Object proceed() {
                return inputState;
            }

            @Override
            public Object proceed(Object[] args) {
                return inputState;
            }
        };

        // 1. State transform keeps the promoted focal post and drops the ad reply.
        FakeSuccessState transformed =
                (FakeSuccessState) transformHook.callback.intercept(transformInvocation);
        assertEquals(1, transformed.b.size());
        assertSame(focalPromoted, transformed.b.get(0));

        // 2. Compose CONVERSATION timeline also preserves the focal post while stripping ad replies.
        FakeHookFramework.Chain convChain = timelineHook.fire(
                new Object(), rawItems, "CONVERSATION");
        assertEquals(1, convChain.replacements.size());
        @SuppressWarnings("unchecked")
        List<Object> convFiltered = (List<Object>) convChain.replacements.get(0)[1];
        assertEquals(Collections.singletonList(focalPromoted), convFiltered);

        // 3. Non-conversation timelines (e.g. FOR_YOU) still strip the same promoted post.
        FakeHookFramework.Chain homeChain = timelineHook.fire(
                new Object(), new FakePersistentList<>(Collections.singletonList(focalPromoted)),
                "FOR_YOU");
        assertEquals(1, homeChain.replacements.size());
        @SuppressWarnings("unchecked")
        List<Object> homeFiltered = (List<Object>) homeChain.replacements.get(0)[1];
        assertEquals(0, homeFiltered.size());

        // 4. Compose post renderer renders the focal promoted post, but skips ad replies
        //    (even when both share currentUser).
        FakeHookFramework.Chain focalRender = postHook.fire(new FakeAvailablePostWithId(
                "promoted-tweet-9001", focalId, currentUser, new UrtListFilterTest.ObfPromoted()));
        assertSame(FakeHookFramework.ORIGINAL, focalRender.result());

        FakeHookFramework.Chain adReplyRender = postHook.fire(new FakeAvailablePostWithId(
                "promoted-tweet-9002", adReplyId, currentUser, new UrtListFilterTest.ObfPromoted()));
        assertNull(adReplyRender.result());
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

        public static void r2(FakeAvailablePostWithId post) {
        }

        public static void e(Object lazy, List<?> list, Object timelineType) {
        }
    }

    public static final class FakePostId {
        public final long id;

        public FakePostId(long id) {
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof FakePostId) && ((FakePostId) o).id == id;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(id);
        }
    }

    public static final class FakeSharedUser {
        public final String userId;

        public FakeSharedUser(String userId) {
            this.userId = userId;
        }
    }

    public static final class FakePostEntity {
        private final FakePostId id;

        public FakePostEntity(FakePostId id) {
            this.id = id;
        }

        public FakePostId getId() {
            return id;
        }
    }

    public static final class ObfPostWithEntity implements UrtListFilterTest.ObfItem {
        /** Deliberately placed before {@code entity} so a missing getId() must not abort field scan. */
        public final String headerLabel;
        public final FakePostEntity entity;
        public final String entryId;
        public final UrtListFilterTest.ObfPromoted promoted;

        public ObfPostWithEntity(String headerLabel, FakePostEntity entity,
                                 String entryId, UrtListFilterTest.ObfPromoted promoted) {
            this.headerLabel = headerLabel;
            this.entity = entity;
            this.entryId = entryId;
            this.promoted = promoted;
        }

        @Override
        public String a() {
            return entryId;
        }

        @Override
        public long p() {
            return 1L;
        }

        @Override
        public Object s() {
            return null;
        }
    }

    public static final class FakeFocalPostDetailComponent {
        public final FakeSharedUser currentUser;
        public final FakePostId focalPostId;

        public FakeFocalPostDetailComponent(FakeSharedUser currentUser, FakePostId focalPostId) {
            this.currentUser = currentUser;
            this.focalPostId = focalPostId;
        }

        public FakeSuccessState T(FakeSuccessState state) {
            return state;
        }
    }

    public static final class FakeAvailablePostWithId {
        public final String a;
        public final FakePostId c;
        public final FakeSharedUser f;
        public final UrtListFilterTest.ObfPromoted r;

        public FakeAvailablePostWithId(String a, FakePostId c, FakeSharedUser f,
                                       UrtListFilterTest.ObfPromoted r) {
            this.a = a;
            this.c = c;
            this.f = f;
            this.r = r;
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

        public FakeSuccessState(String a, FakePersistentList<?> b,
                                int mask, UrtListFilterTest.DefaultConstructorMarker marker) {
            throw new AssertionError("DefaultConstructorMarker constructor must be excluded");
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

    /**
     * Trie-backed persistent list (>= 33 items) whose {@code removeAt} transitions
     * to a distinct {@link SmallTailList} implementation once size drops to 32,
     * reproducing {@code kotlinx.collections.immutable} PersistentVector -> SmallPersistentVector.
     */
    public static final class LargeTrieList<E> extends AbstractList<E> {
        private final List<E> backing;

        public LargeTrieList(List<E> backing) {
            if (backing.size() <= 32) {
                throw new IllegalArgumentException("LargeTrieList requires >= 33 items");
            }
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

        /** Obfuscated persistent insert(index, element) -> size + 1; must not be mistaken for set. */
        public List<E> a(int index, E element) {
            List<E> copy = new ArrayList<>(backing);
            copy.add(index, element);
            return new LargeTrieList<>(copy);
        }

        public List<E> h(int index, E element) {
            List<E> copy = new ArrayList<>(backing);
            copy.set(index, element);
            return new LargeTrieList<>(copy);
        }

        public List<E> f(int index) {
            List<E> copy = new ArrayList<>(backing);
            copy.remove(index);
            return copy.size() <= 32 ? new SmallTailList<>(copy) : new LargeTrieList<>(copy);
        }
    }

    /** Small persistent vector (<= 32 items), distinct class with different method declarations. */
    public static final class SmallTailList<E> extends AbstractList<E> {
        private final List<E> backing;

        public SmallTailList(List<E> backing) {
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

        public SmallTailList<E> removeAt(int index) {
            List<E> copy = new ArrayList<>(backing);
            copy.remove(index);
            return new SmallTailList<>(copy);
        }

        public SmallTailList<E> setAt(int index, E element) {
            List<E> copy = new ArrayList<>(backing);
            copy.set(index, element);
            return new SmallTailList<>(copy);
        }
    }
}
