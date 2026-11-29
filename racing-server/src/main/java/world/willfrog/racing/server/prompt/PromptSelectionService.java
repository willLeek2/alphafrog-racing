package world.willfrog.racing.server.prompt;

import static world.willfrog.racing.server.prompt.PromptSupport.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.Message;
import com.google.protobuf.util.JsonFormat;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import world.willfrog.racing.idl.*;
import world.willfrog.racing.server.evaluation.ExperimentEvaluationService;
import world.willfrog.racing.server.lane.CallerTraffic;
import world.willfrog.racing.server.lane.LaneCreationService;
import world.willfrog.racing.server.security.AuthorizedCall;

/**
 * 根归属和业务选择键确定唯一选择，默认变化不会重写已经确认的选择。
 */
@Service
@Transactional
public class PromptSelectionService {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private final PromptRepository repository;

    private final PromptReadService reads;

    private final PromptSetService sets;

    private final ExperimentEvaluationService evaluations;
    private final LaneCreationService laneCreations;

    public PromptSelectionService(PromptRepository repository, PromptReadService reads, PromptSetService sets,
                                  ExperimentEvaluationService evaluations, LaneCreationService laneCreations) {
        this.repository = repository;
        this.reads = reads;
        this.sets = sets;
        this.evaluations = evaluations;
        this.laneCreations = laneCreations;
    }

    public PromptSelection resolve(AuthorizedCall call, ResolvePromptSelectionRequest request) {
        require(call.context().hasRoot(), "INVALID_ARGUMENT", "选择需要根运行身份");
        laneCreations.rejectClosedOnline(call);
        text(request.getSelectionKey(), "selection_key");
        var existing = repository.selection(call.context(), null, request.getSelectionKey());
        if (existing != null) {
            // 已锁定集合继续有效；常规泳道允许本次请求实验编号与已存实验编号不同。
            validate(call, existing);
            return existing;
        }
        String laneName = CallerTraffic.laneName(call);
        String creationId = CallerTraffic.creationId(call);
        if (!CallerTraffic.isPrimaryEnvironment(call)) {
            text(laneName, "root.owner_route_tag");
            text(creationId, "root.owner_scope_instance_id");
            laneCreations.ensureActive(call.actualTarget().getEnvironment(), laneName, creationId);
        }
        PromptTargetRef selected;
        PromptSelectionOrigin origin;
        if (request.hasPromptDefault()) {
            require(request.getExperimentId().isEmpty(), "INVALID_ARGUMENT", "根实验选择需要集合默认");
            var choice = request.getPromptDefault();
            read(call, choice.getPrompt().getScope());
            id(choice.getPrompt().getPromptId());
            var record = repository.prompt(choice.getPrompt(), false);
            require(record != null && record.hasDefaultVersion(), "PROMPT_DEFAULT_NOT_FOUND", "提示词尚未设置普通默认");
            var ref = PromptVersionRef.newBuilder()
                                      .setScope(choice.getPrompt().getScope())
                                      .setPromptId(choice.getPrompt().getPromptId())
                                      .setVersion(record.getDefaultVersion())
                                      .build();
            reads.getVersion(call, ref, choice.getExpectedPurpose());
            selected = target(ref);
            origin = ordinaryOrigin(ref.getScope(), record.getRevision(), choice.getPrompt().getPromptId());
        } else if (request.hasPromptSetDefault()) {
            ResolvedSetChoice resolved = resolveSetChoice(call, request, laneName, creationId);
            selected = resolved.selected();
            origin = resolved.origin();
        } else {
            throw error("INVALID_ARGUMENT", "需要明确普通提示词或集合默认");
        }
        var selection = PromptSelection.newBuilder()
                                       .setSelectionId(uuid())
                                       .setRoot(call.context().getRoot())
                                       .setTarget(call.context().getTarget())
                                       .setSelectionKey(request.getSelectionKey())
                                       .setSelectedTarget(selected)
                                       .setOrigin(origin)
                                       .setConfirmedAt(now())
                                       .build();
        repository.insertSelection(selection, call.principal());
        var saved = repository.selection(call.context(), null, request.getSelectionKey());
        require(saved != null, "STORAGE_ERROR", "根选择保存未确认");
        validate(call, saved);
        return saved;
    }

