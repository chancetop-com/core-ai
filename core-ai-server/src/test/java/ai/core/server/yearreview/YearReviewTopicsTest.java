package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStatsStore.ConversationTitle;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewTopicsTest {
    private static YearReviewTopics topics(String... titles) {
        return YearReviewTopics.of(IntStream.range(0, titles.length).mapToObj(i -> new ConversationTitle("chat-" + i, titles[i])).toList());
    }

    @Test
    void cutsOutWhatCouldIdentifySomebodyOrOpenSomething() {
        assertEquals("给 回一封邮件", YearReviewTopics.redact("给 li.wei+hr@example.com 回一封邮件"));
        assertEquals("看看 为什么打不开", YearReviewTopics.redact("看看 https://internal.example.com/a?token=abc 为什么打不开"));
        assertEquals("call back about the order", YearReviewTopics.redact("call +86 138-0013-8000 back about the order 20260814123"));
        assertEquals("rotate the key please", YearReviewTopics.redact("rotate the key sk-a1b2c3d4e5f6a7b8 please"));
        assertEquals("why does fail", YearReviewTopics.redact("why does /Users/someone/project/build.gradle fail"));
        assertEquals("open and compare", YearReviewTopics.redact("open C:\\Users\\someone\\report.xlsx and compare"));
        assertEquals("连接失败", YearReviewTopics.redact("mongodb://root:hunter2@mongo:27017 连接失败"));
        assertEquals("打不开", YearReviewTopics.redact("C:\\Users\\张三\\Desktop\\菜单.xlsx 打不开"));
        assertEquals("draft a polite reply to", YearReviewTopics.redact("draft a polite reply to jane.doe@"));
        assertEquals("把合同发给 然后提醒我", YearReviewTopics.redact("把合同发给jane@example.com然后提醒我"));
        assertEquals("进度怎么样了", YearReviewTopics.redact("@王伟 进度怎么样了"));
        assertEquals("手机号 收不到验证码", YearReviewTopics.redact("手机号１３８１２３４５６７８收不到验证码"));
    }

    @Test
    void privateMattersAreNoTopic() {
        for (var title : List.of("帮我看看体检报告", "离婚协议怎么写", "客户经理准备离职怎么交接", "涨薪怎么跟老板开口", "How do I ask for a pay rise", "draft my resignation letter",
            "what does this diagnosis mean")) {
            assertEquals("", YearReviewTopics.redact(title), title);
        }
        assertEquals("debug the failing upload", YearReviewTopics.redact("debug the failing upload"));
    }

    @Test
    void keepsOrdinaryWordsAndShortNumbers() {
        assertEquals("帮我把 Q3 周报改短一点", YearReviewTopics.redact("帮我把 Q3 周报改短一点"));
        assertEquals("compare gpt-5 with the old model", YearReviewTopics.redact("compare gpt-5 with the old model"));
        assertEquals("为什么这个接口在并发高的时候会偶尔返回空列表而且日志里什么都没有", YearReviewTopics.redact("为什么这个接口在并发高的时候会偶尔返回空列表而且日志里什么都没有"));
    }

    @Test
    void dropsWhatNobodyTyped() {
        for (var title : List.of("[File uploaded to sandbox: report.xlsx]", "{\"email\":\"someone@example.com\"}", "<image>", "help", "Help", "I want to report issue of core-ai!")) {
            assertEquals("", YearReviewTopics.redact(title));
        }
    }

    @Test
    void dropsTitlesWithNothingLeftToRead() {
        var topics = topics("someone@example.com", "123456789", "?", "menu ideas", "menu ideas");

        assertEquals(List.of("menu ideas"), topics.titles());
        assertEquals(5, topics.conversationIds().size());
    }

    @Test
    void shortensLongTitles() {
        assertTrue(topics("a very long title that a person gave to one of their conversations by hand").titles().getFirst().length() <= 40);
    }

    @Test
    void tellsTheLanguageFromTheTitles() {
        assertEquals("zh", topics("帮我看下这个 NullPointerException", "fix the build", "写一份周报").language());
        assertEquals("en", topics("fix the build", "draft a menu", "summarise this thread", "写一份周报").language());
        assertNull(topics().language());
        assertNull(topics("42").language());
    }
}
