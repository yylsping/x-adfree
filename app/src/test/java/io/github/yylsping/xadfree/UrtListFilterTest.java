package io.github.yylsping.xadfree;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.junit.Test;

public final class UrtListFilterTest {
    private AtomicInteger errors;
    private AdDetector detector;
    private UrtListFilter filter;

    @Before
    public void setUp() {
        errors = new AtomicInteger();
        detector = new AdDetector((modelClass, error) -> errors.incrementAndGet());
        filter = new UrtListFilter(detector);
    }

    @Test
    public void noAdsReturnsOriginalList() {
        List<?> input = Arrays.asList(new PlainEntry("tweet-1"), new PlainEntry("tweet-2"));

        assertSame(input, filter.filter(input));
        assertEquals(0, errors.get());
    }

    @Test
    public void promotedMetadataIsRemovedWithLazyPrefixCopy() {
        PlainEntry first = new PlainEntry("tweet-1");
        PlainEntry last = new PlainEntry("tweet-3");
        List<?> input = Arrays.asList(first, new PromotedEntry(), last);

        List<?> result = filter.filter(input);

        assertFalse(result == input);
        assertEquals(Arrays.asList(first, last), result);
    }

    @Test
    public void nestedModuleAdsAreRemoved() {
        ModuleEntry module = new ModuleEntry(
                Collections.singletonList(new ModuleItem(new PlainEntry("promoted-tweet"))));

        assertEquals(AdDetector.Verdict.AD, detector.detect(module).verdict);
    }

    @Test
    public void missingMethodsAreNegativelyCachedPerClass() {
        for (int index = 0; index < 100; index++) {
            assertEquals(AdDetector.Verdict.NOT_AD, detector.detect(new Object()).verdict);
        }

        assertEquals(1, detector.cachedPlanCount());
        assertEquals(0, errors.get());
    }

    @Test
    public void unknownVerdictsPassThrough() {
        Throwing throwing = new Throwing();
        PlainEntry last = new PlainEntry("tweet-2");
        List<?> input = Arrays.asList(throwing, new PromotedEntry(), last);

        // The UNKNOWN entry must survive; only the confirmed AD is removed.
        List<?> result = filter.filter(input);

        assertEquals(Arrays.asList(throwing, last), result);
    }

    @Test
    public void triStateVerdictsForDirectDetection() {
        assertEquals(AdDetector.Verdict.AD,
                detector.detect(new PromotedEntry()).verdict);
        assertEquals(AdDetector.Verdict.NOT_AD,
                detector.detect(new PlainEntry("tweet-1")).verdict);
    }

    @Test
    public void obfuscatedPureAdModuleIsDroppedAndMixedModuleIsRebuilt() {
        detector.setModelInterface(ObfItem.class);
        detector.setPromotedMetadataType(ObfPromoted.class);
        detector.setModuleTypes(ObfModule.class, ObfModuleItem.class);

        ObfPost organic = new ObfPost("tweet-organic", null);
        ObfPost ad = new ObfPost("tweet-ad", new ObfPromoted());
        ObfModule pureAdModule = new ObfModule(
                Collections.singletonList(new ObfModuleItem(ad)), "conv-ad");
        ObfModule mixedModule = new ObfModule(
                Arrays.asList(new ObfModuleItem(organic), new ObfModuleItem(ad)),
                "conv-mixed");
        ObfPost topLevel = new ObfPost("tweet-top", null);

        List<?> result = filter.filter(Arrays.asList(topLevel, pureAdModule, mixedModule));

        assertEquals(2, result.size());
        assertSame(topLevel, result.get(0));
        ObfModule rebuilt = (ObfModule) result.get(1);
        assertEquals("conv-mixed", rebuilt.f);
        assertEquals(1, rebuilt.c().size());
        assertSame(organic, rebuilt.c().get(0).a);
    }

