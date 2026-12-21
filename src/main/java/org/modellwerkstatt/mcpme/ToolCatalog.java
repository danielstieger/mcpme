package org.modellwerkstatt.mcpme;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Der feste Satz der Werkzeuge: Namen, Beschreibungen, Eingabeschemata und Kennzeichnung.
 * Er ist für jede Anwendung gleich (docu/mcp-spezifikation.md, Abschnitt "Werkzeuge").
 *
 * Namen und Beschreibungen sind englisch, wie in MCP üblich; sie richten sich an den Agenten.
 */
public final class ToolCatalog {

    public static final String GET_OVERVIEW = "get_overview";
    public static final String DESCRIBE_COMMAND = "describe_command";
    public static final String START_COMMAND = "start_command";
    public static final String GET_STATE = "get_state";
    public static final String GET_ROWS = "get_rows";
    public static final String GET_IMAGE = "get_image";
    public static final String SET_FIELDS = "set_fields";
    public static final String SELECT_ROWS = "select_rows";
    public static final String CONCLUDE = "conclude";
    public static final String CANCEL_COMMAND = "cancel_command";
    public static final String END_APPINSTANCE = "end_appinstance";

    private static final String HANDLE = "Handle of the open command, as listed under 'openCommands', for "
            + "example 'agent1-k7f-c1'.";

    private static final String APPINSTANCE = "Appinstance to work in, 'agent1' to 'agent6' by default. Only for a "
            + "call without 'handle', and only when you use more than one appinstance; a handle names its "
            + "appinstance itself.";

    private ToolCatalog() {
    }

