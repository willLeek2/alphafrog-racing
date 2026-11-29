package world.willfrog.racing.server.lane;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import world.willfrog.racing.idl.CloseLaneCreationRequest;
import world.willfrog.racing.idl.ConfigurationCandidate;
import world.willfrog.racing.idl.EndExperimentRequest;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentScope;
import world.willfrog.racing.idl.GetPromptLaneOverlayRequest;
import world.willfrog.racing.idl.LaneCreationRecord;
import world.willfrog.racing.idl.PromptLaneOverlay;
import world.willfrog.racing.idl.PromptModificationInfo;
import world.willfrog.racing.idl.PublishedExperimentConfiguration;
import world.willfrog.racing.idl.PromptSetVersionRef;
import world.willfrog.racing.idl.RacingError;
import world.willfrog.racing.idl.SetPromptLaneOverlayRequest;
import world.willfrog.racing.server.configuration.ExperimentConfigurationRepository;
import world.willfrog.racing.server.configuration.ExperimentConfigurationService;
import world.willfrog.racing.server.lane.LaneCreationRepository.LaneCreation;
import world.willfrog.racing.server.prompt.PromptBusinessException;
import world.willfrog.racing.server.prompt.PromptRepository;
import world.willfrog.racing.server.security.AuthorizedCall;

