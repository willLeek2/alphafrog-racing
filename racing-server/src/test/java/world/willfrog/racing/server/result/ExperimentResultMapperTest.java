package world.willfrog.racing.server.result;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

class ExperimentResultMapperTest {
    @Test
    void queryJoinsAliveFeedbackUnlessIncludeDeleted() throws Exception {
        Method query = ExperimentResultMapper.class.getDeclaredMethod(
                "query", String.class, String.class, String.class, Long.class, String.class, String.class,
                boolean.class, int.class, int.class);
        String sql = String.join("\n", query.getAnnotation(Select.class).value());
        assertTrue(sql.contains("LEFT JOIN racing_experiment_result_feedback"));
        assertTrue(sql.contains("f.deleted_at IS NULL"));
        assertTrue(sql.contains("includeDeleted"));
        assertTrue(sql.contains("FROM racing_experiment_usage u"));
    }

    @Test
    void lockUsageLocksUsageRowAndAliveFeedback() throws Exception {
        Method lockUsage = ExperimentResultMapper.class.getDeclaredMethod(
                "lockUsage", String.class, String.class, String.class);
        String sql = String.join("\n", lockUsage.getAnnotation(Select.class).value());
        assertTrue(sql.contains("FOR UPDATE OF u"));
        assertTrue(sql.contains("f.deleted_at IS NULL"));
    }

    @Test
    void lockFeedbackLocksAliveRow() throws Exception {
        Method lockFeedback = ExperimentResultMapper.class.getDeclaredMethod("lockFeedback", String.class);
        String sql = String.join("\n", lockFeedback.getAnnotation(Select.class).value());
        assertTrue(sql.contains("FOR UPDATE"));
        assertTrue(sql.contains("deleted_at IS NULL"));
    }

    @Test
    void insertFeedbackCastsJsonb() throws Exception {
        Method insert = ExperimentResultMapper.class.getDeclaredMethod(
                "insertFeedback", String.class, String.class, String.class);
        String sql = String.join("\n", insert.getAnnotation(Insert.class).value());
        assertTrue(sql.contains("CAST(#{resultJson} AS jsonb)"));
        assertTrue(sql.contains("racing_experiment_result_feedback"));
    }

    @Test
    void softDeleteWritesActorAndTimestamp() throws Exception {
        Method softDelete = ExperimentResultMapper.class.getDeclaredMethod(
                "softDeleteFeedback", String.class, String.class);
        String sql = String.join("\n", softDelete.getAnnotation(Update.class).value());
        assertTrue(sql.contains("deleted_at = now()"));
        assertTrue(sql.contains("deleted_by = #{actor}"));
        assertTrue(sql.contains("deleted_at IS NULL"));
    }

    @Test
    void summarizeJoinsAssignmentAndUsageAndExcludesEndedFixedFromSample() throws Exception {
        Method summarize = ExperimentResultMapper.class.getDeclaredMethod(
                "summarize", String.class, String.class, String.class, Long.class, String.class);
        String sql = String.join("\n", summarize.getAnnotation(Select.class).value());
        assertTrue(sql.contains("FULL OUTER JOIN"));
        assertTrue(sql.contains("ENDED_FIXED"));
        assertTrue(sql.contains("f.deleted_at IS NULL"));
        assertTrue(sql.contains("count(DISTINCT u.root_id)"));
    }
}
