package world.willfrog.racing.server.configuration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.ExperimentScope;

class ExperimentConfigurationMapperTest {
    @Test
    void findDoesNotLockWhileUpdateAndShareDo() throws Exception {
        Method find = ExperimentConfigurationMapper.class.getDeclaredMethod(
                "find", ExperimentScope.class, String.class);
        String findSql = String.join("\n", find.getAnnotation(Select.class).value());
        assertFalse(findSql.contains("FOR UPDATE"));
        assertFalse(findSql.contains("FOR SHARE"));

        Method lockForUpdate = ExperimentConfigurationMapper.class.getDeclaredMethod(
                "lockForUpdate", ExperimentScope.class, String.class);
        String updateSql = String.join("\n", lockForUpdate.getAnnotation(Select.class).value());
        assertTrue(updateSql.contains("FOR UPDATE"));

        Method lockForShare = ExperimentConfigurationMapper.class.getDeclaredMethod(
                "lockForShare", ExperimentScope.class, String.class);
        String shareSql = String.join("\n", lockForShare.getAnnotation(Select.class).value());
        assertTrue(shareSql.contains("FOR SHARE"));
    }

    @Test
    void updateMatchesPreviousRevision() throws Exception {
        Method update = ExperimentConfigurationMapper.class.getDeclaredMethod("update", Map.class);
        String sql = String.join("\n", update.getAnnotation(Update.class).value());
        assertTrue(sql.contains("revision = #{previous_revision}"));
    }

    @Test
    void listExcludesDeletedUnlessRequested() throws Exception {
        Method list = ExperimentConfigurationMapper.class.getDeclaredMethod(
                "list", ExperimentScope.class, List.class, boolean.class, int.class, int.class);
        String sql = String.join("\n", list.getAnnotation(Select.class).value());
        assertTrue(sql.contains("deleted_at IS NULL"));
        assertTrue(sql.contains("includeDeleted"));
    }

    @Test
    void lockCloseableLaneExperimentsTargetsRunningOrPausedPublishedRows() throws Exception {
        Method method = ExperimentConfigurationMapper.class.getDeclaredMethod(
                "lockCloseableLaneExperiments", String.class, String.class);
        String sql = String.join("\n", method.getAnnotation(Select.class).value());
        assertTrue(sql.contains("FOR UPDATE"));
        assertTrue(sql.contains("'RUNNING'"));
        assertTrue(sql.contains("'PAUSED'"));
        assertTrue(sql.contains("published_version IS NOT NULL"));
        assertTrue(sql.contains("deleted_at IS NULL"));
    }
}
