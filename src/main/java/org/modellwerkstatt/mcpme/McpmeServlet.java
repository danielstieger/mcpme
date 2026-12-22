package org.modellwerkstatt.mcpme;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.UnavailableException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
import org.joda.time.LocalDate;
import org.modellwerkstatt.mcpme.auth.IMcpAuth;
import org.modellwerkstatt.mcpme.auth.McpServerAddress;
import org.modellwerkstatt.mcpme.core.AppInstance;
import org.modellwerkstatt.mcpme.core.McpAppLoader;
import org.modellwerkstatt.mcpme.core.UploadStore;
import org.modellwerkstatt.mcpme.tools.ToolHandlers;

import io.modelcontextprotocol.json.McpJsonDefaults;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import reactor.core.scheduler.Schedulers;

/**
 * Einstiegspunkt des MCP-Servers im Tomcat.
 *
 * Beim Start der Webanwendung lädt das Servlet die Anwendung (Init-Parameter wie bei turkuforms:
 * {@code xmlConfigFile} und {@code applicationFqName}) und baut den MCP-Server des SDK auf. Danach
 * reicht es jeden Request an dessen Transport weiter; der Transport ist selbst ein Servlet.
 *
 * Den Weg eines Requests beschreibt {@link #service}. Wie sich jemand anmeldet, weiß das Servlet nicht;
 * das bestimmt die konfigurierte Anmeldung ({@link IMcpAuth}: auth.entraid oder auth.demo).
 */
public class McpmeServlet extends HttpServlet {

    /** Pfad des MCP-Endpunkts innerhalb der Webanwendung. */
    public static final String MCP_ENDPOINT = "/mcp";

    private static final String SERVER_NAME = "mcpme";
    private static final String SERVER_VERSION = "0.1";

    private HttpServletStatelessServerTransport transport;
    private McpStatelessSyncServer mcpServer;
    private McpAppLoader application;
    /** Die Anmeldung aus der Konfiguration der Anwendung; null nur, wenn keine Anwendung konfiguriert ist. */
    private IMcpAuth auth;

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
        String contextPath = config.getServletContext().getContextPath();

        Dux.init("/home/rocketdan/mcpsrv.log");

