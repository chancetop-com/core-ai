<#
.SYNOPSIS
    在 core-ai server 上幂等创建并发布 AutoDev 四个 Agent（含完整 sandbox_config）。

.DESCRIPTION
    使用公开 API（POST /api/agents、PUT /api/agents/:id、POST /api/agents/:id/publish）依次处理：
      1. code-explorer
      2. code-reviewer
      3. test-runner
      4. Core AI AutoDev（自动绑定前三个子代理 ID、解析 skill ID，并写入完整 sandbox_config）

    适用于尚未包含「导出/导入 sandbox_config」改动的部署（例如 dev 2.0.423），也适用于任何环境的幂等更新。
    脚本不包含任何硬编码密钥；请通过环境变量 CORE_AI_BASE_URL / CORE_AI_API_KEY 或命令行参数传入。

.EXAMPLE
    $env:CORE_AI_BASE_URL = "https://dev-core-ai.example.com"
    $env:CORE_AI_API_KEY  = "<your-api-key>"
    ./create-autodev.ps1

.EXAMPLE
    ./create-autodev.ps1 -BaseUrl "https://dev-core-ai.example.com" -ApiKey $env:CORE_AI_API_KEY -WorkspaceSizeGb 48

.EXAMPLE
    ./create-autodev.ps1 -DryRun
