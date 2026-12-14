package org.modellwerkstatt.mcpme.auth.entraid;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joda.time.LocalDate;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
import org.modellwerkstatt.mcpme.auth.IMcpAuth;
import org.modellwerkstatt.mcpme.auth.McpServerAddress;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Anmeldung über Entra ID. Der Server ist dabei ein OAuth Resource Server: Der Client holt sich bei
 * Entra ID ein Zugriffstoken und schickt es mit jedem Request; der Server prüft es (TokenVerifier) und
 * ermittelt daraus den Benutzernamen der Anwendung. Ohne gültiges Token antwortet er mit 401 und nennt
 * dem Client, wo die Angaben zur Anmeldung stehen (RFC 9728).
 *
 * Die Angaben entsprechen EntraIdOAuth2 der Oberflächen: Tenant, Kennung und
 * Geheimnis der App-Registrierung, die Abfrage für den Benutzernamen und das Feld daraus.
 *
 * Der Benutzername kommt wie dort aus einer Abfrage (üblich: Microsoft Graph, /me). Das Token des
 * Clients gilt nur für den MCP-Server; für die Abfrage tauscht der Server es mit dem Geheimnis der
 * App-Registrierung gegen ein Token im Namen derselben Person (On-Behalf-Of). Ist keine Abfrage
 * angegeben, steht der Benutzername unter dem Feldnamen direkt im Token; ein Geheimnis braucht es dann
 * nicht.
 */
public class EntraIdMcpAuth implements IMcpAuth {

    private static final String METADATA_PATH = "/.well-known/oauth-protected-resource";
    /** So lange gilt ein abgefragter Benutzername; ändert er sich in Entra ID, wirkt das erst danach. */
    private static final long USER_VALID_MILLIS = TimeUnit.HOURS.toMillis(8);
    private static final int MAX_KNOWN_USERS = 1000;

    /** Ein abgefragter Benutzername und wann er abgefragt wurde. */
    private record KnownUser(String name, long queriedAt) {
    }

    private final String tokenEndpoint;
    private final String issuer;
    private final String clientId;
    private final String clientSecret;
    private final String scope;
    private final String userInfoEndpoint;
    private final String usernameField;
    private LocalDate expirationDate;
    private boolean relay = true;
    private final TokenVerifier verifier;
    private final OAuthRelay oauthRelay;
    /** Je Person (Tenant und Objekt-ID aus dem Token) der abgefragte Benutzername, damit nicht jeder Request fragt. */
    private final Map<String, KnownUser> knownUsers = new ConcurrentHashMap<>();

    /**
     * @param tenant         Tenant-ID
     * @param client_id      Client-ID der App-Registrierung des MCP-Servers (die mit der verfügbar gemachten API)
     * @param client_secret  ihr Geheimnis; nur nötig, wenn query_url gesetzt ist
     * @param scope_name     Name des Bereichs der API, etwa "access"
     * @param query_url      Abfrage für den Benutzernamen, etwa
     *                       https://graph.microsoft.com/v1.0/me?$select=onPremisesSamAccountName; leer = aus dem Token
     * @param username_field Feld der Antwort beziehungsweise Claim des Tokens mit dem Benutzernamen
     */
    public EntraIdMcpAuth(String tenant, String client_id, String client_secret, String scope_name, String query_url,
                          String username_field) {
        this.tokenEndpoint = "https://login.microsoftonline.com/" + tenant.trim() + "/oauth2/v2.0/token";
        this.issuer = "https://login.microsoftonline.com/" + tenant.trim() + "/v2.0";
        this.clientId = client_id.trim();
        this.clientSecret = client_secret == null ? "" : client_secret.trim();
        this.scope = scope_name.contains("://") ? scope_name.trim() : "api://" + this.clientId + "/" + scope_name.trim();
        this.userInfoEndpoint = query_url == null ? "" : query_url.trim();
        this.usernameField = username_field.trim();
        // Token im Format 2 tragen die Client-ID als Audience, ältere die Anwendungs-ID-URI.
        this.verifier = new TokenVerifier(issuer, List.of(clientId, "api://" + clientId), this::retrieveUser);
        this.oauthRelay = new OAuthRelay(verifier, scope);
    }

    /** Format yyyy-MM-dd, wie bei EntraIdOAuth2. */
    public void setExpirationDate(String val) {
        try {
            expirationDate = new LocalDate(val);
        } catch (Exception e) {
            expirationDate = null;
        }
    }

    public String getExpirationDate() {
        return "" + expirationDate;
    }

    /**
     * Der Server vermittelt Anmeldung und Tokenabruf und lässt den Parameter 'resource' weg (Vorgabe:
     * ein). Ausgeschaltet verweist er Clients direkt an Entra ID.
     */
    public void setRelay(boolean relay) {
        this.relay = relay;
    }

    @Override
    public String getName() {
        return "EntraID";
    }

    @Override
    public LocalDate getNullOrCredentialExpirationDate() {
        return expirationDate;
    }

