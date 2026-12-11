package world.willfrog.racing.server.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.apache.dubbo.rpc.RpcContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import world.willfrog.racing.idl.PromptScope;
import world.willfrog.racing.idl.PromptSetVersion;
import world.willfrog.racing.idl.PromptSetVersionRef;
import world.willfrog.racing.idl.PromptVersion;
import world.willfrog.racing.idl.PromptVersionRef;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;
import world.willfrog.racing.idl.ReadAssignmentHistoryRequest;
import world.willfrog.racing.server.config.RacingRuntimeProperties;
import world.willfrog.racing.server.configuration.ExperimentConfigurationRepository;
import world.willfrog.racing.server.evaluation.ExperimentAssignmentMapper;
import world.willfrog.racing.server.evaluation.ExperimentAssignmentMapper.HistoryRow;
import world.willfrog.racing.server.prompt.PromptRepository;
import world.willfrog.racing.server.security.RacingServiceException;
import world.willfrog.racing.server.security.ServiceAuthorization;

class ExperimentHistoryServiceTest {
    private static final String GENERATION = "gen-" + "a".repeat(64);
    private static final String HISTORY_TOKEN = "history-token";
    private static final String ASSIGNMENT_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";

    private ServiceAuthorization authorization;

    @BeforeEach
    void setUp() {
        authorization = new ServiceAuthorization(properties());
        attach("history-key", HISTORY_TOKEN);
    }

    @AfterEach
    void clearAttachments() {
        RpcContext.getServerAttachment().clearAttachments();
    }