#>
[CmdletBinding()]
param(
    [string]$BaseUrl = $env:CORE_AI_BASE_URL,
    [string]$ApiKey = $env:CORE_AI_API_KEY,
    [int]$WorkspaceSizeGb = 0,
    [string]$MainModel = "",
    [switch]$SkipSkills,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$BundleDir = $PSScriptRoot
$SubAgentFiles = @("code-explorer.json", "code-reviewer.json", "test-runner.json")
$MainAgentFile = "autodev.json"

function Read-Utf8Lf {
    param([Parameter(Mandatory)][string]$Path)
    $raw = [System.IO.File]::ReadAllText($Path, [System.Text.UTF8Encoding]::new($false))
    return $raw -replace "`r`n", "`n"
}

function Read-JsonFile {
    param([Parameter(Mandatory)][string]$FileName)
    $path = Join-Path $BundleDir $FileName
    if (-not (Test-Path $path)) {
        throw "Bundle file not found: $path"
    }
    return (Read-Utf8Lf -Path $path | ConvertFrom-Json)
}

function Assert-ScriptsInSync {
    param([Parameter(Mandatory)]$MainEnvelope)
    $bootstrap = Read-Utf8Lf -Path (Join-Path $BundleDir "bootstrap.sh")
    $start = Read-Utf8Lf -Path (Join-Path $BundleDir "start.sh")
    if ($MainEnvelope.sandbox_config.workspace_bootstrap_script -cne $bootstrap) {
        throw "autodev.json workspace_bootstrap_script differs from bootstrap.sh. Keep them byte-for-byte identical."
    }
    if ($MainEnvelope.sandbox_config.workspace_start_script -cne $start) {
        throw "autodev.json workspace_start_script differs from start.sh. Keep them byte-for-byte identical."
    }
}

function Invoke-CoreAiApi {
    param(
        [Parameter(Mandatory)][ValidateSet("GET", "POST", "PUT")][string]$Method,
        [Parameter(Mandatory)][string]$Path,
        $Body = $null
    )
    $uri = $BaseUrl.TrimEnd("/") + $Path
    $headers = @{
        "Authorization" = "Bearer $ApiKey"
        "Accept"        = "application/json"
    }
    $params = @{
        Method  = $Method
        Uri     = $uri
        Headers = $headers
    }
    if ($null -ne $Body) {
        $json = $Body | ConvertTo-Json -Depth 12
        $params["Body"] = [System.Text.Encoding]::UTF8.GetBytes($json)
        $params["ContentType"] = "application/json; charset=utf-8"
    }
    return Invoke-RestMethod @params
}

function Build-AgentPayload {
    param(
        [Parameter(Mandatory)]$Envelope,
        [string[]]$ResolvedSubAgentIds = @(),
        [string[]]$ResolvedSkillIds = @(),
        [string]$ModelOverride = "",
        [int]$SizeGbOverride = 0
    )
    $payload = [ordered]@{
        name            = $Envelope.name
        description     = $Envelope.description
        type            = if ($Envelope.type) { $Envelope.type } else { "AGENT" }
        system_prompt   = $Envelope.system_prompt
        model           = if ($ModelOverride) { $ModelOverride } else { $Envelope.model }
        temperature     = $Envelope.temperature
        thinking_effort = $Envelope.thinking_effort
        max_turns       = $Envelope.max_turns
        timeout_seconds = $Envelope.timeout_seconds
        enable_memory   = [bool]$Envelope.enable_memory
        tools           = @($Envelope.tools)
    }

    if ($ResolvedSubAgentIds.Count -gt 0) {
        $payload["subagent_ids"] = @($ResolvedSubAgentIds)
    }
    if ($ResolvedSkillIds.Count -gt 0) {
        $payload["skill_ids"] = @($ResolvedSkillIds)
    }
    if ($Envelope.PSObject.Properties.Name -contains "sandbox_config" -and $null -ne $Envelope.sandbox_config) {
        $sc = [ordered]@{}
        foreach ($prop in $Envelope.sandbox_config.PSObject.Properties) {
            $sc[$prop.Name] = $prop.Value
        }
        if ($SizeGbOverride -gt 0) {
            $sc["workspace_size_gb"] = $SizeGbOverride
        }
        $payload["sandbox_config"] = $sc
    }
    return $payload
}

function Resolve-SkillIds {
    param([Parameter(Mandatory)]$MainEnvelope)
    if ($SkipSkills -or -not ($MainEnvelope.PSObject.Properties.Name -contains "skills") -or -not $MainEnvelope.skills) {
        return @()
    }
    $resolved = @()
    $availableSkills = @()
    try {
        $resp = Invoke-CoreAiApi -Method "GET" -Path "/api/skills?limit=200"
        if ($resp -and $resp.skills) {
            $availableSkills = @($resp.skills)
        }
    } catch {
        Write-Warning "Failed to list /api/skills ($($_.Exception.Message)); falling back to skill IDs from autodev.json."
    }

    foreach ($ref in $MainEnvelope.skills) {
        $match = $null
        if ($availableSkills.Count -gt 0) {
            if ($ref.qualified_name) {
                $match = $availableSkills | Where-Object { $_.qualified_name -eq $ref.qualified_name } | Select-Object -First 1
            }
            if (-not $match -and $ref.id) {
                $match = $availableSkills | Where-Object { $_.id -eq $ref.id } | Select-Object -First 1
            }
            if ($match) {
                $resolved += $match.id
            } else {
                Write-Warning "Skill '$($ref.qualified_name)' (id=$($ref.id)) not found in target environment; skipping."
            }
        } elseif ($ref.id) {
            $resolved += $ref.id
        }
    }
    return $resolved
}

function Upsert-And-Publish {
    param(
        [Parameter(Mandatory)][hashtable]$ExistingByName,
        [Parameter(Mandatory)][System.Collections.IDictionary]$Payload
    )
    $key = $Payload["name"].Trim().ToLowerInvariant()
    if ($ExistingByName.ContainsKey($key)) {
        $existingId = $ExistingByName[$key]
        Write-Host "[UPDATE] $($Payload['name']) (id=$existingId)..."
        $updated = Invoke-CoreAiApi -Method "PUT" -Path "/api/agents/$existingId" -Body $Payload
        $agentId = $updated.id
    } else {
        Write-Host "[CREATE] $($Payload['name'])..."
        $created = Invoke-CoreAiApi -Method "POST" -Path "/api/agents" -Body $Payload
        $agentId = $created.id
        $ExistingByName[$key] = $agentId
    }

    Write-Host "[PUBLISH] $($Payload['name']) (id=$agentId)..."
    $published = Invoke-CoreAiApi -Method "POST" -Path "/api/agents/$agentId/publish"
    return [pscustomobject]@{
        Name   = $published.name
        Id     = $published.id
        Status = $published.status
        Model  = $published.model
    }
}

# ---- Load and verify local bundle ----
$subEnvelopes = @()
foreach ($file in $SubAgentFiles) {
    $subEnvelopes += Read-JsonFile -FileName $file
}
$mainEnvelope = Read-JsonFile -FileName $MainAgentFile
Assert-ScriptsInSync -MainEnvelope $mainEnvelope

if ($DryRun) {
    Write-Host "=== DRY RUN: Bundle validated (bootstrap.sh & start.sh match autodev.json) ==="
    foreach ($envItem in $subEnvelopes) {
        $p = Build-AgentPayload -Envelope $envItem
        Write-Host ("  Subagent : {0,-18} model={1,-20} tools={2}" -f $p["name"], $p["model"], (($p["tools"] | ForEach-Object { $_.id }) -join ", "))
    }
    $mainPayload = Build-AgentPayload -Envelope $mainEnvelope -ResolvedSubAgentIds @("<code-explorer-id>", "<code-reviewer-id>", "<test-runner-id>") -ResolvedSkillIds @($mainEnvelope.skills | ForEach-Object { $_.id }) -ModelOverride $MainModel -SizeGbOverride $WorkspaceSizeGb
    Write-Host ("  Main     : {0,-18} model={1,-20} image={2} profile={3} size_gb={4} idle_min={5}" -f `
        $mainPayload["name"], `
        $mainPayload["model"], `
        $mainPayload["sandbox_config"]["image"], `
        $mainPayload["sandbox_config"]["workspace_profile"], `
        $mainPayload["sandbox_config"]["workspace_size_gb"], `
        $mainPayload["sandbox_config"]["workspace_idle_sleep_minutes"])
    exit 0
}

if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
    throw "BaseUrl is required. Pass -BaseUrl or set environment variable CORE_AI_BASE_URL."
}
if ([string]::IsNullOrWhiteSpace($ApiKey)) {
    throw "ApiKey is required. Pass -ApiKey or set environment variable CORE_AI_API_KEY."
}

