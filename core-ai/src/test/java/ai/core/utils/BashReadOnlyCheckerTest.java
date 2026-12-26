package ai.core.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Commands are only classified here, never executed.
 *
 * @author xander
 */
class BashReadOnlyCheckerTest {
    @Test
    void commonHarmlessCommandsStayReadOnly() {
        assertReadOnly(
                "ls -la",
                "ls",
                "pwd",
                "cat a | head",
                "cat a.txt b.txt",
                "head -n 20 'my file.txt'",
                "tail -5 \"my file.txt\"",
                "grep -rn foo src",
                "grep -rn 'foo.*bar' src | wc -l",
                "grep -n 'end$' a.txt",
                "grep -n end$ a.txt",
                "rg --pretty foo src",
                "find . -name '*.java' -type f",
                "find . -maxdepth 2 | sort | uniq -c",
                "sort -rn a.txt",
                "sort -t: -k2,2n a.txt",
                "uniq -f 1 a.txt",
                "date",
                "date +%Y-%m-%d",
                "date -u +%s",
                "date -d yesterday +%F",
                "date -d'1 day ago' +%F",
                "date -v-1d +%F",
                "date -r1700000000",
                "date -j -f '%Y-%m-%d' 2024-01-01 +%s",
                "date -jf '%Y-%m-%d' 2024-01-01 +%s",
                "hostname",
                "tree -L 2 src",
                "less a.txt",
                "echo ok && ls",
                "ls foo 2>&1 | head",
                "ls; pwd",
                "/bin/ls -la",
                "command ls",
                "time ls",
                "docker ps -a",
                "docker logs -f web");
    }

    @Test
    void readingGitCommandsStayReadOnly() {
        assertReadOnly(
                "git status",
                "git status --short",
                "git diff",
                "git diff --stat HEAD~1 -- src",
                "git diff --cached",
                "git log --oneline -5",
                "git log -c -1",
                "git --no-pager log -3",
                "git show HEAD@{1}",
                "git blame a.txt",
                "git ls-files",
                "git rev-parse --abbrev-ref HEAD",
                "git branch",
                "git branch -a",
                "git branch -vv",
                "git branch --show-current",
                "git branch --contains HEAD",
                "git branch --list 'feature/x'",
                "git tag",
                "git tag -l 'v1.0'",
                "git tag --sort=-creatordate",
                "git remote",
                "git remote -v",
                "git remote get-url origin",
                "git remote show origin",
                "git config --get user.name",
                "git config --global --get user.name",
                "git config --list --show-origin",
                "git config -l",
                "git config user.name",
                "git config get user.name",
                "git config --file=.gitmodules --list",
                "git config -f .gitmodules --get-regexp path",
                "git branch --format='%(refname)'");
    }

    @Test
    void readingSedCommandsStayReadOnly() {
        assertReadOnly(
                "sed -n '10,20p' a.txt",
                "sed -n 5p a.txt",
                "sed -n '1p;$p' a.txt",
                "sed -n '/start/,/end/p' a.txt",
                "sed -E 's/[0-9]+/N/g' a.txt",
                "cat a.txt | sed 's/^/  /'",
                "sed -e 1d -e '$d' a.txt",
                "sed -ne '1,5p' a.txt",
                "sed 's|^./||' a.txt",
                "sed 's#a#b#g;s,c,d,' a.txt");
    }

    @Test
    void lineBreaksSeparateCommands() {
        assertNotReadOnly(
                "echo ok\npython3 -c 'print(1)'",
                "echo ok\rpython3 -c 'print(1)'",
                "echo ok\r\npython3 -c 'print(1)'",
                "ls\n\nrm a.txt");
        assertReadOnly("echo ok\nls -la\n", "ls |\nhead");
    }

    @Test
    void escapedLineBreakJoinsTheWord() {
        assertNotReadOnly("find . -del\\\nete");
        assertReadOnly("ls \\\n -la");
    }

    @Test
    void commandSubstitutionIsNeverReadOnly() {
        assertNotReadOnly(
                "echo \"$(python3 -c 'print(1)')\"",
                "echo $(python3 -c 'print(1)')",
                "echo `python3 -c 'print(1)'`",
                "echo \"`python3 -c 'print(1)'`\"",
                "echo \"$HOME\"",
                "echo ${HOME}",
                "cat <(python3 -c 'print(1)')");
    }

    @Test
    void quotingAndExpansionCannotHideAnOption() {
        assertNotReadOnly(
                "find . $'\\x2ddelete'",
                "find . -{delete,print}",
                "find . '-del'ete",
                "find . \"-delete\"",
                "find . \\-delete",
                "ls .(e:'touch x':)",
                "ls # '\nrm a.txt\n#'",
                "ls foo\u0000bar",
                "uniq a.txt \rls",
                "git config core.pager \rcat",
                "ls\u2028rm");
    }

    @Test
    void redirectionIsNotReadOnly() {
        assertNotReadOnly(
                "echo x > a.txt",
                "echo x >> a.txt",
                "echo x 2>&1 > a.txt",
                "echo x 2>&1file",
                "echo x &> a.txt",
                "cat < a.txt");
    }

    @Test
    void writingCommandsAreNotReadOnly() {
        assertNotReadOnly(
                "echo '{}' | tee .core-ai/tool-permissions.json",
                "tee a.txt",
                "rm a.txt",
                "nohup ls",
                "FOO=bar ls",
                "",
                "  ");
    }

