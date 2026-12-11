package world.willfrog.racing.server.security;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.apache.dubbo.rpc.RpcContext;
import org.springframework.stereotype.Component;
import world.willfrog.racing.idl.ConfirmedRuntimeContext;
import world.willfrog.racing.idl.PingRacingRequest;
import world.willfrog.racing.idl.RootIdentity;
import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.RuntimeIdentity;
import world.willfrog.racing.idl.TargetIdentity;
import world.willfrog.racing.server.config.RacingRuntimeProperties;

/**
 * 启动时从 {@code RACING_SERVICE_GRANTS_JSON} 读入三类角色凭证。
 * 方法归属写在本类，授权 JSON 不带 actions、rootScopes、readSourceScopes。
 * 匹配环境名、平台实例编号和路由标签；不匹配构建代际和部署编号。
 */
@Component
public final class ServiceAuthorization {
    public static final String KEY_ID_ATTACHMENT = "racing.service-key-id";
    public static final String TOKEN_ATTACHMENT = "racing.service-token";

    /**
     * RUNTIME：ConfirmRuntimeContext、Evaluate、RecordExperimentUsage、
     * ResolvePromptSelection、GetPromptSelection、ReadPromptVersions、
     * ReadPromptSetVersion、GetPromptSetDefault、StoreModelInput；以及 PingRacing。
     */
    private static final Set<String> RUNTIME_ACTIONS = Set.of(
            "ConfirmRuntimeContext",
            "Evaluate",
            "RecordExperimentUsage",
            "ResolvePromptSelection",
            "GetPromptSelection",
            "ReadPromptVersions",
            "ReadPromptSetVersion",
            "GetPromptSetDefault",
            "StoreModelInput");

    /**
     * HISTORY：ReadAssignmentHistory、ReadPromptSetVersionHistory、
     * ReadPromptVersionHistory、QueryExperimentResult、SummarizeExperimentResult；
     * 以及 PingRacing。结果补充、修正、删除属于 ADMIN。
     */
    private static final Set<String> HISTORY_ACTIONS = Set.of(
            "ReadAssignmentHistory",
            "ReadPromptSetVersionHistory",
            "ReadPromptVersionHistory",
            "QueryExperimentResult",
            "SummarizeExperimentResult");

    /**
     * ADMIN：提示词与集合维护、默认指针、覆盖读写、关闭泳道创建编号、
     * 实验配置 CRUD 与启停结束、结果补充/修正/删除；同时可调用 HISTORY 与
     * ReadPromptVersions / ReadPromptSetVersion / GetPromptSetDefault；以及 PingRacing。
     */
    private static final Set<String> ADMIN_OWN_ACTIONS = Set.of(
            "CreatePrompt",
            "UpdatePromptMetadata",
            "CreatePromptVersion",
            "UpdatePromptVersionAuthorization",
            "GetPrompt",
            "ListPrompts",
            "ListPromptVersions",
            "SetPromptDefault",
            "CreatePromptSet",
            "UpdatePromptSetMetadata",
            "CreatePromptSetVersion",
            "GetPromptSet",
            "ListPromptSets",
            "ListPromptSetVersions",
            "SetPromptSetDefault",
            "GetPromptSetDefault",
            "ListPromptReferences",
            "DeletePromptVersion",
            "DeletePromptSetVersion",
            "CloseLaneCreation",
            "SetPromptLaneOverlay",
            "GetPromptLaneOverlay",
            "CreateExperiment",
            "SaveExperimentDraft",
            "PublishExperiment",
            "StartExperiment",
            "PauseExperiment",
            "ResumeExperiment",
            "EndExperiment",
            "PreviewExperimentDelete",
            "DeleteExperiment",
            "GetExperiment",
            "ListExperiments",
            "ListExperimentVersions",
            "ListExperimentOperations",
            "SupplementExperimentResult",
            "CorrectExperimentResult",
            "DeleteExperimentResult",
            "ReadPromptVersions",
            "ReadPromptSetVersion");

