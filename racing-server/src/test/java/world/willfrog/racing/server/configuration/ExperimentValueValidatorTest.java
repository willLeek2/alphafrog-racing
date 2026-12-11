package world.willfrog.racing.server.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.ConfigurationCandidate;
import world.willfrog.racing.idl.ConfigurationJsonType;
import world.willfrog.racing.idl.ConfigurationObjectField;
import world.willfrog.racing.idl.ExperimentConfiguration;
import world.willfrog.racing.idl.ExperimentRunMode;
import world.willfrog.racing.idl.ExperimentScope;
import world.willfrog.racing.idl.ExperimentValueRules;
import world.willfrog.racing.idl.ExperimentValueType;
import world.willfrog.racing.idl.FieldViolation;
import world.willfrog.racing.idl.OfflineReadinessEvidence;
import world.willfrog.racing.idl.PromptScope;
import world.willfrog.racing.idl.PromptTargetRef;
import world.willfrog.racing.idl.PromptVersionRef;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;

class ExperimentValueValidatorTest {
    private final ExperimentValueValidator validator = new ExperimentValueValidator();

    @Test
    void draftAllowsIncompleteConfiguration() {
        validator.validateDraft(ExperimentConfiguration.getDefaultInstance());
    }

    @Test
    void publishedRequiresIdentityFieldsAndRules() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validatePublished(ExperimentConfiguration.getDefaultInstance()));
        assertField(failure, "name", "REQUIRED");
        assertField(failure, "rules", "REQUIRED");
    }

    @Test
    void publishedRejectsDuplicateCandidateIds() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validatePublished(publishable().toBuilder()
                        .setCandidateB(candidate("a", "2", "b-meaning", 1)).build()));
        assertField(failure, "candidate_b.candidate_id", "DUPLICATE");
    }

    @Test
    void publishedRejectsNonPositiveTotalWeight() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validatePublished(publishable().toBuilder()
                        .setCandidateA(candidate("a", "1", "a-meaning", 0))
                        .setCandidateB(candidate("b", "2", "b-meaning", 0)).build()));
        assertField(failure, "weights", "INVALID_WEIGHT");
    }

    @Test
    void draftRejectsNegativeWeight() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateDraft(ExperimentConfiguration.newBuilder()
                        .setCandidateA(ConfigurationCandidate.newBuilder().setWeight(-1)).build()));
        assertField(failure, "candidate_a.weight", "INVALID_WEIGHT");
    }

    @Test
    void publishedOfflineRequiresDataset() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validatePublished(publishable().toBuilder()
                        .setRunMode(ExperimentRunMode.OFFLINE).build()));
        assertField(failure, "dataset_id", "REQUIRED");
        assertField(failure, "dataset_version", "REQUIRED");
    }

    @Test
    void publishedOnlineReturnsTotalWeight() {
        assertEquals(2, validator.validatePublished(publishable()));
    }

    @Test
    void numberValueOutsideRangeIsRejected() {
        ExperimentValueRules rules = ExperimentValueRules.newBuilder()
                .setType(ExperimentValueType.NUMBER).setMinimum(0).setMaximum(10).build();
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateValue("11", rules, "value_json"));
        assertField(failure, "value_json", "INVALID_VALUE");
    }

    @Test
    void booleanIsNotASupportedTopLevelValue() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateSupportedValue("true", "value_json"));
        assertField(failure, "value_json", "INVALID_VALUE");
    }

    @Test
    void trailingJsonIsRejected() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateSupportedValue("1 2", "value_json"));
        assertField(failure, "value_json", "INVALID_VALUE");
    }

    @Test
    void jsonObjectMissingRequiredFieldIsRejected() {
        ExperimentValueRules rules = ExperimentValueRules.newBuilder()
                .setType(ExperimentValueType.JSON_OBJECT)
                .addRequiredFields(ConfigurationObjectField.newBuilder()
                        .setName("score").setType(ConfigurationJsonType.JSON_NUMBER))
                .build();
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateValue("{\"ok\":true}", rules, "value_json"));
        assertField(failure, "value_json.score", "INVALID_VALUE");
    }

    @Test
    void rangeRulesDoNotApplyToStringType() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateDraft(ExperimentConfiguration.newBuilder()
                        .setRules(ExperimentValueRules.newBuilder()
                                .setType(ExperimentValueType.STRING).setMinimum(1))
                        .build()));
        assertField(failure, "rules", "INAPPLICABLE_RULE");
    }

    @Test
    void duplicatePromptReferencesAreRejected() {
        PromptTargetRef ref = PromptTargetRef.newBuilder()
                .setPromptVersion(PromptVersionRef.newBuilder()
                        .setScope(PromptScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform"))
                        .setPromptId("p1").setVersion(1))
                .build();
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateDraft(ExperimentConfiguration.newBuilder()
                        .addPromptReferences(ref).addPromptReferences(ref).build()));
        assertField(failure, "prompt_references[1]", "DUPLICATE");
    }

    @Test
    void activationWithoutPublishedConfigurationFails() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateActivation(scope(), null, null, "admin", true, Instant.parse("2026-01-01T00:00:00Z")));
        assertField(failure, "published", "REQUIRED");
    }

    @Test
    void onlineActivationDoesNotRequireReadiness() {
        PublishedExperimentConfiguration published = PublishedExperimentConfiguration.newBuilder()
                .setConfiguration(publishable()).build();
        assertNull(validator.validateActivation(scope(), published, null, "admin", true,
                Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    void offlineActivationRequiresAdminReadiness() {
        PublishedExperimentConfiguration published = PublishedExperimentConfiguration.newBuilder()
                .setConfiguration(offline()).build();
        ExperimentConfigurationException forbidden = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateActivation(scope(), published, readiness(), "runtime", false,
                        Instant.parse("2026-01-01T00:00:00Z")));
        assertEquals("FORBIDDEN", forbidden.error().getCode());

        OfflineReadinessEvidence accepted = validator.validateActivation(scope(), published, readiness(), "admin", true,
                Instant.parse("2026-01-01T00:00:00Z"));
        assertEquals("admin", accepted.getAcceptedFromPrincipal());
        assertEquals("2026-01-01T00:00:00Z", accepted.getAcceptedAt());
    }

    @Test
    void offlineReadinessMustMatchDataset() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateOfflineReadiness(offline(),
                        readiness().toBuilder().setDatasetVersion("other").build(),
                        "admin", true, Instant.parse("2026-01-01T00:00:00Z")));
        assertField(failure, "readiness.dataset_version", "DATASET_MISMATCH");
    }

    @Test
    void endWithoutPublishedConfigurationIsInvalidState() {
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateFinal("1", "win", "rel-1", null, java.util.List.of()));
        assertEquals("INVALID_STATE", failure.error().getCode());
    }

    @Test
    void endValueMustMatchPublishedRules() {
        PublishedExperimentConfiguration published = PublishedExperimentConfiguration.newBuilder()
                .setConfiguration(publishable()).build();
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> validator.validateFinal("\"text\"", "win", "rel-1", published, java.util.List.of()));
        assertField(failure, "value_json", "INVALID_VALUE");
    }

    private static ExperimentConfiguration publishable() {
        return ExperimentConfiguration.newBuilder()
                .setName("name").setPurpose("purpose").setHypothesis("hypothesis").setResponsible("owner")
                .setRunMode(ExperimentRunMode.ONLINE)
                .setRules(ExperimentValueRules.newBuilder().setType(ExperimentValueType.NUMBER))
                .setCandidateA(candidate("a", "1", "a-meaning", 1))
                .setCandidateB(candidate("b", "2", "b-meaning", 1))
                .build();
    }

    private static ExperimentConfiguration offline() {
        return publishable().toBuilder()
                .setRunMode(ExperimentRunMode.OFFLINE)
                .setDatasetId("ds-1").setDatasetVersion("v1")
                .build();
    }

    private static ConfigurationCandidate candidate(String id, String value, String meaning, long weight) {
        return ConfigurationCandidate.newBuilder()
                .setCandidateId(id).setValueJson(value).setMeaning(meaning).setWeight(weight).build();
    }

    private static ExperimentScope scope() {
        return ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform").build();
    }

    private static OfflineReadinessEvidence readiness() {
        return OfflineReadinessEvidence.newBuilder()
                .setDatasetId("ds-1").setDatasetVersion("v1").setReady(true)
                .setEvidenceLocation("s3://bucket/ready.json")
                .setCheckedAt("2026-01-01T00:00:00Z")
                .build();
    }

    private static void assertField(ExperimentConfigurationException failure, String field, String code) {
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
        assertTrue(failure.error().getFieldViolationsList().stream()
                        .anyMatch(v -> field.equals(v.getField()) && code.equals(v.getCode())),
                () -> field + "/" + code + " missing in " + failure.error().getFieldViolationsList().stream()
                        .map(FieldViolation::toString).toList());
    }
}
