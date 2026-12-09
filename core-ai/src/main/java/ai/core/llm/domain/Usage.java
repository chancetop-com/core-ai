package ai.core.llm.domain;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class Usage {
    @Property(name = "prompt_tokens")
    private int promptTokens;
    @Property(name = "completion_tokens")
    // completionTokens the number of tokens used for completion, caption will be 0
    private int completionTokens;
    @Property(name = "total_tokens")
    private int totalTokens;
    @Property(name = "cache_creation_input_tokens")
    private int cacheCreationInputTokens;
    @Property(name = "completion_tokens_details")
    private CompletionTokensDetails completionTokensDetails;
    @Property(name = "prompt_tokens_details")
    private PromptTokensDetails promptTokensDetails;


    public Usage(int promptTokens, int completionTokens, int totalTokens) {
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.totalTokens = totalTokens;
    }

    public Usage() {
    }

    @Override
    public String toString() {
        String reasoningDetails = null;
        String promptDetails = null;
        if (completionTokensDetails != null) {
            reasoningDetails = String.valueOf(completionTokensDetails.reasoningTokens);
        }
        if (promptTokensDetails != null) {
            promptDetails = String.valueOf(promptTokensDetails.cachedTokens);
        }
        int cacheCreation = getCacheCreationTokens();
        return "Usage{"
                + "promptTokens=" + promptTokens
                + ", completionTokens=" + completionTokens
                + ", completionTokensDetails=" + reasoningDetails
                + ", promptTokensDetails=" + promptDetails
                + (cacheCreation != 0 ? ", cacheCreationTokens=" + cacheCreation : "")
                + ", totalTokens=" + totalTokens
                + '}';
    }

    public int getPromptTokens() {
        return promptTokens;
    }

    public int getCompletionTokens() {
        return completionTokens;
    }

    public int getTotalTokens() {
        return totalTokens;
    }

    public int getCacheCreationInputTokens() {
        return cacheCreationInputTokens;
    }

    public int getCacheCreationTokens() {
        if (cacheCreationInputTokens > 0) {
            return cacheCreationInputTokens;
        }
        return promptTokensDetails != null ? promptTokensDetails.cacheCreationTokens : 0;
    }

    public PromptTokensDetails getPromptTokensDetails() {
        return promptTokensDetails;
    }

    public CompletionTokensDetails getCompletionTokensDetails() {
        return completionTokensDetails;
    }

    public void setPromptTokens(int promptTokens) {
        this.promptTokens = promptTokens;
    }

    public void setCompletionTokens(int completionTokens) {
        this.completionTokens = completionTokens;
    }
    public void setPromptTokensDetails(PromptTokensDetails promptTokensDetails) {
        this.promptTokensDetails = promptTokensDetails;
    }

    public void setCompletionTokensDetails(CompletionTokensDetails completionTokensDetails) {
        this.completionTokensDetails = completionTokensDetails;
    }

    public void setTotalTokens(int totalTokens) {
        this.totalTokens = totalTokens;
    }

    public void setCacheCreationInputTokens(int cacheCreationInputTokens) {
        this.cacheCreationInputTokens = cacheCreationInputTokens;
    }

    public void subtract(Usage usage) {
        this.promptTokens -= usage.promptTokens;
        this.completionTokens -= usage.completionTokens;
        this.totalTokens -= usage.totalTokens;
        this.cacheCreationInputTokens -= usage.cacheCreationInputTokens;
        if (usage.promptTokensDetails != null && this.promptTokensDetails != null) {
            this.promptTokensDetails.cachedTokens -= usage.promptTokensDetails.cachedTokens;
            this.promptTokensDetails.cacheCreationTokens -= usage.promptTokensDetails.cacheCreationTokens;
        }
        if (usage.completionTokensDetails != null && this.completionTokensDetails != null) {
            this.completionTokensDetails.reasoningTokens -= usage.completionTokensDetails.reasoningTokens;
        }
    }

    public void add(Usage usage) {
        this.promptTokens += usage.promptTokens;
        this.completionTokens += usage.completionTokens;
        this.totalTokens += usage.totalTokens;
        this.cacheCreationInputTokens += usage.cacheCreationInputTokens;
        if (usage.promptTokensDetails != null) {
            if (this.promptTokensDetails == null) {
                this.promptTokensDetails = new PromptTokensDetails();
            }
            this.promptTokensDetails.cachedTokens += usage.promptTokensDetails.cachedTokens;
            this.promptTokensDetails.cacheCreationTokens += usage.promptTokensDetails.cacheCreationTokens;
        }
        if (usage.completionTokensDetails != null) {
            if (this.completionTokensDetails == null) {
                this.completionTokensDetails = new CompletionTokensDetails();
            }
            this.completionTokensDetails.reasoningTokens += usage.completionTokensDetails.reasoningTokens;
        }
    }

    public static class CompletionTokensDetails {
        @Property(name = "reasoning_tokens")
        public int reasoningTokens;
    }

    public static class PromptTokensDetails {
        @Property(name = "cached_tokens")
        public int cachedTokens;
        @Property(name = "cache_creation_tokens")
        public int cacheCreationTokens;
    }
}
