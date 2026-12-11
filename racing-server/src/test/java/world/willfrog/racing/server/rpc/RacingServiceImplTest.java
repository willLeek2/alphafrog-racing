package world.willfrog.racing.server.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.apache.dubbo.rpc.RpcContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import world.willfrog.alphafrogmicro.common.lane.LaneContext;
import world.willfrog.alphafrogmicro.common.lane.LaneRegistryAutoConfiguration;
import world.willfrog.racing.idl.CloseLaneCreationRequest;
import world.willfrog.racing.idl.ConfirmRuntimeContextRequest;
import world.willfrog.racing.idl.CorrectExperimentResultRequest;
import world.willfrog.racing.idl.CreateExperimentRequest;
import world.willfrog.racing.idl.CreatePromptRequest;
import world.willfrog.racing.idl.DeleteExperimentResultRequest;
import world.willfrog.racing.idl.EvaluateRequest;
import world.willfrog.racing.idl.GetPromptLaneOverlayRequest;
import world.willfrog.racing.idl.GetPromptRequest;
import world.willfrog.racing.idl.GetPromptSelectionRequest;
import world.willfrog.racing.idl.ListPromptReferencesRequest;
import world.willfrog.racing.idl.PingRacingRequest;
import world.willfrog.racing.idl.QueryExperimentResultRequest;
import world.willfrog.racing.idl.ReadAssignmentHistoryRequest;
import world.willfrog.racing.idl.ReadPromptSetVersionHistoryRequest;
import world.willfrog.racing.idl.ReadPromptVersionHistoryRequest;
import world.willfrog.racing.idl.RecordExperimentUsageRequest;
import world.willfrog.racing.idl.ResolvePromptSelectionRequest;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.SetPromptLaneOverlayRequest;
import world.willfrog.racing.idl.SummarizeExperimentResultRequest;
import world.willfrog.racing.idl.SupplementExperimentResultRequest;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.config.RacingRuntimeProperties;
import world.willfrog.racing.server.security.ServiceAuthorization;

class RacingServiceImplTest {
    private static final String GENERATION = "gen-" + "a".repeat(64);
    private static final String RUNTIME_TOKEN = "runtime-token";
    private static final String ADMIN_TOKEN = "admin-token";
    private static final String HISTORY_TOKEN = "history-token";

    private ServiceAuthorization authorization;
    private RacingServiceImpl rpc;

    @BeforeEach
    void setUp() {
        authorization = new ServiceAuthorization(properties(grantsJson()));
        rpc = new RacingServiceImpl(authorization, none(), none(), none(), none(), none(), none(), none(),
                none(), none(), none(), none(), none());
    }

    @AfterEach
    void clearAttachments() {
        RpcContext.getServerAttachment().clearAttachments();
    }

    @Test
    void laneSpiTypesAreOnClasspath() {
        assertEquals("world.willfrog.alphafrogmicro.common.lane", LaneContext.class.getPackageName());
        assertEquals(LaneRegistryAutoConfiguration.class.getSimpleName(), "LaneRegistryAutoConfiguration");
    }