    @Test
    void blankEnvironmentIsRejectedBeforeLookup() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment(" ").setScopeInstanceId("platform-1").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void assignmentIdMustBeUuid() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setAssignmentId("not-a-uuid").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void optionalWhitespaceIsRejected() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1")
                        .setExperimentId(" exp-1").build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void zeroLimitBecomesFifty() {
        CapturingAssignments capturing = new CapturingAssignments();
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, capturing.mapper(),
                versions(null), prompts(null, null));
        service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals(50, capturing.limit);
        assertEquals(0, capturing.offset);
    }

    @Test
    void assignmentWithoutConfigurationVersionDoesNotLoadPublished() {
        HistoryRow row = row(null);
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of(row)),
                versions(PublishedExperimentConfiguration.getDefaultInstance()), prompts(null, null));
        var page = service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals(1, page.getRowsCount());
        assertEquals(ASSIGNMENT_ID, page.getRows(0).getAssignmentId());
        assertFalse(page.getRows(0).hasConfigurationVersion());
        assertFalse(page.getRows(0).hasConfiguration());
        assertEquals("candidate-a", page.getRows(0).getCandidateId());
    }

    @Test
    void assignmentLoadsPublishedConfiguration() {
        PublishedExperimentConfiguration published = PublishedExperimentConfiguration.newBuilder()
                .setExperimentId("exp-1").setVersion(3).build();
        HistoryRow row = row(3L);
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of(row)),
                versions(published), prompts(null, null));
        var page = service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                .setEnvironment("beta").setScopeInstanceId("platform-1").build());
        assertEquals(3, page.getRows(0).getConfigurationVersion());
        assertEquals("exp-1", page.getRows(0).getConfiguration().getExperimentId());
    }

    @Test
    void nonPositiveStoredConfigurationVersionIsInvalidState() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of(row(0L))),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").build()));
        assertEquals("INVALID_STATE", failure.error().getCode());
    }

    @Test
    void missingStoredConfigurationVersionIsNotFound() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of(row(2L))),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").build()));
        assertEquals("NOT_FOUND", failure.error().getCode());
    }

    @Test
    void promptSetVersionMustBePositive() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readPromptSetVersion("beta", "platform-1", "set-1", 0));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    @Test
    void missingPromptSetVersionIsNotFound() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readPromptSetVersion("beta", "platform-1", "set-1", 1));
        assertEquals("PROMPT_SET_VERSION_NOT_FOUND", failure.error().getCode());
    }

    @Test
    void readPromptSetVersionReturnsStored() {
        PromptSetVersion stored = PromptSetVersion.newBuilder()
                .setReference(PromptSetVersionRef.newBuilder().setPromptSetId("set-1").setVersion(2))
                .build();
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(stored, null));
        assertEquals(stored, service.readPromptSetVersion("beta", "platform-1", "set-1", 2));
    }

    @Test
    void promptVersionRefRequiresScopeAndPositiveVersion() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException missing = assertThrows(RacingServiceException.class,
                () -> service.readPromptVersion(PromptVersionRef.getDefaultInstance()));
        assertEquals("INVALID_ARGUMENT", missing.error().getCode());
        RacingServiceException version = assertThrows(RacingServiceException.class,
                () -> service.readPromptVersion(PromptVersionRef.newBuilder()
                        .setScope(PromptScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform-1"))
                        .setPromptId("p1").setVersion(0).build()));
        assertEquals("INVALID_ARGUMENT", version.error().getCode());
    }

    @Test
    void missingPromptVersionIsNotFound() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readPromptVersion(PromptVersionRef.newBuilder()
                        .setScope(PromptScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform-1"))
                        .setPromptId("p1").setVersion(1).build()));
        assertEquals("PROMPT_VERSION_NOT_FOUND", failure.error().getCode());
    }

    @Test
    void readPromptVersionReturnsStored() {
        PromptVersion stored = PromptVersion.newBuilder()
                .setReference(PromptVersionRef.newBuilder().setPromptId("p1").setVersion(4))
                .build();
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, stored));
        assertEquals(stored, service.readPromptVersion(PromptVersionRef.newBuilder()
                .setScope(PromptScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform-1"))
                .setPromptId("p1").setVersion(4).build()));
    }

    @Test
    void limitAboveTwoHundredIsRejected() {
        ExperimentHistoryService service = new ExperimentHistoryService(authorization, assignments(List.of()),
                versions(null), prompts(null, null));
        RacingServiceException failure = assertThrows(RacingServiceException.class,
                () -> service.readAssignments(ReadAssignmentHistoryRequest.newBuilder()
                        .setEnvironment("beta").setScopeInstanceId("platform-1").setLimit(201).build()));
        assertEquals("INVALID_ARGUMENT", failure.error().getCode());
    }

    private static HistoryRow row(Long configurationVersion) {
        return new HistoryRow(ASSIGNMENT_ID, "beta", "platform-1", "ns", "kind", "owner-1", "root-1",
                "exp-1", configurationVersion, "candidate-a", "1", "EXPERIMENT", "{\"k\":1}", "alphafrog.agent",
                "2026-01-01T00:00:00Z");
    }

    private static ExperimentAssignmentMapper assignments(List<HistoryRow> rows) {
        CapturingAssignments capturing = new CapturingAssignments();
        capturing.rows = rows;
        return capturing.mapper();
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

    private static PromptRepository prompts(PromptSetVersion setVersion, PromptVersion version) {
        return (PromptRepository) Proxy.newProxyInstance(
                PromptRepository.class.getClassLoader(),
                new Class<?>[] {PromptRepository.class},
                (proxy, method, args) -> {
                    if ("setVersion".equals(method.getName())) {
                        return setVersion;
                    }
                    if ("version".equals(method.getName())) {
                        return version;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void attach(String keyId, String token) {
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.KEY_ID_ATTACHMENT, keyId);
        RpcContext.getServerAttachment().setAttachment(ServiceAuthorization.TOKEN_ATTACHMENT, token);
    }

    private static RacingRuntimeProperties properties() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "RACING_SERVICE_GRANTS_JSON", grantsJson(),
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
                [{"role":"HISTORY","keyId":"history-key","tokenSha256":"%s","principal":"racing.history",\
                "environment":"beta","targetScopeInstanceId":"platform-1"}]
                """.formatted(sha256(HISTORY_TOKEN)).strip();
    }

    private static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class CapturingAssignments {
        private List<HistoryRow> rows = List.of();
        private int limit;
        private int offset;

        private ExperimentAssignmentMapper mapper() {
            return (ExperimentAssignmentMapper) Proxy.newProxyInstance(
                    ExperimentAssignmentMapper.class.getClassLoader(),
                    new Class<?>[] {ExperimentAssignmentMapper.class},
                    (proxy, method, args) -> {
                        if ("listByScope".equals(method.getName())) {
                            offset = (Integer) args[8];
                            limit = (Integer) args[9];
                            return rows;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
