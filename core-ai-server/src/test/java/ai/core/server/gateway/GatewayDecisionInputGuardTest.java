package ai.core.server.gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * core-ng constructs beans through {@code BeanFactory.construct}, which rejects any class declaring more
 * than one constructor even when the extra one is package-private for tests. A test-only constructor is
 * therefore invisible to unit tests (they call {@code new}) and only surfaces as {@code FAILED_TO_START}
 * when the server boots, so the shape of this bean is pinned here.
 *
 * @author stephen
 */
class GatewayDecisionInputGuardTest {
    @Test
    void declaresExactlyOnePublicConstructorForCoreNgConstruction() {
        var constructors = GatewayDecisionInputGuard.class.getDeclaredConstructors();
        assertEquals(1, constructors.length, "core-ng requires a single declared constructor");
        assertTrue(java.lang.reflect.Modifier.isPublic(constructors[0].getModifiers()), "the single constructor must be public");
        assertEquals(0, constructors[0].getParameterCount(), "the single constructor must take no parameters");
    }
}
