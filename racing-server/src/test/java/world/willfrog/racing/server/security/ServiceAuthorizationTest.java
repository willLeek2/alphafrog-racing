package world.willfrog.racing.server.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.apache.dubbo.rpc.RpcContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import world.willfrog.racing.idl.PingRacingRequest;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.config.RacingRuntimeProperties;

class ServiceAuthorizationTest {
    private static final String GENERATION_A = "gen-" + "a".repeat(64);
    private static final String GENERATION_B = "gen-" + "b".repeat(64);
    private static final String RUNTIME_TOKEN = "runtime-token";
    private static final String ADMIN_TOKEN = "admin-token";
    private static final String HISTORY_TOKEN = "history-token";

    private ServiceAuthorization authorization;

    @BeforeEach
    void setUp() {
        authorization = new ServiceAuthorization(properties(grantsJson()));
    }

    @AfterEach
    void clearAttachments() {
        RpcContext.getServerAttachment().clearAttachments();
    }

    @Test
    void mismatchedGenerationIsNotScopeMismatch() {
        attach("runtime-key", RUNTIME_TOKEN);
        AuthorizedCall call = authorization.authorize("Evaluate", context(target(GENERATION_B, "deploy-1"), root(),
                "stale-generation"));
        assertEquals("alphafrog.agent", call.principal());
        assertEquals(GENERATION_A, call.actualTarget().getActualTargetGenerationId());
    }

    @Test
    void mismatchedDeploymentIsNotScopeMismatch() {
        attach("runtime-key", RUNTIME_TOKEN);
        AuthorizedCall call = authorization.authorize("StoreModelInput",
                context(target(GENERATION_A, "deploy-other"), root(), GENERATION_A));
        assertEquals("platform-1", call.actualTarget().getScopeInstanceId());
    }

    @Test
    void missingCallerGenerationWithRootDoesNotScopeMismatch() {
        attach("runtime-key", RUNTIME_TOKEN);
        AuthorizedCall call = authorization.authorize("Evaluate", context(target(GENERATION_A, "deploy-1"), root(), ""));
        assertEquals("alphafrog.agent", call.principal());
    }

    @Test
    void runtimeCanGetPromptSetDefault() {
        attach("runtime-key", RUNTIME_TOKEN);
        AuthorizedCall call = authorization.authorize("GetPromptSetDefault",
                context(target(GENERATION_A, "deploy-1"), null, ""));
        assertEquals("alphafrog.agent", call.principal());
    }

    @Test
    void historyGetPromptSetDefaultIsForbidden() {
        attach("history-key", HISTORY_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("GetPromptSetDefault",
                        context(target(GENERATION_A, "deploy-1"), null, "")));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void runtimeCloseLaneCreationIsForbidden() {
        attach("runtime-key", RUNTIME_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("CloseLaneCreation", context(target(GENERATION_A, "deploy-1"), null, "")));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void historyCloseLaneCreationIsForbidden() {
        attach("history-key", HISTORY_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("CloseLaneCreation", context(target(GENERATION_A, "deploy-1"), null, "")));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void adminCanCloseLaneCreation() {
        attach("admin-key", ADMIN_TOKEN);
        AuthorizedCall call = authorization.authorize("CloseLaneCreation",
                context(target(GENERATION_A, "deploy-1"), null, ""));
        assertEquals("racing.beta-admin", call.principal());
        assertTrue(call.maySubmitOfflineReadiness());
    }

    @Test
    void pingAllowsRuntimeAdminAndHistory() {
        attach("runtime-key", RUNTIME_TOKEN);
        assertEquals("alphafrog.agent", authorization.authorizePing(PingRacingRequest.getDefaultInstance()).principal());
        attach("admin-key", ADMIN_TOKEN);
        assertEquals("racing.beta-admin", authorization.authorizePing(PingRacingRequest.getDefaultInstance()).principal());
        attach("history-key", HISTORY_TOKEN);
        assertEquals("racing.history", authorization.authorizePing(PingRacingRequest.getDefaultInstance()).principal());
    }

    @Test
    void pingWithStaleGenerationStillSucceeds() {
        attach("runtime-key", RUNTIME_TOKEN);
        PingRacingRequest request = PingRacingRequest.newBuilder()
                .setTarget(target(GENERATION_B, "deploy-other")).build();
        AuthorizedCall call = authorization.authorizePing(request);
        assertEquals(GENERATION_A, call.actualTarget().getActualTargetGenerationId());
        assertFalse(call.actualTarget().getDeploymentId().isBlank());
    }

    @Test
    void runtimeCannotQueryExperimentResult() {
        attach("runtime-key", RUNTIME_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("QueryExperimentResult", "beta", "platform-1"));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void historyAndAdminCanQueryExperimentResult() {
        attach("history-key", HISTORY_TOKEN);
        assertEquals("racing.history",
                authorization.authorize("QueryExperimentResult", "beta", "platform-1").principal());
        attach("admin-key", ADMIN_TOKEN);
        assertEquals("racing.beta-admin",
                authorization.authorize("QueryExperimentResult", "beta", "platform-1").principal());
    }

    @Test
    void historyCannotDeleteExperimentResult() {
        attach("history-key", HISTORY_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("DeleteExperimentResult", "beta", "platform-1"));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void getModelInputIsForbiddenForAdmin() {
        attach("admin-key", ADMIN_TOKEN);
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> authorization.authorize("GetModelInput", context(target(GENERATION_A, "deploy-1"), root(), "")));
        assertEquals("FORBIDDEN", failure.error().getCode());
    }

    @Test
    void grantsJsonWithActionsIsRejectedAtStartup() {
        String json = """
                [{"role":"RUNTIME","keyId":"runtime-key","tokenSha256":"%s","principal":"alphafrog.agent",\
                "environment":"beta","targetScopeInstanceId":"platform-1","actions":["Evaluate"]}]
                """.formatted(sha256(RUNTIME_TOKEN));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> new ServiceAuthorization(properties(json.strip())));
        assertEquals("SCOPE_UNAVAILABLE", failure.error().getCode());
    }

    @Test
    void runtimePropertiesDoNotRequireDeveloperGrants() {
        RacingRuntimeProperties properties = properties(grantsJson());
        assertTrue(properties.serviceGrantsJson().contains("\"role\""));
        assertEquals("beta", properties.currentIdentity().getEnvironment());
    }

    private static void attach(String keyId, String token) {
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.KEY_ID_ATTACHMENT, keyId);
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.TOKEN_ATTACHMENT, token);
    }

    private static RuntimeCallContext context(TargetIdentity target, RootIdentity root, String callerGenerationId) {
        RuntimeCallContext.Builder builder = RuntimeCallContext.newBuilder().setTarget(target);
        if (root != null) builder.setRoot(root);
        if (callerGenerationId != null && !callerGenerationId.isEmpty()) {
            builder.setCallerGenerationId(callerGenerationId);
        }
        return builder.build();
    }

    private static TargetIdentity target(String generation, String deploymentId) {
        return TargetIdentity.newBuilder()
                .setEnvironment("beta")
                .setTargetScopeInstanceId("platform-1")
                .setTargetRouteTag("main-beta")
                .setTargetDeploymentId(deploymentId)
                .setExpectedTargetGenerationId(generation)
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
                "AF_DEPLOYMENT_GENERATION_ID", GENERATION_A)));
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
}