        try {
            String xmlConfigFile = param(config, "xmlConfigFile");
            String applicationFqName = param(config, "applicationFqName");
            if (xmlConfigFile != null && applicationFqName != null) {
                application = new McpAppLoader(xmlConfigFile, applicationFqName,
                        config.getServletContext().getRealPath("/"), contextPath);
            } else {
                Dux.hl("no application configured (xmlConfigFile / applicationFqName), tools will refuse.");
            }
        } catch (Exception e) {
            log("mcpme: starting the application failed", e);
            Dux.hl("starting the application failed: " + e);
            throw new UnavailableException("mcpme unavailable: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }

        if (application != null) {
            auth = application.getAuth();
            if (auth == null) {
                throw new UnavailableException("mcpme unavailable: no IMcpAuth configured. Add EntraIdMcpAuth "
                        + "(sign-in through Entra ID) or DemoMcpAuth (fixed user, for development) to the "
                        + "configuration.");
            }
            Dux.hl("sign-in through " + auth);
            LocalDate expires = auth.getNullOrCredentialExpirationDate();
            if (expires != null && !expires.isAfter(new LocalDate().plusDays(30))) {
                Dux.hl("WARNING - credentials for " + auth + " will expire at " + expires + "!");
                log("mcpme: credentials for " + auth + " will expire at " + expires);
            }
        }

        // Zustandsloser Transport: Er vergibt keine Mcp-Session-Id und hält nichts zwischen zwei Requests.
        // Was ein Aufruf braucht, trägt er selbst: die Person aus der Anmeldung und, im Handle oder in
        // 'appinstance', die Kennung der Anwendungsinstanz (McpAppLoader.instanceFor).
        transport = HttpServletStatelessServerTransport.builder()
                .messageEndpoint(MCP_ENDPOINT)
                .contextExtractor(McpmeServlet::signedIn)
                .build();
        int idleMinutes = application == null ? 0 : application.getFactory().getAppInstanceIdleMinutes();

        ToolHandlers handlers = new ToolHandlers(application);
        List<SyncToolSpecification> tools = new ArrayList<>();
        for (Tool tool : ToolCatalog.all()) {
            tools.add(SyncToolSpecification.builder()
                    .tool(tool)
                    .callHandler(handlers::call)
                    .build());
        }

        String appInfo = application == null ? "no application" : application.getAppNameAndVersion();
        mcpServer = McpServer.sync(transport)
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .instructions(instructions(appInfo, idleMinutes,
                        application == null ? 0 : application.getFactory().getEmptyAppInstanceIdleMinutes()))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .tools(tools)
                .build();

        // Der Transport ist ein Servlet und braucht dieselbe Konfiguration wie dieses.
        transport.init(config);

        log("mcpme: MCP server ready at " + contextPath + MCP_ENDPOINT + " for " + appInfo);
    }

    /**
     * Der Weg jedes Requests. Tomcat ruft diese Methode für alle Adressen der Webanwendung auf, also für
     * den MCP-Endpunkt /mcp ebenso wie für Adressen, die nur zur Anmeldung gehören.
     *
     * <pre>
     *  Request
     *     |
     *     v
     *  0. Ist es eine Adresse zum Hochladen?  --ja-->  Datei ablegen und ins Feld eintragen, fertig
     *     |  nein
     *     v
     *  1. Gehört die Adresse zur Anmeldung?  --ja-->  die Anmeldung antwortet selbst, fertig
     *     |  nein
     *     v
     *  2. Für welchen Benutzer gilt der Request?  --keiner-->  die Anmeldung hat abgelehnt (401), fertig
     *     |  Benutzername
     *     v
     *  3. Benutzer und Adresse an den Request hängen
     *     |
     *     v
     *  4. MCP-Transport: Protokoll, Tool-Aufruf in einer Anwendungsinstanz dieses Benutzers, Antwort
     * </pre>
     *
     * Die Schritte 1 und 2 erledigt die konfigurierte Anmeldung ({@link IMcpAuth}); das Servlet kennt
     * weder Token noch OAuth. Die Schritte 3 und 4 gelten für jede Art der Anmeldung gleich.
     *
     * Schritt 0 braucht keine Anmeldung: Die Adresse zum Hochladen hat der Server der angemeldeten Person
     * im Zustand eines Upload-Felds genannt, sie ist nicht zu erraten und gilt für eine Datei ({@link #upload}).
     *
     * Beispiel Entra ID, erster Kontakt eines Clients:
     * <ol>
     *   <li>POST /mcp ohne Token: Schritt 2 lehnt mit 401 ab und nennt die Adresse der Angaben.</li>
     *   <li>GET /.well-known/oauth-protected-resource: Schritt 1 antwortet mit den Angaben.</li>
     *   <li>GET /oauth/authorize, POST /oauth/token: Schritt 1 reicht an Entra ID weiter; der Client
     *       hat danach ein Zugriffstoken.</li>
     *   <li>POST /mcp mit Token (initialize): Schritt 2 liefert den Benutzernamen, der Transport antwortet
     *       in Schritt 4. Eine MCP-Session legt er nicht an.</li>
     *   <li>Jeder weitere POST /mcp trägt das Token. Der erste Tool-Aufruf startet in Schritt 4 eine
     *       Anwendungsinstanz für diesen Benutzer (McpAppLoader.instanceFor); spätere Aufrufe desselben
     *       Benutzers finden sie wieder, von welchem Client sie auch kommen.</li>
     * </ol>
     *
     * Beispiel Demo: Schritt 1 antwortet auf die Frage nach Angaben mit 404 (keine Anmeldung nötig),
     * Schritt 2 liefert immer den festen Benutzer.
     */
    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        // Ohne konfigurierte Anwendung gibt es keine Anmeldung; der Transport antwortet, die Tools lehnen ab.
        if (auth == null) {
            transport.service(request, response);
            return;
        }

        // Pfad innerhalb der Webanwendung, etwa "/mcp" oder "/.well-known/oauth-protected-resource".
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        McpServerAddress address = new McpServerAddress(baseUrl(request), MCP_ENDPOINT);

        // 0. Eine Datei für ein Upload-Feld: Die Adresse selbst weist den Absender aus.
        if (path.startsWith(AppInstance.UPLOAD_PATH + "/")) {
            upload(path.substring(AppInstance.UPLOAD_PATH.length() + 1), request, response);
            return;
        }

        // 1. Adressen der Anmeldung (Angaben für Clients, vermittelte Anmeldung) beantwortet sie selbst.
        if (auth.handleOwnPath(path, request, response, address)) {
            return;
        }

        // 2. Für welchen Benutzer der Anwendung gilt der Request? Bei null hat die Anmeldung dem Client
        //    schon geantwortet, etwa mit 401 und dem Hinweis, wo er sich anmeldet.
        String user = auth.authenticate(request, response, address);
        if (user == null) {
            return;
        }

        // 3. Benutzer, Adresse und Name des Clients reisen mit dem Request: Der Transport liest sie in
        //    signedIn() und gibt sie dem Tool-Aufruf mit.
        request.setAttribute(ToolHandlers.USER, user);
        request.setAttribute(ToolHandlers.BASE_URL, address.baseUrl());
        String client = request.getHeader("User-Agent");
        request.setAttribute(ToolHandlers.CLIENT, client == null ? "" : client);

        // 4. Der Transport des MCP-SDK verarbeitet den Request: Er liest die Nachricht, ruft bei einem
        //    Tool-Aufruf ToolHandlers.call und schreibt die Antwort. ToolHandlers holt eine Anwendungsinstanz
        //    des Benutzers aus Schritt 2; welche, sagt der Aufruf. Eine MCP-Session gibt es nicht, und eine
        //    Instanz endet nur nach Leerlauf (McpAppLoader.closeIdleInstances).
        transport.service(request, response);
    }

