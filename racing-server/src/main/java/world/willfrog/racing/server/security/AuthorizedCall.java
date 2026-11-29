package world.willfrog.racing.server.security;

import world.willfrog.racing.idl.RuntimeCallContext;
import world.willfrog.racing.idl.RuntimeIdentity;

/** 由公共授权检查产生，业务使用该执行主体填写操作记录。 */
public final class AuthorizedCall {
    private final String principal;
    private final RuntimeCallContext context;
    private final RuntimeIdentity actualTarget;
    private final boolean admin;

    AuthorizedCall(String principal, RuntimeCallContext context, RuntimeIdentity actualTarget, boolean admin) {
        this.principal = principal;
        this.context = context;
        this.actualTarget = actualTarget;
        this.admin = admin;
    }

    public String principal() { return principal; }
    public RuntimeCallContext context() { return context; }
    public RuntimeIdentity actualTarget() { return actualTarget; }

    /** 离线实验生效时，题集就位凭据只接受平台管理角色提交。 */
    public boolean maySubmitOfflineReadiness() {
        return admin;
    }

    /** 版本自己的读取授权仍由提示词服务核对；本方法核对来源范围是否为本实例。 */
    public void requireReadableSource(String environment, String scopeInstanceId) {
        boolean ownScope = actualTarget.getEnvironment().equals(environment)
                && actualTarget.getScopeInstanceId().equals(scopeInstanceId);
        if (!ownScope) {
            throw RacingServiceException.failure("FORBIDDEN", "执行服务没有读取该来源范围的权限");
        }
    }
}