    public static List<Tool> all() {
        List<Tool> tools = new ArrayList<>();

        tools.add(tool(GET_OVERVIEW, "Get overview",
                "Returns the entry points of the application: the commands that can be started right now, "
                        + "with their current labels, and the commands that are already open. Call this first. "
                        + "Open commands live in an appinstance: an instance of the application that runs "
                        + "for the signed-in person, with its own open commands. It does not belong to the "
                        + "connection: it is still there after a reconnect. Only one agent at a time can "
                        + "operate an appinstance. Agents that work in parallel, for example subagents, each "
                        + "take one of their own: they are named 'agent1', 'agent2' and so on, and "
                        + "'application.limits' says how many there are. Tell each subagent its name; it "
                        + "gives the name with every call that has no handle. 'application.appinstance' "
                        + "names the one a result comes from, and every handle begins with that name. "
                        + "End an appinstance with end_appinstance when the work in it is done.",
                readOnly(),
                schema(props(
                        "appinstance", string("Appinstance to work in, 'agent1' to 'agent6' by default; it "
                                + "is started if it does not run yet. Leave it out if you are the only "
                                + "agent: you then work in the only appinstance of the person, and 'agent1' "
                                + "is started if there is none.")),
                        List.of())));

        tools.add(tool(DESCRIBE_COMMAND, "Describe command",
                "Returns what the application documents for the command behind an entry that "
                        + "get_overview or a page offers: 'userDoc', the user documentation. For an entry of "
                        + "the start page that can be started with your own parameter values also "
                        + "'parameters', its parameters in declaration order, and 'tecDoc', the technical "
                        + "documentation; use it before such a start. A command without documentation "
                        + "returns a note.",
                readOnly(),
                schema(props(
                        "entry", string("Identifier of the entry, for example 'menu-2' or 'page-1'."),
                        "handle", string("Handle of the open command whose page offers the entry. Leave it "
                                + "out for an entry of the start page."),
                        "appinstance", string(APPINSTANCE)),
                        List.of("entry"))));

        tools.add(tool(START_COMMAND, "Start command",
                "Starts a command. A command that opens a page gets a handle; the result is its state. "
                        + "A command can also run and be completed at once, without opening a page; the "
                        + "result then shows the command it was started from. "
                        + "A command runs only once with the same parameters: if it is already open, it is "
                        + "not started again, and the result names its handle and returns its state. "
                        + "From the start page: name an entry that get_overview offers. "
                        + "From an open command: give its 'handle' and name an entry that its page offers. "
                        + "An entry is named by 'entry' (its identifier, always unambiguous) or by 'label', "
                        + "which only works if it matches exactly one entry. The command "
                        + "takes its arguments from the entry and from the current row selection. Give 'entry' "
                        + "together with 'label' to make sure the entry is still the one you mean. "
                        + "The application can change a selection at any time: it selects the first row when "
                        + "a table loads, and any command may select other rows. A table then shows "
                        + "'selectionBy': 'application'. An entry that would run on rows you did not select "
                        + "yourself is refused; give 'table' and 'rows' with the call to name the rows. "
                        + "An entry with 'perRow' runs its command once for each selected row when two or "
                        + "more rows are selected, one run after the other; 'runs' is the number of runs a "
                        + "start would make now. Every run is on its own: there is no common transaction, "
                        + "and what earlier runs saved stays saved. 'afterCancelledRun' says whether the "
                        + "remaining rows still run after a run was cancelled, by a problem or by you "
                        + "('continue'), or not ('stop'). The result of such a start carries 'runs': 'ok' "
                        + "lists the rows whose run went through, 'cancelled' the rows whose run the "
                        + "application cancelled, for example because a precondition did not hold, "
                        + "'failed' the rows whose run ended with a technical error, each with its message, "
                        + "and 'notRun' the rows that were not reached; rows are positions in 'table' as "
                        + "they were at the start. After a failed run no further rows run. The result is an "
                        + "error if no run went through or a run failed; a cancelled run alone does not make "
                        + "it one. Do not repeat the whole call after a partial success: start again only "
                        + "for the rows that still need it. Without 'runs' the server could not follow the "
                        + "runs, and the messages come unassigned. "
                        + "With your own values: name an entry of the start page and give 'params', the "
                        + "complete parameter list of its command in declaration order, as describe_command "
                        + "shows it. The list replaces the arguments of the entry.",
                changing(false),
                schema(props(
                        "handle", string("Handle of the open command whose page offers the entry. Leave it "
                                + "out for an entry of the start page."),
                        "entry", string("Identifier of the entry, for example 'start-1', 'menu-2' or 'page-1'."),
                        "label", string("Label of the entry."),
                        "params", array("Complete parameter list for an entry of the start page, in "
                                + "declaration order, in place of the entry's own arguments. "
                                + "Allowed values: integers, strings and null.",
                                Map.of("type", List.of("integer", "string", "null"))),
                        "table", string("Table of the open command whose rows are selected before the command "
                                + "starts."),
                        "rows", array("Positions of the rows to select in 'table' before the command starts.",
                                Map.of("type", "integer")),
                        "appinstance", string(APPINSTANCE)),
                        List.of())));

        tools.add(tool(GET_STATE, "Get state",
                "Returns the complete state of an open command: page, messages, forms with their fields, "
                        + "tables, the commands the page offers, the conclusion actions and the list of open "
                        + "commands. Every changing tool returns the same structure, but leaves out what it "
                        + "already returned for that command and what is the same since: 'unchanged' lists "
                        + "those forms and tables by their identifiers, and 'commands', 'html' or 'charts'. "
                        + "A form in which only some fields changed comes with 'unchangedFields' and "
                        + "those fields only; its other fields are as you last got them. "
                        + "A table whose rows or selection changed comes with 'unchangedRows', without its "
                        + "columns, and with only the rows that are new or different at their position: a "
                        + "row shown replaces the one at that position, positions from 'rowCount' on are "
                        + "gone, and all other rows are as you last got them. What a result neither "
                        + "shows nor lists under 'unchanged' is no longer on the page. Call get_state "
                        + "whenever you do not have the unchanged parts any more, or have never seen them "
                        + "because another agent in the same appinstance got them."
                        + "A result describes one command and names it under 'command': the one the call "
                        + "addressed, or the one it opened. When the call closes a command that was a step "
                        + "within another command, the result describes that other command. When it closes "
                        + "any other command, the result holds only messages and the open commands. "
                        + "Every call names its command, so calls for different open commands can be sent "
                        + "together; the server runs them one after the other. "
                        + "A table row is a list: its position first, then the cell texts in column order. "
                        + "A table shows its first rows, up to 'application.limits.rowsPerTable' of "
                        + "get_overview, and its selected rows; 'rowCount' is the total, get_rows returns "
                        + "the others. 'documents' lists what the application handed over to open during "
                        + "the call: PDF documents and links, each with a URL to fetch. "
                        + "'charts' holds the data of the charts on the page. "
                        + "A field of kind 'file' takes a file: it is not set with set_fields; send the file "
                        + "over HTTP to the url in the field's 'upload' entry. A field of kind 'image' shows "
                        + "a picture; get_image returns it.",
                readOnly(),
                schema(props(
                        "handle", string(HANDLE)),
                        List.of("handle"))));

        tools.add(tool(GET_ROWS, "Get rows",
                "Returns rows of a table of an open command: a range by position, the matches of a text "
                        + "search over the cell texts, or both. A row is a list: its position first, then the "
                        + "cell texts in column order. One call returns at most "
                        + "'application.limits.rowsPerTable' rows (see get_overview).",
                readOnly(),
                schema(props(
                        "handle", string(HANDLE),
                        "table", string("Identifier of the table."),
                        "from", integer("First position of the range (inclusive)."),
                        "to", integer("Last position of the range (inclusive)."),
                        "search", string("Text to search for in the cell texts.")),
                        List.of("handle", "table"))));

        tools.add(tool(GET_IMAGE, "Get image",
                "Returns the picture of an image field (kind 'image') on the page of an open command as image "
                        + "content, so that you can look at it, for example to describe or classify it. "
                        + "Large pictures are scaled down.",
                readOnly(),
                schema(props(
                        "handle", string(HANDLE),
                        "field", string("Identifier of the image field.")),
                        List.of("handle", "field"))));

        tools.add(tool(SET_FIELDS, "Set fields",
                "Sets values of form fields of an open command. Values are given as text in the format "
                        + "the field states. If one of the fields refreshes the page on change, all values are "
                        + "applied first and the page is refreshed once.",
                changing(false),
                schema(props(
                        "handle", string(HANDLE),
                        "fields", object("Field identifier to value.",
                                Map.of("type", List.of("string", "null")))),
                        List.of("handle", "fields"))));

        tools.add(tool(SELECT_ROWS, "Select rows",
                "Sets the row selection of a table of an open command. A table marked 'selectionBy': "
                        + "'application' has a selection you did not make; setting it makes it yours. "
                        + "Dependent tables and forms reload "
                        + "for the new selection, and the commands the page offers become startable or not "
                        + "accordingly. A table or form with 'detailOf' shows the row selected in the table "
                        + "named there, or details of it, and reloads when "
                        + "that selection changes. With two or more rows selected, an entry marked 'perRow' runs once "
                        + "per row (see start_command).",
                changing(false),
                schema(props(
                        "handle", string(HANDLE),
                        "table", string("Identifier of the table."),
                        "rows", array("Positions of the rows to select; an empty list clears the selection.",
                                Map.of("type", "integer"))),
                        List.of("handle", "table", "rows"))));

        tools.add(tool(CONCLUDE, "Conclude",
                "Runs a conclusion action of the current page of an open command, for example saving or "
                        + "moving on to the next page. Field values given in 'fields' are applied first.",
                changing(false),
                schema(props(
                        "handle", string(HANDLE),
                        "action", string("Identifier of the conclusion action, as listed in the state. It is the same every "
                                + "time the same page of the same command is open."),
                        "fields", object("Field identifier to value, applied before the action runs.",
                                Map.of("type", List.of("string", "null")))),
                        List.of("handle", "action"))));

        tools.add(tool(CANCEL_COMMAND, "Cancel command",
                "Cancels an open command and closes it. A command that saves its own data and has unsaved "
                        + "changes is only cancelled with 'discard_changes' set to true; the changes are then "
                        + "lost. A command marked 'mustCompleteFirst' that is a step within another command is "
                        + "closed without that confirmation, and what was entered in it is lost.",
                changing(true),
                schema(props(
                        "handle", string(HANDLE),
                        "discard_changes", bool("Confirms that unsaved changes are discarded.")),
                        List.of("handle"))));

        tools.add(tool(END_APPINSTANCE, "End appinstance",
                "Ends an appinstance: closes its open commands and shuts it down. Call it when your work in "
                        + "the appinstance is done, so that it does not stay behind; a subagent ends its own "
                        + "before it reports back. Commands with unsaved changes are only closed with "
                        + "'discard_changes' set to true; the changes are then lost. Ending is not needed to "
                        + "save anything: what a command saved stays saved. A later call starts the "
                        + "appinstance again, without open commands.",
                changing(true),
                schema(props(
                        "appinstance", string("Appinstance to end, for example 'agent2'. Leave it out if the "
                                + "person has only one."),
                        "discard_changes", bool("Confirms that unsaved changes are discarded.")),
                        List.of())));

        return tools;
    }

