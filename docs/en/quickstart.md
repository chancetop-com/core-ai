---
description: Run your first agent in a few minutes with the desktop app, CLI, Server or Java framework.
---

# Quick start


There are four ways to use Core AI, and each works on its own. Start with one and add the others when you need them.

| You want to | Use | You need |
| --- | --- | --- |
| Put an agent to work in a graphical app | [Desktop](#desktop) | An Apple silicon Mac or Windows x64 |
| Use an agent in the terminal or in scripts | [CLI](#cli) | macOS, Linux or Windows |
| Give your team agents and tools | [Server](#server) | Your team's service address, or Docker |
| Add an agent to a Java application | [Java framework](#java) | JDK 25 |

The desktop app and the CLI both need a model. Use your own model key, or sign in to your team's Server and use the models it provides.

## Desktop {#desktop}

1. Download the latest `desktop-v*` build from [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true): the `.dmg` for Mac or the `.exe` for Windows.
2. Install and open it. The Mac app is notarized by Apple. The Windows installer isn't signed yet, so you need to [approve it](desktop.md#install) the first time.
3. Add a model key or connect your ChatGPT plan in **Settings → Models & Gateway**, or sign in to Server with the account button at the bottom left.
4. Select **New chat** and send your first message.

To try it out, ask it to "list the files in this folder and explain what each one is for".

Next: [Desktop guide](desktop.md)

<span class="legacy-anchor" id="_1-检查本地入口"></span>

## CLI {#cli}

Download and install:

::: code-group

```sh [macOS]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
```

```sh [Linux]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-linux.tar.gz | tar xz
chmod +x core-ai-cli-linux
sudo mv core-ai-cli-linux /usr/local/bin/core-ai-cli
```

```powershell [Windows]
mkdir "$env:USERPROFILE\bin" -Force
Invoke-WebRequest https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-windows.zip -OutFile core-ai-cli.zip
Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli -Force
Move-Item core-ai-cli\core-ai-cli-windows.exe "$env:USERPROFILE\bin\core-ai-cli.exe" -Force
# Add %USERPROFILE%\bin to your user PATH, then reopen the terminal
```

:::

If it prints a version number, it is installed:

```sh
core-ai-cli --version
```

Then [set up a model](cli.md#configure-model) and start a conversation in your project folder:

```sh
cd my-project
core-ai-cli
```

Next: [CLI guide](cli.md)

<span class="legacy-anchor" id="_3-接入自己的测试环境"></span>

## Server {#server}

**Your team already has a Server**: ask your administrator for the address and an account, sign in with a browser, then pick an agent in **Chat**.

**You want to host your own**: the repository has a Compose file that starts PostgreSQL and Server together. Follow the [Server guide](server.md#deploy).

<span class="legacy-anchor" id="_2-运行离线演示"></span>

## Java framework {#java}

The [framework guide](framework.md) has a complete example you can copy and run. It needs no key and no network, and prints:

```text
result: Hello from an offline agent
status: COMPLETED
```

Once you understand it, switching to a real model means changing one thing.

## Next steps

- Trouble installing or starting: [CLI troubleshooting](cli-troubleshooting.md)
- How the four parts relate: [Overview](overview.md)
- Learn the framework by topic: [Tutorials](tutorials.md)