/** 泳道创建编号在首次使用时登记为活跃；关闭时写入 CLOSED、删除覆盖并结束符合条件的泳道实验。 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class LaneCreationService {
    private final LaneCreationRepository repository;
    private final PromptRepository prompts;
    private final ExperimentConfigurationRepository experiments;
    private final ObjectProvider<ExperimentConfigurationService> configurations;

    public LaneCreationService(LaneCreationRepository repository, PromptRepository prompts,
            ExperimentConfigurationRepository experiments,
            ObjectProvider<ExperimentConfigurationService> configurations) {
        this.repository = repository;
        this.prompts = prompts;
        this.experiments = experiments;
        this.configurations = configurations;
    }

    public LaneCreation ensureActive(String environment, String laneName, String creationId) {
        text(environment, "environment");
        text(laneName, "lane_name");
        text(creationId, "creation_id");
        repository.insertActive(environment, laneName, creationId);
        LaneCreation current = repository.find(environment, creationId);
        require(current != null, "STORAGE_ERROR", "泳道创建编号写入未确认");
        require(!"CLOSED".equals(current.status()), "LANE_CREATION_CLOSED", "该泳道创建编号已关闭");
        require(current.laneName().equals(laneName), "LANE_CREATION_NAME_MISMATCH",
                "同一泳道创建编号不能对应不同的泳道名称");
        return current;
    }

    /**
     * 主环境流量不查表。其余在线请求按环境和创建编号只读查找；已关闭则拒绝，行不存在则继续。
     */
    @Transactional(readOnly = true)
    public void rejectClosedOnline(AuthorizedCall call) {
        if (CallerTraffic.isPrimaryEnvironment(call)) {
            return;
        }
        LaneCreation current = repository.find(call.actualTarget().getEnvironment(), CallerTraffic.creationId(call));
        if (current != null) {
            require(!"CLOSED".equals(current.status()), "LANE_CREATION_CLOSED", "该泳道创建编号已关闭");
        }
    }

    public PromptLaneOverlay setOverlay(AuthorizedCall call, SetPromptLaneOverlayRequest request) {
        String environment = requireEnvironment(call, request.getEnvironment());
        text(request.getLaneName(), "lane_name");
        text(request.getCreationId(), "creation_id");
        text(request.getBusinessKey(), "business_key");
        require(request.hasVersion(), "INVALID_ARGUMENT", "覆盖需要明确的集合版本");
        ensureActive(environment, request.getLaneName(), request.getCreationId());
        LaneCreation creation = repository.lock(environment, request.getCreationId());
        require(creation != null, "STORAGE_ERROR", "泳道创建编号写入未确认");
        require(!"CLOSED".equals(creation.status()), "LANE_CREATION_CLOSED", "该泳道创建编号已关闭");
        require(creation.laneName().equals(request.getLaneName()), "LANE_CREATION_NAME_MISMATCH",
                "覆盖的泳道名称必须与该创建编号已登记的名称相同");
        require(prompts.setVersion(request.getVersion(), true) != null,
                "PROMPT_SET_VERSION_NOT_FOUND", "指定集合版本不存在");
        if (!request.getLaneExperimentId().isBlank()) {
            ExperimentRecord experiment = experiments.find(scope(call), request.getLaneExperimentId());
            require(experiment != null, "NOT_FOUND", "覆盖绑定的泳道实验不存在");
            require(request.getCreationId().equals(experiment.getCallerCreationId())
                            && request.getLaneName().equals(experiment.getLaneName()),
                    "INVALID_ARGUMENT", "覆盖绑定的实验必须属于同一泳道创建编号");
        }
        PromptLaneOverlay existing = repository.lockOverlay(environment, request.getLaneName(),
                request.getCreationId(), request.getBusinessKey());
        long previous = existing == null ? 0 : existing.getRevision();
        require(previous == request.getExpectedRevision(), "REVISION_CONFLICT", "内容已变化，请刷新后重新提交");
        PromptLaneOverlay overlay = PromptLaneOverlay.newBuilder()
                .setEnvironment(environment).setLaneName(request.getLaneName())
                .setCreationId(request.getCreationId()).setBusinessKey(request.getBusinessKey())
                .setRevision(previous + 1).setVersion(request.getVersion())
                .setLaneExperimentId(request.getLaneExperimentId())
                .setLastModification(modification(call, "SET_OVERLAY")).build();
        if (existing == null) repository.insertOverlay(overlay);
        else repository.updateOverlay(overlay, previous);
        PromptLaneOverlay saved = repository.getOverlay(environment, request.getLaneName(),
                request.getCreationId(), request.getBusinessKey());
        require(saved != null, "STORAGE_ERROR", "覆盖写入未确认");
        return saved;
    }

    @Transactional(readOnly = true)
    public PromptLaneOverlay getOverlay(AuthorizedCall call, GetPromptLaneOverlayRequest request) {
        String environment = requireEnvironment(call, request.getEnvironment());
        text(request.getLaneName(), "lane_name");
        text(request.getCreationId(), "creation_id");
        text(request.getBusinessKey(), "business_key");
        PromptLaneOverlay overlay = findOverlay(environment, request.getLaneName(),
                request.getCreationId(), request.getBusinessKey());
        require(overlay != null, "NOT_FOUND", "该泳道创建编号没有指定业务的覆盖");
        return overlay;
    }

    public PromptLaneOverlay findOverlay(String environment, String laneName, String creationId, String businessKey) {
        text(environment, "environment");
        text(laneName, "lane_name");
        text(creationId, "creation_id");
        text(businessKey, "business_key");
        return repository.getOverlay(environment, laneName, creationId, businessKey);
    }

    public LaneCreationRecord close(AuthorizedCall call, CloseLaneCreationRequest request) {
        String environment = requireEnvironment(call, request.getEnvironment());
        text(request.getLaneName(), "lane_name");
        text(request.getCreationId(), "creation_id");
        boolean insertedClosed = repository.insertClosed(environment, request.getLaneName(),
                request.getCreationId());
        LaneCreation current = repository.lock(environment, request.getCreationId());
        require(current != null, "STORAGE_ERROR", "泳道创建编号写入未确认");
        require(current.laneName().equals(request.getLaneName()), "LANE_CREATION_NAME_MISMATCH",
                "关闭请求的泳道名称必须与该创建编号已登记的名称相同");
        if ("CLOSED".equals(current.status())) {
            if (insertedClosed) {
                repository.insertAudit(UUID.randomUUID().toString(), environment, request.getCreationId(),
                        "CLOSE", call.principal(), "{\"lane_name\":\"" + escapeJson(request.getLaneName()) + "\"}");
            }
            return toRecord(current);
        }
        require(repository.closeActive(environment, request.getCreationId()) == 1, "STORAGE_ERROR",
                "泳道创建编号关闭未确认");
        repository.deleteOverlays(environment, request.getCreationId());
        ExperimentConfigurationService configurationService = configurations.getIfAvailable();
        require(configurationService != null, "SCOPE_UNAVAILABLE", "实验配置服务尚未配置");
        for (ExperimentRecord experiment : experiments.lockCloseableLaneExperiments(environment,
                request.getCreationId())) {
            configurationService.end(call, endRequest(call, experiment));
        }
        repository.insertAudit(UUID.randomUUID().toString(), environment, request.getCreationId(),
                "CLOSE", call.principal(), "{\"lane_name\":\"" + escapeJson(request.getLaneName()) + "\"}");
        LaneCreation closed = repository.lock(environment, request.getCreationId());
        require(closed != null && "CLOSED".equals(closed.status()), "STORAGE_ERROR", "泳道创建编号关闭未确认");
        return toRecord(closed);
    }

    public long countOverlays(PromptSetVersionRef version) {
        return repository.countOverlays(version);
    }

    private static EndExperimentRequest endRequest(AuthorizedCall call, ExperimentRecord experiment) {
        require(experiment.hasPublished(), "INVALID_STATE", "结束需要当前已发布配置");
        PublishedExperimentConfiguration published = experiment.getPublished();
        ConfigurationCandidate candidate = published.getConfiguration().getCandidateA();
        require(candidate.hasValueJson() && !candidate.getMeaning().isBlank(), "INVALID_STATE",
                "结束需要当前已发布配置的合法候选值");
        return EndExperimentRequest.newBuilder().setContext(call.context())
                .setExperimentId(experiment.getExperimentId()).setExpectedRevision(experiment.getRevision())
                .setValueJson(candidate.getValueJson()).setMeaning(candidate.getMeaning())
                .setCleanupRelease("泳道创建编号已关闭")
                .addAllPromptReferences(published.getConfiguration().getPromptReferencesList()).build();
    }

    private static String requireEnvironment(AuthorizedCall call, String environment) {
        text(environment, "environment");
        require(call.actualTarget().getEnvironment().equals(environment), "FORBIDDEN",
                "只能操作当前授权目标环境的泳道创建编号");
        return environment;
    }

    private static ExperimentScope scope(AuthorizedCall call) {
        return ExperimentScope.newBuilder().setEnvironment(call.actualTarget().getEnvironment())
                .setScopeInstanceId(call.actualTarget().getScopeInstanceId()).build();
    }

    private static LaneCreationRecord toRecord(LaneCreation creation) {
        return LaneCreationRecord.newBuilder().setEnvironment(creation.environment())
                .setLaneName(creation.laneName()).setCreationId(creation.creationId())
                .setStatus(creation.status()).build();
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void require(boolean value, String code, String message) {
        if (!value) {
            throw new PromptBusinessException(RacingError.newBuilder().setCode(code).setMessage(message).build());
        }
    }

    private static void text(String value, String field) {
        require(value != null && !value.isBlank() && value.indexOf('\0') < 0, "INVALID_ARGUMENT",
                "需要提供有效字段：" + field);
    }

    private static PromptModificationInfo modification(AuthorizedCall call, String action) {
        Instant now = Instant.now();
        return PromptModificationInfo.newBuilder().setPrincipal(call.principal())
                .setModifiedAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano()))
                .setAction(action).build();
    }
}