    // ---- Bausteine -------------------------------------------------------------------------------

    private static Tool tool(String name, String title, String description, ToolAnnotations annotations,
                             Map<String, Object> inputSchema) {
        return Tool.builder(name, inputSchema)
                .title(title)
                .description(description)
                .annotations(annotations)
                .build();
    }

    private static ToolAnnotations readOnly() {
        return ToolAnnotations.builder()
                .readOnlyHint(true)
                .openWorldHint(false)
                .build();
    }

    private static ToolAnnotations changing(boolean destructive) {
        return ToolAnnotations.builder()
                .readOnlyHint(false)
                .destructiveHint(destructive)
                .idempotentHint(false)
                .openWorldHint(false)
                .build();
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    /** Name und Schema abwechselnd, in der Reihenfolge der Anzeige. */
    private static Map<String, Object> props(Object... nameThenSchema) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int i = 0; i < nameThenSchema.length; i += 2) {
            properties.put((String) nameThenSchema[i], nameThenSchema[i + 1]);
        }
        return properties;
    }

    private static Map<String, Object> string(String description) {
        return typed("string", description);
    }

    private static Map<String, Object> integer(String description) {
        return typed("integer", description);
    }

    private static Map<String, Object> bool(String description) {
        return typed("boolean", description);
    }

    private static Map<String, Object> array(String description, Map<String, Object> items) {
        Map<String, Object> schema = typed("array", description);
        schema.put("items", items);
        return schema;
    }

    private static Map<String, Object> object(String description, Map<String, Object> valueSchema) {
        Map<String, Object> schema = typed("object", description);
        schema.put("additionalProperties", valueSchema);
        return schema;
    }

    private static Map<String, Object> typed(String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", description);
        return schema;
    }
}