    @Test
    void writingOptionsAreNotReadOnly() {
        assertNotReadOnly(
                "sort -o a.txt a.txt",
                "sort -oa.txt a.txt",
                "sort -uo a.txt a.txt",
                "sort --output=a.txt a.txt",
                "sort --outp a.txt a.txt",
                "sort --compress-program=./x a.txt",
                "uniq a.txt b.txt",
                "uniq -c a.txt b.txt",
                "uniq a.txt -c",
                "uniq - -c",
                "tree -o a.txt",
                "tree -ao a.txt",
                "tree -R",
                "date -s 2020-01-01",
                "date -s2020-01-01",
                "date --set=2020-01-01",
                "date 010100002020",
                "date +%F 010100002020",
                "date -f %Y 2020",
                "hostname evil",
                "hostname -F a.txt",
                "file -C -m magic",
                "file --compile",
                "less -o a.txt b.txt",
                "less -Oa.txt b.txt",
                "less --log-file=a.txt b.txt",
                "less '+!touch x' a.txt",
                "find . -delete",
                "find . -exec rm {} +",
                "find . -execdir rm {} +",
                "find . -ok rm {} +",
                "find . -fprint a.txt",
                "find . -fprint0 a.txt",
                "find . -fprintf a.txt %p",
                "find . -fls a.txt");
    }

    @Test
    void optionsThatRunAnotherProgramAreNotReadOnly() {
        assertNotReadOnly(
                "fd foo -x rm",
                "fd foo -Hx rm",
                "fd foo -X rm",
                "fd foo --exec rm",
                "fd foo --exec-batch=rm",
                "rg --pre ./x foo",
                "rg --pre=./x foo",
                "rg --hostname-bin=./x foo");
    }

    @Test
    void sameNamedProgramOutsideTheSystemDirectoriesIsNotReadOnly() {
        assertNotReadOnly("./ls", "/tmp/ls", "tools/cat a.txt", "/usr/bin/../../tmp/ls", "./git status");
    }

    @Test
    void writingSedCommandsAreNotReadOnly() {
        assertNotReadOnly(
                "sed -i s/a/b/ a.txt",
                "sed -i.bak s/a/b/ a.txt",
                "sed -Ei s/a/b/ a.txt",
                "sed -I '' s/a/b/ a.txt",
                "sed --in-place s/a/b/ a.txt",
                "sed --in-place=.bak s/a/b/ a.txt",
                "sed --in-pl s/a/b/ a.txt",
                "sed p a.txt -i",
                "sed -n 'w b.txt' a.txt",
                "sed 's/a/b/w b.txt' a.txt",
                "sed 's/a/b/e' a.txt",
                "sed '1e touch x' a.txt",
                "sed -n '1p;w b.txt' a.txt",
                "sed -n '1p\nw b.txt' a.txt",
                "sed -f script.sed a.txt",
                "sed -e p -e 'w b.txt' a.txt",
                "sed -ne 'w b.txt' a.txt",
                "sed 'w b.txt' -e p",
                "sed 's|a|b|w b.txt' a.txt",
                "sed 's#a#b#e' a.txt",
                "sed");
    }

    @Test
    void writingGitCommandsAreNotReadOnly() {
        assertNotReadOnly(
                "git config core.hooksPath x",
                "git config --global core.hooksPath x",
                "git config --add core.hooksPath x",
                "git config --unset core.hooksPath",
                "git config --replace-all core.hooksPath x",
                "git config --edit",
                "git config -e",
                "git config edit",
                "git config set core.hooksPath x",
                "git config unset core.hooksPath",
                "git config --remove-section core",
                "git config --file a.txt core.hooksPath x",
                "git config core.fsmonitor '--value=;touch x'",
                "git config core.pager --global",
                "git config core.hooksPath --get",
                "git config -f a.txt core.hooksPath x",
                "git branch --format --list evil",
                "git branch --sort --list evil",
                "git tag --format --list evil",
                "git branch feature",
                "git branch -v feature",
                "git branch -D main",
                "git branch --del main",
                "git branch -m a b",
                "git branch -u origin/main",
                "git branch --edit-description",
                "git tag v1",
                "git tag -d v1",
                "git tag -a v1 -m x",
                "git remote add evil https://example.com/x.git",
                "git remote set-url origin https://example.com/x.git",
                "git remote -v update",
                "git remote remove origin",
                "git remote show https://example.com/x.git",
                "git diff --output=a.txt",
                "git diff --output a.txt",
                "git log -p --outpu=a.txt",
                "git show --ext-diff",
                "git commit -m x",
                "git push",
                "git");
    }

    @Test
    void gitGlobalOptionsThatChangeTheConfigurationAreNotReadOnly() {
        assertNotReadOnly(
                "git -c core.fsmonitor=./x status",
                "git --config-env=core.fsmonitor=X status",
                "git --exec-path=. status",
                "git --git-dir=evil status",
                "git -C evil status");
    }

    @Test
    void dockerGlobalOptionsAndWritesAreNotReadOnly() {
        assertNotReadOnly(
                "docker run alpine",
                "docker --config=evil ps",
                "docker --host=tcp://example.com ps",
                "docker");
    }

    private void assertReadOnly(String... commands) {
        for (var command : commands) {
            assertTrue(BashReadOnlyChecker.isReadOnly(command), () -> "must stay auto-allowed: " + command);
        }
    }

    private void assertNotReadOnly(String... commands) {
        for (var command : commands) {
            assertFalse(BashReadOnlyChecker.isReadOnly(command), () -> "must ask: " + command);
        }
    }
}
