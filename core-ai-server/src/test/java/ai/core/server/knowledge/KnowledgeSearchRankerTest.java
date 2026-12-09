package ai.core.server.knowledge;

import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class KnowledgeSearchRankerTest {
    @Test
    void ranksTitleAndHeadingMatchesHigherAndDeduplicatesByDoc() {
        var terms = KnowledgeSearchTerms.parse("退款 优惠券");
        var now = ZonedDateTime.now();
        var bodyOnly = new KnowledgeSearchRanker.Candidate("s1", "kb-1", "d1", "/notes/chat.md", "杂记", 1,
            KnowledgeValues.MANAGED_NATIVE, null, null, Boolean.FALSE, now, "讨论", "客户问退款和优惠券怎么算", 10, 12, 2);
        var titleAndHeading = new KnowledgeSearchRanker.Candidate("s2", "kb-1", "d2", "/processes/refund.md", "订单退款流程", 1,
            KnowledgeValues.MANAGED_NATIVE, null, null, Boolean.FALSE, now, "2. 优惠券扣减",
            "普通行\n部分退款先按比例扣除已用优惠券\n下一行", 20, 22, 2);
        var secondSection = new KnowledgeSearchRanker.Candidate("s3", "kb-1", "d2", "/processes/refund.md", "订单退款流程", 1,
            KnowledgeValues.MANAGED_NATIVE, null, null, Boolean.FALSE, now, "3. 优惠券异常",
            "优惠券超过3张时退款转人工", 40, 42, 2);

        var result = KnowledgeSearchRanker.rank("退款 优惠券", terms, List.of(bodyOnly, titleAndHeading, secondSection), false, 8);
        assertFalse(result.weakMatch());
        assertNull(result.hint());
        assertEquals(1.0, result.bestCoverage(), 0.0001);
        assertEquals(3, result.hits().size());
        assertEquals("d2", result.hits().get(0).candidate().documentId());
        assertEquals("s2", result.hits().get(0).candidate().sectionId());
        assertEquals(20, result.hits().get(0).snippetStartLine());
        assertEquals("d2", result.hits().get(1).candidate().documentId());
        assertEquals("s3", result.hits().get(1).candidate().sectionId());
        assertEquals("d1", result.hits().get(2).candidate().documentId());
    }

    @Test
    void flagsPartialAndEmptyResultsWithHint() {
        var terms = KnowledgeSearchTerms.parse("跨境 关税 汇率");
        var now = ZonedDateTime.now();
        var partial = new KnowledgeSearchRanker.Candidate("s1", "kb-1", "d1", "/agents/refund.md", "refund", 1,
            KnowledgeValues.MANAGED_NATIVE, null, null, Boolean.FALSE, now, "限制", "跨境订单转人工", 1, 3, 1);

        var partialResult = KnowledgeSearchRanker.rank("跨境 关税 汇率", terms, List.of(partial), true, 8);
        assertTrue(partialResult.weakMatch());
        assertNotNull(partialResult.hint());
        assertTrue(partialResult.hint().contains("partial match"));

        var emptyResult = KnowledgeSearchRanker.rank("跨境 关税 汇率", terms, List.of(), true, 8);
        assertTrue(emptyResult.weakMatch());
        assertTrue(emptyResult.hits().isEmpty());
        assertTrue(emptyResult.hint().contains("NOT_FOUND"));
    }
}
