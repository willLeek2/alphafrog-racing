package world.willfrog.racing.server.lane;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentScope;

class CallerTrafficTest {
    @Test
    void primaryWhenCallerRouteMatchesPlatform() {
        assertTrue(CallerTraffic.isPrimaryEnvironment("main-beta", "main-beta"));
    }

    @Test
    void primaryWhenCallerRouteIsEmpty() {
        assertTrue(CallerTraffic.isPrimaryEnvironment("", "main-beta"));
    }

    @Test
    void regularLaneWhenCallerRouteDiffers() {
        assertFalse(CallerTraffic.isPrimaryEnvironment("lane-a", "main-beta"));
    }

    @Test
    void mainTestExperimentAssignsOnlyInPrimary() {
        ExperimentRecord mainTest = ExperimentRecord.newBuilder()
                .setExperimentId("exp-main")
                .setScope(ExperimentScope.newBuilder().setEnvironment("beta").setScopeInstanceId("platform"))
                .build();
        assertTrue(CallerTraffic.allowsNewAssignment(true, mainTest, "caller-1"));
        assertFalse(CallerTraffic.allowsNewAssignment(false, mainTest, "caller-1"));
    }

    @Test
    void laneExperimentAssignsWhenCreationIdMatches() {
        ExperimentRecord lane = ExperimentRecord.newBuilder()
                .setExperimentId("exp-lane")
                .setLaneName("lane-a")
                .setCallerCreationId("caller-1")
                .build();
        assertTrue(CallerTraffic.allowsNewAssignment(false, lane, "caller-1"));
        assertFalse(CallerTraffic.allowsNewAssignment(false, lane, "caller-2"));
        assertTrue(CallerTraffic.allowsNewAssignment(true, lane, "caller-1"));
    }
}
