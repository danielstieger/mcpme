package org.modellwerkstatt.mcpme.tools;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
import org.modellwerkstatt.mcpme.ToolCatalog;
import org.modellwerkstatt.mcpme.core.AppInstance;
import org.modellwerkstatt.mcpme.core.ImageStore;
import org.modellwerkstatt.mcpme.core.McpAppLoader;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Führt die Werkzeugaufrufe aus: ordnet den Aufruf der Anwendungsinstanz seiner MCP-Session zu und
 * bildet aus deren Antwort das Ergebnis für den Agenten.
 */
public class ToolHandlers {

    private final McpAppLoader application;

    /** @param application die gestartete Anwendung, oder null, wenn das WAR ohne Anwendung läuft */
    public ToolHandlers(McpAppLoader application) {
        this.application = application;
    }

    /** Längste Antwort, die TraceCalls vollständig ins Protokoll schreibt; ein Zustand hat leicht 25 KB. */
    private static final int TRACE_MAX_CHARS = 2000;

    public CallToolResult call(McpSyncServerExchange exchange, CallToolRequest request) {
        if (application == null || !application.getFactory().isTraceCalls()) {
            return dispatch(exchange, request);
        }
        long start = System.currentTimeMillis();
        CallToolResult result = dispatch(exchange, request);
        Dux.hl(exchange.sessionId() + " > " + request.name() + " " + traceJson(request.arguments())
                + "\n" + exchange.sessionId() + " < " + (System.currentTimeMillis() - start) + " ms "
                + (Boolean.TRUE.equals(result.isError()) ? "ERROR " : "") + traceText(result));
        return result;
    }

    private static String traceJson(Map<String, Object> arguments) {
        try {
            return McpJsonDefaults.getMapper().writeValueAsString(arguments == null ? Map.of() : arguments);
        } catch (IOException e) {
            return String.valueOf(arguments);
        }
    }

    /** Die Textinhalte der Antwort, gekürzt; von Bildern nur der Typ, nicht die Daten. */
    private static String traceText(CallToolResult result) {
        StringBuilder text = new StringBuilder();
        if (result.content() != null) {
            for (McpSchema.Content content : result.content()) {
                if (content instanceof McpSchema.TextContent part) {
                    text.append(part.text());
                } else if (content instanceof McpSchema.ImageContent image) {
                    text.append(" [image ").append(image.mimeType()).append("]");
                } else {
                    text.append(" [").append(content.type()).append("]");
                }
            }
        }
        if (text.length() <= TRACE_MAX_CHARS) {
            return text.toString();
        }
        return text.substring(0, TRACE_MAX_CHARS) + " ... (" + text.length() + " chars)";
    }

