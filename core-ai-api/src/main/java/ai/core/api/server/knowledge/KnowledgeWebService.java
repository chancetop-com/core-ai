package ai.core.api.server.knowledge;

import core.framework.api.web.service.DELETE;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.PUT;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;

/**
 * Knowledge spaces and their Markdown documents, shared by the web console and core-ai-cli.
 *
 * @author xander
 */
public interface KnowledgeWebService {
    @POST
    @Path("/api/knowledge/bases")
    KnowledgeBaseView createBase(CreateKnowledgeBaseRequest request);

    @GET
    @Path("/api/knowledge/bases")
    ListKnowledgeBasesResponse listBases();

    @GET
    @Path("/api/knowledge/bases/:kbId")
    KnowledgeBaseView getBase(@PathParam("kbId") String kbId);

    @PUT
    @Path("/api/knowledge/bases/:kbId")
    KnowledgeBaseView updateBase(@PathParam("kbId") String kbId, UpdateKnowledgeBaseRequest request);

    @PUT
    @Path("/api/knowledge/bases/:kbId/owner")
    KnowledgeBaseView transferOwner(@PathParam("kbId") String kbId, TransferKnowledgeBaseOwnerRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/archive")
    KnowledgeBaseView archiveBase(@PathParam("kbId") String kbId);

    @DELETE
    @Path("/api/knowledge/bases/:kbId")
    void deleteBase(@PathParam("kbId") String kbId);

    @GET
    @Path("/api/knowledge/bases/:kbId/members")
    ListKnowledgeMembersResponse listMembers(@PathParam("kbId") String kbId);

    @PUT
    @Path("/api/knowledge/bases/:kbId/members/:userId")
    KnowledgeMemberView putMember(@PathParam("kbId") String kbId, @PathParam("userId") String userId, PutKnowledgeMemberRequest request);

    @DELETE
    @Path("/api/knowledge/bases/:kbId/members/:userId")
    void deleteMember(@PathParam("kbId") String kbId, @PathParam("userId") String userId);

    @GET
    @Path("/api/knowledge/bases/:kbId/documents")
    ListKnowledgeDocumentsResponse listDocuments(@PathParam("kbId") String kbId, ListKnowledgeDocumentsRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/documents")
    KnowledgeDocumentView createDocument(@PathParam("kbId") String kbId, CreateKnowledgeDocumentRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/documents/batch-upsert")
    BatchUpsertKnowledgeDocumentsResponse batchUpsert(@PathParam("kbId") String kbId, BatchUpsertKnowledgeDocumentsRequest request);

    @GET
    @Path("/api/knowledge/bases/:kbId/documents/:docId")
    KnowledgeDocumentView getDocument(@PathParam("kbId") String kbId, @PathParam("docId") String docId, GetKnowledgeDocumentRequest request);

    @PUT
    @Path("/api/knowledge/bases/:kbId/documents/:docId")
    KnowledgeDocumentView updateDocument(@PathParam("kbId") String kbId, @PathParam("docId") String docId, UpdateKnowledgeDocumentRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/documents/:docId/verify")
    KnowledgeDocumentView verifyDocument(@PathParam("kbId") String kbId, @PathParam("docId") String docId);

    @DELETE
    @Path("/api/knowledge/bases/:kbId/documents/:docId")
    void archiveDocument(@PathParam("kbId") String kbId, @PathParam("docId") String docId);

    @GET
    @Path("/api/knowledge/bases/:kbId/documents/:docId/revisions")
    ListKnowledgeRevisionsResponse listRevisions(@PathParam("kbId") String kbId, @PathParam("docId") String docId);

    @GET
    @Path("/api/knowledge/bases/:kbId/search")
    SearchKnowledgeResponse search(@PathParam("kbId") String kbId, SearchKnowledgeRequest request);

    @GET
    @Path("/api/knowledge/bases/:kbId/read")
    ReadKnowledgeResponse read(@PathParam("kbId") String kbId, ReadKnowledgeRequest request);

    @GET
    @Path("/api/knowledge/bases/:kbId/proposals")
    ListKnowledgeProposalsResponse listProposals(@PathParam("kbId") String kbId, ListKnowledgeProposalsRequest request);

    @GET
    @Path("/api/knowledge/bases/:kbId/proposals/:proposalId")
    KnowledgeProposalView getProposal(@PathParam("kbId") String kbId, @PathParam("proposalId") String proposalId);

    @POST
    @Path("/api/knowledge/bases/:kbId/proposals")
    KnowledgeProposalView createProposal(@PathParam("kbId") String kbId, CreateKnowledgeProposalRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/proposals/:proposalId/approve")
    KnowledgeProposalView approveProposal(@PathParam("kbId") String kbId, @PathParam("proposalId") String proposalId,
                                          ReviewKnowledgeProposalRequest request);

    @POST
    @Path("/api/knowledge/bases/:kbId/proposals/:proposalId/reject")
    KnowledgeProposalView rejectProposal(@PathParam("kbId") String kbId, @PathParam("proposalId") String proposalId,
                                         ReviewKnowledgeProposalRequest request);
}
