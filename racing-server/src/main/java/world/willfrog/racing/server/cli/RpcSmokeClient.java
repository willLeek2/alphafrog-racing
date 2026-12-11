package world.willfrog.racing.server.cli;

import com.google.protobuf.util.JsonFormat;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.apache.dubbo.common.constants.CommonConstants;
import org.apache.dubbo.config.ApplicationConfig;
import org.apache.dubbo.config.ReferenceConfig;
import org.apache.dubbo.config.RegistryConfig;
import org.apache.dubbo.config.bootstrap.DubboBootstrap;
import org.apache.dubbo.rpc.RpcContext;
import world.willfrog.alphafrogmicro.common.lane.LaneContext;
import world.willfrog.racing.idl.PingRacingReply;
import world.willfrog.racing.idl.PingRacingRequest;
import world.willfrog.racing.idl.RacingService;
import world.willfrog.racing.server.security.ServiceAuthorization;

/** 使用生成的 Dubbo 接口调用 RacingService.PingRacing，凭据从环境放入附件。 */
public final class RpcSmokeClient {

    private static final Set<String> OPTIONS = Set.of("--url", "--lane", "--timeout-ms", "--expected-scope-id");

    private RpcSmokeClient() {
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    private static int run(String[] args) {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.println("rpc_smoke.sh [--url tri://host:port] [--lane tag] "
                    + "[--expected-scope-id id] [--timeout-ms 5000]\n"
                    + "凭据从 RACING_SERVICE_KEY_ID 与 RACING_SERVICE_TOKEN 读取，放入 "
                    + ServiceAuthorization.KEY_ID_ATTACHMENT + " / "
                    + ServiceAuthorization.TOKEN_ATTACHMENT + "。\n"
                    + "未指定 --url 时，通过 RACING_REGISTRY_ADDRESS 或 DUBBO_REGISTRY_ADDRESS 发现服务；"
                    + "--lane 仅用于服务发现模式。不核对应答里的构建代际。");
            return 0;
        }
        DubboBootstrap bootstrap = null;
        try {
            Map<String, String> options = parseOptions(args);
            String directUrl = options.get("--url");
            String lane = options.get("--lane");
            if (directUrl != null && !directUrl.startsWith("tri://")) {
                throw new IllegalArgumentException("--url requires tri protocol");
            }
            if (directUrl != null && lane != null) {
                throw new IllegalArgumentException("Lane verification requires service discovery");
            }
            String keyId = requiredEnv("RACING_SERVICE_KEY_ID");
            String token = requiredEnv("RACING_SERVICE_TOKEN");
            String registryAddress = System.getenv("RACING_REGISTRY_ADDRESS");
            if (registryAddress == null || registryAddress.isBlank()) {
                registryAddress = System.getenv("DUBBO_REGISTRY_ADDRESS");
            }
            if (directUrl == null && (registryAddress == null || registryAddress.isBlank())) {
                throw new IllegalArgumentException("Registry address required without --url");
            }

            ApplicationConfig application = new ApplicationConfig("racing-rpc-smoke");
            application.setQosEnable(false);
            application.setRegisterMode("interface");
            RegistryConfig registry = new RegistryConfig(directUrl == null ? registryAddress : "N/A");
            registry.setUseAsConfigCenter(false);
            registry.setUseAsMetadataCenter(false);
            registry.setGroup(System.getenv("DUBBO_REGISTRY_GROUP"));
            if (directUrl == null) {
                registry.setUsername(System.getenv("DUBBO_REGISTRY_USERNAME"));
                registry.setPassword(System.getenv("DUBBO_REGISTRY_PASSWORD"));
            }

            ReferenceConfig<RacingService> reference = new ReferenceConfig<>();
            reference.setInterface(RacingService.class);
            reference.setProtocol("tri");
            reference.setInjvm(false);
            reference.setCheck(true);
            reference.setRetries(0);
            int timeout = Integer.parseInt(options.getOrDefault("--timeout-ms", "5000"));
            if (timeout <= 0) {
                throw new IllegalArgumentException("Timeout must be positive");
            }
            reference.setTimeout(timeout);
            reference.setGroup(System.getenv("RACING_SERVICE_GROUP"));
            reference.setVersion(System.getenv("RACING_SERVICE_VERSION"));
            if (directUrl != null) {
                reference.setUrl(directUrl);
            }

            bootstrap = DubboBootstrap.getInstance().application(application).registry(registry).reference(reference);
            bootstrap.start();
            String previousScope = LaneContext.trafficScopeId();
            PingRacingReply reply;
            try {
                LaneContext.setTrafficScopeId(lane);
                RpcContext.getClientAttachment().setAttachment(ServiceAuthorization.KEY_ID_ATTACHMENT, keyId);
                RpcContext.getClientAttachment().setAttachment(ServiceAuthorization.TOKEN_ATTACHMENT, token);
                String official = LaneContext.officialDubboTag();
                if (official == null) {
                    RpcContext.getClientAttachment().removeAttachment(CommonConstants.TAG_KEY);
                    RpcContext.getClientAttachment().removeAttachment("dubbo.force.tag");
                } else {
                    RpcContext.getClientAttachment().setAttachment(CommonConstants.TAG_KEY, official);
                    RpcContext.getClientAttachment().setAttachment("dubbo.force.tag", "true");
                }
                reply = reference.get().pingRacing(PingRacingRequest.getDefaultInstance());
            } finally {
                LaneContext.restore(previousScope);
            }
            boolean matches = reply.hasActualTarget()
                    && !reply.hasError()
                    && matches(options.get("--expected-scope-id"),
                            reply.getActualTarget().getScopeInstanceId());
            System.out.println("RACING_RPC_SMOKE_RESULT=" + JsonFormat.printer()
                    .omittingInsignificantWhitespace().print(reply));
            System.out.println("RACING_RPC_SMOKE_MATCH=" + matches);
            return matches ? 0 : 1;
        } catch (Exception error) {
            System.err.println("RACING_RPC_SMOKE_ERROR=" + error.getClass().getSimpleName());
            return 1;
        } finally {
            RpcContext.getClientAttachment().removeAttachment(ServiceAuthorization.KEY_ID_ATTACHMENT);
            RpcContext.getClientAttachment().removeAttachment(ServiceAuthorization.TOKEN_ATTACHMENT);
            RpcContext.getClientAttachment().removeAttachment(CommonConstants.TAG_KEY);
            RpcContext.getClientAttachment().removeAttachment("dubbo.force.tag");
            if (bootstrap != null) {
                bootstrap.destroy();
            }
        }
    }

    private static boolean matches(String expected, String actual) {
        return expected == null || expected.isBlank() || expected.equals(actual);
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + key);
        }
        return value;
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int index = 0; index < args.length; index += 2) {
            if (!OPTIONS.contains(args[index]) || index + 1 >= args.length) {
                throw new IllegalArgumentException("Unknown or incomplete option");
            }
            options.put(args[index], args[index + 1]);
        }
        return options;
    }
}