    @Test
    public void moduleClassifiedAsAdItselfIsDroppedEvenWhenChildrenAreOrganic() {
        detector.setModelInterface(ObfItem.class);
        detector.setPromotedMetadataType(ObfPromoted.class);
        detector.setModuleTypes(ObfPromotedCarrierModule.class, ObfModuleItem.class);

        ObfPost organicChild = new ObfPost("tweet-organic-child", null);
        ObfPost adChild = new ObfPost("tweet-ad-child", new ObfPromoted());
        ObfPost topLevelOrganic = new ObfPost("tweet-top", null);

        // 1. Module carries promoted entryId prefix while its child is ordinary content.
        ObfPromotedCarrierModule promotedIdModule = new ObfPromotedCarrierModule(
                Collections.singletonList(new ObfModuleItem(organicChild)),
                "promoted-module-1",
                null);
        // 2. Module carries promotedMetadata field directly with ordinary and mixed children.
        ObfPromotedCarrierModule promotedFieldModule = new ObfPromotedCarrierModule(
                Collections.singletonList(new ObfModuleItem(organicChild)),
                "carousel-1",
                new ObfPromoted());
        ObfPromotedCarrierModule promotedMixedModule = new ObfPromotedCarrierModule(
                Arrays.asList(new ObfModuleItem(organicChild), new ObfModuleItem(adChild)),
                "carousel-2",
                new ObfPromoted());

        List<?> result = filter.filter(Arrays.asList(
                topLevelOrganic, promotedIdModule, promotedFieldModule, promotedMixedModule));

        assertEquals(Collections.singletonList(topLevelOrganic), result);
    }

    @Test
    public void obfuscatedNestedTrendAndEventSummaryPromotedPayloadsAreDetected() {
        detector.setModelInterface(ObfItem.class);
        detector.setPromotedMetadataType(ObfPromoted.class);

        ObfTrendWrapper organicTrend = new ObfTrendWrapper(
                new ObfTrendPayload("Organic Trend", null), "trend-organic");
        ObfTrendWrapper promotedTrend = new ObfTrendWrapper(
                new ObfTrendPayload("Sponsored Trend", new ObfPromoted()), "trend-sponsored");

        assertEquals(AdDetector.Verdict.NOT_AD, detector.detect(organicTrend).verdict);
        assertEquals(AdDetector.Verdict.AD, detector.detect(promotedTrend).verdict);

        List<?> filtered = filter.filter(Arrays.asList(organicTrend, promotedTrend));
        assertEquals(Collections.singletonList(organicTrend), filtered);
    }

    @Test
    public void obfuscatedModelEntriesParticipateInAdHelperSemanticWitness() throws Exception {
        detector.setModelInterface(ObfItem.class);
        detector.setPromotedMetadataType(ObfPromoted.class);
        detector.setAppIsAd(FakeObfAdHelper.class.getDeclaredMethod("isAd", ObfItem.class));

        assertEquals(AdDetector.HelperWitnessState.UNVERIFIED, detector.helperWitnessState());
        for (int i = 0; i < AdDetector.HELPER_MIN_SAMPLES - 1; i++) {
            detector.detect(new ObfPost("tweet-" + i, null));
        }
        detector.detect(new ObfPost("tweet-ad", new ObfPromoted()));

        assertEquals(AdDetector.HelperWitnessState.VERIFIED, detector.helperWitnessState());
    }

