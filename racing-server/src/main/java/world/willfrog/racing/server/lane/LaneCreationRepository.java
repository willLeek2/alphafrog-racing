package world.willfrog.racing.server.lane;

import com.google.protobuf.Timestamp;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import world.willfrog.racing.idl.PromptLaneOverlay;
import world.willfrog.racing.idl.PromptModificationInfo;
import world.willfrog.racing.idl.PromptScope;
import world.willfrog.racing.idl.PromptSetVersionRef;
import world.willfrog.racing.idl.RacingError;
import world.willfrog.racing.server.prompt.PromptBusinessException;

/** 把泳道创建编号和覆盖行映射成协议对象。 */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class LaneCreationRepository {
    private final LaneCreationMapper mapper;

    public LaneCreationRepository(LaneCreationMapper mapper) {
        this.mapper = mapper;
    }

    public LaneCreation lock(String environment, String creationId) {
        return creation(mapper.lockCreation(environment, creationId));
    }

    public LaneCreation find(String environment, String creationId) {
        return creation(mapper.findCreation(environment, creationId));
    }

    public boolean insertActive(String environment, String laneName, String creationId) {
        return mapper.insertActive(environment, laneName, creationId) == 1;
    }

    public boolean insertClosed(String environment, String laneName, String creationId) {
        return mapper.insertClosed(environment, laneName, creationId) == 1;
    }

    public int closeActive(String environment, String creationId) {
        return mapper.closeActive(environment, creationId);
    }

    public int deleteOverlays(String environment, String creationId) {
        return mapper.deleteOverlays(environment, creationId);
    }

    public void insertAudit(String auditId, String environment, String creationId, String action,
            String actor, String detailJson) {
        Map<String, Object> row = new HashMap<>();
        row.put("audit_id", auditId);
        row.put("environment", environment);
        row.put("creation_id", creationId);
        row.put("action", action);
        row.put("actor", actor);
        row.put("detail_json", detailJson);
        mapper.insertAudit(row);
    }

    public PromptLaneOverlay lockOverlay(String environment, String laneName, String creationId, String businessKey) {
        return overlay(mapper.lockOverlay(environment, laneName, creationId, businessKey));
    }

    public PromptLaneOverlay getOverlay(String environment, String laneName, String creationId, String businessKey) {
        return overlay(mapper.getOverlay(environment, laneName, creationId, businessKey));
    }

    public void insertOverlay(PromptLaneOverlay overlay) {
        mapper.insertOverlay(overlayRow(overlay));
    }

    public void updateOverlay(PromptLaneOverlay overlay, long previousRevision) {
        Map<String, Object> row = overlayRow(overlay);
        row.put("previous_revision", previousRevision);
        if (mapper.updateOverlay(row) != 1) {
            throw new PromptBusinessException(RacingError.newBuilder()
                    .setCode("REVISION_CONFLICT").setMessage("覆盖已被其他操作修改，请重新读取").build());
        }
    }

    public long countOverlays(PromptSetVersionRef version) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("environment", version.getScope().getEnvironment());
        parameters.put("scope", version.getScope().getScopeInstanceId());
        parameters.put("id", version.getPromptSetId());
        parameters.put("version", version.getVersion());
        return mapper.countOverlaysBySetVersion(parameters);
    }

    private static Map<String, Object> overlayRow(PromptLaneOverlay overlay) {
        Map<String, Object> row = new HashMap<>();
        row.put("environment", overlay.getEnvironment());
        row.put("lane_name", overlay.getLaneName());
        row.put("creation_id", overlay.getCreationId());
        row.put("business_key", overlay.getBusinessKey());
        row.put("revision", overlay.getRevision());
        row.put("set_environment", overlay.getVersion().getScope().getEnvironment());
        row.put("set_scope_instance_id", overlay.getVersion().getScope().getScopeInstanceId());
        row.put("set_id", overlay.getVersion().getPromptSetId());
        row.put("set_version", overlay.getVersion().getVersion());
        row.put("lane_experiment_id", overlay.getLaneExperimentId().isBlank() ? null : overlay.getLaneExperimentId());
        row.put("modified_by", overlay.getLastModification().getPrincipal());
        return row;
    }

    private static LaneCreation creation(Map<String, Object> row) {
        if (row == null) return null;
        return new LaneCreation(text(row, "environment"), text(row, "lane_name"),
                text(row, "creation_id"), text(row, "status"));
    }

    private static PromptLaneOverlay overlay(Map<String, Object> row) {
        if (row == null) return null;
        PromptLaneOverlay.Builder overlay = PromptLaneOverlay.newBuilder()
                .setEnvironment(text(row, "environment")).setLaneName(text(row, "lane_name"))
                .setCreationId(text(row, "creation_id")).setBusinessKey(text(row, "business_key"))
                .setRevision(number(row, "revision"))
                .setVersion(PromptSetVersionRef.newBuilder()
                        .setScope(PromptScope.newBuilder()
                                .setEnvironment(text(row, "set_environment"))
                                .setScopeInstanceId(text(row, "set_scope_instance_id")))
                        .setPromptSetId(text(row, "set_id"))
                        .setVersion(number(row, "set_version")))
                .setLastModification(PromptModificationInfo.newBuilder()
                        .setPrincipal(text(row, "modified_by"))
                        .setModifiedAt(time(row, "modified_at"))
                        .setAction("SET_OVERLAY"));
        if (row.get("lane_experiment_id") != null) overlay.setLaneExperimentId(text(row, "lane_experiment_id"));
        return overlay.build();
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? "" : value.toString();
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static Timestamp time(Map<String, Object> row, String key) {
        Object value = row.get(key);
        java.time.Instant instant;
        if (value instanceof java.sql.Timestamp timestamp) instant = timestamp.toInstant();
        else if (value instanceof OffsetDateTime time) instant = time.toInstant();
        else throw new PromptBusinessException(RacingError.newBuilder()
                .setCode("STORAGE_ERROR").setMessage("泳道覆盖时间无法读取").build());
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }

    public record LaneCreation(String environment, String laneName, String creationId, String status) { }
}
