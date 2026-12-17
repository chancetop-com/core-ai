package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * A registered shared skill namespace. Personal user names and repository owners stay implicit
 * namespaces and are never stored here.
 *
 * @author core-ai
 */
public class SkillNamespace {
    public String name;

    public String description;

    public String createdBy;

    public ZonedDateTime createdAt;
}
