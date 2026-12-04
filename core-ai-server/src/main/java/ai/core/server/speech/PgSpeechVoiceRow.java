package ai.core.server.speech;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * Internal record of one voice profile. It carries the provider handles ({@code azure*} ids and the
 * speaker profile) that must never reach an API response.
 *
 * @author stephen
 */
public class PgSpeechVoiceRow {
    @Column(name = "id")
    public String id;

    @Column(name = "owner_user_id")
    public String ownerUserId;

    @Column(name = "display_name")
    public String displayName;

    @Column(name = "description")
    public String description;

    @Column(name = "provider")
    public String provider;

    @Column(name = "azure_region")
    public String azureRegion;

    @Column(name = "azure_endpoint")
    public String azureEndpoint;

    @Column(name = "azure_project_id")
    public String azureProjectId;

    @Column(name = "azure_consent_id")
    public String azureConsentId;

    @Column(name = "azure_personal_voice_id")
    public String azurePersonalVoiceId;

    @Column(name = "speaker_profile_id")
    public String speakerProfileId;

    @Column(name = "consent_status")
    public SpeechVoiceConsentStatus consentStatus;

    @Column(name = "consent_failure_code")
    public String consentFailureCode;

    @Column(name = "consent_cleaned_at")
    public ZonedDateTime consentCleanedAt;

    @Column(name = "base_model")
    public String baseModel;

    @Column(name = "locale")
    public String locale;

    @Column(name = "voice_talent_name")
    public String voiceTalentName;

    @Column(name = "company_name")
    public String companyName;

    @Column(name = "sample_count")
    public Integer sampleCount;

    @Column(name = "sample_total_bytes")
    public Long sampleTotalBytes;

    @Column(name = "status")
    public SpeechVoiceStatus status;

    @Column(name = "failure_code")
    public String failureCode;

    @Column(name = "failure_message")
    public String failureMessage;

    @Column(name = "last_refreshed_at")
    public ZonedDateTime lastRefreshedAt;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;

    @Column(name = "deleted_at")
    public ZonedDateTime deletedAt;
}