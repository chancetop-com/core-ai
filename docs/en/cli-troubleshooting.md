---
description: Fix common problems installing, starting, signing in and calling tools with core-ai-cli on macOS, Linux and Windows.
---

# CLI troubleshooting


Look for the problem you see. If it isn't here, open a [GitHub issue](https://github.com/chancetop-com/core-ai/issues) with your version, your system and the error with any keys removed.

## Installing and starting {#install}

### Command not found {#command-not-found}

The program's folder is not on your PATH. Check whether the system can find it:

::: code-group

```sh [macOS / Linux]
command -v core-ai-cli
```

```powershell [Windows]
Get-Command core-ai-cli -All
```

:::

If nothing prints, add the program's folder to your PATH and reopen the terminal. Edit `~/.zshrc` for zsh, `~/.bashrc` for bash, or your user environment variables on Windows.

### Still the old version after upgrading {#old-version}

You have more than one copy, and the old one comes first on your PATH. List them all and delete the ones you don't use:

::: code-group

```sh [macOS / Linux]
type -a core-ai-cli
```

```powershell [Windows]
Get-Command core-ai-cli -All
```

:::

### It asks you to sign in to a Server {#login-prompt}

The CLI found no model settings it can use. Sign in to a Server, or press <kbd>Ctrl+C</kbd> to cancel and [add your own key](cli.md#own-key).

If you already set up a model in the desktop app and still see this prompt, your CLI is version 2.0.113 or earlier. Run `core-ai-cli --upgrade`, and it will use the desktop settings directly.

### `No model is configured` {#no-provider}

There is no model to use, so the CLI lists the ways to set one up and exits with code 1. [Set up a model](cli.md#configure-model), then run the command again.

In scripts and CI, the CLI shows this message instead of asking you to sign in. Before you run it, create `~/.core-ai/agent.properties` or sign in with `core-ai-cli --login <address>`.

## macOS {#macos}

| Problem | Fix |
| --- | --- |
| `permission denied` | Run `chmod +x <path to the program>` |
| The developer cannot be verified | Make sure the file came from the official Releases page, then select Open Anyway in System Settings → Privacy & Security |
| `bad CPU type in executable` | Compare `uname -m` with `file <path to the program>`. If they differ, [build from source](https://github.com/chancetop-com/core-ai#run-from-source) |

## Windows {#windows}

| Problem | Fix |
| --- | --- |
| It won't start from a path with spaces | Use the call operator: `& 'C:\path with spaces\core-ai-cli.exe' --version` |
| The file is in use during an upgrade | Exit every running session, then upgrade |
| Settings have no effect | Check that the file wasn't saved as `agent.properties.txt`. It belongs at `%USERPROFILE%\.core-ai\agent.properties` |
| Hooks don't run | Hooks run through `sh -c`, so `sh` must be on your PATH. For example, install Git for Windows and add its `bin` folder |
| A multi-line command fails when pasted | The `\` line breaks in these pages are for bash. In PowerShell, use one line or end lines with a backtick |

To run commands, the agent uses the first one available of `pwsh`, `powershell` and `cmd`. You don't need Bash.

<span class="legacy-anchor" id="两个系统都适用"></span>

## Sign-in and permissions {#login}

| Problem | Fix |
| --- | --- |
| `server is required` | You are not signed in. Run `core-ai-cli --login <address>` |
| Exit code 3 | Your sign-in expired. Sign in again |
| Exit code 4 | Your account can't use this resource. Ask your administrator |
| `certificate of ... is not trusted` | The service has a self-signed certificate, see below |

To call Server resources in CI without signing in, set `CORE_AI_SERVER` and `CORE_AI_API_KEY`. They work only for commands such as `mcp`, `agent` and `skill`, and do not give `--prompt` a model.

### Connect to a Server with a self-signed certificate {#self-signed}

A Server you start yourself with Docker has a self-signed certificate, which the CLI rejects by default. Do this only for a Server of your own:

- **Accept it when you sign in**: run `core-ai-cli --login https://localhost:8443`. When the certificate is not trusted, the CLI asks. Answer `y` and it remembers this Server. Add `--insecure` to skip the question. If you signed in earlier and keep getting certificate errors, sign in once more.
- **Put it in the configuration**: if you don't sign in, or your model gateway has a self-signed certificate too, list the host names in `~/.core-ai/agent.properties` or set the environment variable `TLS_INSECURE_HOSTS`. The Server uses the same variable.

```properties
# Host names only, without https:// and port; separate them with commas, * matches any characters
tls.insecure.hosts=localhost,192.168.1.*
```

The certificates of all other hosts are still checked. The `.core-ai/agent.properties` of a project can't set this, so that opening somebody else's project never turns the check off.

## Arguments and encoding {#arguments}

### JSON arguments fail to parse {#json}

Shells handle quotes differently. Putting the arguments in a file is the most reliable:

```sh
core-ai-cli mcp call <server>/<tool> --args-file args.json --json
```

Save the file as UTF-8.

### Non-English text in settings is garbled {#encoding}

`agent.properties` uses the Java Properties format, so write non-English characters as `\uXXXX`. In Windows paths, use `/` or double backslashes: `C:\\work`.

## Get more detail {#debug}

```sh
core-ai-cli --debug
```

Logs are in `~/.core-ai/logs/`. Check them for keys and business data before you share them.
