package org.modellwerkstatt.mcpme.auth.demo;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joda.time.LocalDate;
import org.modellwerkstatt.mcpme.auth.IMcpAuth;
import org.modellwerkstatt.mcpme.auth.McpServerAddress;

import java.io.IOException;

/**
 * Keine Anmeldung: Jeder Request gilt für denselben, fest konfigurierten Benutzer der Anwendung. Wer den
 * Server erreicht, arbeitet mit dessen Rechten. Nur für Entwicklung, Tests und Vorführungen.
 */
public class DemoMcpAuth implements IMcpAuth {

    private final String user;

    /**
     * @param user Benutzername der Anwendung, unter dem alle Anwendungsinstanzen laufen
     */
    public DemoMcpAuth(String user) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("DemoMcpAuth needs a user name.");
        }
        this.user = user.trim();
    }

    @Override
    public String getName() {
        return "Demo";
    }

    @Override
    public LocalDate getNullOrCredentialExpirationDate() {
        return null;
    }

    /**
     * Clients fragen vor dem ersten Aufruf nach Angaben zur Anmeldung. Die Antwort 404 sagt ihnen, dass
     * es hier keine gibt.
     */
    @Override
    public boolean handleOwnPath(String path, HttpServletRequest request, HttpServletResponse response,
                                 McpServerAddress address) throws IOException {
        if (path.startsWith("/.well-known/")) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return true;
        }
        return false;
    }

    @Override
    public String authenticate(HttpServletRequest request, HttpServletResponse response, McpServerAddress address) {
        return user;
    }

    @Override
    public String toString() {
        return getName() + " (NO sign-in, every appinstance runs as user '" + user + "'; for development only)";
    }
}