    @Test
    public void mixedModuleWithKotlinDefaultParametersAndMarkerConstructorsRebuildsCleanly() {
        detector.setModelInterface(ObfItem.class);
        detector.setPromotedMetadataType(ObfPromoted.class);
        detector.setModuleTypes(ObfDefaultArgModule.class, ObfModuleItem.class);

        ObfPost organic = new ObfPost("tweet-organic", null);
        ObfPost ad = new ObfPost("tweet-ad", new ObfPromoted());

        // 1. Obfuscated Kotlin model with default parameters: exposes both a 6-arg
        //    (..., int mask, DefaultConstructorMarker) constructor and a 5-arg
        //    R8-pruned (..., int mask) constructor with more params than the 4-arg
        //    primary constructor, plus a trailing lazy field.
        ObfDefaultArgModule obfMixed = new ObfDefaultArgModule(
                Arrays.asList(new ObfModuleItem(organic), new ObfModuleItem(ad)),
                "custom-header",
                "custom-footer",
                "conv-default");

        List<?> obfResult = filter.filter(Collections.singletonList(obfMixed));
        assertEquals(1, obfResult.size());
        ObfDefaultArgModule obfRebuilt = (ObfDefaultArgModule) obfResult.get(0);
        assertFalse(obfRebuilt == obfMixed);
        assertEquals("custom-header", obfRebuilt.b);
        assertEquals("custom-footer", obfRebuilt.c);
        assertEquals("conv-default", obfRebuilt.f);
        assertEquals(1, obfRebuilt.c().size());
        assertSame(organic, obfRebuilt.c().get(0).a);

        // 2. Unobfuscated Kotlin data-class module with component1..4 accessors,
        //    alphabetical field layout differing from constructor order, and a
        //    6-arg DefaultConstructorMarker constructor.
        detector.setModuleTypes(NamedKotlinDefaultArgModule.class, ModuleItem.class);
        PlainEntry plainOrganic = new PlainEntry("tweet-1");
        PlainEntry plainAd = new PlainEntry("promoted-tweet-2");
        NamedKotlinDefaultArgModule namedMixed = new NamedKotlinDefaultArgModule(
                Arrays.asList(new ModuleItem(plainOrganic), new ModuleItem(plainAd)),
                "named-header",
                "named-footer",
                "conv-named");

        List<?> namedResult = filter.filter(Collections.singletonList(namedMixed));
        assertEquals(1, namedResult.size());
        NamedKotlinDefaultArgModule namedRebuilt =
                (NamedKotlinDefaultArgModule) namedResult.get(0);
        assertFalse(namedRebuilt == namedMixed);
        assertEquals("named-header", namedRebuilt.header);
        assertEquals("named-footer", namedRebuilt.footer);
        assertEquals("conv-named", namedRebuilt.entryId);
        assertEquals(1, namedRebuilt.getItems().size());
        assertSame(plainOrganic, namedRebuilt.getItems().get(0).getItem());
    }

    public static final class Throwing {
        public Object getPromotedMetadata() {
            throw new IllegalStateException("broken");
        }
    }

    public static final class PlainEntry {
        private final String entryId;

        PlainEntry(String entryId) {
            this.entryId = entryId;
        }

        public String getEntryId() {
            return entryId;
        }
    }

    public static final class PromotedEntry {
        public Object getPromotedMetadata() {
            return new Object();
        }
    }

    public static final class ModuleEntry {
        private final List<ModuleItem> items;

        ModuleEntry(List<ModuleItem> items) {
            this.items = items;
        }

        public List<ModuleItem> getItems() {
            return items;
        }
    }

    public static final class ModuleItem {
        private final Object item;

        ModuleItem(Object item) {
            this.item = item;
        }

        public Object getItem() {
            return item;
        }
    }

    public interface ObfItem {
        String a();

        long p();

        Object s();
    }

    public static final class ObfPromoted {
    }

    public static final class ObfPost implements ObfItem {
        public final String c;
        public final ObfPromoted e;

        public ObfPost(String id, ObfPromoted promoted) {
            this.c = id;
            this.e = promoted;
        }

