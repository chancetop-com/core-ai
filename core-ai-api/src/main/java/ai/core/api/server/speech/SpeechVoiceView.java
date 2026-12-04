package ai.core.api.server.speech;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;

/**
 * A cloned voice profile. Cloud-provider identifiers (project, consent, personal voice, speaker
 * profile) are deliberately absent: callers only ever reference the server-issued {@code id}.
 *
 * @author stephen
 */
public class SpeechVoiceView {
    @Property(name = "id")
    public String id;

    @Property(name = "displayName")
    public String displayName;

    @Property(name = "description")
    public String description;

    @Property(name = "provider")
    public String provider;

    @Property(name = "region")
    public String region;

    @Property(name = "baseModel")
    public String baseModel;

    @Property(name = "locale")
    public String locale;

    @Property(name = "voiceTalentName")
    public String voiceTalentName;

    @Property(name = "companyName")
    public String companyName;

    @Property(name = "sampleCount")
    public Integer sampleCount;

    @Property(name = "status")
    public SpeechVoiceStatusView status;

    @Property(name = "consentFailureCode")
    public String consentFailureCode;

    @Property(name = "failureCode")
    public String failureCode;

    @Property(name = "failureMessage")
    public String failureMessage;

    /** Suggested polling interval while the profile is still being created or deleted. */
    @Property(name = "retryAfterSeconds")
    public Integer retryAfterSeconds;

    @Property(name = "ownerUserId")
    public String ownerUserId;

    @Property(name = "createdAt")
    public ZonedDateTime createdAt;

    @Property(name = "updatedAt")
    public ZonedDateTime updatedAt;
}