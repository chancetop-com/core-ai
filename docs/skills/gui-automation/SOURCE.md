# gui-automation (vendored)

Vendored from [trycua/cua](https://github.com/trycua/cua) `skills/gui-automation`, pinned at commit
[`0f921000ba7721ffc7be8b563dbb96ef8b3d543c`](https://github.com/trycua/cua/tree/0f921000ba7721ffc7be8b563dbb96ef8b3d543c/skills/gui-automation).

The desktop app installs this copy into `~/.core-ai/skills/gui-automation` when Computer use is
enabled (see `core-ai-desktop/src/main/computer/`). Desktop context (host target already selected,
setup done by the app) is injected by the CLI's computer-use prompt section.

core-ai additions on top of the pinned upstream revision:

- `SKILL.md`: the accessibility-tree (UIA/AX) section and the `cua do a11y` quick-reference rows.
- `references/command-reference.md`: argument syntax for `cua do a11y tree`, `find` and `act`.

## License

MIT License — Copyright (c) 2025 Cua AI, Inc.

Permission is hereby granted, free of charge, to any person obtaining a copy of this software
and associated documentation files (the "Software"), to deal in the Software without
restriction, including without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or
substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