# ---- Load existing owned agents for idempotent upsert ----
Write-Host "Loading existing user-owned agents from $BaseUrl ..."
$listResp = Invoke-CoreAiApi -Method "GET" -Path "/api/agents?my=true&include_system_default=false&limit=200"
$existingByName = @{}
if ($listResp -and $listResp.agents) {
    foreach ($agent in $listResp.agents) {
        if ($agent.name) {
            $existingByName[$agent.name.Trim().ToLowerInvariant()] = $agent.id
        }
    }
}

$results = @()
$subAgentIdByName = @{}

# ---- Step 1: Upsert & publish subagents first (main agent publish requires published subagents) ----
foreach ($subEnv in $subEnvelopes) {
    $payload = Build-AgentPayload -Envelope $subEnv
    $res = Upsert-And-Publish -ExistingByName $existingByName -Payload $payload
    $subAgentIdByName[$subEnv.name.Trim().ToLowerInvariant()] = $res.Id
    $results += $res
}

# ---- Step 2: Resolve subagent IDs & skill IDs, then upsert & publish Core AI AutoDev ----
$resolvedSubIds = @()
foreach ($ref in $mainEnvelope.subagents) {
    $refKey = $ref.name.Trim().ToLowerInvariant()
    if (-not $subAgentIdByName.ContainsKey($refKey)) {
        throw "Subagent '$($ref.name)' was not created in step 1."
    }
    $resolvedSubIds += $subAgentIdByName[$refKey]
}
$resolvedSkillIds = @(Resolve-SkillIds -MainEnvelope $mainEnvelope)

$mainPayload = Build-AgentPayload `
    -Envelope $mainEnvelope `
    -ResolvedSubAgentIds $resolvedSubIds `
    -ResolvedSkillIds $resolvedSkillIds `
    -ModelOverride $MainModel `
    -SizeGbOverride $WorkspaceSizeGb

$results += Upsert-And-Publish -ExistingByName $existingByName -Payload $mainPayload

Write-Host ""
Write-Host "=== AutoDev Bundle Ready ==="
$results | Format-Table -AutoSize
