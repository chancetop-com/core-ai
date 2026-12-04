package ai.core.server.speech;

import ai.core.api.server.speech.ListSpeechVoicesResponse;
import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.server.audio.AzureCustomVoiceClient.VoiceAudio;
import ai.core.server.gateway.GatewayCallAuditService;
import ai.core.server.gateway.MediaJobOwner;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import ai.core.utils.JsonUtil;
import core.framework.api.http.HTTPStatus;
import core.framework.inject.Inject;
import core.framework.util.StopWatch;
import core.framework.web.MultipartFile;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code /api/speech/voices} management surface. Creating and deleting cloned voices (and reading the
 * consent statement) requires {@code speech.voice.manage}; listing and showing the caller's own
 * profiles only needs {@code chat.use}. Responses never carry provider identifiers.
 *
 * @author stephen
 */
public class SpeechVoiceController {
    private static final String CONSENT_FIELD = "consent";
    private static final String SAMPLE_FIELD = "sample";
    private static final String SAMPLE_PREFIX = "sample_";

    @Inject
    SpeechVoiceService voiceService;
    @Inject
    GatewayCallAuditService gatewayCallAudit;
    @Inject
    WebContext webContext;

    @PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)
    public Response consentText(Request request) {
        var query = request.queryParams();
        return Response.bean(voiceService.consentText(query.get("locale"), query.get("talentName"), query.get("companyName")));
    }

    @PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)
    public Response create(Request request) {
        var userId = AuthContext.userId(webContext);
        var fields = request.formParams();
        var consent = audio(request.files().get(CONSENT_FIELD), CONSENT_FIELD);
        var samples = samples(request.files());
        if (consent == null) throw new BadRequestException("consent audio is required (multipart field 'consent')", "INVALID_VOICE_AUDIO");
        long total = consent.data().length;
        for (var sample : samples) total += sample.data().length;
        if (total > SpeechVoiceService.MAX_TOTAL_UPLOAD_BYTES) {
            throw new BadRequestException("audio is too large: " + total + " bytes (max " + SpeechVoiceService.MAX_TOTAL_UPLOAD_BYTES
                    + "); downsample with ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav", "AUDIO_TOO_LARGE");
        }
        var command = new SpeechVoiceService.CreateCommand(fields.get("displayName"), fields.get("voiceTalentName"),
                fields.get("companyName"), fields.get("locale"), fields.get("baseModel"), fields.get("description"), consent, samples);
        var auditId = gatewayCallAudit.begin(HubCallAuditService.KIND_MEDIA, "create_voice_profile", "audio",
                SpeechVoiceService.PROVIDER, createArguments(command, total), owner(request, userId));
        var watch = new StopWatch();
        try {
            var row = voiceService.create(userId, command);
            gatewayCallAudit.finish(auditId, watch, GatewayCallAuditService.Result.completed(null, row.id, null, null));
            return Response.bean(SpeechVoiceViews.view(row)).status(HTTPStatus.ACCEPTED);
        } catch (RuntimeException e) {
            gatewayCallAudit.finish(auditId, watch,
                    GatewayCallAuditService.Result.failure(gatewayCallAudit.failureStatus(e), e.getMessage()));
            throw e;
        }
    }

    @PermissionsRequired(PermissionCodes.CHAT_USE)
    public Response list(Request request) {
        var query = request.queryParams();
        var all = "true".equalsIgnoreCase(query.get("all"));
        var rows = voiceService.list(AuthContext.userId(webContext), status(query.get("status")), all);
        var response = new ListSpeechVoicesResponse();
        response.voices = rows.stream().map(SpeechVoiceViews::view).toList();
        response.defaultBaseModel = SpeechVoiceService.DEFAULT_BASE_MODEL;
        response.supportedBaseModels = SpeechVoiceService.SUPPORTED_BASE_MODELS;
        response.azureConfigured = voiceService.azureConfigured();
        response.voiceCloningSupportedRegion = voiceService.regionSupported();
        return Response.bean(response);
    }

    @PermissionsRequired(PermissionCodes.CHAT_USE)
    public Response get(Request request) {
        var row = voiceService.get(AuthContext.userId(webContext), request.pathParam("id"));
        return Response.bean(SpeechVoiceViews.view(row));
    }

    @PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)
    public Response delete(Request request) {
        var userId = AuthContext.userId(webContext);
        var id = request.pathParam("id");
        var args = new LinkedHashMap<String, Object>();
        args.put("voiceProfileId", id);
        var auditId = gatewayCallAudit.begin(HubCallAuditService.KIND_MEDIA, "delete_voice_profile", "audio",
                SpeechVoiceService.PROVIDER, JsonUtil.toJson(args), owner(request, userId));
        var watch = new StopWatch();
        try {
            var row = voiceService.delete(userId, id);
            gatewayCallAudit.finish(auditId, watch, GatewayCallAuditService.Result.completed(null, id, null, null));
            var status = row.status == SpeechVoiceStatus.DELETED ? HTTPStatus.OK : HTTPStatus.ACCEPTED;
            return Response.bean(SpeechVoiceViews.deleteView(row)).status(status);
        } catch (RuntimeException e) {
            gatewayCallAudit.finish(auditId, watch,
                    GatewayCallAuditService.Result.failure(gatewayCallAudit.failureStatus(e), e.getMessage()));
            throw e;
        }
    }

    private List<VoiceAudio> samples(Map<String, MultipartFile> files) {
        var ordered = new TreeMap<String, MultipartFile>();
        for (var entry : files.entrySet()) {
            var key = entry.getKey();
            if (SAMPLE_FIELD.equals(key) || key.startsWith(SAMPLE_PREFIX)) ordered.put(key, entry.getValue());
        }
        var samples = new ArrayList<VoiceAudio>();
        for (var entry : ordered.entrySet()) samples.add(audio(entry.getValue(), entry.getKey()));
        return samples;
    }

    private VoiceAudio audio(MultipartFile file, String field) {
        if (file == null) return null;
        var name = file.fileName == null ? "" : file.fileName;
        var extension = extension(name);
        if (!"wav".equals(extension) && !"mp3".equals(extension)) {
            throw new BadRequestException("field '" + field + "' must be a wav or mp3 file, got '" + name + "'", "INVALID_VOICE_AUDIO");
        }
        byte[] data;
        try {
            data = Files.readAllBytes(file.path);
        } catch (IOException e) {
            throw new BadRequestException("failed to read uploaded audio: " + e.getMessage(), "BAD_REQUEST", e);
        }
        if (data.length == 0) throw new BadRequestException("field '" + field + "' is empty", "INVALID_VOICE_AUDIO");
        return new VoiceAudio(name, "wav".equals(extension) ? "audio/wav" : "audio/mpeg", data);
    }

    private String extension(String name) {
        var dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private SpeechVoiceStatus status(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return SpeechVoiceViews.status(SpeechVoiceStatusView.valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("unknown status: " + value, "BAD_REQUEST", e);
        }
    }

    private MediaJobOwner owner(Request request, String userId) {
        return new MediaJobOwner(userId, request.header("x-session-id").orElse(null), null);
    }

    private String createArguments(SpeechVoiceService.CreateCommand command, long totalBytes) {
        var args = new LinkedHashMap<String, Object>();
        args.put("displayName", command.displayName());
        args.put("baseModel", command.baseModel() == null || command.baseModel().isBlank()
                ? SpeechVoiceService.DEFAULT_BASE_MODEL : command.baseModel());
        args.put("locale", command.locale() == null || command.locale().isBlank() ? SpeechVoiceService.DEFAULT_LOCALE : command.locale());
        args.put("sampleCount", command.samples().size());
        args.put("totalBytes", totalBytes);
        return JsonUtil.toJson(args);
    }
}