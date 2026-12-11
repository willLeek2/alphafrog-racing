package world.willfrog.racing.server.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.ConfigurationCandidate;
import world.willfrog.racing.idl.CreateExperimentRequest;
import world.willfrog.racing.idl.EndExperimentRequest;
import world.willfrog.racing.idl.ExperimentConfiguration;
import world.willfrog.racing.idl.ExperimentMutationRequest;
import world.willfrog.racing.idl.ExperimentOperation;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentRunMode;
import world.willfrog.racing.idl.ExperimentScope;
import world.willfrog.racing.idl.ExperimentStatus;
import world.willfrog.racing.idl.ExperimentValueRules;
import world.willfrog.racing.idl.ExperimentValueType;
import world.willfrog.racing.idl.GetExperimentRequest;
import world.willfrog.racing.idl.ListExperimentsRequest;
import world.willfrog.racing.idl.PromptReferenceReplacement;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.RuntimeIdentity;
import world.willfrog.racing.idl.SaveExperimentDraftRequest;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.lane.LaneCreationRepository.LaneCreation;
import world.willfrog.racing.server.lane.LaneCreationService;
import world.willfrog.racing.server.prompt.PromptReferenceService;
import world.willfrog.racing.server.security.AuthorizedCall;

class ExperimentConfigurationServiceTest {
    @Test
    void createPlatformExperimentInsertsDraftAndWritesCreateOperation() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        CountingReferences references = new CountingReferences();
        SpyLanes lanes = new SpyLanes();
        ExperimentConfigurationService service = service(repository, references, lanes);
        ExperimentRecord created = service.create(call(false), CreateExperimentRequest.newBuilder()
                .setDraft(ExperimentConfiguration.newBuilder().setName("draft")).build());
        assertEquals(ExperimentStatus.DRAFT, created.getStatus());
        assertEquals(1, created.getRevision());
        assertEquals(1, repository.insertCalls);
        assertEquals("CREATE", repository.lastAction);
        assertEquals(1, references.replaceCalls);
        assertEquals(0, lanes.ensureActiveCalls);
        assertTrue(created.getLaneName().isEmpty());
    }

    @Test
    void createLaneExperimentRequiresBothLaneNameAndCreationId() throws Exception {
        ExperimentConfigurationService service = service(new FakeConfigurations(), new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException missingCreation = assertThrows(ExperimentConfigurationException.class,
                () -> service.create(call(false), CreateExperimentRequest.newBuilder()
                        .setDraft(ExperimentConfiguration.getDefaultInstance()).setLaneName("lane-a").build()));
        assertEquals("INVALID_ARGUMENT", missingCreation.error().getCode());
        ExperimentConfigurationException missingLane = assertThrows(ExperimentConfigurationException.class,
                () -> service.create(call(false), CreateExperimentRequest.newBuilder()
                        .setDraft(ExperimentConfiguration.getDefaultInstance()).setCallerCreationId("creation-1").build()));
        assertEquals("INVALID_ARGUMENT", missingLane.error().getCode());
    }

    @Test
    void createLaneExperimentCallsEnsureActive() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        SpyLanes lanes = new SpyLanes();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), lanes);
        ExperimentRecord created = service.create(call(false), CreateExperimentRequest.newBuilder()
                .setDraft(ExperimentConfiguration.getDefaultInstance())
                .setLaneName("lane-a").setCallerCreationId("creation-1").build());
        assertEquals(1, lanes.ensureActiveCalls);
        assertEquals("lane-a", created.getLaneName());
        assertEquals("creation-1", created.getCallerCreationId());
    }

    @Test
    void saveDraftIncrementsDraftRevision() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1);
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentRecord after = service.saveDraft(call(false), SaveExperimentDraftRequest.newBuilder()
                .setExperimentId("exp-1").setExpectedRevision(1)
                .setDraft(ExperimentConfiguration.newBuilder().setName("updated")).build());
        assertEquals(2, after.getRevision());
        assertEquals(2, after.getDraftRevision());
        assertEquals("updated", after.getDraft().getName());
        assertEquals("SAVE_DRAFT", repository.lastAction);
        assertEquals(1, repository.lastPreviousRevision);
    }

    @Test
    void saveDraftRejectsStaleRevision() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(2);
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.saveDraft(call(false), SaveExperimentDraftRequest.newBuilder()
                        .setExperimentId("exp-1").setExpectedRevision(1)
                        .setDraft(ExperimentConfiguration.getDefaultInstance()).build()));
        assertEquals("REVISION_CONFLICT", failure.error().getCode());
        assertEquals(0, repository.updateCalls);
    }

    @Test
    void saveDraftRejectsEndedExperiment() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1).toBuilder().setStatus(ExperimentStatus.ENDED).build();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.saveDraft(call(false), SaveExperimentDraftRequest.newBuilder()
                        .setExperimentId("exp-1").setExpectedRevision(1)
                        .setDraft(ExperimentConfiguration.getDefaultInstance()).build()));
        assertEquals("INVALID_STATE", failure.error().getCode());
    }

    @Test
    void publishDraftWritesVersionOne() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1).toBuilder().setDraft(publishable()).build();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentRecord after = service.publish(call(false), mutation(1));
        assertEquals(1, after.getPublished().getVersion());
        assertEquals(2, after.getPublished().getTotalWeight());
        assertEquals("admin", after.getPublished().getPublishedBy());
        assertEquals(1, repository.insertVersionCalls);
        assertEquals("PUBLISH", repository.lastAction);
        assertEquals(ExperimentStatus.DRAFT, after.getStatus());
    }

    @Test
    void startWithoutPublishedConfigurationFails() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1);
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.start(call(false), mutation(1)));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
        assertEquals(0, repository.updateCalls);
    }

    @Test
    void startPublishedDraftBecomesRunning() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = publishedDraft(2);
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentRecord after = service.start(call(false), mutation(2));
        assertEquals(ExperimentStatus.RUNNING, after.getStatus());
        assertEquals("START", repository.lastAction);
    }

    @Test
    void pauseAndResumeFollowStatusMachine() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = publishedDraft(2).toBuilder().setStatus(ExperimentStatus.RUNNING).build();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentRecord paused = service.pause(call(false), mutation(2));
        assertEquals(ExperimentStatus.PAUSED, paused.getStatus());
        assertEquals("PAUSE", repository.lastAction);
        ExperimentRecord resumed = service.resume(call(false), mutation(3));
        assertEquals(ExperimentStatus.RUNNING, resumed.getStatus());
        assertEquals("RESUME", repository.lastAction);
    }

    @Test
    void startFromRunningIsInvalidState() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = publishedDraft(2).toBuilder().setStatus(ExperimentStatus.RUNNING).build();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.start(call(false), mutation(2)));
        assertEquals("INVALID_STATE", failure.error().getCode());
    }

    @Test
    void endRunningStoresFinalRecord() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = publishedDraft(2).toBuilder().setStatus(ExperimentStatus.RUNNING).build();
        CountingReferences references = new CountingReferences();
        ExperimentConfigurationService service = service(repository, references, new SpyLanes());
        ExperimentRecord after = service.end(call(false), EndExperimentRequest.newBuilder()
                .setExperimentId("exp-1").setExpectedRevision(2)
                .setValueJson("1").setMeaning("keep-a").setCleanupRelease("rel-1").build());
        assertEquals(ExperimentStatus.ENDED, after.getStatus());
        assertEquals("1", after.getFinalRecord().getValueJson());
        assertEquals(1, after.getFinalRecord().getConfigurationVersion());
        assertEquals("END", repository.lastAction);
        assertEquals(1, references.replaceCalls);
    }

    @Test
    void deleteAllowsDraftAndRejectsRunning() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1);
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentRecord deleted = service.delete(call(false), mutation(1));
        assertFalse(deleted.getDeletedAt().isEmpty());
        assertEquals("DELETE", repository.lastAction);

        repository.current = publishedDraft(2).toBuilder().setStatus(ExperimentStatus.RUNNING).build();
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.delete(call(false), mutation(2)));
        assertEquals("INVALID_STATE", failure.error().getCode());
        assertFalse(service.previewDelete(call(false), GetExperimentRequest.newBuilder()
                .setExperimentId("exp-1").build()).getAllowed());
    }

    @Test
    void getMissingExperimentIsNotFound() throws Exception {
        ExperimentConfigurationService service = service(new FakeConfigurations(), new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.get(call(false), GetExperimentRequest.newBuilder().setExperimentId("exp-1").build()));
        assertEquals("NOT_FOUND", failure.error().getCode());
    }

    @Test
    void listRejectsUnspecifiedStatusAndNegativeOffset() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException status = assertThrows(ExperimentConfigurationException.class,
                () -> service.list(call(false), ListExperimentsRequest.newBuilder()
                        .addStatuses(ExperimentStatus.EXPERIMENT_STATUS_UNSPECIFIED).build()));
        assertEquals("INVALID_ARGUMENT", status.error().getCode());
        ExperimentConfigurationException offset = assertThrows(ExperimentConfigurationException.class,
                () -> service.list(call(false), ListExperimentsRequest.newBuilder().setOffset(-1).build()));
        assertEquals("INVALID_ARGUMENT", offset.error().getCode());
    }

    @Test
    void listZeroLimitBecomesFifty() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        service.list(call(false), ListExperimentsRequest.getDefaultInstance());
        assertEquals(50, repository.lastLimit);
        assertEquals(0, repository.lastOffset);
    }

    @Test
    void lockForEvaluationRejectsDeleted() throws Exception {
        FakeConfigurations repository = new FakeConfigurations();
        repository.current = draft(1).toBuilder().setDeletedAt("2026-01-01T00:00:00Z").build();
        ExperimentConfigurationService service = service(repository, new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.lockForEvaluation(scope(), "exp-1"));
        assertEquals("NOT_FOUND", failure.error().getCode());
    }

    @Test
    void blankExperimentIdIsInvalidArgument() throws Exception {
        ExperimentConfigurationService service = service(new FakeConfigurations(), new CountingReferences(), new SpyLanes());
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> service.get(call(false), GetExperimentRequest.newBuilder().setExperimentId(" ").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    private static ExperimentConfigurationService service(FakeConfigurations repository,
            CountingReferences references, SpyLanes lanes) {
        return new ExperimentConfigurationService(repository, new ExperimentValueValidator(), references, lanes);
    }

    private static ExperimentRecord draft(long revision) {
        return ExperimentRecord.newBuilder()
                .setExperimentId("exp-1").setScope(scope()).setStatus(ExperimentStatus.DRAFT)
                .setRevision(revision).setDraftRevision(revision)
                .setDraft(ExperimentConfiguration.newBuilder().setName("draft"))
                .setCreatedAt("2026-01-01T00:00:00Z").setUpdatedAt("2026-01-01T00:00:00Z")
                .build();
    }

    private static ExperimentRecord publishedDraft(long revision) {
        return draft(revision).toBuilder()
                .setDraft(publishable())
                .setPublished(PublishedExperimentConfiguration.newBuilder()
                        .setExperimentId("exp-1").setVersion(1)
                        .setConfiguration(publishable()).setTotalWeight(2)
                        .setPublishedBy("admin").setPublishedAt("2026-01-01T00:00:00Z"))
                .build();
    }

    private static ExperimentConfiguration publishable() {
        return ExperimentConfiguration.newBuilder()
                .setName("name").setPurpose("purpose").setHypothesis("hypothesis").setResponsible("owner")
                .setRunMode(ExperimentRunMode.ONLINE)
                .setRules(ExperimentValueRules.newBuilder().setType(ExperimentValueType.NUMBER))
                .setCandidateA(ConfigurationCandidate.newBuilder()
                        .setCandidateId("a").setValueJson("1").setMeaning("a-meaning").setWeight(1))
                .setCandidateB(ConfigurationCandidate.newBuilder()
                        .setCandidateId("b").setValueJson("2").setMeaning("b-meaning").setWeight(1))
                .build();
    }

    private static ExperimentMutationRequest mutation(long revision) {
        return ExperimentMutationRequest.newBuilder().setExperimentId("exp-1").setExpectedRevision(revision).build();
    }

    private static ExperimentScope scope() {
        return ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform").build();
    }

    private static AuthorizedCall call(boolean admin) throws Exception {
        RootIdentity root = RootIdentity.newBuilder()
                .setOwnerNamespace("ns").setOwnerKind("kind")
                .setOwnerScopeInstanceId("creation-1").setRootId("root-1")
                .setOwnerRouteTag("lane-a").build();
        RuntimeCallContext context = RuntimeCallContext.newBuilder()
                .setRoot(root)
                .setTarget(TargetIdentity.newBuilder()
                        .setEnvironment("beta")
                        .setTargetScopeInstanceId("platform")
                        .setTargetRouteTag("main-beta").build())
                .build();
        RuntimeIdentity actual = RuntimeIdentity.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform")
                .setRouteTag("main-beta").build();
        Constructor<AuthorizedCall> constructor = AuthorizedCall.class.getDeclaredConstructor(
                String.class, RuntimeCallContext.class, RuntimeIdentity.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance("admin", context, actual, admin);
    }

    private static final class CountingReferences implements PromptReferenceService {
        private int replaceCalls;

        @Override
        public void replaceForOwner(AuthorizedCall authorizedCall, PromptReferenceReplacement replacement) {
            replaceCalls++;
        }
    }

    private static final class SpyLanes extends LaneCreationService {
        private int ensureActiveCalls;

        private SpyLanes() {
            super(null, null, null, null);
        }

        @Override
        public LaneCreation ensureActive(String environment, String laneName, String creationId) {
            ensureActiveCalls++;
            return new LaneCreation(environment, laneName, creationId, "ACTIVE");
        }
    }

    private static final class FakeConfigurations implements ExperimentConfigurationRepository {
        private ExperimentRecord current;
        private int insertCalls;
        private int updateCalls;
        private int insertVersionCalls;
        private long lastPreviousRevision;
        private int lastLimit;
        private int lastOffset;
        private String lastAction;

        @Override
        public ExperimentRecord find(ExperimentScope scope, String experimentId) {
            return current;
        }

        @Override
        public ExperimentRecord lockForUpdate(ExperimentScope scope, String experimentId) {
            return current;
        }

        @Override
        public ExperimentRecord lockForShare(ExperimentScope scope, String experimentId) {
            return current;
        }

        @Override
        public void insert(ExperimentRecord record) {
            insertCalls++;
            current = record;
        }

        @Override
        public void updateWithRevision(ExperimentRecord record, long previousRevision) {
            updateCalls++;
            lastPreviousRevision = previousRevision;
            current = record;
        }

        @Override
        public void insertVersion(ExperimentScope scope, PublishedExperimentConfiguration version) {
            insertVersionCalls++;
        }

        @Override
        public void appendOperation(ExperimentScope scope, ExperimentOperation operation) {
            lastAction = operation.getAction();
        }

        @Override
        public List<ExperimentRecord> list(ExperimentScope scope, List<ExperimentStatus> statuses,
                boolean includeDeleted, int offset, int limit) {
            lastOffset = offset;
            lastLimit = limit;
            return current == null ? List.of() : List.of(current);
        }

        @Override
        public List<PublishedExperimentConfiguration> listVersions(ExperimentScope scope, String experimentId,
                int offset, int limit) {
            return new ArrayList<>();
        }

        @Override
        public PublishedExperimentConfiguration findVersion(ExperimentScope scope, String experimentId, long version) {
            return current != null && current.hasPublished() ? current.getPublished() : null;
        }

        @Override
        public List<ExperimentOperation> listOperations(ExperimentScope scope, String experimentId, int offset, int limit) {
            return List.of();
        }

        @Override
        public List<ExperimentRecord> lockCloseableLaneExperiments(String environment, String creationId) {
            return List.of();
        }
    }
}
