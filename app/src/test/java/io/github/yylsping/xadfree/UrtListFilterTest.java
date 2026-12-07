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
}