    /**
     * Nimmt eine Datei für ein Upload-Feld entgegen: PUT oder POST an /upload/&lt;Ticket&gt;/&lt;Dateiname&gt;, die
     * Datei ist der Inhalt des Requests. Das Ticket stammt aus dem Zustand des Felds und gilt einmal.
     *
     * @param ticketAndName der Pfad nach /upload/
     */
    private void upload(String ticketAndName, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"PUT".equals(request.getMethod()) && !"POST".equals(request.getMethod())) {
            response.setHeader("Allow", "PUT, POST");
            uploadAnswer(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Send the file with PUT.");
            return;
        }
        int slash = ticketAndName.indexOf('/');
        String ticket = slash < 0 ? ticketAndName : ticketAndName.substring(0, slash);
        String fileName = slash < 0 ? "" : ticketAndName.substring(slash + 1);
        String invalid = "This upload address is not valid or was already used. Call get_state for a current one.";

        AppInstance instance = application.instanceForUpload(ticket);
        if (instance == null) {
            uploadAnswer(response, HttpServletResponse.SC_NOT_FOUND, invalid);
            return;
        }
        if (fileName.isEmpty()) {
            // Das Ticket bleibt gültig: Der Agent kann denselben Aufruf mit Dateinamen wiederholen.
            uploadAnswer(response, HttpServletResponse.SC_BAD_REQUEST,
                    "The file name is missing. Append it to the address: .../" + ticket + "/<file name>");
            return;
        }
        int maxBytes = application.getFactory().getUploadMaxSize();
        if (request.getContentLengthLong() > maxBytes) {
            uploadAnswer(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                    "The file is larger than the " + maxBytes + " bytes allowed.");
            return;
        }
        try {
            Map<String, Object> result = instance.upload(ticket, fileName, request.getInputStream());
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write(McpJsonDefaults.getMapper().writeValueAsString(result));
        } catch (AppInstance.Refusal e) {
            uploadAnswer(response, HttpServletResponse.SC_NOT_FOUND, invalid);
        } catch (IllegalArgumentException e) {
            uploadAnswer(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() + " Call get_state for a new upload address.");
        } catch (UploadStore.TooLargeException e) {
            uploadAnswer(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                    e.getMessage() + " Call get_state for a new upload address.");
        } catch (IOException e) {
            Dux.hl("storing the uploaded file '" + fileName + "' failed: " + e);
            uploadAnswer(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "The server could not store the file. Call get_state for a new upload address.");
        }
    }