        @Override
        public String a() {
            return c;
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

    public static final class ObfModuleItem {
        public final ObfItem a;

        public ObfModuleItem(ObfItem a) {
            this.a = a;
        }
    }

    public static final class ObfModule implements ObfItem {
        public final List<ObfModuleItem> a;
        public final String f;

        public ObfModule(List<ObfModuleItem> a, String f) {
            this.a = a;
            this.f = f;
        }

        public List<ObfModuleItem> c() {
            return a;
        }

        @Override
        public String a() {
            return f;
        }

        @Override
        public long p() {
            return 2L;
        }

        @Override
        public Object s() {
            return null;
        }
    }

    public static final class ObfPromotedCarrierModule implements ObfItem {
        public final List<ObfModuleItem> a;
        public final String f;
        public final ObfPromoted g;

        public ObfPromotedCarrierModule(List<ObfModuleItem> a, String f, ObfPromoted g) {
            this.a = a;
            this.f = f;
            this.g = g;
        }

        public List<ObfModuleItem> c() {
            return a;
        }

        @Override
        public String a() {
            return f;
        }

        @Override
        public long p() {
            return 2L;
        }

        @Override
        public Object s() {
            return null;
        }
    }

    public static final class ObfTrendPayload {
        public final String a;
        public final ObfPromoted j;

        public ObfTrendPayload(String a, ObfPromoted j) {
            this.a = a;
            this.j = j;
        }
    }

    public static final class ObfTrendWrapper implements ObfItem {
        public final ObfTrendPayload a;
        public final String c;

        public ObfTrendWrapper(ObfTrendPayload a, String c) {
            this.a = a;
            this.c = c;
        }

        @Override
        public String a() {
            return c;
        }

        @Override
        public long p() {
            return 3L;
        }

        @Override
        public Object s() {
            return null;
        }
    }

    public static final class FakeObfAdHelper {
        public static boolean isAd(ObfItem item) {
            return item instanceof ObfPost && ((ObfPost) item).e != null;
        }
    }

    /** Mirrors kotlin.jvm.internal.DefaultConstructorMarker by simple name suffix. */
    public static final class DefaultConstructorMarker {
        private DefaultConstructorMarker() {
        }
    }

    public static final class ObfDefaultArgModule implements ObfItem {
        public final List<ObfModuleItem> a;
        public final String b;
        public final String c;
        public final String f;
        /** Trailing lazy delegate field (mirrors kotlin.Lazy field j on UrtTimelineModule). */
        public final Object j;

        /** Primary 4-arg constructor. */
        public ObfDefaultArgModule(List<ObfModuleItem> a, String b, String c, String f) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.f = f;
            this.j = a;
        }

        /** R8-pruned 5-arg default-mask constructor (more params than primary, incompatible mask). */
        public ObfDefaultArgModule(List<ObfModuleItem> a, String b, String c, String f, int mask) {
            this(a, (mask & 2) != 0 ? null : b, (mask & 4) != 0 ? null : c, f);
        }

        /** Standard Kotlin 6-arg default-parameter constructor (highest parameter count). */
        public ObfDefaultArgModule(List<ObfModuleItem> a, String b, String c, String f,
                                   int mask, DefaultConstructorMarker marker) {
            throw new AssertionError("DefaultConstructorMarker constructor must be excluded");
        }

        public List<ObfModuleItem> c() {
            return a;
        }

        @Override
        public String a() {
            return f;
        }

        @Override
        public long p() {
            return 2L;
        }

        @Override
        public Object s() {
            return null;
        }
    }

    public static final class NamedKotlinDefaultArgModule {
        // Declared alphabetically (not constructor order) to mirror DEX field ordering.
        public final String entryId;
        public final String footer;
        public final String header;
        public final List<ModuleItem> innerContent;

        public NamedKotlinDefaultArgModule(List<ModuleItem> innerContent, String header,
                                           String footer, String entryId) {
            this.innerContent = innerContent;
            this.header = header;
            this.footer = footer;
            this.entryId = entryId;
        }

        public NamedKotlinDefaultArgModule(List<ModuleItem> innerContent, String header,
                                           String footer, String entryId,
                                           int mask, DefaultConstructorMarker marker) {
            throw new AssertionError("DefaultConstructorMarker constructor must be excluded");
        }

        public List<ModuleItem> getItems() {
            return innerContent;
        }

        public List<ModuleItem> component1() {
            return innerContent;
        }

        public String component2() {
            return header;
        }

        public String component3() {
            return footer;
        }

        public String component4() {
            return entryId;
        }
    }
}
