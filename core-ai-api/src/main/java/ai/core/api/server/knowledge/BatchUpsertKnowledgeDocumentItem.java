package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author xander
 */
public class BatchUpsertKnowledgeDocumentItem {
    @NotNull
    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "summary")
    public String summary;

    @NotNull
    @Property(name = "content")
    public String content;

    @Property(name = "doc_type")
    public String docType;

    @Property(name = "source_url")
    public String sourceUrl;

    @NotNull
    @Property(name = "source_version")
    public Long sourceVersion;
}
