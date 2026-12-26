package ai.core.cli.appserver;

import ai.core.agent.AttachedContent;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.session.transcript.TranscriptStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Messages the user sent into a running turn that was cut off before the model read them. Continuing the
 * turn without them would follow instructions the user has already corrected.
 *
 * @author xander
 */
final class UndeliveredInputs {
    /** @return everything unread as one input, or null when the model had read it all */
    static SendParts.Parsed of(List<TranscriptRecord> turn, TranscriptStore store) {
        var delivered = new HashSet<Long>();
        for (var record : turn) {
            if (isSteer(record, TranscriptKinds.STEER_COMMITTED)) delivered.add(record.number("ref_seq"));
        }
        var texts = new ArrayList<String>();
        var attachments = new ArrayList<AttachedContent>();
        for (var record : turn) {
            if (!isSteer(record, TranscriptKinds.STEER_PENDING) || delivered.contains(record.seq)) continue;
            var text = record.text("text");
            if (text == null) text = store.readBlob(record.text("text_ref"));
            if (text != null && !text.isBlank()) texts.add(text);
            attachments.addAll(attachments(record.objects("attachments"), store));
        }
        var unread = new SendParts.Parsed(String.join("\n\n", texts), attachments);
        return unread.hasContent() ? unread : null;
    }

    private static boolean isSteer(TranscriptRecord record, String state) {
        return TranscriptKinds.STEER.equals(record.kind) && state.equals(record.text("state"));
    }

    private static List<AttachedContent> attachments(List<Map<String, Object>> recorded, TranscriptStore store) {
        if (recorded == null) return List.of();
        var attachments = new ArrayList<AttachedContent>();
        for (var item : recorded) {
            if (!(item.get("blob_ref") instanceof String ref) || !(item.get("mediaType") instanceof String mediaType)) continue;
            var data = store.readBlob(ref);
            if (data == null) continue;
            var filename = item.get("filename") instanceof String name ? name : "";
            attachments.add(AttachedContent.ofBase64(data, mediaType, type(mediaType), filename));
        }
        return attachments;
    }

    private static AttachedContent.AttachedContentType type(String mediaType) {
        var normalized = mediaType.toLowerCase(Locale.ROOT);
        if (normalized.contains("pdf")) return AttachedContent.AttachedContentType.PDF;
        return normalized.startsWith("video/") ? AttachedContent.AttachedContentType.VIDEO : AttachedContent.AttachedContentType.IMAGE;
    }

    private UndeliveredInputs() {
    }
}