    private ResolvedSetChoice resolveSetChoice(AuthorizedCall call, ResolvePromptSelectionRequest request,
            String laneName, String creationId) {
        var choice = request.getPromptSetDefault();
        read(call, choice.getScope());
        text(choice.getBusinessName(), "business_name");
        PromptLaneOverlay overlay = CallerTraffic.isPrimaryEnvironment(call) ? null
                : laneCreations.findOverlay(call.actualTarget().getEnvironment(),
                        laneName, creationId, choice.getBusinessName());
        ResolvedSetChoice resolved;
        if (overlay != null) {
            PromptSetDefault overlayDefault = PromptSetDefault.newBuilder()
                    .setScope(overlay.getVersion().getScope())
                    .setBusinessName(choice.getBusinessName())
                    .setVersion(overlay.getVersion())
                    .setRevision(overlay.getRevision())
                    .build();
            PromptTargetRef overlayTarget = target(overlay.getVersion());
            if (!overlay.getLaneExperimentId().isBlank()) {
                resolved = bindExperiment(call, overlay.getLaneExperimentId(), overlayDefault, overlayTarget, true);
            } else {
                resolved = new ResolvedSetChoice(overlayTarget,
                        ordinaryOrigin(overlay.getVersion().getScope(), overlay.getRevision(),
                                choice.getBusinessName()));
            }
        } else {
            var record = repository.defaultSet(choice.getScope(), choice.getBusinessName(), false);
            require(record != null, "PROMPT_DEFAULT_NOT_FOUND", "该业务尚未设置默认集合");
            PromptTargetRef defaultTarget = target(record.getVersion());
            if (CallerTraffic.isPrimaryEnvironment(call) && !request.getExperimentId().isEmpty()) {
                resolved = bindExperiment(call, request.getExperimentId(), record, defaultTarget, false);
            } else {
                resolved = new ResolvedSetChoice(defaultTarget,
                        ordinaryOrigin(record.getVersion().getScope(), record.getRevision(),
                                choice.getBusinessName()));
            }
        }
        sets.readVersion(call, resolved.selected().getPromptSetVersion());
        require(repository.setVersion(resolved.selected().getPromptSetVersion(), false) != null,
                "PROMPT_SET_VERSION_NOT_FOUND", "指定集合版本不存在");
        return resolved;
    }

    /**
     * 主测试对照实验按取值结果选定集合版本；覆盖绑定的泳道实验冻结覆盖集合，并把该实验编号写入来源。
     */
    private ResolvedSetChoice bindExperiment(AuthorizedCall call, String experimentId, PromptSetDefault ordinary,
            PromptTargetRef frozenSet, boolean freezeOverlaySet) {
        text(experimentId, "experiment_id");
        var value = evaluations.evaluate(call, EvaluateRequest.newBuilder().setContext(call.context())
                .setExperimentId(experimentId)
                .setOrdinaryDefaultJson(json(target(ordinary.getVersion())))
                .setOrdinaryDefaultSourceJson(json(ordinary)).build());
        PromptTargetRef selected = freezeOverlaySet
                ? frozenSet
                : parseEvaluation(value.getValueJson(), PromptTargetRef.newBuilder()).build();
        require(selected.hasPromptSetVersion(), "INVALID_ARGUMENT", "提示词整组实验值必须引用明确集合版本");
        targetKey(selected);
        var actualSource = value.getSource();
        var experiment = PromptExperimentSource.newBuilder().setExperimentId(experimentId)
                .setValueSource(actualSource);
        long defaultRevision;
        if (actualSource.getKind() == ValueSourceKind.ORDINARY_DEFAULT) {
            var original = parseEvaluation(actualSource.getBusinessDefaultSourceJson(), PromptSetDefault.newBuilder()).build();
            require(original.getScope().equals(ordinary.getScope())
                            && original.getBusinessName().equals(ordinary.getBusinessName())
                            && original.getVersion().equals(selected.getPromptSetVersion())
                            && original.getRevision() > 0,
                    "PROMPT_SOURCE_MISMATCH", "实验普通默认与已保存的默认集合来源不一致");
            defaultRevision = defaultRevisionForExperimentOrigin(actualSource.getKind(), original.getRevision());
        } else {
            require(actualSource.getKind() == ValueSourceKind.EXPERIMENT
                            || actualSource.getKind() == ValueSourceKind.ENDED_FIXED,
                    "PROMPT_SOURCE_MISMATCH", "整组实验缺少实际取值来源");
            defaultRevision = defaultRevisionForExperimentOrigin(actualSource.getKind(), ordinary.getRevision());
        }
        if (actualSource.getKind() == ValueSourceKind.ENDED_FIXED) {
            require(value.getAssignmentId().isEmpty(), "PROMPT_SOURCE_MISMATCH", "结束固定集合不能携带分配编号");
        } else if (value.getAssignmentId().isEmpty()) {
            require(actualSource.getKind() == ValueSourceKind.ORDINARY_DEFAULT,
                    "PROMPT_SOURCE_MISMATCH", "整组实验缺少实际取值来源");
        } else {
            text(value.getAssignmentId(), "assignment_id");
            experiment.setAssignmentId(value.getAssignmentId());
        }
        PromptSelectionOrigin origin = PromptSelectionOrigin.newBuilder()
                .setSourceScope(selected.getPromptSetVersion().getScope())
                .setBusinessName(ordinary.getBusinessName()).setDefaultRevision(defaultRevision)
                .setExperiment(experiment).build();
        return new ResolvedSetChoice(selected, origin);
    }

