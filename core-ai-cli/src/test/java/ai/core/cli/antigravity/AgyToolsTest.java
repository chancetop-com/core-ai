package ai.core.cli.antigravity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgyToolsTest {
    private static void assertMapped(String tool, String arguments, String name, String input) {
        var call = AgyTools.toFunctionCall(FakeAgy.json("{'toolCallId':'1','name':'" + name + "','title':'Title','rawInput':" + input + "}"));
        assertEquals(tool, call.function.name);
        assertEquals(FakeAgy.json(arguments).toString(), call.function.arguments);
    }

    @Test
    void mapsToTheToolThatDoesTheSame() {
        assertMapped("read_file", "{'file_path':'/w/a'}", "read_file", "{'Path':'/w/a'}");
        assertMapped("write_file", "{'file_path':'/w/a','content':'x'}", "write_to_file", "{'TargetFile':'/w/a','CodeContent':'x'}");
        assertMapped("write_file", "{'file_path':'/w/a','content':'x'}", "edit_file", "{'Path':'/w/a','Replacement':'x'}");
        assertMapped("edit_file", "{'file_path':'/w/a','old_string':'x','new_string':''}", "edit_file",
                "{'Path':'/w/a','Edits':[{'Target':'x','Replacement':''}]}");
        assertMapped("edit_file", "{'file_path':'/w/a','edits':[{'old_string':'a','new_string':'b'},{'old_string':'c','new_string':'d'}]}", "edit_file",
                "{'Path':'/w/a','Edits':[{'Target':'a','Replacement':'b'},{'Target':'c','Replacement':'d'}]}");
        assertMapped("web_search", "{'query':'q'}", "search_web", "{'Query':'q'}");
    }

    @Test
    void keepsWhatItDoesNotKnowVisible() {
        assertMapped("run_bash_command", "{'command':'ls','other':{'path':'x','Unsandboxed':true}}", "run_command",
                "{'CommandLine':'ls','path':'x','Unsandboxed':true,'WaitMsBeforeAsync':1}");
        assertMapped("run_bash_command", "{'command':'npm run dev','description':'Start dev server','is_daemon':true}", "run_command",
                "{'CommandLine':'npm run dev','toolSummary':'Start dev server','IsDaemon':true,'WaitMsBeforeAsync':500}");
        assertMapped("run_bash_command", "{'command':'ls'}", "run_command",
                "{'CommandLine':'ls','IsDaemon':false,'WaitMsBeforeAsync':5000}");
        assertMapped("run_command", "{'Script':'ls'}", "run_command", "{'Script':'ls'}");
        assertMapped("call_mcp_tool", "{'ServerName':'s'}", "call_mcp_tool", "{'ServerName':'s'}");
        assertMapped("Title", "{}", "", "{}");
    }
}
