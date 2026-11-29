package world.willfrog.racing.server.lane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.CloseLaneCreationRequest;
import world.willfrog.racing.idl.LaneCreationRecord;
import world.willfrog.racing.idl.PromptLaneOverlay;
import world.willfrog.racing.idl.PromptSetVersion;
import world.willfrog.racing.idl.PromptSetVersionRef;
import world.willfrog.racing.idl.SetPromptLaneOverlayRequest;
import world.willfrog.racing.server.prompt.PromptRepository;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.RuntimeIdentity;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.lane.LaneCreationRepository.LaneCreation;
import world.willfrog.racing.server.prompt.PromptBusinessException;
import world.willfrog.racing.server.security.AuthorizedCall;

class LaneCreationServiceTest {
    @Test
    void ensureActiveReadsWithoutLock() {
        FakeRepository repository = new FakeRepository();
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        LaneCreation created = service.ensureActive("beta", "lane-a", "creation-1");
        assertEquals("ACTIVE", created.status());
        assertEquals(1, repository.insertActiveCalls);
        assertEquals(1, repository.findCalls);
        assertEquals(0, repository.lockCalls);
    }

    @Test
    void ensureActiveRejectsClosedWithoutLocking() {
        FakeRepository repository = new FakeRepository();
        repository.current = new LaneCreation("beta", "lane-a", "creation-1", "CLOSED");
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.ensureActive("beta", "lane-a", "creation-1"));
        assertEquals("LANE_CREATION_CLOSED", failure.error().getCode());
        assertEquals(0, repository.lockCalls);
    }

    @Test
    void closeInsertsClosedRowAndWritesAuditWhenMissing() throws Exception {
        FakeRepository repository = new FakeRepository();
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        LaneCreationRecord record = service.close(call("lane-a", "main-beta"), CloseLaneCreationRequest.newBuilder()
                .setEnvironment("beta").setLaneName("lane-a").setCreationId("creation-1").build());
        assertEquals("CLOSED", record.getStatus());
        assertEquals(1, repository.insertClosedCalls);
        assertEquals(1, repository.lockCalls);
        assertEquals(1, repository.auditCalls);
        assertEquals("CLOSE", repository.lastAuditAction);
    }

    @Test
    void closeOfExistingClosedRowDoesNotDuplicateAudit() throws Exception {
        FakeRepository repository = new FakeRepository();
        repository.current = new LaneCreation("beta", "lane-a", "creation-1", "CLOSED");
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        LaneCreationRecord record = service.close(call("lane-a", "main-beta"), CloseLaneCreationRequest.newBuilder()
                .setEnvironment("beta").setLaneName("lane-a").setCreationId("creation-1").build());
        assertEquals("CLOSED", record.getStatus());
        assertEquals(1, repository.insertClosedCalls);
        assertEquals(0, repository.auditCalls);
    }

    @Test
    void setOverlayRejectsWhenLockSeesClosedAfterEnsureActive() throws Exception {
        FakeRepository repository = new FakeRepository();
        repository.current = new LaneCreation("beta", "lane-a", "creation-1", "ACTIVE");
        repository.lockResult = new LaneCreation("beta", "lane-a", "creation-1", "CLOSED");
        LaneCreationService service = new LaneCreationService(repository, prompts(), null, null);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.setOverlay(call("lane-a", "main-beta"), overlayRequest()));
        assertEquals("LANE_CREATION_CLOSED", failure.error().getCode());
        assertEquals(1, repository.lockCalls);
        assertEquals(0, repository.insertOverlayCalls);
    }

    @Test
    void setOverlayLocksCreationBeforeInsert() throws Exception {
        FakeRepository repository = new FakeRepository();
        LaneCreationService service = new LaneCreationService(repository, prompts(), null, null);
        PromptLaneOverlay saved = service.setOverlay(call("lane-a", "main-beta"), overlayRequest());
        assertEquals(1, saved.getRevision());
        assertEquals(1, repository.lockCalls);
        assertEquals(1, repository.insertOverlayCalls);
    }

    @Test
    void rejectClosedOnlineThrowsForClosedLaneAndSkipsPrimary() throws Exception {
        FakeRepository repository = new FakeRepository();
        repository.current = new LaneCreation("beta", "lane-a", "creation-1", "CLOSED");
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.rejectClosedOnline(call("lane-a", "main-beta")));
        assertEquals("LANE_CREATION_CLOSED", failure.error().getCode());
        assertEquals(1, repository.findCalls);

        repository.findCalls = 0;
        service.rejectClosedOnline(call("", "main-beta"));
        service.rejectClosedOnline(call("main-beta", "main-beta"));
        assertEquals(0, repository.findCalls);
    }

    @Test
    void rejectClosedOnlineIgnoresMissingRow() throws Exception {
        FakeRepository repository = new FakeRepository();
        LaneCreationService service = new LaneCreationService(repository, null, null, null);
        service.rejectClosedOnline(call("lane-a", "main-beta"));
        assertEquals(1, repository.findCalls);
    }

    private static SetPromptLaneOverlayRequest overlayRequest() {
        return SetPromptLaneOverlayRequest.newBuilder()
                .setEnvironment("beta").setLaneName("lane-a").setCreationId("creation-1")
                .setBusinessKey("alphafrog.agent").setExpectedRevision(0)
                .setVersion(PromptSetVersionRef.newBuilder()
                        .setPromptSetId("set-1").setVersion(1).build())
                .build();
    }

    private static PromptRepository prompts() {
        return (PromptRepository) Proxy.newProxyInstance(
                PromptRepository.class.getClassLoader(),
                new Class<?>[] {PromptRepository.class},
                (proxy, method, args) -> {
                    if ("setVersion".equals(method.getName())) {
                        return PromptSetVersion.getDefaultInstance();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static AuthorizedCall call(String ownerRouteTag, String platformRouteTag) throws Exception {
        RootIdentity root = RootIdentity.newBuilder()
                .setOwnerNamespace("ns").setOwnerKind("kind")
                .setOwnerScopeInstanceId("creation-1").setRootId("root-1")
                .setOwnerRouteTag(ownerRouteTag).build();
        RuntimeCallContext context = RuntimeCallContext.newBuilder()
                .setRoot(root)
                .setTarget(TargetIdentity.newBuilder()
                        .setEnvironment("beta")
                        .setTargetScopeInstanceId("platform")
                        .setTargetRouteTag(platformRouteTag).build())
                .build();
        RuntimeIdentity actual = RuntimeIdentity.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform")
                .setRouteTag(platformRouteTag).build();
        Constructor<AuthorizedCall> constructor = AuthorizedCall.class.getDeclaredConstructor(
                String.class, RuntimeCallContext.class, RuntimeIdentity.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance("principal", context, actual, false);
    }

    private static final class FakeRepository extends LaneCreationRepository {
        private LaneCreation current;
        private LaneCreation lockResult;
        private PromptLaneOverlay overlay;
        private int insertActiveCalls;
        private int insertClosedCalls;
        private int findCalls;
        private int lockCalls;
        private int insertOverlayCalls;
        private int auditCalls;
        private String lastAuditAction;

        private FakeRepository() {
            super(null);
        }

        @Override
        public LaneCreation lock(String environment, String creationId) {
            lockCalls++;
            return lockResult != null ? lockResult : current;
        }

        @Override
        public LaneCreation find(String environment, String creationId) {
            findCalls++;
            return current;
        }

        @Override
        public boolean insertActive(String environment, String laneName, String creationId) {
            insertActiveCalls++;
            if (current != null) {
                return false;
            }
            current = new LaneCreation(environment, laneName, creationId, "ACTIVE");
            return true;
        }

        @Override
        public boolean insertClosed(String environment, String laneName, String creationId) {
            insertClosedCalls++;
            if (current != null) {
                return false;
            }
            current = new LaneCreation(environment, laneName, creationId, "CLOSED");
            return true;
        }

        @Override
        public void insertAudit(String auditId, String environment, String creationId, String action,
                String actor, String detailJson) {
            auditCalls++;
            lastAuditAction = action;
        }

        @Override
        public PromptLaneOverlay lockOverlay(String environment, String laneName, String creationId, String businessKey) {
            return overlay;
        }

        @Override
        public PromptLaneOverlay getOverlay(String environment, String laneName, String creationId, String businessKey) {
            return overlay;
        }

        @Override
        public void insertOverlay(PromptLaneOverlay value) {
            insertOverlayCalls++;
            overlay = value;
        }
    }
}