    /**
     * 实验候选和结束固定集合不能携带普通默认修订号；普通默认才写真实修订。
     */
    static long defaultRevisionForExperimentOrigin(ValueSourceKind kind, long ordinaryRevision) {
        return kind == ValueSourceKind.ORDINARY_DEFAULT ? ordinaryRevision : 0L;
    }

    private static PromptSelectionOrigin ordinaryOrigin(PromptScope scope, long revision, String business) {
        return PromptSelectionOrigin.newBuilder().setSourceScope(scope).setDefaultRevision(revision)
                .setBusinessName(business).setValueSource(ValueSource.newBuilder()
                        .setKind(ValueSourceKind.ORDINARY_DEFAULT)
                        .setConfigurationScopeInstanceId(scope.getScopeInstanceId())).build();
    }

    private static <T extends Message.Builder> T parseEvaluation(String value, T builder) {
        try {
            var parsed = JSON.readTree(value);
            require(parsed != null && parsed.isObject(), "INVALID_ARGUMENT", "集合实验值及来源必须是完整JSON对象");
            JsonFormat.parser().merge(value, builder);
            return builder;
        } catch (PromptBusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            throw error("INVALID_ARGUMENT", "集合实验值或来源无法解释为明确版本");
        }
    }

    @Transactional(readOnly = true)
    public PromptSelection get(AuthorizedCall call, GetPromptSelectionRequest request) {
        laneCreations.rejectClosedOnline(call);
        PromptSelection value = getStoredForSource(call, request);
        validate(call, value);
        return value;
    }

    @Transactional(readOnly = true)
    PromptSelection getStoredForSource(AuthorizedCall call, GetPromptSelectionRequest request) {
        require(call.context().hasRoot(), "INVALID_ARGUMENT", "选择需要根运行身份");
        String id = null, key = null;
        if (request.hasSelectionId()) {
            id = request.getSelectionId();
            id(id);
        } else if (request.hasSelectionKey()) {
            key = request.getSelectionKey();
            text(key, "selection_key");
        } else {
            throw error("INVALID_ARGUMENT", "需要选择编号或业务选择键");
        }
        var value = repository.selection(call.context(), id, key);
        require(value != null, "PROMPT_SELECTION_NOT_FOUND", "该根运行没有指定选择");
        validateIdentity(call, value);
        return value;
    }

    private void validate(AuthorizedCall call, PromptSelection selection) {
        validateIdentity(call, selection);
        if (selection.getSelectedTarget().hasPromptVersion()) {
            reads.getVersion(call, selection.getSelectedTarget().getPromptVersion(), "");
        } else if (selection.getSelectedTarget().hasPromptSetVersion()) {
            sets.readVersion(call, selection.getSelectedTarget().getPromptSetVersion());
        } else {
            throw error("STORAGE_ERROR", "选择缺少具体版本");
        }
    }

    private void validateIdentity(AuthorizedCall call, PromptSelection selection) {
        require(selection.getRoot().equals(call.context().getRoot()), "FORBIDDEN", "选择不属于当前根运行");
        require(selection.getTarget()
                         .getEnvironment()
                         .equals(call.actualTarget().getEnvironment()) && selection.getTarget()
                                                                                   .getTargetScopeInstanceId()
                                                                                   .equals(call.actualTarget().getScopeInstanceId()), "SCOPE_MISMATCH", "选择不属于当前目标范围");
    }

    private record ResolvedSetChoice(PromptTargetRef selected, PromptSelectionOrigin origin) {
    }
}