    private static final Set<String> ROOT_REQUIRED = Set.of(
            "Evaluate", "RecordExperimentUsage", "ResolvePromptSelection", "GetPromptSelection", "StoreModelInput");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final RacingRuntimeProperties properties;
    private final List<Grant> grants;

    public ServiceAuthorization(RacingRuntimeProperties properties) {
        this.properties = properties;
        this.grants = loadGrants();
    }

    public AuthorizedCall authorize(String action, RuntimeCallContext context) {
        requireText(action, "action");
        if (context == null || !context.hasTarget()) throw invalid("缺少实验平台目标范围");
        Grant grant = authenticate();
        requireAllowed(grant.role(), action);
        RuntimeIdentity actual = properties.currentIdentity();
        TargetIdentity target = context.getTarget();
        requireGrantMatches(grant, target.getEnvironment(), target.getTargetScopeInstanceId());
        requireActualMatches(actual, target.getEnvironment(), target.getTargetScopeInstanceId(),
                target.getTargetRouteTag());
        if (ROOT_REQUIRED.contains(action) && !context.hasRoot()) throw invalid("业务动作缺少根归属");
        if (context.hasRoot()) validateRoot(context.getRoot());
        return new AuthorizedCall(grant.principal(), context, actual, grant.role() == Role.ADMIN);
    }

    /**
     * 历史与结果接口没有 RuntimeCallContext 时，用请求里的环境和平台实例编号匹配同一套 Grant。
     * 不比较路由标签、构建代际和部署编号。
     */
    public AuthorizedDeveloper authorize(String action, String environment, String scopeInstanceId) {
        requireText(action, "action");
        requireText(environment, "environment");
        requireText(scopeInstanceId, "scope_instance_id");
        Grant grant = authenticate();
        requireAllowed(grant.role(), action);
        requireGrantMatches(grant, environment, scopeInstanceId);
        RuntimeIdentity actual = properties.currentIdentity();
        requireActualMatches(actual, environment, scopeInstanceId, null);
        return new AuthorizedDeveloper(grant.principal(), environment, scopeInstanceId);
    }

    public AuthorizedCall authorizePing(PingRacingRequest request) {
        Grant grant = authenticate();
        requireAllowed(grant.role(), "PingRacing");
        RuntimeIdentity actual = properties.currentIdentity();
        RuntimeCallContext.Builder context = RuntimeCallContext.newBuilder();
        if (request != null && request.hasTarget()) {
            TargetIdentity target = request.getTarget();
            requireGrantMatches(grant, target.getEnvironment(), target.getTargetScopeInstanceId());
            requireActualMatches(actual, target.getEnvironment(), target.getTargetScopeInstanceId(),
                    target.getTargetRouteTag());
            context.setTarget(target);
        } else {
            requireGrantMatches(grant, actual.getEnvironment(), actual.getScopeInstanceId());
        }
        return new AuthorizedCall(grant.principal(), context.build(), actual, grant.role() == Role.ADMIN);
    }

    public ConfirmedRuntimeContext confirm(String action, RuntimeCallContext context) {
        AuthorizedCall call = authorize("ConfirmRuntimeContext", context);
        if (text(action) && !"ConfirmRuntimeContext".equals(action)) {
            requireAllowed(authenticate().role(), action);
        }
        return ConfirmedRuntimeContext.newBuilder().setContext(call.context())
                .setActualTarget(call.actualTarget()).setServicePrincipal(call.principal()).build();
    }

    private Grant authenticate() {
        String keyId = RpcContext.getServerAttachment().getAttachment(KEY_ID_ATTACHMENT);
        String token = RpcContext.getServerAttachment().getAttachment(TOKEN_ATTACHMENT);
        if (keyId == null || keyId.isBlank() || token == null || token.isBlank()) throw unauthenticated();
        Grant match = null;
        for (Grant grant : grants) {
            if (grant.keyId().equals(keyId)) match = grant;
        }
        if (match == null || !MessageDigest.isEqual(sha256(token), HexFormat.of().parseHex(match.tokenSha256()))) {
            throw unauthenticated();
        }
        return match;
    }

