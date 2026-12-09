package ai.core.decision;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class DecisionInputParserTest {
    @Test
    void parsesAllFiveBlockTypesAndNormalizesWireShape() {
        var json = """
                [
                  {"type":"text","text":"Warranty claim #123","name":"ignored-name"},
                  {"type":"image","uri":"https://cdn.example.com/photo.jpg","mime_type":"IMAGE/JPEG; charset=utf-8","resolution":"high","name":"img1"},
                  {"type":"audio","uri":"https://cdn.example.com/call.mp3","mime_type":"audio/mp3",
                   "processing":{"type":"static","start_offset":"1.5s","end_offset":"20s"}},
                  {"type":"video","uri":"https://cdn.example.com/unbox.mov","mime_type":"video/quicktime","resolution":"high",
                   "processing":{"type":"static","start_offset":"5s","end_offset":"45s","fps":1,"content_layers":["frames","audio"]}},
                  {"type":"document","uri":"https://cdn.example.com/invoice.pdf","mime_type":"application/pdf",
                   "processing":{"page_options":["page_image"],"content_layers":["page_text"]}}
                ]""";

        var blocks = DecisionInputParser.parseJson(json);

        assertEquals(5, blocks.size());
        assertEquals("Warranty claim #123", assertInstanceOf(DecisionInputBlock.Text.class, blocks.get(0)).text());
        var image = assertInstanceOf(DecisionInputBlock.Image.class, blocks.get(1));
        assertEquals("image/jpeg", image.mimeType());
        assertEquals("high", image.resolution());
        var audio = assertInstanceOf(DecisionInputBlock.Audio.class, blocks.get(2));
        assertEquals("1.5s", audio.processing().startOffset());
        assertEquals("20s", audio.processing().endOffset());
        var video = assertInstanceOf(DecisionInputBlock.Video.class, blocks.get(3));
        assertEquals("video/quicktime", video.mimeType());
        assertEquals("high", video.resolution());
        assertEquals(List.of("frames", "audio"), video.processing().contentLayers());
        var document = assertInstanceOf(DecisionInputBlock.Document.class, blocks.get(4));
        assertEquals("application/pdf", document.mimeType());
        assertEquals(List.of("page_image"), document.processing().pageOptions());
        assertEquals(List.of("page_text"), document.processing().contentLayers());

        var wire = DecisionInputParser.toWireMaps(blocks);
        for (var item : wire) {
            assertFalse(item.containsKey("name"), "P0 must not emit optional name field on wire");
        }
        assertEquals("video/quicktime", wire.get(3).get("mime_type"));
        assertEquals("high", wire.get(3).get("resolution"));
    }

    @Test
    void enforcesResolutionSupportPerBlockType() {
        for (var resolution : List.of("low", "medium", "high", "ultra_high")) {
            var image = assertInstanceOf(DecisionInputBlock.Image.class, DecisionInputParser.parseObject(Map.of(
                    "type", "image", "uri", "https://cdn.example.com/photo.jpg",
                    "mime_type", "image/jpeg", "resolution", resolution)).getFirst());
            assertEquals(resolution, image.resolution());
        }
        var upperCaseImage = assertInstanceOf(DecisionInputBlock.Image.class, DecisionInputParser.parseObject(Map.of(
                "type", "image", "uri", "https://cdn.example.com/photo.jpg",
                "mime_type", "image/jpeg", "resolution", "ULTRA_HIGH")).getFirst());
        assertEquals("ultra_high", upperCaseImage.resolution());

        for (var resolution : List.of("low", "medium", "high")) {
            var video = assertInstanceOf(DecisionInputBlock.Video.class, DecisionInputParser.parseObject(Map.of(
                    "type", "video", "uri", "https://cdn.example.com/clip.mp4",
                    "mime_type", "video/mp4", "resolution", resolution)).getFirst());
            assertEquals(resolution, video.resolution());
        }

        var rejected = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/clip.mp4",
                "mime_type", "video/mp4", "resolution", "ultra_high")));
        assertEquals("INVALID_PROCESSING_OPTION", rejected.code());
        assertTrue(rejected.getMessage().contains("ultra_high"), rejected.getMessage());
        assertTrue(rejected.getMessage().contains("for video block"), rejected.getMessage());
        assertTrue(rejected.getMessage().contains("low, medium, high"), rejected.getMessage());
    }

    @Test
    void normalizesStringAndSingleObjectInputToBlocks() {
        var fromString = DecisionInputParser.parseObject("plain text input");
        assertEquals(1, fromString.size());
        assertEquals("plain text input", assertInstanceOf(DecisionInputBlock.Text.class, fromString.getFirst()).text());

        var fromObject = DecisionInputParser.parseObject(Map.of(
                "type", "video",
                "uri", "https://cdn.example.com/clip.mov",
                "mime_type", "video/mov"
        ));
        assertEquals(1, fromObject.size());
        assertEquals("video/mov", assertInstanceOf(DecisionInputBlock.Video.class, fromObject.getFirst()).mimeType());
    }

    @Test
    void enforcesStateAndInputMutualExclusionOnDecisionRequest() {
        var question = List.of(DecisionQuestion.noul("q", "?", null));
        var blocks = List.<DecisionInputBlock>of(new DecisionInputBlock.Text("hello"));

        assertThrows(IllegalArgumentException.class, () -> new DecisionRequest(null, null, null, question));
        assertThrows(IllegalArgumentException.class, () -> new DecisionRequest(null, "state", blocks, question));

        var request = DecisionRequest.ofInputs("gemini-decision-1", blocks, question);
        assertTrue(request.hasInputs());
        assertFalse(request.hasMediaBlocks());
        assertNull(request.state());
    }

    @Test
    void rejectsInvalidBlockStructureAndMimeMismatches() {
        var bothUriAndData = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "image", "uri", "https://cdn.example.com/a.png", "data", "abc", "mime_type", "image/png")));
        assertEquals("INVALID_MEDIA_BLOCK", bothUriAndData.code());

        var neitherUriNorData = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "image", "mime_type", "image/png")));
        assertEquals("INVALID_MEDIA_BLOCK", neitherUriNorData.code());

        var wrongMime = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "image", "uri", "https://cdn.example.com/a.mp4", "mime_type", "video/mp4")));
        assertEquals("UNSUPPORTED_MIME_TYPE", wrongMime.code());

        var octetStream = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/a.bin", "mime_type", "application/octet-stream")));
        assertEquals("UNSUPPORTED_MIME_TYPE", octetStream.code());

        var unknownType = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "spreadsheet", "uri", "https://cdn.example.com/a.xlsx")));
        assertEquals("UNSUPPORTED_CONTENT_TYPE", unknownType.code());
    }

    @Test
    void validatesProcessingOffsetAndFpsBounds() {
        assertEquals(0.5, new DecisionInputBlock.MediaProcessing("static", "0s", "600s", 0.5, null).fps());
        assertEquals(24.0, new DecisionInputBlock.MediaProcessing(null, "10s", "20s", 24.0, null).fps());

        var zeroFps = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/a.mp4", "mime_type", "video/mp4",
                "processing", Map.of("type", "static", "fps", 0))));
        assertEquals("INVALID_PROCESSING_OPTION", zeroFps.code());

        var highFps = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/a.mp4", "mime_type", "video/mp4",
                "processing", Map.of("type", "static", "fps", 24.1))));
        assertEquals("INVALID_PROCESSING_OPTION", highFps.code());

        var reversedOffsets = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/a.mp4", "mime_type", "video/mp4",
                "processing", Map.of("start_offset", "30s", "end_offset", "20s"))));
        assertEquals("INVALID_PROCESSING_OPTION", reversedOffsets.code());

        var overMaxDuration = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "video", "uri", "https://cdn.example.com/a.mp4", "mime_type", "video/mp4",
                "processing", Map.of("start_offset", "10s", "end_offset", "611s"))));
        assertEquals("INVALID_PROCESSING_OPTION", overMaxDuration.code());

        var badOffsetFormat = assertThrows(DecisionInputParser.InvalidInputException.class, () -> DecisionInputParser.parseObject(Map.of(
                "type", "audio", "uri", "https://cdn.example.com/a.wav", "mime_type", "audio/wav",
                "processing", Map.of("start_offset", "10ms"))));
        assertEquals("INVALID_PROCESSING_OPTION", badOffsetFormat.code());
    }

    @Test
    void validatesUriSchemesAndBlocksGsYoutubeAndCredentials() {
        assertEquals("cdn.example.com", DecisionInputParser.validateUriSchemeAndSource("https://cdn.example.com/a.mp4").getHost());

        assertEquals("UNSUPPORTED_MEDIA_URI", assertThrows(DecisionInputParser.InvalidInputException.class,
                () -> DecisionInputParser.validateUriSchemeAndSource("gs://bucket/video.mp4")).code());
        assertEquals("UNSUPPORTED_MEDIA_URI", assertThrows(DecisionInputParser.InvalidInputException.class,
                () -> DecisionInputParser.validateUriSchemeAndSource("https://www.youtube.com/watch?v=123")).code());
        assertEquals("UNSUPPORTED_MEDIA_URI", assertThrows(DecisionInputParser.InvalidInputException.class,
                () -> DecisionInputParser.validateUriSchemeAndSource("https://youtu.be/abc")).code());
        assertEquals("INVALID_MEDIA_URI", assertThrows(DecisionInputParser.InvalidInputException.class,
                () -> DecisionInputParser.validateUriSchemeAndSource("http://cdn.example.com/a.mp4")).code());
        assertEquals("FORBIDDEN_MEDIA_URI", assertThrows(DecisionInputParser.InvalidInputException.class,
                () -> DecisionInputParser.validateUriSchemeAndSource("https://user:pass@cdn.example.com/a.mp4")).code());
    }

    @Test
    void sanitizesUrisForAuditTraceAndErrors() {
        var uri = "https://cdn.example.com/secret-case-99/clip.mp4?sig=secret_token&X-Amz-Signature=abc123#frag";
        var traceRedacted = DecisionInputParser.redactUriForTrace(uri);
        assertEquals("https://cdn.example.com/secret-case-99/clip.mp4?<redacted>", traceRedacted);

        var auditHashed = DecisionInputParser.summarizeMediaUriForAudit(uri, false);
        assertTrue(auditHashed.startsWith("https://cdn.example.com/#"), auditHashed);
        assertTrue(auditHashed.endsWith(".mp4"), auditHashed);
        assertFalse(auditHashed.contains("secret-case-99"));
        assertFalse(auditHashed.contains("secret_token"));

        var auditFull = DecisionInputParser.summarizeMediaUriForAudit(uri, true);
        assertEquals("https://cdn.example.com/secret-case-99/clip.mp4", auditFull);

        var errorMsg = DecisionInputParser.sanitizeErrorMessage("Failed fetching " + uri);
        assertFalse(errorMsg.contains("secret_token"));
        assertFalse(errorMsg.contains("abc123"));
        assertTrue(errorMsg.contains("sig=<redacted>"));
        assertTrue(errorMsg.contains("X-Amz-Signature=<redacted>"));
    }
}
