package ai.core.server.messaging;

import ai.core.agent.AttachedContent;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.sandbox.PendingFile;
import ai.core.server.sandbox.SandboxService;
import ai.core.utils.ImageDownscaler;
import core.framework.web.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The attachment side of an inbound chat message: the multimodal entries the web layer put into the command
 * payload become model attachments, a sandbox copy the agent can work on locally, and the hints that tell it
 * where both are. The A2A delivery reuses it so a hub run sees the same message a chat composer would produce.
 *
 * @author stephen
 */
public class ChatMessageAttachments {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatMessageAttachments.class);
    static final long MAX_IMAGE_BYTES = 50L * 1024 * 1024;
    private static final String SANDBOX_HINT = "\n\n[Attachments are also staged in the sandbox at ";
    private static final String SANDBOX_HINT_USE = " — use a path to work on that file locally";
    private static final String SANDBOX_HINT_END = " an extra reference changes the result and prompt wording does not cancel it]";

    private static final Pattern STAGED_FILE = Pattern.compile("(?:Image \\d+|Video|File) -> /\\S.*?(?=, (?:Image \\d+|Video|File) -> |$)");
    private static final Pattern UPLOAD_ADDRESS = Pattern.compile("://\\S+/ai/(?:uploads|conv)/");

    /** What people are shown of a message: without the note that {@link #appendSandboxPaths} wrote for the agent. */
    public static String shownText(ChatMessage message) {
        if (message.content == null || !"user".equals(message.role)) return message.content;
        var start = message.content.lastIndexOf(SANDBOX_HINT);
        if (start < 0 && message.content.startsWith(SANDBOX_HINT.strip())) start = 0;
        var end = start < 0 ? -1 : message.content.indexOf(SANDBOX_HINT_END, start);
        if (end < 0) return message.content;
        var text = (message.content.substring(0, start) + message.content.substring(end + SANDBOX_HINT_END.length())).strip();
        // a chat message names its uploads by their address; one from a channel or another agent only in the note
        if (UPLOAD_ADDRESS.matcher(text).find()) return text;
        var files = message.content.substring(start, end).split(SANDBOX_HINT_USE, 2)[0];
        var names = STAGED_FILE.matcher(files).results()
                .map(file -> file.group().substring(file.group().lastIndexOf('/') + 1)).collect(Collectors.joining(", "));
        return names.isEmpty() ? text : (text + "\n\n[Attached: " + names + "]").strip();
    }

    private static String extension(String mediaType) {
        if (mediaType == null) return "png";
        var slash = mediaType.indexOf('/');
        return slash < 0 ? mediaType : mediaType.substring(slash + 1);
    }

    private final SandboxService sandboxService;
    private final ObjectStorageServiceResolver objectStorageResolver;
    private final SessionAttachmentRefRepository attachmentRepository;

    public ChatMessageAttachments(SandboxService sandboxService, ObjectStorageServiceResolver objectStorageResolver,
                                  SessionAttachmentRefRepository attachmentRepository) {
        this.sandboxService = sandboxService;
        this.objectStorageResolver = objectStorageResolver;
        this.attachmentRepository = attachmentRepository;
    }

    public List<AttachedContent> contents(Map<String, Object> payload, String sessionId, String userId) {
        var attachments = attachments(payload);
        if (attachments.isEmpty()) return null;
        var storageService = objectStorageResolver.resolve();
        if (storageService == null) throw new IllegalStateException("object storage is not configured");
        var contents = new ArrayList<AttachedContent>(attachments.size());
        for (var attachment : attachments) {
            var type = (String) attachment.get("type");
            if ("VIDEO".equals(type)) {
                contents.add(videoContent(attachment, sessionId, userId, storageService));
            } else if (type == null || "IMAGE".equals(type)) {
                // a missing type is a legacy payload: images were the only non-video kind the web layer sent
                contents.add(imageContent(attachment, sessionId, userId, storageService));
            }
        }
        return contents;
    }

    /**
     * Copies the message's attachments into the sandbox so the agent can process the uploaded bytes itself —
     * convert a container a model refuses, crop, extract a frame, read a PDF — and hand the result back to a
     * media tool. Best effort: the attachment always also arrives as a URL.
     *
     * @return one "label -> sandbox path" line per staged attachment, labelled the way the message labels it
     *         (Image 1, Image 2, …) so a request about one picture can name it instead of sending all of them
     */
    public List<String> stageInto(String sessionId, String userId, Map<String, Object> payload) {
        if (sandboxService == null) return List.of();
        var attachments = attachments(payload);
        if (attachments.isEmpty()) return List.of();
        var files = new ArrayList<PendingFile>(attachments.size());
        for (var attachment : attachments) {
            var container = (String) attachment.get("container");
            var blobName = (String) attachment.get("blobName");
            if (container == null || blobName == null) continue;
            files.add(new PendingFile((String) attachment.get("fileName"), container, blobName,
                    (String) attachment.get("contentType")));
        }
        if (files.isEmpty()) return List.of();
        Map<String, String> staged;
        try {
            staged = sandboxService.stageAttachments(sessionId, userId, files);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to stage attachments into the sandbox: sessionId={}", sessionId, e);
            return List.of();
        }
        return staged.isEmpty() ? List.of() : labelled(attachments, staged);
    }

    private List<String> labelled(List<Map<String, Object>> attachments, Map<String, String> staged) {
        var hints = new ArrayList<String>();
        var imageOrdinal = 0;
        for (var attachment : attachments) {
            var type = (String) attachment.get("type");
            String label;
            if (type == null || "IMAGE".equals(type)) {
                imageOrdinal++;
                label = "Image " + imageOrdinal;
            } else if ("VIDEO".equals(type)) {
                label = "Video";
            } else {
                label = "File";
            }
            var path = staged.get(attachment.get("blobName"));
            if (path != null) hints.add(label + " -> " + path);
        }
        return hints;
    }

    /**
     * Tells the agent the staged copy exists, which picture each path is, and how to hand a locally fixed file
     * back to a media tool.
     */
    public String appendSandboxPaths(String message, List<String> stagedPaths) {
        if (stagedPaths == null || stagedPaths.isEmpty()) return message;
        var hint = SANDBOX_HINT + String.join(", ", stagedPaths)
                + SANDBOX_HINT_USE + " (a container a model refuses, a crop, a mask) and pass the"
                + " result back with {\"sandbox_path\": \"<path>\"}. Reference only the attachments this request is about:"
                + SANDBOX_HINT_END;
        return message == null || message.isBlank() ? hint.strip() : message + hint;
    }

    /**
     * Hands the agent a fetchable URL for each video attachment. Staging is best effort — an oversized clip is
     * only recorded, and a rejected upload is dropped — so without this the model has no way to fetch the bytes
     * itself. The message's own URL is preferred (it is what the browser uploaded to and never expires); a
     * short-lived signed URL is minted when the client did not send one.
     */
    public String appendVideoDownloadHints(String message, Map<String, Object> payload) {
        var attachments = attachments(payload);
        if (attachments.isEmpty()) return message;
        var hints = new ArrayList<String>();
        for (var attachment : attachments) {
            if (!"VIDEO".equals(attachment.get("type"))) continue;
            var url = videoDownloadUrl(attachment);
            if (url == null) continue;
            var name = (String) attachment.get("fileName");
            hints.add("[Video download] " + (name != null ? name : "video") + ": " + url
                    + " — use it with curl when the staged copy is missing");
        }
        if (hints.isEmpty()) return message;
        var text = String.join("\n", hints);
        return message == null || message.isBlank() ? text : message + "\n\n" + text;
    }

    private String videoDownloadUrl(Map<String, Object> attachment) {
        var url = (String) attachment.get("url");
        if (url != null && !url.isBlank()) return url;
        var storageService = objectStorageResolver == null ? null : objectStorageResolver.resolve();
        if (storageService == null) return null;
        var container = (String) attachment.get("container");
        var blobName = (String) attachment.get("blobName");
        if (container == null || blobName == null) return null;
        try {
            return storageService.generateDownloadCredential(container, blobName).downloadUrl();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to sign a video attachment url: container={}, blobName={}", container, blobName, e);
            return null;
        }
    }

    public String appendVideoHints(String message, List<AttachedContent> attachedContents) {
        if (attachedContents == null || attachedContents.isEmpty()) return message;
        var hints = new ArrayList<String>();
        for (var content : attachedContents) {
            if (content.type != AttachedContent.AttachedContentType.VIDEO) continue;
            var name = content.filename != null ? content.filename : "video";
            // the same reference also publishes the clip: a video over the staging limit never reaches the
            // sandbox, so submit_artifacts must be able to take the platform reference instead of a path
            hints.add("[Video attachment: " + name + "]\nreference: " + content.url
                    + "\n(if the video must be reachable outside the platform, publish it with submit_artifacts:"
                    + " {\"source\": \"" + content.url + "\", \"public\": true})");
        }
        if (hints.isEmpty()) return message;
        var text = String.join("\n", hints);
        return message == null || message.isBlank() ? text : message + "\n\n" + text;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> attachments(Map<String, Object> payload) {
        var attachments = (List<Map<String, Object>>) payload.get("multimodalAttachments");
        if (attachments == null || attachments.isEmpty()) {
            attachments = (List<Map<String, Object>>) payload.get("imageAttachments");
        }
        return attachments == null ? List.of() : attachments;
    }

    private AttachedContent videoContent(Map<String, Object> attachment, String sessionId, String userId,
                                         ObjectStorageService storageService) {
        var container = (String) attachment.get("container");
        var blobName = (String) attachment.get("blobName");
        if (!validVideoAttachment(container, blobName)) throw new IllegalArgumentException("invalid video attachment");

        var reference = new SessionAttachmentRef();
        reference.id = "video_" + UUID.randomUUID();
        reference.sessionId = sessionId;
        reference.userId = userId;
        reference.container = container;
        reference.blobName = blobName;
        reference.fileName = (String) attachment.get("fileName");
        reference.kind = SessionAttachmentRef.KIND_VIDEO;
        reference.createdAt = ZonedDateTime.now();
        var metadata = storageService.headObject(container, blobName);
        reference.sourceETag = metadata.etag();
        reference.sourceSizeBytes = metadata.sizeBytes();
        reference.contentType = resolveVideoContentType(metadata.contentType(), (String) attachment.get("contentType"));
        attachmentRepository.insert(reference);
        return AttachedContent.ofReference(reference.id, reference.contentType, reference.fileName);
    }

    private AttachedContent imageContent(Map<String, Object> attachment, String sessionId, String userId, ObjectStorageService storageService) {
        var container = (String) attachment.get("container");
        var blobName = (String) attachment.get("blobName");
        var contentType = (String) attachment.get("contentType");
        if (!validImageAttachment(container, blobName, contentType)) throw new IllegalArgumentException("invalid image attachment");

        var metadata = storageService.headObject(container, blobName);
        if (metadata != null && metadata.sizeBytes() != null && metadata.sizeBytes() > MAX_IMAGE_BYTES) {
            throw new BadRequestException("image attachment is larger than 50MB");
        }
        var bytes = storageService.downloadObject(container, blobName);
        var original = Base64.getEncoder().encodeToString(bytes);
        var image = ImageDownscaler.shrink(original, contentType);
        var content = AttachedContent.ofBase64(image.data(), image.format(),
                AttachedContent.AttachedContentType.IMAGE, (String) attachment.get("fileName"));
        content.url = (String) attachment.get("url");
        if (image.data().equals(original)) {
            // the uploaded blob already holds the final wire bytes: the message build registers this ref
            // instead of copying the payload into conversation state
            var sizeBytes = metadata == null || metadata.sizeBytes() == null
                    ? Long.valueOf(bytes.length) : metadata.sizeBytes();
            content.mediaRef = ai.core.media.MediaRef.blob(null, container, blobName, image.format(),
                            extension(image.format()), sizeBytes)
                    .etag(metadata == null ? null : metadata.etag())
                    .displayName((String) attachment.get("fileName"))
                    .source("upload");
        }
        recordImageReference(attachment, sessionId, userId, metadata, bytes.length);
        return content;
    }

    private void recordImageReference(Map<String, Object> attachment, String sessionId, String userId,
                                      ObjectStorageService.ObjectMetadata metadata, long size) {
        if (attachmentRepository == null) return;
        var container = (String) attachment.get("container");
        var blobName = (String) attachment.get("blobName");
        if (attachmentRepository.findBySource(sessionId, userId, container, blobName) != null) return;
        var reference = new SessionAttachmentRef();
        reference.id = "image_" + UUID.randomUUID();
        reference.sessionId = sessionId;
        reference.userId = userId;
        reference.container = container;
        reference.blobName = blobName;
        reference.fileName = (String) attachment.get("fileName");
        reference.kind = SessionAttachmentRef.KIND_IMAGE;
        reference.contentType = (String) attachment.get("contentType");
        reference.sourceSizeBytes = size;
        reference.sourceETag = metadata == null ? null : metadata.etag();
        reference.createdAt = ZonedDateTime.now();
        attachmentRepository.insert(reference);
    }

    private String resolveVideoContentType(String storageContentType, String clientContentType) {
        if (storageContentType != null && storageContentType.startsWith("video/")) return storageContentType;
        if (clientContentType != null && clientContentType.startsWith("video/")) return clientContentType;
        return "video/mp4";
    }

    private boolean validImageAttachment(String container, String blobName, String contentType) {
        return validObjectAttachment(container, blobName, contentType) && contentType.startsWith("image/");
    }

    private boolean validVideoAttachment(String container, String blobName) {
        return container != null && blobName != null
                && container.equals(objectStorageResolver.multimodalContainer())
                && blobName.startsWith("ai/");
    }

    private boolean validObjectAttachment(String container, String blobName, String contentType) {
        return container != null && blobName != null && contentType != null
                && container.equals(objectStorageResolver.multimodalContainer())
                && blobName.startsWith("ai/");
    }
}
