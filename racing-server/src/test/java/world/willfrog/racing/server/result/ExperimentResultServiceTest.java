package world.willfrog.racing.server.result;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.CorrectExperimentResultRequest;
import world.willfrog.racing.idl.DeleteExperimentResultRequest;
import world.willfrog.racing.idl.ExperimentConfiguration;
import world.willfrog.racing.idl.ExperimentResultPage;
import world.willfrog.racing.idl.ExperimentRunMode;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;
import world.willfrog.racing.idl.QueryExperimentResultRequest;
import world.willfrog.racing.idl.SummarizeExperimentResultRequest;
import world.willfrog.racing.idl.SupplementExperimentResultRequest;
import world.willfrog.racing.server.configuration.ExperimentConfigurationRepository;
import world.willfrog.racing.server.result.ExperimentResultMapper.FeedbackRow;
import world.willfrog.racing.server.result.ExperimentResultMapper.ResultRow;
import world.willfrog.racing.server.result.ExperimentResultMapper.SummaryCount;
import world.willfrog.racing.server.security.RacingServiceException;

class ExperimentResultServiceTest {
    private static final String USAGE_ID = "11111111-1111-1111-1111-111111111111";

    @Test
    void queryRejectsNonPositiveConfigurationVersion() {
        ExperimentResultService service = service(new FakeResults(), versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.query(QueryExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setConfigurationVersion(0).build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void queryRejectsNegativeOffsetAndOversizedLimit() {
        ExperimentResultService service = service(new FakeResults(), versions(null));
        RacingServiceException offset = assertThrows(RacingServiceException.class,
                () -> service.query(QueryExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setOffset(-1).build()));
        assertEquals("INVALID_ARGUMENT", offset.error().getCode());
        RacingServiceException limit = assertThrows(RacingServiceException.class,
                () -> service.query(QueryExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setLimit(201).build()));
        assertEquals("INVALID_ARGUMENT", limit.error().getCode());
    }

    @Test
    void queryZeroLimitBecomesFiftyAndFillsRunModeFromPublished() {
        FakeResults results = new FakeResults();
        results.queryRows.add(usageRow(1L, null));
        ExperimentResultService service = service(results, versions(published(ExperimentRunMode.ONLINE)));
        ExperimentResultPage page = service.query(QueryExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals(50, results.lastLimit);
        assertEquals(1, page.getRowsCount());
        assertEquals("ONLINE", page.getRows(0).getRunMode());
        assertEquals(USAGE_ID, page.getRows(0).getUsageId());
    }

    @Test
    void queryLeavesRunModeEmptyWhenPublishedVersionIsMissing() {
        FakeResults results = new FakeResults();
        results.queryRows.add(usageRow(1L, null));
        ExperimentResultService service = service(results, versions(null));
        ExperimentResultPage page = service.query(QueryExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals("", page.getRows(0).getRunMode());
    }

    @Test
    void supplementInsertsWhenFeedbackIsMissing() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, null);
        ExperimentResultService service = service(results, versions(null));
        service.supplement(SupplementExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1")
                .setUsageId(USAGE_ID).setResultJson("{\"score\":1}").build());
        assertEquals(1, results.insertCalls);
        assertEquals(0, results.updateCalls);
    }

    @Test
    void supplementSameJsonDoesNotInsertAgain() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, "{\"score\":1}");
        results.feedback = new FeedbackRow("fb-1", "{\"score\": 1}");
        ExperimentResultService service = service(results, versions(null));
        service.supplement(SupplementExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1")
                .setUsageId(USAGE_ID).setResultJson("{\"score\":1}").build());
        assertEquals(0, results.insertCalls);
        assertEquals(0, results.updateCalls);
    }

    @Test
    void supplementDifferentJsonIsConflict() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, "{\"score\":1}");
        results.feedback = new FeedbackRow("fb-1", "{\"score\":1}");
        ExperimentResultService service = service(results, versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.supplement(SupplementExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setUsageId(USAGE_ID).setResultJson("{\"score\":2}").build()));
        assertEquals("CONFLICT", failure.error().getCode());
        assertEquals(0, results.insertCalls);
    }

    @Test
    void supplementRejectsNonObjectJson() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, null);
        ExperimentResultService service = service(results, versions(null));
        RacingServiceException array = assertThrows(RacingServiceException.class,
                () -> service.supplement(SupplementExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setUsageId(USAGE_ID).setResultJson("[1]").build()));
        assertEquals("INVALID_ARGUMENT", array.error().getCode());
        RacingServiceException trailing = assertThrows(RacingServiceException.class,
                () -> service.supplement(SupplementExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setUsageId(USAGE_ID).setResultJson("{\"a\":1}{}").build()));
        assertEquals("INVALID_ARGUMENT", trailing.error().getCode());
    }

    @Test
    void correctMissingFeedbackIsNotFound() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, null);
        ExperimentResultService service = service(results, versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.correct(CorrectExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setUsageId(USAGE_ID).setResultJson("{\"score\":1}").build()));
        assertEquals("NOT_FOUND", failure.error().getCode());
    }

    @Test
    void correctUpdatesWhenJsonDiffersAndSkipsWhenSame() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, "{\"score\":1}");
        results.feedback = new FeedbackRow("fb-1", "{\"score\":1}");
        ExperimentResultService service = service(results, versions(null));
        service.correct(CorrectExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1")
                .setUsageId(USAGE_ID).setResultJson("{\"score\":2}").build());
        assertEquals(1, results.updateCalls);
        service.correct(CorrectExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1")
                .setUsageId(USAGE_ID).setResultJson("{\"score\":2}").build());
        assertEquals(1, results.updateCalls);
    }

    @Test
    void deleteSoftDeletesExistingFeedbackAndIgnoresMissing() {
        FakeResults results = new FakeResults();
        results.usage = usageRow(1L, "{\"score\":1}");
        results.feedback = new FeedbackRow("fb-1", "{\"score\":1}");
        ExperimentResultService service = service(results, versions(null));
        service.delete(DeleteExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId(USAGE_ID).build(), "admin");
        assertEquals(1, results.deleteCalls);
        assertEquals("admin", results.lastActor);

        results.feedback = null;
        service.delete(DeleteExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId(USAGE_ID).build(), "admin");
        assertEquals(1, results.deleteCalls);
    }

    @Test
    void locateMissingUsageIsNotFound() {
        ExperimentResultService service = service(new FakeResults(), versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.delete(DeleteExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId(USAGE_ID).build(), "admin"));
        assertEquals("NOT_FOUND", failure.error().getCode());
    }

    @Test
    void invalidUsageIdIsRejected() {
        ExperimentResultService service = service(new FakeResults(), versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.delete(DeleteExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId("not-uuid").build(), "admin"));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void summarizeFiltersByRunModeAndRejectsUnknownMode() {
        FakeResults results = new FakeResults();
        results.summaryRows.add(new SummaryCount("exp-1", 1L, "1", 2, 3, 1, 2));
        results.summaryRows.add(new SummaryCount("exp-2", 1L, "1", 1, 1, 0, 1));
        ExperimentResultService service = service(results, (ExperimentConfigurationRepository) Proxy.newProxyInstance(
                ExperimentConfigurationRepository.class.getClassLoader(),
                new Class<?>[] {ExperimentConfigurationRepository.class},
                (proxy, method, args) -> {
                    if ("findVersion".equals(method.getName())) {
                        String experimentId = (String) args[1];
                        ExperimentRunMode mode = "exp-1".equals(experimentId)
                                ? ExperimentRunMode.ONLINE : ExperimentRunMode.OFFLINE;
                        return published(mode);
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
        var summary = service.summarize(SummarizeExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setRunMode("ONLINE").build());
        assertEquals(1, summary.getGroupsCount());
        assertEquals("exp-1", summary.getGroups(0).getExperimentId());
        assertEquals("ONLINE", summary.getGroups(0).getRunMode());
        assertEquals(2, summary.getGroups(0).getAssignmentCount());
        assertEquals(1, summary.getGroups(0).getMissingResultCount());

        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.summarize(SummarizeExperimentResultRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setRunMode("MIXED").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void whitespaceEnvironmentIsRejected() {
        ExperimentResultService service = service(new FakeResults(), versions(null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.query(QueryExperimentResultRequest.newBuilder()
                        .setEnvironment(" beta").setScopeInstanceId("platform-1").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    private static ExperimentResultService service(FakeResults results,
            ExperimentConfigurationRepository configurations) {
        return new ExperimentResultService(results, configurations);
    }

    private static ExperimentConfigurationRepository versions(PublishedExperimentConfiguration version) {
        return (ExperimentConfigurationRepository) Proxy.newProxyInstance(
                ExperimentConfigurationRepository.class.getClassLoader(),
                new Class<?>[] {ExperimentConfigurationRepository.class},
                (proxy, method, args) -> {
                    if ("findVersion".equals(method.getName())) {
                        return version;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static PublishedExperimentConfiguration published(ExperimentRunMode mode) {
        return PublishedExperimentConfiguration.newBuilder()
                .setExperimentId("exp-1").setVersion(1)
                .setConfiguration(ExperimentConfiguration.newBuilder().setRunMode(mode))
                .build();
    }

    private static ResultRow usageRow(Long configurationVersion, String resultJson) {
        return new ResultRow(USAGE_ID, "asg-1", "beta", "platform-1", "exp-1",
                "ns", "kind", "owner-1", "root-1", "EXPERIMENT", configurationVersion, "1",
                "root-run", "current-run", "call-1", "2026-01-01T00:00:00.000000Z",
                "checksum", resultJson, null, null);
    }

    private static final class FakeResults extends ExperimentResultRepository {
        private final List<ResultRow> queryRows = new ArrayList<>();
        private final List<SummaryCount> summaryRows = new ArrayList<>();
        private ResultRow usage;
        private FeedbackRow feedback;
        private int lastLimit;
        private int insertCalls;
        private int updateCalls;
        private int deleteCalls;
        private String lastActor;

        private FakeResults() {
            super(null);
        }

        @Override
        public List<ResultRow> query(String environment, String scopeInstanceId, String experimentId,
                Long configurationVersion, String adoptedValueJson, String usageId, boolean includeDeleted,
                int limit, int offset) {
            lastLimit = limit;
            return queryRows;
        }

        @Override
        public ResultRow lockUsage(String environment, String scopeInstanceId, String usageId) {
            return usage;
        }

        @Override
        public FeedbackRow lockFeedback(String usageId) {
            return feedback;
        }

        @Override
        public void insertFeedback(String feedbackId, String usageId, String resultJson) {
            insertCalls++;
            feedback = new FeedbackRow(feedbackId, resultJson);
        }

        @Override
        public void updateFeedback(String usageId, String resultJson) {
            updateCalls++;
            feedback = new FeedbackRow(feedback.feedbackId(), resultJson);
        }

        @Override
        public void softDeleteFeedback(String usageId, String actor) {
            deleteCalls++;
            lastActor = actor;
        }

        @Override
        public List<SummaryCount> summarize(String environment, String scopeInstanceId, String experimentId,
                Long configurationVersion, String adoptedValueJson) {
            return summaryRows;
        }
    }
}