    @Test
    void pingRacingReturnsActualTarget() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.pingRacing(PingRacingRequest.getDefaultInstance());
        assertFalse(reply.hasError());
        assertEquals("beta", reply.getActualTarget().getEnvironment());
        assertEquals("platform-1", reply.getActualTarget().getScopeInstanceId());
    }

    @Test
    void confirmRuntimeContextReturnsPrincipal() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.confirmRuntimeContext(ConfirmRuntimeContextRequest.newBuilder()
                .setContext(context(root())).build());
        assertFalse(reply.hasError());
        assertEquals("alphafrog.agent", reply.getConfirmed().getServicePrincipal());
    }

    @Test
    void confirmRuntimeContextRejectsMissingContext() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.confirmRuntimeContext(ConfirmRuntimeContextRequest.getDefaultInstance());
        assertEquals("INVALID_ARGUMENT", reply.getError().getCode());
    }

    @Test
    void evaluateRejectsMissingContext() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.evaluate(EvaluateRequest.getDefaultInstance());
        assertEquals("INVALID_ARGUMENT", reply.getError().getCode());
    }

    @Test
    void evaluateReportsMissingServiceAfterAuthorize() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.evaluate(EvaluateRequest.newBuilder().setContext(context(root())).build());
        assertEquals("SCOPE_UNAVAILABLE", reply.getError().getCode());
    }

    @Test
    void recordExperimentUsageReportsMissingServiceAfterAuthorize() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.recordExperimentUsage(RecordExperimentUsageRequest.newBuilder()
                .setContext(context(root())).build());
        assertEquals("SCOPE_UNAVAILABLE", reply.getError().getCode());
    }

    @Test
    void resolveAndGetPromptSelectionReportMissingService() {
        attach("runtime-key", RUNTIME_TOKEN);
        var resolve = rpc.resolvePromptSelection(ResolvePromptSelectionRequest.newBuilder()
                .setContext(context(root())).build());
        var get = rpc.getPromptSelection(GetPromptSelectionRequest.newBuilder()
                .setContext(context(root())).build());
        assertEquals("SCOPE_UNAVAILABLE", resolve.getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", get.getError().getCode());
    }

    @Test
    void runtimeCreateExperimentIsForbidden() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.createExperiment(CreateExperimentRequest.newBuilder()
                .setContext(context(null)).build());
        assertEquals("FORBIDDEN", reply.getError().getCode());
    }

    @Test
    void adminCreateExperimentReportsMissingService() {
        attach("admin-key", ADMIN_TOKEN);
        var reply = rpc.createExperiment(CreateExperimentRequest.newBuilder()
                .setContext(context(null)).build());
        assertEquals("SCOPE_UNAVAILABLE", reply.getError().getCode());
    }

    @Test
    void adminPromptAndLanePathsReportMissingService() {
        attach("admin-key", ADMIN_TOKEN);
        var context = context(null);
        assertEquals("SCOPE_UNAVAILABLE", rpc.createPrompt(CreatePromptRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.getPrompt(GetPromptRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.listPromptReferences(ListPromptReferencesRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.closeLaneCreation(CloseLaneCreationRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.setPromptLaneOverlay(SetPromptLaneOverlayRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.getPromptLaneOverlay(GetPromptLaneOverlayRequest.newBuilder()
                .setContext(context).build()).getError().getCode());
    }

    @Test
    void historyQueryAndSummarizeReportMissingService() {
        attach("history-key", HISTORY_TOKEN);
        var query = QueryExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build();
        var summarize = SummarizeExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build();
        assertEquals("SCOPE_UNAVAILABLE", rpc.queryExperimentResult(query).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.summarizeExperimentResult(summarize).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.readAssignmentHistory(ReadAssignmentHistoryRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build()).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.readPromptSetVersionHistory(ReadPromptSetVersionHistoryRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setPromptSetId("set-1")
                .setVersion(1).build()).getError().getCode());
    }

    @Test
    void readPromptVersionHistoryRejectsMissingVersion() {
        attach("history-key", HISTORY_TOKEN);
        var reply = rpc.readPromptVersionHistory(ReadPromptVersionHistoryRequest.getDefaultInstance());
        assertEquals("INVALID_ARGUMENT", reply.getError().getCode());
    }

    @Test
    void runtimeCannotQueryExperimentResult() {
        attach("runtime-key", RUNTIME_TOKEN);
        var reply = rpc.queryExperimentResult(QueryExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals("FORBIDDEN", reply.getError().getCode());
    }

    @Test
    void adminResultMutationsReportMissingService() {
        attach("admin-key", ADMIN_TOKEN);
        var supplement = SupplementExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId("usage-1").build();
        var correct = CorrectExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId("usage-1").build();
        var delete = DeleteExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId("usage-1").build();
        assertEquals("SCOPE_UNAVAILABLE", rpc.supplementExperimentResult(supplement).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.correctExperimentResult(correct).getError().getCode());
        assertEquals("SCOPE_UNAVAILABLE", rpc.deleteExperimentResult(delete).getError().getCode());
    }

    @Test
    void historyCannotDeleteExperimentResult() {
        attach("history-key", HISTORY_TOKEN);
        var reply = rpc.deleteExperimentResult(DeleteExperimentResultRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").setUsageId("usage-1").build());
        assertEquals("FORBIDDEN", reply.getError().getCode());
    }

    @Test
    void missingRequestsReturnInvalidArgument() {
        attach("history-key", HISTORY_TOKEN);
        assertEquals("INVALID_ARGUMENT", rpc.queryExperimentResult(null).getError().getCode());
        assertEquals("INVALID_ARGUMENT", rpc.readAssignmentHistory(null).getError().getCode());
        attach("runtime-key", RUNTIME_TOKEN);
        assertEquals("INVALID_ARGUMENT", rpc.evaluate(null).getError().getCode());
        assertEquals("INVALID_ARGUMENT", rpc.recordExperimentUsage(null).getError().getCode());
        attach("admin-key", ADMIN_TOKEN);
        assertEquals("INVALID_ARGUMENT", rpc.createExperiment(null).getError().getCode());
        assertEquals("INVALID_ARGUMENT", rpc.createPrompt(null).getError().getCode());
        assertEquals("INVALID_ARGUMENT", rpc.closeLaneCreation(null).getError().getCode());
    }

    private static void attach(String keyId, String token) {
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.KEY_ID_ATTACHMENT, keyId);
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.TOKEN_ATTACHMENT, token);
    }

    private static RuntimeCallContext context(RootIdentity root) {
        RuntimeCallContext.Builder builder = RuntimeCallContext.newBuilder().setTarget(target());
        if (root != null) builder.setRoot(root);
        return builder.build();
    }

    private static TargetIdentity target() {
        return TargetIdentity.newBuilder()
                .setEnvironment("beta")
                .setTargetScopeInstanceId("platform-1")
                .setTargetRouteTag("main-beta")
                .setTargetDeploymentId("deploy-1")
                .setExpectedTargetGenerationId(GENERATION)
                .build();
    }

    private static RootIdentity root() {
        return RootIdentity.newBuilder()
                .setOwnerNamespace("alphafrog")
                .setOwnerKind("agent_run")
                .setRootId("root-1")
                .setOwnerScopeInstanceId("lane-scope")
                .setOwnerRouteTag("")
                .build();
    }

    private static RacingRuntimeProperties properties(String grantsJson) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "RACING_SERVICE_GRANTS_JSON", grantsJson,
                "RACING_ENVIRONMENT", "beta",
                "AF_LANE_CREATION_ID", "platform-1",
                "AF_LANE_TRAFFIC_SCOPE_ID", "main-beta",
                "AF_LANE_TAG", "main-beta",
                "AF_DEPLOYMENT_ID", "deploy-1",
                "AF_DEPLOYMENT_GENERATION_ID", GENERATION)));
        return new RacingRuntimeProperties(environment);
    }

    private static String grantsJson() {
        return """
                [
                  {"role":"RUNTIME","keyId":"runtime-key","tokenSha256":"%s","principal":"alphafrog.agent",\
                "environment":"beta","targetScopeInstanceId":"platform-1"},
                  {"role":"ADMIN","keyId":"admin-key","tokenSha256":"%s","principal":"racing.beta-admin",\
                "environment":"beta","targetScopeInstanceId":"platform-1"},
                  {"role":"HISTORY","keyId":"history-key","tokenSha256":"%s","principal":"racing.history",\
                "environment":"beta","targetScopeInstanceId":"platform-1"}
                ]
                """.formatted(sha256(RUNTIME_TOKEN), sha256(ADMIN_TOKEN), sha256(HISTORY_TOKEN)).strip();
    }

    private static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static <T> ObjectProvider<T> none() {
        return new ObjectProvider<>() {
            @Override
            public T getObject() throws BeansException {
                return null;
            }

            @Override
            public T getObject(Object... args) throws BeansException {
                return null;
            }

            @Override
            public T getIfAvailable() {
                return null;
            }

            @Override
            public T getIfUnique() {
                return null;
            }
        };
    }
}
