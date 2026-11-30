package ai.core.server.workspace;

/**
 * Resource profile of the workspace runtime. Deliberately separate from {@code SandboxConfig},
 * whose chat defaults clamp memory to 2 GiB and CPU to 2 cores; a workspace build needs more.
 *
 * <p>CPU requests stay below the limit so a build profile can be scheduled on a node whose
 * allocatable CPU is under 4 cores (dev nodes expose 3860m). Memory stays guaranteed: an
 * under-provisioned heap is what actually gets the container OOM-killed.</p>
 *
 * @author stephen
 */
public enum WorkspaceProfile {
    SMALL("workspace-small", 2048, 1000, 500),
    DEFAULT("workspace-default", 4096, 2000, 1000),
    BUILD("workspace-build", 8192, 4000, 3000);

    public final String id;
    public final int memoryMb;
    public final int cpuMillicores;
    public final int cpuRequestMillicores;

    WorkspaceProfile(String id, int memoryMb, int cpuMillicores, int cpuRequestMillicores) {
        this.id = id;
        this.memoryMb = memoryMb;
        this.cpuMillicores = cpuMillicores;
        this.cpuRequestMillicores = cpuRequestMillicores;
    }

    public static WorkspaceProfile of(String id) {
        if (id == null || id.isBlank()) return DEFAULT;
        for (var profile : values()) {
            if (profile.id.equalsIgnoreCase(id.trim())) return profile;
        }
        throw new IllegalArgumentException("unknown workspace profile: " + id);
    }
}
