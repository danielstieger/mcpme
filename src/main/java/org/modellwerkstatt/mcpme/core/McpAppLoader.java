package org.modellwerkstatt.mcpme.core;

import org.modellwerkstatt.dataux.runtime.genspecification.IGenAppUiModule;
import org.modellwerkstatt.dataux.runtime.telemetrics.AppJmxRegistration;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
import org.modellwerkstatt.dataux.runtime.toolkit.IToolkit_UiFactory;
import org.modellwerkstatt.manmap.runtime.IM3DatabaseDescription;
import org.modellwerkstatt.objectflow.runtime.MoVersion;
import org.modellwerkstatt.mcpme.auth.IMcpAuth;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.ClassPathXmlApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Die Anwendung im Serverprozess: einmal je Webanwendung. Lädt die Spring-Konfiguration, erzeugt das
 * Anwendungsmodul und verwaltet die Anwendungsinstanzen der MCP-Sessions.
 *
 * Der Start folgt TurkuServlet.servletInitialized() von turkuforms, ohne Vaadin.
 */
public class McpAppLoader {

    private final String applicationFqName;
    private final String serverName;
    private final String deployedVersion;

    private final AbstractApplicationContext springContext;
    private final IGenAppUiModule appUiModule;
    private final McpAppFactory factory;
    private final AppJmxRegistration jmxRegistration;

    private final Map<String, AppInstance> instances = new ConcurrentHashMap<>();
    private final Map<String, String> signedInUsers = new ConcurrentHashMap<>();
    /** Je Session die Adresse der Webanwendung, wie der Client sie sieht. */
    private final Map<String, String> baseUrls = new ConcurrentHashMap<>();
    /** MCP-Sessions, deren Instanz wegen Leerlaufs beendet wurde, mit dem Zeitpunkt. */
    private final Map<String, Long> idleClosed = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sweeper;

