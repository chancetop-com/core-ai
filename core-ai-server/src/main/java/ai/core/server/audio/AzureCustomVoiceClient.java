package ai.core.server.audio;

import ai.core.server.settings.SystemSettingsService;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.http.HTTPResponse;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Azure Custom Voice (Personal Voice) management over plain REST. It always talks to the resource-level
 * host configured as {@code azureSpeechEndpoint}: the regional hosts are different services, so a missing
 * endpoint fails fast instead of guessing one. Uploads are assembled in memory like the ASR multipart
 * (bounded by the 9 MB request limit); two permits cap how many uploads run at once.
 *
 * @author stephen
 */
public class AzureCustomVoiceClient {
    public static final String API_VERSION = "2026-01-01";
    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,62}[A-Za-z0-9]");
    private static final int MAX_DETAIL = 300;
    private static final int CREATE_PERMITS = 2;
    private static final Duration PERMIT_WAIT = Duration.ofSeconds(30);

    static byte[] multipart(String boundary, Map<String, String> fields, List<FilePart> files) {
        var out = new ByteArrayOutputStream();
        for (var field : fields.entrySet()) {
            if (field.getValue() == null || field.getValue().isBlank()) continue;
            write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + header(field.getKey()) + "\"\r\n\r\n");
            write(out, field.getValue() + "\r\n");
        }
        for (var file : files) {
            var audio = file.audio();
            write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + header(file.field()) + "\"; filename=\""
                    + header(audio.fileName()) + "\"\r\nContent-Type: "
                    + (audio.contentType() == null ? "application/octet-stream" : header(audio.contentType())) + "\r\n\r\n");
            out.writeBytes(audio.data());
            write(out, "\r\n");
        }
        write(out, "--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String header(String value) {
        return value.replace("\"", "").replace("\r", "").replace("\n", "");
    }

    private static String boundary() {
        return "----voice" + Long.toHexString(System.nanoTime()) + Long.toHexString(System.currentTimeMillis());
    }

    private static boolean isSuccess(HTTPResponse response) {
        return response.statusCode >= 200 && response.statusCode < 300;
    }

    @SuppressWarnings("unchecked")
    private static Operation parse(HTTPResponse response) {
        Map<String, Object> root;
        try {
            root = JsonUtil.toMap(new String(response.body, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return new Operation(OperationStatus.RUNNING, null, null, null);
        }
        if (root == null) return new Operation(OperationStatus.RUNNING, null, null, null);
        var status = status(root.get("status"));
        var speakerProfileId = root.get("speakerProfileId") instanceof String value && !value.isBlank() ? value : null;
        String code = null;
        String message = null;
        var failure = failure(root);
        if (failure != null) {
            code = failure.get("code") instanceof String value ? value : null;
            message = failure.get("message") instanceof String value ? value : null;
        }
        return new Operation(status, speakerProfileId, code, message);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> failure(Map<String, Object> root) {
        if (root.get("error") instanceof Map<?, ?> error) return (Map<String, Object>) error;
        if (root.get("properties") instanceof Map<?, ?> properties && properties.get("error") instanceof Map<?, ?> error) {
            return (Map<String, Object>) error;
        }
        return null;
    }

    private static OperationStatus status(Object value) {
        if (!(value instanceof String text)) return OperationStatus.RUNNING;
        return switch (text.toLowerCase(Locale.ROOT)) {
            case "notstarted" -> OperationStatus.NOT_STARTED;
            case "succeeded" -> OperationStatus.SUCCEEDED;
            case "failed" -> OperationStatus.FAILED;
            default -> OperationStatus.RUNNING;
        };
    }

    private final HTTPClient httpClient = HTTPClient.builder()
            .connectTimeout(Duration.ofSeconds(10))
            .timeout(Duration.ofSeconds(90))
            .build();
    private final Semaphore createPermits = new Semaphore(CREATE_PERMITS);
    private final Set<String> knownProjects = ConcurrentHashMap.newKeySet();

    @Inject
    SystemSettingsService settingsService;

    public void ensureProject(String projectId, String description) {
        var base = base();
        var cacheKey = base + "|" + projectId;
        if (knownProjects.contains(cacheKey)) return;
        var request = request(HTTPMethod.PUT, base, "projects", projectId);
        var body = new LinkedHashMap<String, Object>();
        body.put("kind", "PersonalVoice");
        if (description != null && !description.isBlank()) body.put("description", description);
        request.body(JsonUtil.toJson(body).getBytes(StandardCharsets.UTF_8), ContentType.APPLICATION_JSON);
        var response = execute(request);
        if (!isSuccess(response) && response.statusCode != 409) throw error(response, false);
        knownProjects.add(cacheKey);
    }

    public Operation createConsent(ConsentRequest consent) {
        var base = base();
        var request = request(HTTPMethod.POST, base, "consents", consent.consentId());
        var fields = new LinkedHashMap<String, String>();
        fields.put("projectId", consent.projectId());
        fields.put("voiceTalentName", consent.voiceTalentName());
        fields.put("companyName", consent.companyName());
        fields.put("locale", consent.locale());
        fields.put("description", consent.description());
        var boundary = boundary();
        request.body(multipart(boundary, fields, List.of(new FilePart("audiodata", consent.audio()))),
                ContentType.parse("multipart/form-data; boundary=" + boundary));
        var response = executeWithPermit(request);
        if (response.statusCode == 409) return getConsent(consent.consentId());
        if (!isSuccess(response)) throw error(response, true);
        return parse(response);
    }

    public Operation getConsent(String consentId) {
        var response = execute(request(HTTPMethod.GET, base(), "consents", consentId));
        if (!isSuccess(response)) throw error(response, false);
        return parse(response);
    }

    public Operation createPersonalVoice(PersonalVoiceRequest voice) {
        var base = base();
        var request = request(HTTPMethod.POST, base, "personalvoices", voice.personalVoiceId());
        var fields = new LinkedHashMap<String, String>();
        fields.put("projectId", voice.projectId());
        fields.put("consentId", voice.consentId());
        var files = new ArrayList<FilePart>();
        for (var sample : voice.samples()) files.add(new FilePart("audiodata", sample));
        var boundary = boundary();
        request.body(multipart(boundary, fields, files), ContentType.parse("multipart/form-data; boundary=" + boundary));
        var response = executeWithPermit(request);
        if (response.statusCode == 409) return getPersonalVoice(voice.personalVoiceId());
        if (!isSuccess(response)) throw error(response, true);
        return parse(response);
    }

    public Operation getPersonalVoice(String personalVoiceId) {
        var response = execute(request(HTTPMethod.GET, base(), "personalvoices", personalVoiceId));
        if (!isSuccess(response)) throw error(response, false);
        return parse(response);
    }

    /** A missing voice counts as deleted; a conflict means Azure is still processing it. */
    public void deletePersonalVoice(String personalVoiceId) {
        delete("personalvoices", personalVoiceId);
    }

    /** A missing consent counts as deleted; call this only after the personal voice is gone. */
    public void deleteConsent(String consentId) {
        delete("consents", consentId);
    }

    private void delete(String collection, String id) {
        var response = execute(request(HTTPMethod.DELETE, base(), collection, id));
        if (isSuccess(response) || response.statusCode == 404) return;
        throw error(response, false);
    }

    private HTTPRequest request(HTTPMethod method, String base, String collection, String id) {
        if (id == null || !RESOURCE_ID.matcher(id).matches()) {
            throw new BadRequestException("invalid Azure resource id: " + id, "BAD_REQUEST");
        }
        var request = new HTTPRequest(method, base + "/customvoice/" + collection + "/" + id + "?api-version=" + API_VERSION);
        request.headers.put("Ocp-Apim-Subscription-Key", key());
        return request;
    }

    private HTTPResponse execute(HTTPRequest request) {
        try {
            return httpClient.execute(request);
        } catch (HTTPClientException e) {
            throw VoiceCloningErrors.upstream("Azure Speech upstream error (" + e.getMessage() + "), please retry later", e);
        }
    }

    private HTTPResponse executeWithPermit(HTTPRequest request) {
        boolean acquired;
        try {
            acquired = createPermits.tryAcquire(PERMIT_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw VoiceCloningErrors.busy("interrupted while waiting for a voice upload slot", e);
        }
        if (!acquired) throw VoiceCloningErrors.busy("too many voice uploads are running; retry shortly");
        try {
            return execute(request);
        } finally {
            createPermits.release();
        }
    }

    private RuntimeException error(HTTPResponse response, boolean audioUpload) {
        var status = response.statusCode;
        var detail = detail(response);
        if (status == 401) return VoiceCloningErrors.authFailed();
        if (status == 403) {
            return new ForbiddenException("Azure Speech resource is not approved for Personal Voice (Limited Access required,"
                    + " F0 tier unsupported)", "AZURE_VOICE_CLONING_NOT_APPROVED");
        }
        if (status == 404) return new NotFoundException("Azure resource not found" + detail, "AZURE_RESOURCE_NOT_FOUND");
        if (status == 409) return new ConflictException("Azure resource is still being processed" + detail, "AZURE_RESOURCE_CONFLICT");
        if (status == 429) {
            var retryAfter = response.headers.get("Retry-After");
            return VoiceCloningErrors.rateLimited("AZURE_SPEECH_RATE_LIMITED", "Azure Speech rate limit exceeded; retry after "
                    + (retryAfter == null ? "a few" : retryAfter) + "s");
        }
        if (status >= 500) return VoiceCloningErrors.upstream("Azure Speech upstream error (HTTP " + status + "), please retry later");
        if (audioUpload) {
            return new BadRequestException("Azure rejected the voice audio (HTTP " + status + "); it needs 5-90 seconds of clean "
                    + "speech in wav or mp3" + detail, "INVALID_VOICE_AUDIO");
        }
        return new BadRequestException("Azure Speech rejected the request (HTTP " + status + ")" + detail, "AZURE_SPEECH_BAD_REQUEST");
    }

    private String detail(HTTPResponse response) {
        if (response.body == null || response.body.length == 0) return "";
        var text = new String(response.body, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) return "";
        return ": " + (text.length() > MAX_DETAIL ? text.substring(0, MAX_DETAIL) + "..." : text);
    }

    private String base() {
        var endpoint = settingsService.azureSpeechEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            throw new BadRequestException("set the Azure Speech endpoint (https://<resource>.cognitiveservices.azure.com) before using"
                    + " voice cloning", "VOICE_CLONING_ENDPOINT_REQUIRED");
        }
        var trimmed = endpoint.trim();
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        var lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            throw new BadRequestException("the Azure Speech endpoint must be an http(s) URL", "VOICE_CLONING_ENDPOINT_REQUIRED");
        }
        return trimmed;
    }

    private String key() {
        var key = settingsService.azureSpeechKey();
        if (key == null || key.isBlank()) throw new BadRequestException("Azure Speech is not configured on this server", "SPEECH_NOT_CONFIGURED");
        return key;
    }

    public enum OperationStatus {
        NOT_STARTED,
        RUNNING,
        SUCCEEDED,
        FAILED
    }

    public record VoiceAudio(String fileName, String contentType, byte[] data) {
    }

    public record ConsentRequest(String projectId, String consentId, String voiceTalentName, String companyName, String locale,
                                 String description, VoiceAudio audio) {
    }

    public record PersonalVoiceRequest(String projectId, String consentId, String personalVoiceId, List<VoiceAudio> samples) {
    }

    /** Status of a consent or personal voice; the failure fields are set only when {@code FAILED}. */
    public record Operation(OperationStatus status, String speakerProfileId, String errorCode, String errorMessage) {
    }

    record FilePart(String field, VoiceAudio audio) {
    }
}