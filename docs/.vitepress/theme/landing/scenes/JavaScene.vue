<script setup lang="ts">
import type { LandingCopy } from '../copy.zh';

defineProps<{ copy: LandingCopy['stage']['java'] }>();
</script>

<template>
  <div class="sc-java">
    <header class="sc-java-tabs"><b>ExpenseAgent.java</b></header>
    <pre class="sc-code"><code><span class="k">public static class</span> ExpenseTools {
    <span class="a">@CoreAiMethod</span>(name = <span class="s">"sum_expenses"</span>, description = <span class="s">"Sum expenses by category"</span>)
    <span class="k">public</span> String sum(<span class="a">@CoreAiParameter</span>(name = <span class="s">"file"</span>, description = <span class="s">"CSV path"</span>) String file) {
        <span class="k">return</span> ledger.sumByCategory(file);
    }
}

<span class="c">// {{ copy.comment }}</span>
<span class="k">var</span> agent = Agent.builder()
    .name(<span class="s">"expense-agent"</span>)
    .llmProvider(provider)
    .model(model)
    .toolCalls(Functions.from(<span class="k">new</span> ExpenseTools()))
    .build();

String result = agent.run(<span class="s">"{{ copy.ask }}"</span>, context);</code></pre>
    <div class="sc-console"><span>Run</span><p>{{ copy.output }}</p></div>
  </div>
</template>