    /**
     * @param xmlConfigFile     Spring-Konfiguration der Anwendung auf dem Klassenpfad (aus der OFXConfig)
     * @param applicationFqName Klasse des AppUI Module
     * @param realPath          Verzeichnis der Webanwendung; trägt nach "##" die bereitgestellte Version
     * @param contextPath       Pfad der Webanwendung im Tomcat
     */
    public McpAppLoader(String xmlConfigFile, String applicationFqName, String realPath, String contextPath)
            throws Exception {
        this.applicationFqName = applicationFqName;
        this.serverName = System.getProperty("server.instancename", "local");
        this.deployedVersion = versionFromPath(realPath);

        // Die generierte Konfiguration verweist auf ${MOWARE_APP_PROPPATH}; ohne Wert scheitert das Laden.
        if (System.getProperty("MOWARE_APP_PROPPATH") == null && System.getenv("MOWARE_APP_PROPPATH") == null) {
            String fallback = System.getProperty("catalina.base", System.getProperty("user.home")) + "/conf";
            System.setProperty("MOWARE_APP_PROPPATH", fallback);
            Dux.hl("MOWARE_APP_PROPPATH is not set, using " + fallback);
        }

        jmxRegistration = new AppJmxRegistration(applicationFqName,
                deployedVersion == null ? "mcp" : deployedVersion, realPath, contextPath);

        springContext = new ClassPathXmlApplicationContext(xmlConfigFile);

        Class<?> appClass = getClass().getClassLoader().loadClass(applicationFqName);
        appUiModule = (IGenAppUiModule) springContext.getAutowireCapableBeanFactory().createBean(appClass);
        String nameAndVersion = appUiModule.getShortAppName() + " " + appUiModule.getApplicationVersion();

        IToolkit_UiFactory configured = springContext.getBean(IToolkit_UiFactory.class);
        if (!(configured instanceof McpAppFactory)) {
            throw new IllegalStateException("The configuration " + xmlConfigFile + " declares "
                    + configured.getClass().getName() + " as app factory; the MCP server needs "
                    + McpAppFactory.class.getName() + ".");
        }
        factory = (McpAppFactory) configured;

        springContext.getBean(IM3DatabaseDescription.class).setSessionInfo(nameAndVersion + " " + serverName);
        factory.getEventBus().setSysInfo(factory.getMowarePlatform() + " " + serverName + ": " + nameAndVersion
                + " (" + AppInstance.DEVICE_NAME + ")");

        String version = deployedVersion == null ? appUiModule.getApplicationVersion() : deployedVersion.replace("_", ".");
        jmxRegistration.registerAppTelemetrics(factory, applicationFqName, appUiModule.getShortAppName(), version,
                MoVersion.MOWARE_PLUGIN_VERSION, serverName);
        if (factory.isAutoParDeploymentForwardGracefully()) {
            jmxRegistration.enableAutoForwardGracefully();
        }

        sweeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcpme-session-sweeper");
            thread.setDaemon(true);
            return thread;
        });
        sweeper.scheduleWithFixedDelay(this::closeIdleInstances, 1, 1, TimeUnit.MINUTES);

        Dux.hl(nameAndVersion + " (" + applicationFqName + ") ready on " + contextPath);
    }

    public McpAppFactory getFactory() {
        return factory;
    }

    public String getAppNameAndVersion() {
        return appUiModule.getShortAppName() + " " + appUiModule.getApplicationVersion();
    }

    /**
     * Liefert die Anwendungsinstanz der MCP-Session und legt sie beim ersten Aufruf an.
     *
     * @param harness Name und Version des MCP-Clients
     */
    public AppInstance instanceFor(String sessionId, String harness) {
        AppInstance instance = instances.computeIfAbsent(sessionId, id -> {
            String user = signedInUsers.get(id);
            if (user == null) {
                throw new IllegalStateException("No signed-in person for this session.");
            }
            AppInstance created = new AppInstance(id, user, harness, factory, appUiModule, jmxRegistration, serverName);
            if (idleClosed.remove(id) != null) {
                // Der Client arbeitet in seiner MCP-Session weiter; der Agent muss erfahren, dass die Commands weg sind.
                created.replacesEarlierInstance("it was idle for more than " + factory.getSessionIdleMinutes()
                        + " minutes");
            }
            return created;
        });
        instance.setBaseUrl(baseUrls.get(sessionId));
        return instance;
    }

    /** Die Instanz, die diese Adresse zum Hochladen ausgegeben hat, oder null. */
    public AppInstance instanceForUpload(String ticket) {
        for (AppInstance instance : instances.values()) {
            if (instance.hasUploadTicket(ticket)) {
                return instance;
            }
        }
        return null;
    }

    /** Die Anmeldung aus der Konfiguration, oder null, wenn keine konfiguriert ist. */
    public IMcpAuth getAuth() {
        Map<String, IMcpAuth> providers = springContext.getBeansOfType(IMcpAuth.class);
        if (providers.size() > 1) {
            throw new IllegalStateException("More than one IMcpAuth configured: " + providers.keySet());
        }
        return providers.isEmpty() ? null : providers.values().iterator().next();
    }

    /**
     * Bindet eine MCP-Session an die Person, die die Anmeldung festgestellt hat. Eine Session gehört für ihre ganze
     * Dauer einer Person.
     *
     * @param baseUrl Adresse der Webanwendung, wie der Client sie in diesem Request sieht
     * @return false, wenn die Session schon einer anderen Person gehört
     */
    public boolean bindUser(String sessionId, String user, String baseUrl) {
        String bound = signedInUsers.putIfAbsent(sessionId, user);
        if (bound != null && !bound.equals(user)) {
            return false;
        }
        baseUrls.put(sessionId, baseUrl);
        return true;
    }

    /** Fährt die Instanz einer MCP-Session herunter, falls es eine gibt. */
    public void closeInstance(String sessionId) {
        idleClosed.remove(sessionId);
        closeInstanceKeepingSession(sessionId);
    }

    private void closeInstanceKeepingSession(String sessionId) {
        signedInUsers.remove(sessionId);
        baseUrls.remove(sessionId);
        AppInstance instance = instances.remove(sessionId);
        if (instance != null) {
            shutdownQuietly(instance);
        }
    }

    private void closeIdleInstances() {
        long idleLimit = TimeUnit.MINUTES.toMillis(factory.getSessionIdleMinutes());
        long now = System.currentTimeMillis();
        for (AppInstance instance : new ArrayList<>(instances.values())) {
            if (now - instance.getLastUsedMillis() > idleLimit) {
                Dux.hl("session " + instance.getSessionId() + " idle for more than "
                        + factory.getSessionIdleMinutes() + " minutes");
                closeInstanceKeepingSession(instance.getSessionId());
                idleClosed.put(instance.getSessionId(), now);
            }
        }
        // Eine Session, die nach dem Leerlauf nicht wiederkommt, wird nach einem Tag vergessen.
        idleClosed.values().removeIf(closedAt -> now - closedAt > TimeUnit.DAYS.toMillis(1));
    }

    /** Prozessende: alle Instanzen, Event-Bus, Monitoring, Datenbankverbindungen, Spring-Kontext. */
    public void stop() {
        sweeper.shutdownNow();
        List<AppInstance> open = new ArrayList<>(instances.values());
        instances.clear();
        for (AppInstance instance : open) {
            shutdownQuietly(instance);
        }
        try {
            factory.getEventBus().close();
        } catch (RuntimeException e) {
            Dux.hl("closing the event bus failed: " + e);
        }
        try {
            jmxRegistration.gcClean();
        } catch (RuntimeException e) {
            Dux.hl("unregistering telemetrics failed: " + e);
        }
        // Schließt auch die DataSource, sofern die Konfiguration eine destroy-method nennt.
        springContext.close();
        Dux.hl(applicationFqName + " stopped");
    }

    private static void shutdownQuietly(AppInstance instance) {
        try {
            instance.shutdown();
        } catch (RuntimeException e) {
            Dux.hl("shutting down session " + instance.getSessionId() + " failed: " + e);
        }
    }

    private static String versionFromPath(String realPath) {
        if (realPath == null) {
            return null;
        }
        int start = realPath.indexOf("##");
        if (start < 0 || realPath.length() <= start + 2) {
            return null;
        }
        String version = realPath.substring(start + 2);
        while (version.endsWith("/") || version.endsWith("\\")) {
            version = version.substring(0, version.length() - 1);
        }
        return version.isEmpty() ? null : version;
    }
}
