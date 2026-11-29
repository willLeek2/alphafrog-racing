package world.willfrog.racing.server.usage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class ExperimentUsageServiceTest {
    @Test
    void recordJoinsCurrentTransactionAndDoesNotRecompareRows() throws Exception {
        ExperimentUsageService service = new ExperimentUsageService(null, null, null, null, new NoopTransactions());
        Field field = ExperimentUsageService.class.getDeclaredField("transaction");
        field.setAccessible(true);
        TransactionTemplate template = (TransactionTemplate) field.get(service);
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRED, template.getPropagationBehavior());
        int sameMethods = 0;
        for (Method method : ExperimentUsageService.class.getDeclaredMethods()) {
            if ("same".equals(method.getName())) {
                sameMethods++;
            }
        }
        assertEquals(0, sameMethods);
    }

    @Test
    void feedbackSqlMatchesAlivePartialUniqueIndex() throws Exception {
        Method findFeedback = ExperimentUsageMapper.class.getDeclaredMethod("findFeedback", String.class);
        String findSql = String.join("\n", findFeedback.getAnnotation(Select.class).value());
        assertTrue(findSql.contains("deleted_at IS NULL"));

        Method insertFeedback = ExperimentUsageMapper.class.getDeclaredMethod(
                "insertFeedbackIfAbsent", String.class, String.class, String.class);
        String insertSql = String.join("\n", insertFeedback.getAnnotation(Insert.class).value());
        assertTrue(insertSql.contains("ON CONFLICT (usage_id) WHERE deleted_at IS NULL"));
    }

    private static final class NoopTransactions extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
