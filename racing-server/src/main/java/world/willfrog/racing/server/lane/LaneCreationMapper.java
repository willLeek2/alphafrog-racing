package world.willfrog.racing.server.lane;

import java.util.Map;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 泳道创建编号、覆盖和关闭审计使用当前业务事务。 */
@Mapper
public interface LaneCreationMapper {
    String CREATION_COLUMNS = "environment, lane_name, creation_id, status, opened_at, closed_at";
    String OVERLAY_COLUMNS = "environment, lane_name, creation_id, business_key, revision, "
            + "set_environment, set_scope_instance_id, set_id::text AS set_id, set_version, "
            + "lane_experiment_id, modified_by, modified_at";

    @Select("SELECT " + CREATION_COLUMNS
            + " FROM racing_lane_creation WHERE environment = #{environment} AND creation_id = #{creationId} FOR UPDATE")
    Map<String, Object> lockCreation(@Param("environment") String environment, @Param("creationId") String creationId);

    @Select("SELECT " + CREATION_COLUMNS
            + " FROM racing_lane_creation WHERE environment = #{environment} AND creation_id = #{creationId}")
    Map<String, Object> findCreation(@Param("environment") String environment, @Param("creationId") String creationId);

    @Insert("""
            INSERT INTO racing_lane_creation (environment, lane_name, creation_id, status)
            VALUES (#{environment}, #{laneName}, #{creationId}, 'ACTIVE')
            ON CONFLICT (environment, creation_id) DO NOTHING
            """)
    int insertActive(@Param("environment") String environment, @Param("laneName") String laneName,
            @Param("creationId") String creationId);

    @Insert("""
            INSERT INTO racing_lane_creation (environment, lane_name, creation_id, status, closed_at)
            VALUES (#{environment}, #{laneName}, #{creationId}, 'CLOSED', now())
            ON CONFLICT (environment, creation_id) DO NOTHING
            """)
    int insertClosed(@Param("environment") String environment, @Param("laneName") String laneName,
            @Param("creationId") String creationId);

    @Update("""
            UPDATE racing_lane_creation SET status = 'CLOSED', closed_at = now()
            WHERE environment = #{environment} AND creation_id = #{creationId} AND status = 'ACTIVE'
            """)
    int closeActive(@Param("environment") String environment, @Param("creationId") String creationId);

    @Delete("DELETE FROM racing_prompt_lane_overlay WHERE environment = #{environment} AND creation_id = #{creationId}")
    int deleteOverlays(@Param("environment") String environment, @Param("creationId") String creationId);

    @Insert("""
            INSERT INTO racing_lane_creation_audit
                (audit_id, environment, creation_id, action, actor, detail_json)
            VALUES (CAST(#{audit_id} AS uuid), #{environment}, #{creation_id}, #{action}, #{actor},
                CAST(#{detail_json,jdbcType=VARCHAR} AS jsonb))
            """)
    int insertAudit(Map<String, Object> row);

    @Select("SELECT " + OVERLAY_COLUMNS
            + " FROM racing_prompt_lane_overlay WHERE environment = #{environment} AND lane_name = #{laneName}"
            + " AND creation_id = #{creationId} AND business_key = #{businessKey} FOR UPDATE")
    Map<String, Object> lockOverlay(@Param("environment") String environment, @Param("laneName") String laneName,
            @Param("creationId") String creationId, @Param("businessKey") String businessKey);

    @Select("SELECT " + OVERLAY_COLUMNS
            + " FROM racing_prompt_lane_overlay WHERE environment = #{environment} AND lane_name = #{laneName}"
            + " AND creation_id = #{creationId} AND business_key = #{businessKey}")
    Map<String, Object> getOverlay(@Param("environment") String environment, @Param("laneName") String laneName,
            @Param("creationId") String creationId, @Param("businessKey") String businessKey);

    @Insert("""
            INSERT INTO racing_prompt_lane_overlay
                (environment, lane_name, creation_id, business_key, revision, set_environment,
                 set_scope_instance_id, set_id, set_version, lane_experiment_id, modified_by)
            VALUES (#{environment}, #{lane_name}, #{creation_id}, #{business_key}, #{revision},
                #{set_environment}, #{set_scope_instance_id}, CAST(#{set_id} AS uuid), #{set_version},
                #{lane_experiment_id,jdbcType=VARCHAR}, #{modified_by})
            """)
    int insertOverlay(Map<String, Object> row);

    @Update("""
            UPDATE racing_prompt_lane_overlay SET revision = #{revision}, set_environment = #{set_environment},
                set_scope_instance_id = #{set_scope_instance_id}, set_id = CAST(#{set_id} AS uuid),
                set_version = #{set_version}, lane_experiment_id = #{lane_experiment_id,jdbcType=VARCHAR},
                modified_by = #{modified_by}, modified_at = now()
            WHERE environment = #{environment} AND lane_name = #{lane_name} AND creation_id = #{creation_id}
                AND business_key = #{business_key} AND revision = #{previous_revision}
            """)
    int updateOverlay(Map<String, Object> row);

    @Select("""
            SELECT count(*) FROM racing_prompt_lane_overlay
            WHERE set_environment = #{environment} AND set_scope_instance_id = #{scope}
                AND set_id = CAST(#{id} AS uuid) AND set_version = #{version}
            """)
    long countOverlaysBySetVersion(Map<String, Object> parameters);
}
