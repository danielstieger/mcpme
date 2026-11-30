package org.modellwerkstatt.mcpme.auth.entraid;

import io.modelcontextprotocol.json.McpJsonDefaults;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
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

/**
 * Vermittelte Anmeldung: Der Server nennt sich dem Client als Stelle für die Anmeldung und reicht
 * Anmeldung und Tokenabruf an Entra ID weiter, ohne den Parameter 'resource'. Entra ID lehnt diesen
 * Parameter ab, wenn er nicht der Anwendungs-ID-URI entspricht (AADSTS9010010); MCP-Clients schicken
 * dort aber die Adresse des MCP-Endpunkts.
 *
 * Der Server stellt selbst nichts aus und sieht kein Kennwort; die Token kommen von Entra ID.
 */
final class OAuthRelay {

    static final String PATH = "/oauth";

    private final TokenVerifier verifier;
    private final String scope;

    OAuthRelay(TokenVerifier verifier, String scope) {
        this.verifier = verifier;
        this.scope = scope;
    }

    /**
     * @param path "/.well-known/..." (Angaben über die Stelle für die Anmeldung), "/oauth/authorize" oder
     *             "/oauth/token"
     */
    void handle(String path, HttpServletRequest request, HttpServletResponse response, McpServerAddress address)
            throws IOException {
        try {
            Map<String, Object> issuer = verifier.issuerMetadata();
            String base = address.baseUrl();
            if (path.startsWith("/.well-known/")) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("issuer", base);
                metadata.put("authorization_endpoint", base + PATH + "/authorize");
                metadata.put("token_endpoint", base + PATH + "/token");
                metadata.put("response_types_supported", List.of("code"));
                metadata.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
                metadata.put("code_challenge_methods_supported", List.of("S256"));
                // "client_secret_post": für App-Registrierungen mit Geheimnis (Plattform „Web“). Der Client
                // schickt es im Formular mit, das Relay reicht es wie alle Parameter weiter. Kein
                // "client_secret_basic": den Authorization-Header reicht das Relay nicht weiter.
                metadata.put("token_endpoint_auth_methods_supported", List.of("none", "client_secret_post"));
                // Clients erreichen diese Angaben unter dem Pfad der Webanwendung nur als OpenID-Konfiguration
                // und verlangen dann deren Pflichtangaben.
                metadata.put("jwks_uri", issuer.get("jwks_uri"));
                metadata.put("subject_types_supported", List.of("public"));
                metadata.put("id_token_signing_alg_values_supported", List.of("RS256"));
                if (scope != null) {
                    metadata.put("scopes_supported", List.of(scope));
                }
                response.setContentType("application/json");
                response.getWriter().write(McpJsonDefaults.getMapper().writeValueAsString(metadata));

            } else if (path.equals(PATH + "/authorize")) {
                response.sendRedirect(issuer.get("authorization_endpoint") + "?" + formWithoutResource(request));

            } else if (path.equals(PATH + "/token") && "POST".equals(request.getMethod())) {
                HttpResponse<String> answer = HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(URI.create((String) issuer.get("token_endpoint")))
                                .header("Content-Type", "application/x-www-form-urlencoded")
                                .POST(HttpRequest.BodyPublishers.ofString(formWithoutResource(request)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                if (answer.statusCode() != 200) {
                    Dux.hl("mcpme: issuer refused the token request: " + answer.statusCode() + " " + answer.body());
                }
                response.setStatus(answer.statusCode());
                response.setContentType("application/json");
                response.setHeader("Cache-Control", "no-store");
                response.getWriter().write(answer.body());

            } else {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            Dux.hl("mcpme: relaying the sign-in failed: " + e);
            response.sendError(HttpServletResponse.SC_BAD_GATEWAY, "The issuer could not be reached.");
        }
    }

    /** Die Parameter des Requests als Formulartext, ohne 'resource'. */
    private static String formWithoutResource(HttpServletRequest request) {
        StringBuilder form = new StringBuilder();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            if ("resource".equals(parameter.getKey())) {
                continue;
            }
            for (String value : parameter.getValue()) {
                form.append(form.length() == 0 ? "" : "&")
                        .append(URLEncoder.encode(parameter.getKey(), StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        }
        return form.toString();
    }
}
