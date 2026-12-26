package ai.core.cli.listener;

import ai.core.api.server.session.AgentEventListener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The CLI renders through {@link DialogAwareListener}, so a callback it does not forward would silently never print.
 *
 * @author xander
 */
class DialogAwareListenerTest {
    @Test
    void forwardsEveryCallbackTheCliRenders() {
        var callbacks = Arrays.stream(AgentEventListener.class.getMethods()).map(Method::getName).collect(Collectors.toSet());
        var rendered = Stream.of(BaseEventListener.class, CliEventListener.class)
                .flatMap(type -> declared(type).stream()).filter(callbacks::contains).collect(Collectors.toSet());

        assertEquals(rendered, declared(DialogAwareListener.class).stream().filter(callbacks::contains).collect(Collectors.toSet()));
    }

    private Set<String> declared(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods()).map(Method::getName).collect(Collectors.toSet());
    }
}
