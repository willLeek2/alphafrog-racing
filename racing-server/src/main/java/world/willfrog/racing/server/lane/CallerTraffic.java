package world.willfrog.racing.server.lane;

import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.server.security.AuthorizedCall;

/**
 * 用根运行上的路由标签和泳道创建编号识别调用方流量身份。
 * 请求还没有独立泳道名称字段时，泳道名称使用 {@code root.owner_route_tag}。
 */
public final class CallerTraffic {
    private CallerTraffic() {
    }

    /** 调用方路由标签等于平台实例标签，或调用方路由标签为空字符串。 */
    public static boolean isPrimaryEnvironment(AuthorizedCall call) {
        return isPrimaryEnvironment(call.context().getRoot().getOwnerRouteTag(),
                call.actualTarget().getRouteTag());
    }

    public static boolean isPrimaryEnvironment(String callerRouteTag, String platformRouteTag) {
        String caller = callerRouteTag == null ? "" : callerRouteTag;
        String platform = platformRouteTag == null ? "" : platformRouteTag;
        return caller.isEmpty() || caller.equals(platform);
    }

    public static String laneName(AuthorizedCall call) {
        return call.context().getRoot().getOwnerRouteTag();
    }

    public static String creationId(AuthorizedCall call) {
        return call.context().getRoot().getOwnerScopeInstanceId();
    }

    /**
     * 主测试实验两列为空，只在主环境写入新分配。
     * 泳道实验两列都有值，并且 {@code caller_creation_id} 等于当前根运行的创建编号时写入新分配。
     */
    public static boolean allowsNewAssignment(boolean primaryEnvironment, ExperimentRecord experiment,
            String callerCreationId) {
        if (experiment == null) {
            return false;
        }
        boolean laneExperiment = !experiment.getLaneName().isBlank()
                && !experiment.getCallerCreationId().isBlank();
        if (laneExperiment) {
            return experiment.getCallerCreationId().equals(callerCreationId);
        }
        return primaryEnvironment;
    }
}