    /**
     * Zur Anmeldung gehören die Angaben über diese Ressource (RFC 9728) und, wenn eingeschaltet, die
     * vermittelte Anmeldung unter /.well-known/... und /oauth/...
     */
    @Override
    public boolean handleOwnPath(String path, HttpServletRequest request, HttpServletResponse response,
                                 McpServerAddress address) throws IOException {
        if (path.startsWith(METADATA_PATH)) {
            writeResourceMetadata(response, address);
            return true;
        }
        if (path.startsWith("/.well-known/") || path.startsWith(OAuthRelay.PATH)) {
            if (relay) {
                oauthRelay.handle(path, request, response, address);
            } else {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
            return true;
        }
        return false;
    }

    /**
     * Prüft das Zugriffstoken des Requests. Ohne gültiges Token antwortet der Server mit 401 und nennt
     * dem Client, wo die Angaben zur Anmeldung stehen.
     */
    @Override
    public String authenticate(HttpServletRequest request, HttpServletResponse response, McpServerAddress address)
            throws IOException {
        String header = request.getHeader("Authorization");
        String problem = "no access token";
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            try {
                return verifier.userOf(header.substring(7).trim());
            } catch (TokenVerifier.Rejected e) {
                problem = e.getMessage();
                Dux.hl(problem);
            }
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer resource_metadata=\"" + address.baseUrl() + METADATA_PATH
                + "\"" + (header == null ? "" : ", error=\"invalid_token\""));
        response.setContentType("text/plain");
        response.getWriter().write("Sign-in required: " + problem);
        return null;
    }

    /** Angaben für Clients nach RFC 9728: welche Ressource dies ist und wer die Token dafür ausstellt. */
    private void writeResourceMetadata(HttpServletResponse response, McpServerAddress address) throws IOException {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("resource", address.mcpUrl());
        metadata.put("authorization_servers", List.of(relay ? address.baseUrl() : issuer));
        metadata.put("scopes_supported", List.of(scope));
        metadata.put("bearer_methods_supported", List.of("header"));
        response.setContentType("application/json");
        response.getWriter().write(McpJsonDefaults.getMapper().writeValueAsString(metadata));
    }

    /**
     * Der Benutzername der Anwendung für ein geprüftes Token.
     *
     * @param accessToken das Token, wie der Client es geschickt hat
     * @param claims      seine geprüften Angaben
     */
    private String retrieveUser(String accessToken, Map<String, Object> claims) throws IOException {
        if (userInfoEndpoint.isEmpty()) {
            Object value = claims.get(usernameField);
            if (!(value instanceof String name) || name.isBlank()) {
                throw new IOException("The token has no claim '" + usernameField + "'; claims: " + claims.keySet());
            }
            return name.trim();
        }

        // Die Abfrage kostet zwei Aufrufe bei Entra ID. Ihr Ergebnis gilt für die Person, nicht für das Token:
        // Ein neues Token derselben Person fragt nicht neu. Ohne Objekt-ID im Token wird jedes Mal gefragt.
        String person = claims.get("tid") instanceof String tid && claims.get("oid") instanceof String oid
                ? tid + "/" + oid : null;
        long now = System.currentTimeMillis();
        KnownUser known = person == null ? null : knownUsers.get(person);
        if (known != null && now - known.queriedAt() < USER_VALID_MILLIS) {
            return known.name();
        }
        String name = queryUser(accessToken);
        if (person != null) {
            if (knownUsers.size() >= MAX_KNOWN_USERS) {
                knownUsers.values().removeIf(user -> now - user.queriedAt() >= USER_VALID_MILLIS);
            }
            if (knownUsers.size() >= MAX_KNOWN_USERS) {
                knownUsers.clear();
            }
            knownUsers.put(person, new KnownUser(name, now));
        }
        return name;
    }

    /** Fragt den Benutzernamen mit einem Token im Namen derselben Person ab (On-Behalf-Of). */
    private String queryUser(String accessToken) throws IOException {
        URI query = URI.create(userInfoEndpoint);
        String form = "grant_type=" + enc("urn:ietf:params:oauth:grant-type:jwt-bearer")
                + "&client_id=" + enc(clientId)
                + "&client_secret=" + enc(clientSecret)
                + "&assertion=" + enc(accessToken)
                + "&scope=" + enc(query.getScheme() + "://" + query.getHost() + "/.default")
                + "&requested_token_use=on_behalf_of";
        Map<String, Object> token = json(send(HttpRequest.newBuilder(URI.create(tokenEndpoint))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build()));
        if (!(token.get("access_token") instanceof String queryToken)) {
            throw new IOException("Did not receive a token for the user query: " + token.get("error") + " "
                    + token.get("error_description"));
        }

        Map<String, Object> user = json(send(HttpRequest.newBuilder(query)
                .header("Authorization", "Bearer " + queryToken).GET().build()));
        Object value = user.get(usernameField);
        if (!(value instanceof String name) || name.isBlank()) {
            throw new IOException("The field " + usernameField + " was not found or is empty in the answer of "
                    + userInfoEndpoint + "; fields: " + user.keySet());
        }
        return name.trim();
    }

    private static String send(HttpRequest request) throws IOException {
        try {
            return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static Map<String, Object> json(String text) throws IOException {
        return McpJsonDefaults.getMapper().readValue(text, new TypeRef<Map<String, Object>>() {
        });
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return getName() + " " + issuer;
    }
}
