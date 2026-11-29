package world.willfrog.racing.server.prompt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.PromptSelection;
import world.willfrog.racing.idl.RacingError;
import world.willfrog.racing.idl.ValueSourceKind;
import world.willfrog.racing.idl.ResolvePromptSelectionRequest;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.RuntimeIdentity;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.lane.LaneCreationRepository.LaneCreation;
import world.willfrog.racing.server.lane.LaneCreationService;
import world.willfrog.racing.server.security.AuthorizedCall;

class PromptSelectionServiceTest {
    @Test
    void existingRootResolveRejectsClosedCreation() throws Exception {
        SpyLanes lanes = new SpyLanes();
        lanes.closed = true;
        PromptSelection existing = PromptSelection.newBuilder().setSelectionKey("search").build();
        PromptSelectionService service = new PromptSelectionService(selections(existing), null, null, null, lanes);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.resolve(call("lane-a", "main-beta"), request()));
        assertEquals("LANE_CREATION_CLOSED", failure.error().getCode());
        assertEquals(0, lanes.ensureActiveCalls);
    }

    @Test
    void emptyRouteTagPrimarySkipsEnsureActive() throws Exception {
        SpyLanes lanes = new SpyLanes();
        PromptSelectionService service = new PromptSelectionService(selections(null), null, null, null, lanes);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.resolve(call("", "main-beta"), request()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
        assertEquals(0, lanes.ensureActiveCalls);
    }

    @Test
    void platformTagPrimarySkipsEnsureActive() throws Exception {
        SpyLanes lanes = new SpyLanes();
        PromptSelectionService service = new PromptSelectionService(selections(null), null, null, null, lanes);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.resolve(call("main-beta", "main-beta"), request()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
        assertEquals(0, lanes.ensureActiveCalls);
    }

    @Test
    void experimentCandidateAndEndedFixedOriginUseZeroDefaultRevision() {
        assertEquals(0, PromptSelectionService.defaultRevisionForExperimentOrigin(
                ValueSourceKind.EXPERIMENT, 7));
        assertEquals(0, PromptSelectionService.defaultRevisionForExperimentOrigin(
                ValueSourceKind.ENDED_FIXED, 7));
        assertEquals(7, PromptSelectionService.defaultRevisionForExperimentOrigin(
                ValueSourceKind.ORDINARY_DEFAULT, 7));
    }

    @Test
    void ordinaryLaneCallsEnsureActive() throws Exception {
        SpyLanes lanes = new SpyLanes();
        PromptSelectionService service = new PromptSelectionService(selections(null), null, null, null, lanes);
        PromptBusinessException failure = assertThrows(PromptBusinessException.class,
                () -> service.resolve(call("lane-a", "main-beta"), request()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
        assertEquals(1, lanes.ensureActiveCalls);
    }

    private static ResolvePromptSelectionRequest request() {
        return ResolvePromptSelectionRequest.newBuilder().setSelectionKey("search").build();
    }

    private static PromptRepository selections(PromptSelection existing) {
        return (PromptRepository) Proxy.newProxyInstance(
                PromptRepository.class.getClassLoader(),
                new Class<?>[] {PromptRepository.class},
                (proxy, method, args) -> {
                    if ("selection".equals(method.getName())) {
                        return existing;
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

    private static final class SpyLanes extends LaneCreationService {
        private int ensureActiveCalls;
        private boolean closed;

        private SpyLanes() {
            super(null, null, null, null);
        }

        @Override
        public LaneCreation ensureActive(String environment, String laneName, String creationId) {
            ensureActiveCalls++;
            return new LaneCreation(environment, laneName, creationId, "ACTIVE");
        }

        @Override
        public void rejectClosedOnline(AuthorizedCall call) {
            if (closed) {
                throw new PromptBusinessException(RacingError.newBuilder()
                        .setCode("LANE_CREATION_CLOSED").setMessage("该泳道创建编号已关闭").build());
            }
        }
    }
}