    private CallToolResult dispatch(McpSyncServerExchange exchange, CallToolRequest request) {
        String tool = request.name();
        try {
            if (application == null) {
                return error("This server has no application configured.");
            }
            AppInstance instance = application.instanceFor(exchange.sessionId(), harnessOf(exchange));

            Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();
            String handle = (String) args.get("handle");
            switch (tool) {
                case ToolCatalog.GET_OVERVIEW:
                    return result(instance.overview());
                case ToolCatalog.GET_STATE:
                    return result(instance.state(handle));
                case ToolCatalog.START_COMMAND:
                    return result(startCommand(instance, args));
                case ToolCatalog.DESCRIBE_COMMAND:
                    return result(describeCommand(instance, args));
                case ToolCatalog.GET_ROWS:
                    return result(instance.rows(handle, (String) args.get("table"), integer(args, "from"), integer(args, "to"),
                            (String) args.get("search")));
                case ToolCatalog.GET_IMAGE:
                    return image((String) args.get("field"), instance.image(handle, (String) args.get("field")));
                case ToolCatalog.SELECT_ROWS:
                    return result(instance.selectRows(handle, (String) args.get("table"), positions(args.get("rows"))));
                case ToolCatalog.SET_FIELDS:
                    return result(instance.setFields(handle, map(args, "fields")));
                case ToolCatalog.CONCLUDE:
                    return result(instance.conclude(handle, (String) args.get("action"), map(args, "fields")));
                case ToolCatalog.CANCEL_COMMAND:
                    return result(instance.cancel(handle, Boolean.TRUE.equals(args.get("discard_changes"))));
                default:
                    return error("Tool '" + tool + "' is not implemented yet.");
            }

        } catch (AppInstance.Refusal e) {
            return error(e.getMessage());

        } catch (AppInstance.LoginRefusedException e) {
            return error("Sign-in refused by the application: " + e.getMessage());

        } catch (Exception e) {
            // Unerwartet: vollständig ins Protokoll, knapp an den Agenten.
            StringWriter trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            Dux.hl("tool '" + tool + "' failed in session " + exchange.sessionId() + "\n" + trace);
            return error("Tool '" + tool + "' failed: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " - " + e.getMessage()));
        }
    }

    private static String harnessOf(McpSyncServerExchange exchange) {
        McpSchema.Implementation client = exchange.getClientInfo();
        if (client == null) {
            return "";
        }
        String name = client.name() == null ? "" : client.name();
        String version = client.version() == null ? "" : client.version();
        return (name + " " + version).trim();
    }

    private static AppInstance.Outcome describeCommand(AppInstance instance, Map<String, Object> args) {
        String entry = (String) args.get("entry");
        String command = (String) args.get("command");
        if (entry != null) {
            return instance.describeEntry((String) args.get("handle"), entry);
        }
        if (command == null) {
            throw new AppInstance.Refusal("Name the command: 'entry' (with 'handle' for an entry of a page) or "
                    + "'command', the fully qualified name.");
        }
        return instance.describeCommand(command);
    }

    @SuppressWarnings("unchecked")
    private static AppInstance.Outcome startCommand(AppInstance instance, Map<String, Object> args) {
        String entry = (String) args.get("entry");
        String label = (String) args.get("label");
        String command = (String) args.get("command");
        if (args.get("params") != null) {
            if (command == null) {
                throw new AppInstance.Refusal("A direct start with 'params' needs 'command', the fully qualified name.");
            }
            return instance.startDirect(command, (List<Object>) args.get("params"));
        }
        if (entry == null && label == null && command == null) {
            throw new AppInstance.Refusal("Name what to start: 'entry', 'label' or 'command'.");
        }
        return instance.startFromContext((String) args.get("handle"), entry, label, command, (String) args.get("table"),
                args.get("rows") == null ? null : positions(args.get("rows")));
    }

    private static Integer integer(Map<String, Object> args, String name) {
        Object value = args.get(name);
        return value == null ? null : ((Number) value).intValue();
    }

    private static List<Integer> positions(Object value) {
        List<Integer> positions = new ArrayList<>();
        for (Object item : (List<?>) value) {
            positions.add(((Number) item).intValue());
        }
        return positions;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> args, String name) {
        Object value = args.get(name);
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    /** Dasselbe Ergebnis strukturiert und als JSON-Text, für Clients, die nur Text auswerten. */
    private static CallToolResult result(AppInstance.Outcome outcome) throws IOException {
        return CallToolResult.builder()
                .structuredContent(outcome.state)
                .addTextContent(McpJsonDefaults.getMapper().writeValueAsString(outcome.state))
                .isError(outcome.error)
                .build();
    }

    /** Das Bild als Bildinhalt, davor ein Text, der sagt, was es ist. */
    private static CallToolResult image(String field, ImageStore.Image image) throws IOException {
        Map<String, Object> about = new LinkedHashMap<>();
        about.put("field", field);
        about.put("file", image.fileName());
        if (image.width() > 0) {
            about.put("width", image.width());
            about.put("height", image.height());
        }
        if (image.scaledDown()) {
            about.put("note", "Scaled down; the stored picture is larger.");
        }
        return CallToolResult.builder()
                .addTextContent(McpJsonDefaults.getMapper().writeValueAsString(about))
                .addContent(McpSchema.ImageContent.builder(
                        Base64.getEncoder().encodeToString(image.data()), image.mimeType()).build())
                .build();
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder()
                .addTextContent(message)
                .isError(true)
                .build();
    }
}
