package world.willfrog.racing.server.result;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 按获准范围读取使用记录。列表与汇总连接未删除反馈；按使用行编号读取可以返回已删除反馈的操作者与时间。 */
@Mapper
public interface ExperimentResultMapper {
    String ROW_COLUMNS = """
            u.usage_id::text AS "usageId", u.assignment_id::text AS "assignmentId",
            u.environment, u.scope_instance_id AS "scopeInstanceId", u.experiment_id AS "experimentId",
            u.owner_namespace AS "ownerNamespace", u.owner_kind AS "ownerKind",
            u.owner_scope_instance_id AS "ownerScopeInstanceId", u.root_id AS "rootId",
            u.source_kind AS "sourceKind", u.configuration_version AS "configurationVersion",
            u.adopted_value_json AS "adoptedValueJson", u.root_run_id AS "rootRunId",
            u.current_run_id AS "currentRunId", u.call_id AS "callId",
            to_char(u.occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') AS "recordedAt",
            u.content_checksum AS "contentChecksum", f.result_json::text AS "resultJson",
            to_char(f.deleted_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') AS "deletedAt",
            f.deleted_by AS "deletedBy"
            """;

    @Select("""
            <script>
            """ + "SELECT " + ROW_COLUMNS + """
            FROM racing_experiment_usage u
            LEFT JOIN racing_experiment_result_feedback f ON f.usage_id = u.usage_id
            <if test="!includeDeleted">AND f.deleted_at IS NULL</if>
            WHERE u.environment = #{environment}
              AND u.scope_instance_id = #{scopeInstanceId}
            <if test="experimentId != ''">AND u.experiment_id = #{experimentId}</if>
            <if test="configurationVersion != null">AND u.configuration_version = #{configurationVersion}</if>
            <if test="adoptedValueJson != ''">AND u.adopted_value_json = #{adoptedValueJson}</if>
            <if test="usageId != null and usageId != ''">AND u.usage_id = CAST(#{usageId} AS uuid)</if>
            ORDER BY u.occurred_at, u.call_id, f.feedback_id
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<ResultRow> query(@Param("environment") String environment, @Param("scopeInstanceId") String scopeInstanceId,
            @Param("experimentId") String experimentId, @Param("configurationVersion") Long configurationVersion,
            @Param("adoptedValueJson") String adoptedValueJson, @Param("usageId") String usageId,
            @Param("includeDeleted") boolean includeDeleted, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT " + ROW_COLUMNS + """
             FROM racing_experiment_usage u
             LEFT JOIN racing_experiment_result_feedback f
               ON f.usage_id = u.usage_id AND f.deleted_at IS NULL
             WHERE u.usage_id = CAST(#{usageId} AS uuid)
               AND u.environment = #{environment}
               AND u.scope_instance_id = #{scopeInstanceId}
             FOR UPDATE OF u
            """)
    ResultRow lockUsage(@Param("environment") String environment, @Param("scopeInstanceId") String scopeInstanceId,
            @Param("usageId") String usageId);

    @Select("""
            SELECT feedback_id::text AS "feedbackId", result_json::text AS "resultJson"
            FROM racing_experiment_result_feedback
            WHERE usage_id = CAST(#{usageId} AS uuid)
              AND deleted_at IS NULL
            FOR UPDATE
            """)
    FeedbackRow lockFeedback(@Param("usageId") String usageId);

    @Insert("""
            INSERT INTO racing_experiment_result_feedback (feedback_id, usage_id, result_json)
            VALUES (CAST(#{feedbackId} AS uuid), CAST(#{usageId} AS uuid), CAST(#{resultJson} AS jsonb))
            """)
    int insertFeedback(@Param("feedbackId") String feedbackId, @Param("usageId") String usageId,
            @Param("resultJson") String resultJson);

    @Update("""
            UPDATE racing_experiment_result_feedback
            SET result_json = CAST(#{resultJson} AS jsonb)
            WHERE usage_id = CAST(#{usageId} AS uuid)
              AND deleted_at IS NULL
            """)
    int updateFeedback(@Param("usageId") String usageId, @Param("resultJson") String resultJson);

    @Update("""
            UPDATE racing_experiment_result_feedback
            SET deleted_at = now(), deleted_by = #{actor}
            WHERE usage_id = CAST(#{usageId} AS uuid)
              AND deleted_at IS NULL
            """)
    int softDeleteFeedback(@Param("usageId") String usageId, @Param("actor") String actor);

    @Select("""
            <script>
            SELECT COALESCE(assigned.experiment_id, used.experiment_id) AS "experimentId",
                   COALESCE(assigned.configuration_version, used.configuration_version) AS "configurationVersion",
                   COALESCE(assigned.value_json, used.adopted_value_json) AS "adoptedValueJson",
                   COALESCE(assigned.assignment_count, 0) AS "assignmentCount",
                   COALESCE(used.usage_count, 0) AS "usageCount",
                   COALESCE(used.missing_count, 0) AS "missingCount",
                   COALESCE(used.sample_count, 0) AS "sampleCount"
            FROM (
                SELECT experiment_id, configuration_version, value_json, count(*) AS assignment_count
                FROM racing_experiment_assignment
                WHERE environment = #{environment}
                  AND scope_instance_id = #{scopeInstanceId}
                <if test="experimentId != ''">AND experiment_id = #{experimentId}</if>
                <if test="configurationVersion != null">AND configuration_version = #{configurationVersion}</if>
                <if test="adoptedValueJson != ''">AND value_json = #{adoptedValueJson}</if>
                GROUP BY experiment_id, configuration_version, value_json
            ) assigned
            FULL OUTER JOIN (
                SELECT u.experiment_id, u.configuration_version, u.adopted_value_json,
                       count(DISTINCT u.root_id) AS usage_count,
                       count(DISTINCT u.root_id) FILTER (WHERE f.usage_id IS NULL) AS missing_count,
                       count(DISTINCT u.root_id) FILTER (WHERE u.source_kind &lt;&gt; 'ENDED_FIXED') AS sample_count
                FROM racing_experiment_usage u
                LEFT JOIN racing_experiment_result_feedback f
                  ON f.usage_id = u.usage_id AND f.deleted_at IS NULL
                WHERE u.environment = #{environment}
                  AND u.scope_instance_id = #{scopeInstanceId}
                <if test="experimentId != ''">AND u.experiment_id = #{experimentId}</if>
                <if test="configurationVersion != null">AND u.configuration_version = #{configurationVersion}</if>
                <if test="adoptedValueJson != ''">AND u.adopted_value_json = #{adoptedValueJson}</if>
                GROUP BY u.experiment_id, u.configuration_version, u.adopted_value_json
            ) used
              ON assigned.experiment_id = used.experiment_id
             AND assigned.configuration_version IS NOT DISTINCT FROM used.configuration_version
             AND assigned.value_json = used.adopted_value_json
            ORDER BY COALESCE(assigned.experiment_id, used.experiment_id),
                     COALESCE(assigned.configuration_version, used.configuration_version),
                     COALESCE(assigned.value_json, used.adopted_value_json)
            </script>
            """)
    List<SummaryCount> summarize(@Param("environment") String environment,
            @Param("scopeInstanceId") String scopeInstanceId, @Param("experimentId") String experimentId,
            @Param("configurationVersion") Long configurationVersion,
            @Param("adoptedValueJson") String adoptedValueJson);

    record ResultRow(String usageId, String assignmentId, String environment, String scopeInstanceId,
            String experimentId, String ownerNamespace, String ownerKind, String ownerScopeInstanceId, String rootId,
            String sourceKind, Long configurationVersion, String adoptedValueJson, String rootRunId,
            String currentRunId, String callId, String recordedAt, String contentChecksum, String resultJson,
            String deletedAt, String deletedBy) {
    }

    record FeedbackRow(String feedbackId, String resultJson) {
    }

    record SummaryCount(String experimentId, Long configurationVersion, String adoptedValueJson, long assignmentCount,
            long usageCount, long missingCount, long sampleCount) {
    }
}
