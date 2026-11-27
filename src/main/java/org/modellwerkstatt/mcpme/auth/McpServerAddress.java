package org.modellwerkstatt.mcpme.auth;

/**
 * Die Adressen des Servers, wie Clients sie sehen. Die Anmeldung braucht sie für Verweise an den Client.
 *
 * @param baseUrl     Adresse der Webanwendung ohne Schrägstrich am Ende, etwa http://host:8180/simpleone
 * @param mcpEndpoint Pfad des MCP-Endpunkts darin, etwa /mcp
 */
public record McpServerAddress(String baseUrl, String mcpEndpoint) {

    /** Vollständige Adresse des MCP-Endpunkts. */
    public String mcpUrl() {
        return baseUrl + mcpEndpoint;
    }
}
