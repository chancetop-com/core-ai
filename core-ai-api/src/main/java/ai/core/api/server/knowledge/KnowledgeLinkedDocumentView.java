package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

/**
 * An internal Markdown link inside a read slice resolved to a published document in the same space.
 *
 * @author xander
 */
public class KnowledgeLinkedDocumentView {
    @Property(name = "doc_id")
    public String docId;

    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;
}