    /** Antwort als Text, damit der Agent sie in der Ausgabe seines HTTP-Aufrufs liest. */
    private static void uploadAnswer(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("text/plain");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(message + "\n");
    }

    /** Adresse der Webanwendung, wie Clients sie sehen: aus der Einstellung PublicUrl oder aus dem Request. */
    private String baseUrl(HttpServletRequest request) {
        String configured = application.getFactory().getPublicUrl();
        if (configured != null) {
            String url = configured.endsWith(MCP_ENDPOINT)
                    ? configured.substring(0, configured.length() - MCP_ENDPOINT.length()) : configured;
            return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        }
        boolean defaultPort = request.getServerPort() == ("https".equals(request.getScheme()) ? 443 : 80);
        return request.getScheme() + "://" + request.getServerName()
                + (defaultPort ? "" : ":" + request.getServerPort()) + request.getContextPath();
    }

    @Override
    public void destroy() {
        try {
            if (mcpServer != null) {
                mcpServer.closeGracefully();
            }
        } finally {
            if (transport != null) {
                transport.destroy();
            }
            if (application != null) {
                application.stop();
            }
            // Reactor (aus dem MCP-SDK) startet je Classloader eigene Scheduler mit Threads, die sonst nach dem
            // Undeploy weiterlaufen und den Classloader der Webanwendung im Speicher halten.
            Schedulers.shutdownNow();
            super.destroy();
        }
    }

    /** Was das Servlet in Schritt 3 an den Request gehängt hat, als Kontext für den Tool-Aufruf. */
    private static McpTransportContext signedIn(HttpServletRequest request) {
        Object user = request.getAttribute(ToolHandlers.USER);
        Object baseUrl = request.getAttribute(ToolHandlers.BASE_URL);
        Object client = request.getAttribute(ToolHandlers.CLIENT);
        if (user == null || baseUrl == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(ToolHandlers.USER, user, ToolHandlers.BASE_URL, baseUrl,
                ToolHandlers.CLIENT, client == null ? "" : client));
    }

    private static String instructions(String appInfo, int idleMinutes, int emptyIdleMinutes) {
        return "This server operates the business application '" + appInfo + "' on behalf of the signed-in person, "
                + "with that person's permissions. "
                + "The application consists of commands. Call get_overview to see which commands can be started. "
                + "A started command stays open under a handle until it is completed or cancelled; several can "
                + "be open at once. Every tool that works in a command takes that handle and returns the "
                + "command's state, without the parts that are unchanged since the last result for that "
                + "command; get_state returns all of it. "
                + "While a command is marked 'mustCompleteFirst', only it can be operated. "
                + "Conclusion actions are the steps that complete or advance the current page of a command "
                + "(in the application's model: page conclusions). "
                + "Open commands live in an appinstance: an instance of the application that runs for the "
                + "signed-in person, with its own open commands. It does not belong to the connection: it is "
                + "still there after a reconnect. Let only one agent at a time operate an appinstance; agents "
                + "that work in parallel, for example subagents, each take one of their own ('agent1', "
                + "'agent2', ...; see get_overview). get_overview names the appinstance under "
                + "'application.appinstance', and every handle begins with that name."
                + " End an appinstance with end_appinstance when the work in it is done."
                + (emptyIdleMinutes <= 0 || emptyIdleMinutes == idleMinutes ? "" : " Without open commands the "
                + "server ends it by itself after " + emptyIdleMinutes + " minutes without a call.")
                + (idleMinutes <= 0 ? "" : " After " + idleMinutes + " minutes without a call the server "
                + "ends an appinstance in any case: open commands are closed and their unsaved changes are lost.");
    }

    /** Init-Parameter; ein nicht ersetzter Platzhalter der web.xml-Vorlage gilt als nicht gesetzt. */
    private static String param(ServletConfig config, String name) {
        String value = config.getInitParameter(name);
        if (value == null || value.isBlank() || value.startsWith("APPLICATION_")) {
            return null;
        }
        return value.trim();
    }
}
