package ai.core.server.domain;

import ai.core.sandbox.SandboxConfig;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentSandboxConfig {

    public static AgentSandboxConfig fromConfig(SandboxConfig config) {
        if (config == null) return null;
        var doc = new AgentSandboxConfig();
        doc.enabled = config.enabled;
        doc.image = config.image;
        doc.memoryLimitMb = config.memoryLimitMb;
        doc.cpuLimitMillicores = config.cpuLimitMillicores;
        doc.timeoutSeconds = config.timeoutSeconds;
        doc.networkEnabled = config.networkEnabled;
        doc.gitRepoUrl = config.gitRepoUrl;
        doc.gitBranch = config.gitBranch;
        doc.tmpSizeLimit = config.tmpSizeLimit;
        doc.maxAsyncTasks = config.maxAsyncTasks;
        doc.environmentVariables = config.env;
        return doc;
    }

    public Boolean enabled;

    public String image;

    public Integer memoryLimitMb;

    public Integer cpuLimitMillicores;

    public Integer timeoutSeconds;

    public Boolean networkEnabled;

    public String gitRepoUrl;

    public String gitBranch;

    public String tmpSizeLimit;

    public Integer maxAsyncTasks;

    public Map<String, String> environmentVariables;

    /** null follows the deployment switch; false opts this agent out of persistent workspaces */
    public Boolean workspaceEnabled;

    public Integer workspaceSizeGb;

    public String workspaceProfile;

    public String workspaceBootstrapScript;

    public String workspaceStartScript;

    public Integer workspaceIdleSleepMinutes;

    public SandboxConfig toConfig() {
        var config = new SandboxConfig();
        applyTo(config);
        return config;
    }

    public void applyTo(SandboxConfig config) {
        if (enabled != null) config.enabled = enabled;
        if (image != null) config.image = image;
        if (memoryLimitMb != null) config.memoryLimitMb = memoryLimitMb;
        if (cpuLimitMillicores != null) config.cpuLimitMillicores = cpuLimitMillicores;
        if (timeoutSeconds != null) config.timeoutSeconds = timeoutSeconds;
        if (networkEnabled != null) config.networkEnabled = networkEnabled;
        if (gitRepoUrl != null) config.gitRepoUrl = gitRepoUrl;
        if (gitBranch != null) config.gitBranch = gitBranch;
        if (tmpSizeLimit != null) config.tmpSizeLimit = tmpSizeLimit;
        if (maxAsyncTasks != null) config.maxAsyncTasks = maxAsyncTasks;
        if (environmentVariables != null) config.env = new LinkedHashMap<>(environmentVariables);
    }
}

