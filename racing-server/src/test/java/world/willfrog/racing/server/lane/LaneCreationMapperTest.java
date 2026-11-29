package world.willfrog.racing.server.lane;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

class LaneCreationMapperTest {
    @Test
    void lockCreationUsesForUpdateAndFindCreationDoesNot() throws Exception {
        Method lockCreation = LaneCreationMapper.class.getDeclaredMethod(
                "lockCreation", String.class, String.class);
        String lockSql = String.join("\n", lockCreation.getAnnotation(Select.class).value());
        assertTrue(lockSql.contains("FOR UPDATE"));

        Method findCreation = LaneCreationMapper.class.getDeclaredMethod(
                "findCreation", String.class, String.class);
        String findSql = String.join("\n", findCreation.getAnnotation(Select.class).value());
        assertFalse(findSql.contains("FOR UPDATE"));
    }

    @Test
    void insertActiveAndInsertClosedDoNothingOnConflict() throws Exception {
        Method insertActive = LaneCreationMapper.class.getDeclaredMethod(
                "insertActive", String.class, String.class, String.class);
        String activeSql = String.join("\n", insertActive.getAnnotation(Insert.class).value());
        assertTrue(activeSql.contains("ON CONFLICT (environment, creation_id) DO NOTHING"));
        assertTrue(activeSql.contains("'ACTIVE'"));

        Method insertClosed = LaneCreationMapper.class.getDeclaredMethod(
                "insertClosed", String.class, String.class, String.class);
        String closedSql = String.join("\n", insertClosed.getAnnotation(Insert.class).value());
        assertTrue(closedSql.contains("ON CONFLICT (environment, creation_id) DO NOTHING"));
        assertTrue(closedSql.contains("'CLOSED'"));
        assertTrue(closedSql.contains("closed_at"));
        assertFalse(closedSql.contains("'ACTIVE'"));
    }
}