    private List<Grant> loadGrants() {
        try {
            List<Grant> parsed = JSON.readValue(properties.serviceGrantsJson(),
                    JSON.getTypeFactory().constructCollectionType(List.class, Grant.class));
            if (parsed == null) throw new IllegalArgumentException();
            Set<String> keys = new HashSet<>();
            for (Grant grant : parsed) {
                if (grant == null || grant.role() == null || !text(grant.keyId()) || !keys.add(grant.keyId())
                        || !text(grant.principal()) || !text(grant.environment())
                        || !text(grant.targetScopeInstanceId()) || grant.tokenSha256() == null
                        || !grant.tokenSha256().matches("[0-9a-f]{64}")) {
                    throw new IllegalArgumentException();
                }
            }
            return List.copyOf(parsed);
        } catch (RacingServiceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw RacingServiceException.failure("SCOPE_UNAVAILABLE", "实验平台服务授权配置格式错误");
        }
    }

    private static void requireAllowed(Role role, String action) {
        if ("GetModelInput".equals(action) || !allowed(role, action)) {
            throw RacingServiceException.failure("FORBIDDEN", "执行服务没有该动作的权限");
        }
    }

    private static boolean allowed(Role role, String action) {
        if ("PingRacing".equals(action)) return true;
        return switch (role) {
            case RUNTIME -> RUNTIME_ACTIONS.contains(action);
            case HISTORY -> HISTORY_ACTIONS.contains(action);
            case ADMIN -> ADMIN_OWN_ACTIONS.contains(action) || HISTORY_ACTIONS.contains(action);
        };
    }

    private static void requireGrantMatches(Grant grant, String environment, String scopeInstanceId) {
        if (!grant.environment().equals(environment) || !grant.targetScopeInstanceId().equals(scopeInstanceId)) {
            throw RacingServiceException.failure("FORBIDDEN", "执行服务没有该目标范围的权限");
        }
    }

    private static void requireActualMatches(RuntimeIdentity actual, String environment, String scopeInstanceId,
            String routeTag) {
        if (!actual.getEnvironment().equals(environment)
                || !actual.getScopeInstanceId().equals(scopeInstanceId)
                || (routeTag != null && !actual.getRouteTag().equals(routeTag))) {
            throw RacingServiceException.failure("SCOPE_MISMATCH", "请求目标与实际实验平台实例不一致");
        }
    }

    private static void validateRoot(RootIdentity root) {
        requireText(root.getOwnerNamespace(), "root.owner_namespace");
        requireText(root.getOwnerKind(), "root.owner_kind");
        requireText(root.getRootId(), "root.root_id");
        requireText(root.getOwnerScopeInstanceId(), "root.owner_scope_instance_id");
        if (!root.getOwnerRouteTag().equals(root.getOwnerRouteTag().strip())) {
            throw invalid("根路由标签格式错误");
        }
    }

    private static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Java 运行环境缺少 SHA-256");
        }
    }

    private static boolean text(String value) {
        return value != null && !value.isBlank() && value.equals(value.strip());
    }

    private static void requireText(String value, String field) {
        if (!text(value)) throw invalid("字段缺失或格式错误：" + field);
    }

    private static RacingServiceException invalid(String message) {
        return RacingServiceException.failure("INVALID_ARGUMENT", message);
    }

    private static RacingServiceException unauthenticated() {
        return RacingServiceException.failure("UNAUTHENTICATED", "服务调用凭据缺失或无效");
    }

    enum Role { RUNTIME, ADMIN, HISTORY }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record Grant(Role role, String keyId, String tokenSha256, String principal, String environment,
            String targetScopeInstanceId) {
        @Override
        public String toString() { return "RacingServiceGrant[redacted]"; }
    }
}
