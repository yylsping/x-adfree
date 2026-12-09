package io.github.yylsping.xadfree;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public final class CandidateScoringTest {
    private static Set<String> strings(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    private static CandidateScoring.CandidateFeatures features(
            Set<String> usingStrings, String methodName, boolean cpsShape,
            boolean shapeConflict, XTargetVerifier.TriState flowOverride,
            boolean inUrtPackage) {
        return new CandidateScoring.CandidateFeatures(
                usingStrings, methodName, cpsShape, shapeConflict, flowOverride, inUrtPackage);
    }

    @Test
    public void fullStrongFingerprintReachesStaticAcceptance() {
        CandidateScoring.Report report = CandidateScoring.scoreReport(features(
                strings(CandidateScoring.STRING_PRIMARY, CandidateScoring.STRING_SECONDARY,
                        CandidateScoring.STRING_SPACING, CandidateScoring.STRING_BRAND_SAFETY),
                "emit", true, false, XTargetVerifier.TriState.YES, true));

        assertTrue("score=" + report.score,
                report.score >= CandidateScoring.ACCEPT_STATIC);
        assertTrue(report.evidence.contains("strings:both"));
        assertTrue(report.evidence.contains("cpsShape"));
        assertTrue(report.evidence.contains("emitOverride"));
    }

    @Test
    public void primaryStringAloneIsNotStaticAcceptance() {
        CandidateScoring.Report report = CandidateScoring.scoreReport(features(
                strings(CandidateScoring.STRING_PRIMARY), "emit", true, false,
                XTargetVerifier.TriState.YES, false));

        assertTrue(report.score < CandidateScoring.ACCEPT_STATIC);
        assertTrue(report.score >= 0);
    }

    @Test
    public void packageAloneNeverAccepts() {
        CandidateScoring.Report report = CandidateScoring.scoreReport(features(
                Collections.<String>emptySet(), "emit", true, false,
                XTargetVerifier.TriState.YES, true));

        assertTrue(report.score < CandidateScoring.ACCEPT_WITH_WITNESS);
    }

    @Test
    public void unknownOverrideCreditsNothing() {
        int yes = CandidateScoring.score(features(
                Collections.<String>emptySet(), "emit", true, false,
                XTargetVerifier.TriState.YES, false));
        int unknown = CandidateScoring.score(features(
                Collections.<String>emptySet(), "emit", true, false,
                XTargetVerifier.TriState.UNKNOWN, false));

        // P1-2: an unverifiable check adds no credit and never validates.
        assertEquals(yes - 10, unknown);
    }

    @Test
    public void noOverridePenalizes() {
        int unknown = CandidateScoring.score(features(
                Collections.<String>emptySet(), "emit", true, false,
                XTargetVerifier.TriState.UNKNOWN, false));
        int no = CandidateScoring.score(features(
                Collections.<String>emptySet(), "emit", true, false,
                XTargetVerifier.TriState.NO, false));

        assertEquals(unknown - CandidateScoring.NO_INTERFACE_OVERRIDE_PENALTY, no);
    }

    @Test
    public void shapeConflictIsPenalizedHard() {
        CandidateScoring.Report clean = CandidateScoring.scoreReport(features(
                strings(CandidateScoring.STRING_PRIMARY), "emit", true, false,
                XTargetVerifier.TriState.UNKNOWN, false));
        CandidateScoring.Report conflicted = CandidateScoring.scoreReport(features(
                strings(CandidateScoring.STRING_PRIMARY), "emit", false, true,
                XTargetVerifier.TriState.UNKNOWN, false));

        assertEquals(clean.score - 25 - 15, conflicted.score);
        assertTrue(conflicted.evidence.contains("shapeConflict"));
    }

    @Test
    public void noEvidenceScoresZeroOrBelow() {
        CandidateScoring.Report report = CandidateScoring.scoreReport(features(
                Collections.<String>emptySet(), "bind", false, false,
                XTargetVerifier.TriState.UNKNOWN, false));

        assertEquals(0, report.score);
        assertEquals("none", report.evidence);
    }

    @Test
    public void ambiguityDetectsCloseTopScores() {
        List<CandidateScoring.ScoredCandidate> ranked = Arrays.asList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 55, "x"),
                new CandidateScoring.ScoredCandidate("LB;", "LB;->b()", 50, "y"));
        List<CandidateScoring.ScoredCandidate> clear = Arrays.asList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 95, "x"),
                new CandidateScoring.ScoredCandidate("LB;", "LB;->b()", 40, "y"));

        assertTrue(CandidateScoring.isAmbiguousTop(ranked));
        assertFalse(CandidateScoring.isAmbiguousTop(clear));
        assertFalse(CandidateScoring.isAmbiguousTop(
                Collections.singletonList(new CandidateScoring.ScoredCandidate(
                        "LA;", "LA;->a()", 55, "x"))));
    }

    @Test
    public void discoveryStopsOnlyOnUnambiguousLeader() {
        List<CandidateScoring.ScoredCandidate> clearLeader = Arrays.asList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 95,
                        "strings:both|adRemovalSemantics"),
                new CandidateScoring.ScoredCandidate("LB;", "LB;->b()", 40, "y"));
        List<CandidateScoring.ScoredCandidate> ambiguous = Arrays.asList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 95,
                        "strings:both|adRemovalSemantics"),
                new CandidateScoring.ScoredCandidate("LB;", "LB;->b()", 90,
                        "strings:both|adRemovalSemantics"));
        List<CandidateScoring.ScoredCandidate> weak = Collections.singletonList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 55,
                        "strings:both|adRemovalSemantics"));

        assertTrue(CandidateScoring.discoveryCanStop(clearLeader));
        assertFalse(CandidateScoring.discoveryCanStop(ambiguous));
        assertFalse(CandidateScoring.discoveryCanStop(weak));
        assertFalse(CandidateScoring.discoveryCanStop(Collections.<CandidateScoring.ScoredCandidate>emptyList()));
    }

    /**
     * A high-scoring candidate without ad-removal semantics must not stop
     * discovery: X has copied the business log strings into sibling
     * repositories, and such a method can outscore the real emit on strings
     * alone while lacking the removal logic.
     */
    @Test
    public void discoveryKeepsRunningWhenLeaderLacksAdRemovalSemantics() {
        List<CandidateScoring.ScoredCandidate> stringOnlyLeader = Arrays.asList(
                new CandidateScoring.ScoredCandidate("LA;", "LA;->a()", 95,
                        "strings:both|spacingLogic"),
                new CandidateScoring.ScoredCandidate("LB;", "LB;->b()", 40, "y"));

        assertFalse(CandidateScoring.discoveryCanStop(stringOnlyLeader));
    }

    /** The semantic feature needs both the removal reasons and the metrics. */
    @Test
    public void adRemovalSemanticsNeedsReasonsAndMetrics() {
        Set<String> full = new HashSet<>(Arrays.asList(
                CandidateScoring.STRING_SPACING,
                CandidateScoring.STRING_BRAND_SAFETY,
                CandidateScoring.STRING_LOGICAL_DUPLICATE,
                CandidateScoring.STRING_SPACING_METRIC,
                CandidateScoring.STRING_LOGICAL_DUPLICATE_METRIC));
        Set<String> reasonsOnly = new HashSet<>(Arrays.asList(
                CandidateScoring.STRING_SPACING,
                CandidateScoring.STRING_BRAND_SAFETY,
                CandidateScoring.STRING_LOGICAL_DUPLICATE));

        CandidateScoring.Report withBoth = CandidateScoring.scoreReport(
                new CandidateScoring.CandidateFeatures(full, "emit", true, false,
                        XTargetVerifier.TriState.YES, true));
        CandidateScoring.Report withReasons = CandidateScoring.scoreReport(
                new CandidateScoring.CandidateFeatures(reasonsOnly, "emit", true, false,
                        XTargetVerifier.TriState.YES, true));

        assertTrue(withBoth.evidence.contains("adRemovalSemantics"));
        assertFalse(withReasons.evidence.contains("adRemovalSemantics"));
        assertTrue(withBoth.score > withReasons.score);
    }
}
