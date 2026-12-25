package ai.core.cli;

import java.io.Serial;
import java.nio.file.Path;

/**
 * No LLM provider is available after startup configuration was loaded. The message is user facing.
 *
 * @author stephen
 */
public class ModelNotConfiguredException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    private static String message(Path configFile) {
        return String.join("\n",
                "No model is configured. Set one up, then run the command again:",
                "",
                "  Use your own API key: add these lines to " + configFile,
                "    openai.api.base=https://api.openai.com/v1",
                "    openai.api.key=<your key>",
                "    openai.model=<model name>",
                "",
                "  Or sign in to a Core AI Server:",
                "    core-ai-cli --login <server-url>");
    }

    public ModelNotConfiguredException(Path configFile) {
        super(message(configFile));
    }
}
