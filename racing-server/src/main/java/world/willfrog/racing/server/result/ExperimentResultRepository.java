package world.willfrog.racing.server.result;

import java.util.List;
import org.springframework.stereotype.Repository;

/** 查询与更新共同使用调用方事务。 */
@Repository
public class ExperimentResultRepository {
    private final ExperimentResultMapper mapper;

    public ExperimentResultRepository(ExperimentResultMapper mapper) {
        this.mapper = mapper;
    }

    public List<ExperimentResultMapper.ResultRow> query(String environment, String scopeInstanceId,
            String experimentId, Long configurationVersion, String adoptedValueJson, String usageId,
            boolean includeDeleted, int limit, int offset) {
        return mapper.query(environment, scopeInstanceId, experimentId, configurationVersion, adoptedValueJson,
                usageId, includeDeleted, limit, offset);
    }

    public ExperimentResultMapper.ResultRow lockUsage(String environment, String scopeInstanceId, String usageId) {
        return mapper.lockUsage(environment, scopeInstanceId, usageId);
    }

    public ExperimentResultMapper.FeedbackRow lockFeedback(String usageId) {
        return mapper.lockFeedback(usageId);
    }

    public void insertFeedback(String feedbackId, String usageId, String resultJson) {
        mapper.insertFeedback(feedbackId, usageId, resultJson);
    }

    public void updateFeedback(String usageId, String resultJson) {
        mapper.updateFeedback(usageId, resultJson);
    }

    public void softDeleteFeedback(String usageId, String actor) {
        mapper.softDeleteFeedback(usageId, actor);
    }

    public List<ExperimentResultMapper.SummaryCount> summarize(String environment, String scopeInstanceId,
            String experimentId, Long configurationVersion, String adoptedValueJson) {
        return mapper.summarize(environment, scopeInstanceId, experimentId, configurationVersion, adoptedValueJson);
    }
}
