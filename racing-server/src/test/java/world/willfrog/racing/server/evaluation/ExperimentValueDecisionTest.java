package world.willfrog.racing.server.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.ConfigurationCandidate;
import world.willfrog.racing.idl.ExperimentConfiguration;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentScope;
import world.willfrog.racing.idl.ExperimentStatus;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;
import world.willfrog.racing.idl.ValueSourceKind;

class ExperimentValueDecisionTest {
    private final ExperimentValueDecision decisions = new ExperimentValueDecision();
    private final ExperimentBucket.EvaluationKey key = new ExperimentBucket.EvaluationKey(
            "beta", "platform", "ns", "kind", "caller-1", "root-1", "exp-1");

    @Test
    void runningSelectsCandidateWithoutPublishedRuleCheck() {
        ExperimentRecord experiment = ExperimentRecord.newBuilder()
                .setExperimentId("exp-1")
                .setScope(ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform"))
                .setStatus(ExperimentStatus.RUNNING)
                .setPublished(PublishedExperimentConfiguration.newBuilder()
                        .setExperimentId("exp-1")
                        .setVersion(1)
                        .setConfiguration(ExperimentConfiguration.newBuilder()
                                .setCandidateA(candidate("a", "1", 1))
                                .setCandidateB(candidate("b", "2", 1))))
                .build();
        ExperimentValueDecision.Decision decision = decisions.select(key, experiment, "0", "{}");
        assertTrue(decision.requiresAssignment());
        assertEquals(ValueSourceKind.EXPERIMENT, decision.source().getKind());
        assertTrue("1".equals(decision.valueJson()) || "2".equals(decision.valueJson()));
    }

    @Test
    void endedReturnsFixedValueWithoutRuleCheck() {
        ExperimentRecord experiment = ExperimentRecord.newBuilder()
                .setExperimentId("exp-1")
                .setScope(ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform"))
                .setStatus(ExperimentStatus.ENDED)
                .setPublished(PublishedExperimentConfiguration.newBuilder()
                        .setExperimentId("exp-1")
                        .setVersion(2)
                        .setConfiguration(ExperimentConfiguration.getDefaultInstance()))
                .setFinalRecord(world.willfrog.racing.idl.ExperimentFinalRecord.newBuilder()
                        .setValueJson("9")
                        .setConfigurationVersion(2))
                .build();
        ExperimentValueDecision.Decision decision = decisions.select(key, experiment, "0", "{}");
        assertFalse(decision.requiresAssignment());
        assertEquals(ValueSourceKind.ENDED_FIXED, decision.source().getKind());
        assertEquals("9", decision.valueJson());
    }

    @Test
    void pausedKeepsOrdinaryDefault() {
        ExperimentRecord experiment = ExperimentRecord.newBuilder()
                .setExperimentId("exp-1")
                .setScope(ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform"))
                .setStatus(ExperimentStatus.PAUSED)
                .setPublished(PublishedExperimentConfiguration.newBuilder()
                        .setExperimentId("exp-1")
                        .setVersion(1)
                        .setConfiguration(ExperimentConfiguration.getDefaultInstance()))
                .build();
        ExperimentValueDecision.Decision decision = decisions.select(key, experiment, "3", "{\"k\":1}");
        assertTrue(decision.requiresAssignment());
        assertEquals(ValueSourceKind.ORDINARY_DEFAULT, decision.source().getKind());
        assertEquals("3", decision.valueJson());
    }

    private static ConfigurationCandidate candidate(String id, String value, int weight) {
        return ConfigurationCandidate.newBuilder().setCandidateId(id).setValueJson(value).setWeight(weight).build();
    }
}
