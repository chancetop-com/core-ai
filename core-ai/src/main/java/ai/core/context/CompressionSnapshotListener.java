package ai.core.context;

/**
 * @author xander
 */
@FunctionalInterface
public interface CompressionSnapshotListener {
    void onCompressed(CompressionSnapshot snapshot);
}
