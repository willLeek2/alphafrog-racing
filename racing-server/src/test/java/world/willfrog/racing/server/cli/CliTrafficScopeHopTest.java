package world.willfrog.racing.server.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicReference;
import org.apache.dubbo.common.URL;
import org.apache.dubbo.rpc.AsyncRpcResult;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcContext;
import org.apache.dubbo.rpc.RpcException;
import org.apache.dubbo.rpc.RpcInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import world.willfrog.alphafrogmicro.common.lane.LaneConsumerHopFilter;
import world.willfrog.alphafrogmicro.common.lane.LaneContext;

class CliTrafficScopeHopTest {
    @AfterEach
    void reset() {
        LaneContext.clear();
        RpcContext.removeContext();
        RpcContext.removeServerContext();
    }

    @Test
    void targetLaneTagRemainsValidAfterConsumerHopFilter() {
        String previousScope = LaneContext.trafficScopeId();
        AtomicReference<String> hopTag = new AtomicReference<>();
        AtomicReference<String> hopScope = new AtomicReference<>();
        RpcInvocation invocation = new RpcInvocation();
        try {
            LaneContext.setTrafficScopeId("lane-a");
            new LaneConsumerHopFilter().invoke(recordingInvoker(hopTag, hopScope), invocation);
            assertEquals("lane-a", LaneContext.trafficScopeId());
            assertEquals("lane-a", LaneContext.officialDubboTag());
        } finally {
            LaneContext.restore(previousScope);
        }
        assertEquals("lane-a", hopTag.get());
        assertEquals("lane-a", hopScope.get());
        assertEquals(previousScope, LaneContext.trafficScopeId());
        assertNull(invocation.getAttachment(LaneContext.DUBBO_TAG_KEY));
    }

    @Test
    void targetMainBetaDoesNotSetDubboTagOnTheWire() {
        String previousScope = LaneContext.trafficScopeId();
        AtomicReference<String> hopTag = new AtomicReference<>();
        AtomicReference<String> hopScope = new AtomicReference<>();
        RpcInvocation invocation = new RpcInvocation();
        try {
            LaneContext.setTrafficScopeId(LaneContext.MAIN_BETA_TRAFFIC_SCOPE_ID);
            new LaneConsumerHopFilter().invoke(recordingInvoker(hopTag, hopScope), invocation);
            assertEquals(LaneContext.MAIN_BETA_TRAFFIC_SCOPE_ID, LaneContext.trafficScopeId());
            assertNull(LaneContext.officialDubboTag());
        } finally {
            LaneContext.restore(previousScope);
        }
        assertNull(hopTag.get());
        assertEquals(LaneContext.MAIN_BETA_TRAFFIC_SCOPE_ID, hopScope.get());
        assertEquals(previousScope, LaneContext.trafficScopeId());
        assertNull(invocation.getAttachment(LaneContext.DUBBO_TAG_KEY));
    }

    private static Invoker<Object> recordingInvoker(
            AtomicReference<String> hopTag, AtomicReference<String> hopScope) {
        return new Invoker<Object>() {
            @Override
            public Class<Object> getInterface() {
                return Object.class;
            }

            @Override
            public Result invoke(Invocation invocation) throws RpcException {
                hopTag.set(invocation.getAttachment(LaneContext.DUBBO_TAG_KEY));
                hopScope.set(LaneContext.trafficScopeId());
                return AsyncRpcResult.newDefaultAsyncResult(invocation);
            }

            @Override
            public URL getUrl() {
                return URL.valueOf("consumer://127.0.0.1/demo");
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public void destroy() {
            }
        };
    }
}
