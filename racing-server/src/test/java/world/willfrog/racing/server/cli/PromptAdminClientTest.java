package world.willfrog.racing.server.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.Message;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import world.willfrog.racing.idl.CorrectExperimentResultReply;
import world.willfrog.racing.idl.CreatePromptRequest;
import world.willfrog.racing.idl.DeleteExperimentResultReply;
import world.willfrog.racing.idl.EvaluateReply;
import world.willfrog.racing.idl.EvaluateRequest;
import world.willfrog.racing.idl.EvaluationValue;
import world.willfrog.racing.idl.ExperimentRecord;
import world.willfrog.racing.idl.ExperimentResultAccepted;
import world.willfrog.racing.idl.ExperimentRecordReply;
import world.willfrog.racing.idl.ExperimentResultSummary;
import world.willfrog.racing.idl.ExperimentUsageReceipt;
import world.willfrog.racing.idl.PromptDetails;
import world.willfrog.racing.idl.PromptDetailsReply;
import world.willfrog.racing.idl.PromptLaneOverlay;
import world.willfrog.racing.idl.PromptLaneOverlayReply;
import world.willfrog.racing.idl.RacingError;
import world.willfrog.racing.idl.RecordExperimentUsageReply;
import world.willfrog.racing.idl.RecordExperimentUsageRequest;
import world.willfrog.racing.idl.RuntimeIdentity;
import world.willfrog.racing.idl.SetPromptLaneOverlayRequest;
import world.willfrog.racing.idl.SummarizeExperimentResultReply;
import world.willfrog.racing.idl.SummarizeExperimentResultRequest;
import world.willfrog.racing.idl.SupplementExperimentResultReply;
import world.willfrog.racing.idl.TargetIdentity;

class PromptAdminClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SECRET = "super-secret-token";

    @Test
    void successfulSingleModeMatchesBatchReceipt(@TempDir Path dir) throws Exception {
        Path request = writeRequest(dir.resolve("nested/one.json"), "宽基", "lane-a");
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(Map.of("operation", "CreatePrompt", "request", "nested/one.json")));
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();

        Captured single = capture(() -> PromptAdminClient.run(new String[]{
                "--operation", "CreatePrompt", "--request", request.toString()}, factory(fake)));
        Captured batched = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(0, single.code());
        assertEquals("", single.stderr());
        assertEquals(0, batched.code());
        assertEquals("OK one" + System.lineSeparator(), batched.stdout());
        assertEquals("", batched.stderr());
        assertEquals(single.stdout(), Files.readString(receipts.resolve("one.json")));
        assertFalse(batched.stdout().contains("actualTarget"));
        assertEquals(List.of("宽基", "宽基"), fake.names);
        assertEquals(List.of("lane-a", "lane-a"), fake.routeTags);
        assertEquals(2, fake.opened);

        Captured again = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));
        assertEquals(1, again.code());
        assertEquals("RACING_PROMPT_ADMIN_ERROR=IllegalStateException" + System.lineSeparator(), again.stderr());
        assertEquals(single.stdout(), Files.readString(receipts.resolve("one.json")));
        assertEquals(2, fake.opened);
    }

    @Test
    void itemFailureDoesNotStopLaterItems(@TempDir Path dir) throws Exception {
        Path rejected = writeRequest(dir.resolve("rejected.json"), "reject", "lane-a");
        writeRequest(dir.resolve("accepted.json"), "ok", "lane-b");
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(
                Map.of("operation", "CreatePrompt", "request", "missing.json"),
                Map.of("operation", "CreatePrompt", "request", "rejected.json"),
                Map.of("operation", "CreatePrompt", "request", "accepted.json"),
                Map.of("operation", "CreatePrompt", "request", requestMap("inline", ""))));
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();

        Captured singleRejected = capture(() -> PromptAdminClient.run(new String[]{
                "--operation", "CreatePrompt", "--request", rejected.toString()}, factory(fake)));
        Captured batched = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(1, batched.code());
        assertEquals("", batched.stderr());
        assertEquals("FAILED missing NoSuchFileException" + System.lineSeparator()
                + "FAILED rejected PROMPT_DEFAULT_NOT_FOUND" + System.lineSeparator()
                + "OK accepted" + System.lineSeparator()
                + "OK 0004" + System.lineSeparator(), batched.stdout());
        assertFalse(Files.exists(receipts.resolve("missing.json")));
        assertEquals(singleRejected.stdout(), Files.readString(receipts.resolve("rejected.json")));
        assertTrue(singleRejected.stdout().contains("PROMPT_DEFAULT_NOT_FOUND"));
        assertEquals("", singleRejected.stderr());
        assertEquals(1, singleRejected.code());
        assertTrue(Files.exists(receipts.resolve("accepted.json")));
        assertTrue(Files.exists(receipts.resolve("0004.json")));
        assertEquals(List.of("reject", "ok", "inline"), fake.names.subList(1, 4));
        assertEquals(List.of("lane-a", "lane-b", ""), fake.routeTags.subList(1, 4));
        assertEquals(2, fake.opened);
    }

    @Test
    void promptFailureContinuesOverlayAndSummaryOnSameConnection(@TempDir Path dir) throws Exception {
        writeRequest(dir.resolve("rejected.json"), "reject", "lane-a");
        Path overlay = dir.resolve("overlay.json");
        JSON.writeValue(overlay.toFile(), overlayRequestMap("creation-explicit", "lane-explicit", "lane-c"));
        Path summary = dir.resolve("summary.json");
        JSON.writeValue(summary.toFile(), summarizeRequestMap());
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(
                Map.of("operation", "CreatePrompt", "request", "rejected.json", "key", "rejected"),
                Map.of("operation", "SetPromptLaneOverlay", "request", "overlay.json", "key", "overlay"),
                Map.of("operation", "SummarizeExperimentResult", "request", "summary.json", "key", "summary")));
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();
        Captured batched = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(1, batched.code());
        assertEquals("", batched.stderr());
        assertEquals("FAILED rejected PROMPT_DEFAULT_NOT_FOUND" + System.lineSeparator()
                + "OK overlay" + System.lineSeparator()
                + "OK summary" + System.lineSeparator(), batched.stdout());
        assertTrue(Files.exists(receipts.resolve("rejected.json")));
        assertTrue(Files.exists(receipts.resolve("overlay.json")));
        assertTrue(Files.exists(receipts.resolve("summary.json")));
        assertEquals(List.of("CreatePrompt", "SetPromptLaneOverlay", "SummarizeExperimentResult"),
                fake.operations);
        assertEquals(1, fake.opened);
        assertEquals(1, fake.overlays.size());
        assertEquals("creation-explicit", fake.overlays.get(0).getCreationId());
        assertEquals("lane-explicit", fake.overlays.get(0).getLaneName());
        assertEquals(List.of("lane-a", "lane-c", ""), fake.routeTags);
    }

    @Test
    void overlayKeepsExplicitCreationId(@TempDir Path dir) throws Exception {
        Path overlay = dir.resolve("overlay.json");
        JSON.writeValue(overlay.toFile(), overlayRequestMap("explicit-creation", "explicit-lane", "lane-c"));
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(
                Map.of("operation", "SetPromptLaneOverlay", "request", "overlay.json", "key", "overlay")));
        Fake fake = new Fake();
        Function<String, String> previous = PromptAdminClient.envReader;
        PromptAdminClient.envReader = name -> switch (name) {
            case "AF_LANE_CREATION_ID" -> "creation-from-env";
            case "AF_LANE_TRAFFIC_SCOPE_ID" -> "lane-from-env";
            case "AF_LANE_TAG" -> "tag-from-env";
            default -> null;
        };
        try {
            Captured batched = capture(() -> PromptAdminClient.run(new String[]{
                    "--batch", batch.toString(), "--out-dir", dir.resolve("receipts").toString()}, factory(fake)));
            assertEquals(0, batched.code());
            assertEquals("explicit-creation", fake.overlays.get(0).getCreationId());
            assertEquals("explicit-lane", fake.overlays.get(0).getLaneName());
        } finally {
            PromptAdminClient.envReader = previous;
        }
    }

    @Test
    void overlayRejectsMissingFieldsAndIgnoresLaneEnvVars(@TempDir Path dir) throws Exception {
        Path overlay = dir.resolve("overlay.json");
        JSON.writeValue(overlay.toFile(), overlayRequestMap("", "", "lane-c"));
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(
                Map.of("operation", "SetPromptLaneOverlay", "request", "overlay.json", "key", "overlay")));
        Fake fake = new Fake();
        Function<String, String> previous = PromptAdminClient.envReader;
        PromptAdminClient.envReader = name -> switch (name) {
            case "AF_LANE_CREATION_ID" -> "creation-from-env";
            case "AF_LANE_TRAFFIC_SCOPE_ID" -> "lane-from-env";
            case "AF_LANE_TAG" -> "tag-from-env";
            default -> null;
        };
        try {
            Captured batched = capture(() -> PromptAdminClient.run(new String[]{
                    "--batch", batch.toString(), "--out-dir", dir.resolve("receipts").toString()}, factory(fake)));
            assertEquals(1, batched.code());
            assertEquals("FAILED overlay IllegalArgumentException" + System.lineSeparator(), batched.stdout());
            assertTrue(fake.overlays.isEmpty());
            assertEquals(0, fake.opened);
        } finally {
            PromptAdminClient.envReader = previous;
        }
    }

    @Test
    void remoteStartupFailureIsRecordedOnce(@TempDir Path dir) throws Exception {
        writeRequest(dir.resolve("one.json"), "one", "lane-a");
        writeRequest(dir.resolve("two.json"), "two", "lane-a");
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(
                Map.of("operation", "CreatePrompt", "request", "one.json"),
                Map.of("operation", "CreatePrompt", "request", "two.json")));
        AtomicInteger opened = new AtomicInteger();
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", dir.resolve("receipts").toString()}, settings -> {
            opened.incrementAndGet();
            throw new IllegalStateException("registry down");
        }));

        assertEquals(1, captured.code());
        assertEquals("", captured.stderr());
        assertEquals(1, opened.get());
        assertEquals("FAILED one IllegalStateException" + System.lineSeparator()
                + "FAILED two IllegalStateException" + System.lineSeparator(), captured.stdout());
        assertFalse(Files.exists(dir.resolve("receipts/one.json")));
        assertFalse(Files.exists(dir.resolve("receipts/two.json")));
    }

    @Test
    void planShapeKeepsExtraFieldsAndUsesKey(@TempDir Path dir) throws Exception {
        Path request = writeRequest(dir.resolve("requests/prompt-0000.json"), "named", "lane-a");
        ObjectNode action = JSON.createObjectNode();
        action.put("operation", "CreatePrompt");
        action.put("requestType", "CreatePromptRequest");
        action.put("request", request.toString());
        action.put("requestRelative", "requests/prompt-0000.json");
        action.put("saveReplyAs", dir.resolve("should-not-write.json").toString());
        action.put("saveReplyRelative", "replies/prompt-0000.json");
        action.put("replyRule", "保留CLI原stdout/stderr/退出码");
        action.put("key", "prompt-0000");
        ObjectNode batchNode = JSON.createObjectNode();
        batchNode.put("stage", "prompts");
        batchNode.set("pendingActions", JSON.createArrayNode().add(action));
        Path batch = dir.resolve("plans/prompts-plan.json");
        Files.createDirectories(batch.getParent());
        JSON.writeValue(batch.toFile(), batchNode);
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();

        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(0, captured.code());
        assertEquals("OK prompt-0000" + System.lineSeparator(), captured.stdout());
        assertTrue(Files.exists(receipts.resolve("prompt-0000.json")));
        assertFalse(Files.exists(dir.resolve("should-not-write.json")));
        assertEquals(1, fake.opened);
    }

    @Test
    void credentialFieldInBatchIsRejectedAndNotWritten(@TempDir Path dir) throws Exception {
        Map<String, Object> smuggled = new LinkedHashMap<>();
        smuggled.put("operation", "CreatePrompt");
        smuggled.put("request", requestMap("hidden", "lane-a"));
        smuggled.put("token", SECRET);
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), List.of(smuggled, Map.of(
                "operation", "CreatePrompt", "request", requestMap("visible", "lane-b"))));
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();

        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(1, captured.code());
        assertEquals(List.of("visible"), fake.names);
        assertEquals(1, fake.opened);
        assertEquals("FAILED 0001 IllegalArgumentException" + System.lineSeparator()
                + "OK 0002" + System.lineSeparator(), captured.stdout());
        assertFalse(Files.exists(receipts.resolve("0001.json")));
        String written = captured.stdout() + captured.stderr() + Files.readString(receipts.resolve("0002.json"));
        assertFalse(written.contains(SECRET));
    }

    @Test
    void unknownCredentialArgumentIsRejected() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--operation", "CreatePrompt", "--request", "request.json", "--token", SECRET}, settings -> {
            opened.incrementAndGet();
            throw new AssertionError("invalid arguments should not open a session");
        }));

        assertEquals(1, captured.code());
        assertEquals("", captured.stdout());
        assertEquals("RACING_PROMPT_ADMIN_ERROR=IllegalArgumentException" + System.lineSeparator(), captured.stderr());
        assertFalse(captured.stderr().contains(SECRET));
        assertEquals(0, opened.get());
    }

    @Test
    void helpMentionsBatchMode() throws Exception {
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{"--help"}, settings -> {
            throw new AssertionError("help should not open a session");
        }));
        assertEquals(0, captured.code());
        assertEquals("", captured.stderr());
        assertTrue(captured.stdout().contains("--operation"));
        assertTrue(captured.stdout().contains("--batch"));
        assertTrue(captured.stdout().contains("--out-dir"));
        assertTrue(captured.stdout().contains("OK <key>"));
        assertTrue(captured.stdout().contains("CreateExperiment"));
        assertTrue(captured.stdout().contains("SaveExperimentDraft"));
        assertTrue(captured.stdout().contains("PublishExperiment"));
        assertTrue(captured.stdout().contains("StartExperiment"));
        assertTrue(captured.stdout().contains("PauseExperiment"));
        assertTrue(captured.stdout().contains("ResumeExperiment"));
        assertTrue(captured.stdout().contains("EndExperiment"));
        assertTrue(captured.stdout().contains("GetExperiment"));
        assertTrue(captured.stdout().contains("ListExperiments"));
        assertTrue(captured.stdout().contains("SetPromptLaneOverlay"));
        assertTrue(captured.stdout().contains("GetPromptLaneOverlay"));
        assertTrue(captured.stdout().contains("CloseLaneCreation"));
        assertTrue(captured.stdout().contains("QueryExperimentResult"));
        assertTrue(captured.stdout().contains("SummarizeExperimentResult"));
        assertTrue(captured.stdout().contains("SupplementExperimentResult"));
        assertTrue(captured.stdout().contains("CorrectExperimentResult"));
        assertTrue(captured.stdout().contains("DeleteExperimentResult"));
        assertTrue(captured.stdout().contains("ReadAssignmentHistory"));
        assertTrue(captured.stdout().contains("ReadPromptSetVersionHistory"));
        assertTrue(captured.stdout().contains("ReadPromptVersionHistory"));
        assertTrue(captured.stdout().contains("RecordExperimentUsage"));
        assertTrue(captured.stdout().contains("Evaluate"));
    }

    @Test
    void recordExperimentUsageIsRegistered(@TempDir Path dir) throws Exception {
        Path request = dir.resolve("usage.json");
        JSON.writeValue(request.toFile(), usageRequestMap());
        Fake fake = new Fake();
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--operation", "RecordExperimentUsage", "--request", request.toString()}, factory(fake)));
        assertEquals(0, captured.code(), captured.stderr() + captured.stdout());
        assertEquals("", captured.stderr());
        assertEquals(List.of("RecordExperimentUsage"), fake.operations);
        assertEquals(1, fake.opened);
    }

    @Test
    void evaluateIsRegistered(@TempDir Path dir) throws Exception {
        Path request = dir.resolve("evaluate.json");
        JSON.writeValue(request.toFile(), evaluateRequestMap());
        Fake fake = new Fake();
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--operation", "Evaluate", "--request", request.toString()}, factory(fake)));
        assertEquals(0, captured.code(), captured.stderr() + captured.stdout());
        assertEquals("", captured.stderr());
        assertEquals(List.of("Evaluate"), fake.operations);
        assertEquals(1, fake.opened);
    }

    @Test
    void experimentResultMutationOperationsAreRegistered(@TempDir Path dir) throws Exception {
        Path request = dir.resolve("result.json");
        JSON.writeValue(request.toFile(), Map.of(
                "environment", "beta",
                "scopeInstanceId", "scope-1",
                "usageId", "usage-1"));
        Fake fake = new Fake();
        for (String operation : List.of(
                "SupplementExperimentResult", "CorrectExperimentResult", "DeleteExperimentResult")) {
            Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                    "--operation", operation, "--request", request.toString()}, factory(fake)));
            assertEquals(0, captured.code(), captured.stderr() + captured.stdout());
            assertEquals("", captured.stderr());
        }
        assertEquals(
                List.of("SupplementExperimentResult", "CorrectExperimentResult", "DeleteExperimentResult"),
                fake.operations);
        assertEquals(3, fake.opened);
    }

    @Test
    void emptyBatchIsRejected(@TempDir Path dir) throws Exception {
        Path batch = dir.resolve("batch.json");
        Files.writeString(batch, "{\"pendingActions\":[]}");
        Path receipts = dir.resolve("receipts");
        AtomicInteger opened = new AtomicInteger();
        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, settings -> {
            opened.incrementAndGet();
            throw new AssertionError("empty batch should not open a session");
        }));
        assertEquals(1, captured.code());
        assertEquals("RACING_PROMPT_ADMIN_ERROR=IllegalArgumentException" + System.lineSeparator(), captured.stderr());
        assertFalse(Files.exists(receipts));
        assertEquals(0, opened.get());
    }

    @Test
    void sampleRequestsParse(@TempDir Path dir) throws Exception {
        String rootText = System.getenv("PROMPT_ADMIN_SAMPLES");
        assumeTrue(rootText != null && !rootText.isBlank());
        Path root = Path.of(rootText);
        List<Path> requests;
        try (Stream<Path> listing = Files.list(root.resolve("requests"))) {
            requests = listing.filter(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("prompt-") && name.endsWith(".json");
            }).sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
        }
        assertEquals(220, requests.size());
        ArrayNode actions = JSON.createArrayNode();
        for (Path request : requests) {
            ObjectNode action = JSON.createObjectNode();
            action.put("operation", "CreatePrompt");
            action.put("requestType", "CreatePromptRequest");
            action.put("request", request.toString());
            action.put("requestRelative", "requests/" + request.getFileName());
            action.put("saveReplyAs", dir.resolve("unused").resolve(request.getFileName()).toString());
            action.put("saveReplyRelative", "replies/" + request.getFileName());
            action.put("replyRule", "保留CLI原stdout/stderr/退出码");
            actions.add(action);
        }
        ObjectNode batchNode = JSON.createObjectNode();
        batchNode.put("stage", "prompts");
        batchNode.set("pendingActions", actions);
        Path batch = dir.resolve("batch.json");
        JSON.writeValue(batch.toFile(), batchNode);
        Path receipts = dir.resolve("receipts");
        Fake fake = new Fake();

        Captured captured = capture(() -> PromptAdminClient.run(new String[]{
                "--batch", batch.toString(), "--out-dir", receipts.toString()}, factory(fake)));

        assertEquals(0, captured.code(), captured.stdout());
        assertEquals("", captured.stderr());
        assertEquals(220, fake.names.size());
        assertEquals(1, fake.opened);
        assertEquals(220, captured.stdout().lines().filter(line -> line.startsWith("OK ")).count());
        assertTrue(Files.isRegularFile(receipts.resolve("prompt-0000.json")));
        assertTrue(Files.isRegularFile(receipts.resolve("prompt-0219.json")));
        assertFalse(captured.stdout().contains("actualTarget"));
        assertFalse(Files.exists(dir.resolve("unused")));
    }

    private static Path writeRequest(Path path, String name, String routeTag) throws Exception {
        Files.createDirectories(path.getParent());
        JSON.writeValue(path.toFile(), requestMap(name, routeTag));
        return path;
    }

    private static Map<String, Object> requestMap(String name, String routeTag) {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("environment", "beta");
        target.put("targetScopeInstanceId", "scope-1");
        target.put("targetRouteTag", routeTag);
        target.put("targetDeploymentId", "deploy-1");
        target.put("expectedTargetGenerationId", "gen-1");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("context", Map.of("target", target));
        request.put("name", name);
        return request;
    }

    private static Map<String, Object> overlayRequestMap(String creationId, String laneName, String routeTag) {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("environment", "beta");
        target.put("targetScopeInstanceId", "scope-1");
        target.put("targetRouteTag", routeTag);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("context", Map.of("target", target));
        request.put("environment", "beta");
        request.put("laneName", laneName);
        request.put("creationId", creationId);
        request.put("businessKey", "search");
        request.put("expectedRevision", 0);
        request.put("version", Map.of("promptSetId", "set-1", "version", 1));
        return request;
    }

    private static Map<String, Object> evaluateRequestMap() {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("environment", "beta");
        target.put("targetScopeInstanceId", "scope-1");
        target.put("targetRouteTag", "main-beta");
        target.put("targetDeploymentId", "deploy-1");
        target.put("expectedTargetGenerationId", "gen-1");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("context", Map.of("target", target));
        request.put("experimentId", "exp-1");
        request.put("ordinaryDefaultJson", "\"0\"");
        request.put("ordinaryDefaultSourceJson", "{}");
        return request;
    }

    private static Map<String, Object> usageRequestMap() {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("environment", "beta");
        target.put("targetScopeInstanceId", "scope-1");
        target.put("targetRouteTag", "main-beta");
        target.put("targetDeploymentId", "deploy-1");
        target.put("expectedTargetGenerationId", "gen-1");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("context", Map.of("target", target));
        request.put("experimentId", "exp-1");
        request.put("usageAttemptId", "attempt-1");
        request.put("assignmentId", "assign-1");
        request.put("adoptedValueJson", "\"c16\"");
        request.put("occurredAt", "2026-12-03T17:00:00Z");
        return request;
    }

    private static Map<String, Object> summarizeRequestMap() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("environment", "beta");
        request.put("scopeInstanceId", "scope-1");
        request.put("experimentId", "exp-1");
        return request;
    }

    private static PromptAdminClient.SessionFactory factory(Fake fake) {
        return settings -> {
            fake.opened++;
            return fake;
        };
    }

    private static Captured capture(Callable<Integer> call) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        try {
            int code = call.call();
            return new Captured(code, outBytes.toString(StandardCharsets.UTF_8), errBytes.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    private record Captured(int code, String stdout, String stderr) { }

    private static final class Fake implements PromptAdminClient.RemoteSession {
        private final List<String> names = new ArrayList<>();
        private final List<String> routeTags = new ArrayList<>();
        private final List<String> operations = new ArrayList<>();
        private final List<SetPromptLaneOverlayRequest> overlays = new ArrayList<>();
        private int opened;

        @Override
        public Message invoke(String operation, Class<? extends Message> type, Message request, TargetIdentity target) {
            operations.add(operation);
            routeTags.add(target.getTargetRouteTag());
            if (request instanceof CreatePromptRequest create) {
                names.add(create.getName());
                if (create.getName().equals("reject")) {
                    return PromptDetailsReply.newBuilder()
                            .setError(RacingError.newBuilder().setCode("PROMPT_DEFAULT_NOT_FOUND").setMessage("该业务尚未设置默认集合").build())
                            .setActualTarget(actualFrom(target))
                            .build();
                }
                return PromptDetailsReply.newBuilder()
                        .setPrompt(PromptDetails.getDefaultInstance())
                        .setActualTarget(actualFrom(target))
                        .build();
            }
            if (request instanceof EvaluateRequest) {
                return EvaluateReply.newBuilder()
                        .setValue(EvaluationValue.getDefaultInstance())
                        .build();
            }
            if (request instanceof RecordExperimentUsageRequest) {
                return RecordExperimentUsageReply.newBuilder()
                        .setReceipt(ExperimentUsageReceipt.getDefaultInstance())
                        .setActualTarget(actualFrom(target))
                        .build();
            }
            if (request instanceof SetPromptLaneOverlayRequest overlay) {
                overlays.add(overlay);
                return PromptLaneOverlayReply.newBuilder()
                        .setOverlay(PromptLaneOverlay.getDefaultInstance())
                        .setActualTarget(actualFrom(target))
                        .build();
            }
            if (request instanceof SummarizeExperimentResultRequest) {
                return SummarizeExperimentResultReply.newBuilder()
                        .setSummary(ExperimentResultSummary.getDefaultInstance())
                        .build();
            }
            if ("SupplementExperimentResult".equals(operation)) {
                return SupplementExperimentResultReply.newBuilder()
                        .setAccepted(ExperimentResultAccepted.getDefaultInstance())
                        .build();
            }
            if ("CorrectExperimentResult".equals(operation)) {
                return CorrectExperimentResultReply.newBuilder()
                        .setAccepted(ExperimentResultAccepted.getDefaultInstance())
                        .build();
            }
            if ("DeleteExperimentResult".equals(operation)) {
                return DeleteExperimentResultReply.newBuilder()
                        .setAccepted(ExperimentResultAccepted.getDefaultInstance())
                        .build();
            }
            return ExperimentRecordReply.newBuilder()
                    .setExperiment(ExperimentRecord.getDefaultInstance())
                    .setActualTarget(actualFrom(target))
                    .build();
        }

        @Override
        public void close() { }

        private static RuntimeIdentity actualFrom(TargetIdentity target) {
            return RuntimeIdentity.newBuilder()
                    .setEnvironment(target.getEnvironment())
                    .setScopeInstanceId(target.getTargetScopeInstanceId())
                    .setRouteTag(target.getTargetRouteTag())
                    .setDeploymentId(target.getTargetDeploymentId())
                    .setActualTargetGenerationId(target.getExpectedTargetGenerationId())
                    .build();
        }
    }
}
