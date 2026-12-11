package world.willfrog.racing.server.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import world.willfrog.racing.idl.ExperimentConfiguration;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentScope;
import world.willfrog.racing.idl.ExperimentStatus;

class MyBatisExperimentConfigurationRepositoryTest {
    @Test
    void insertDuplicateKeyBecomesAlreadyExists() {
        ExperimentConfigurationMapper mapper = mapper((method, args) -> {
            if ("insert".equals(method)) {
                throw new DuplicateKeyException("duplicate name");
            }
            throw new UnsupportedOperationException(method);
        });
        MyBatisExperimentConfigurationRepository repository = new MyBatisExperimentConfigurationRepository(mapper);
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> repository.insert(record()));
        assertEquals("ALREADY_EXISTS", failure.error().getCode());
    }

    @Test
    void updateZeroRowsIsRevisionConflict() {
        ExperimentConfigurationMapper mapper = mapper((method, args) -> {
            if ("update".equals(method)) {
                return 0;
            }
            throw new UnsupportedOperationException(method);
        });
        MyBatisExperimentConfigurationRepository repository = new MyBatisExperimentConfigurationRepository(mapper);
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> repository.updateWithRevision(record(), 1));
        assertEquals("REVISION_CONFLICT", failure.error().getCode());
    }

    @Test
    void findMapsTimestampCreatedAt() {
        Map<String, Object> row = new HashMap<>();
        row.put("environment", "beta");
        row.put("scope_instance_id", "platform");
        row.put("experiment_id", "exp-1");
        row.put("status", "DRAFT");
        row.put("revision", 1L);
        row.put("draft_revision", 1L);
        row.put("draft_json", "{}");
        row.put("created_at", Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
        row.put("updated_at", Timestamp.from(Instant.parse("2026-01-02T00:00:00Z")));
        ExperimentConfigurationMapper mapper = mapper((method, args) -> {
            if ("find".equals(method)) {
                return row;
            }
            throw new UnsupportedOperationException(method);
        });
        MyBatisExperimentConfigurationRepository repository = new MyBatisExperimentConfigurationRepository(mapper);
        ExperimentRecord found = repository.find(scope(), "exp-1");
        assertEquals("exp-1", found.getExperimentId());
        assertEquals(ExperimentStatus.DRAFT, found.getStatus());
        assertEquals("2026-01-01T00:00:00Z", found.getCreatedAt());
        assertEquals("2026-01-02T00:00:00Z", found.getUpdatedAt());
    }

    @Test
    void findRejectsUnreadableTimestamp() {
        Map<String, Object> row = new HashMap<>();
        row.put("environment", "beta");
        row.put("scope_instance_id", "platform");
        row.put("experiment_id", "exp-1");
        row.put("status", "DRAFT");
        row.put("revision", 1L);
        row.put("draft_revision", 1L);
        row.put("draft_json", "{}");
        row.put("created_at", "not-a-timestamp");
        ExperimentConfigurationMapper mapper = mapper((method, args) -> {
            if ("find".equals(method)) {
                return row;
            }
            throw new UnsupportedOperationException(method);
        });
        MyBatisExperimentConfigurationRepository repository = new MyBatisExperimentConfigurationRepository(mapper);
        ExperimentConfigurationException failure = assertThrows(ExperimentConfigurationException.class,
                () -> repository.find(scope(), "exp-1"));
        assertEquals("STORAGE_ERROR", failure.error().getCode());
    }

    private static ExperimentRecord record() {
        return ExperimentRecord.newBuilder()
                .setExperimentId("exp-1").setScope(scope()).setStatus(ExperimentStatus.DRAFT)
                .setRevision(1).setDraftRevision(1)
                .setDraft(ExperimentConfiguration.newBuilder().setName("name"))
                .setCreatedAt("2026-01-01T00:00:00Z").setUpdatedAt("2026-01-01T00:00:00Z")
                .build();
    }

    private static ExperimentScope scope() {
        return ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform").build();
    }

    @FunctionalInterface
    private interface Handler {
        Object handle(String method, Object[] args) throws Exception;
    }

    private static ExperimentConfigurationMapper mapper(Handler handler) {
        return (ExperimentConfigurationMapper) Proxy.newProxyInstance(
                ExperimentConfigurationMapper.class.getClassLoader(),
                new Class<?>[] {ExperimentConfigurationMapper.class},
                (proxy, method, args) -> handler.handle(method.getName(), args));
    }
}
