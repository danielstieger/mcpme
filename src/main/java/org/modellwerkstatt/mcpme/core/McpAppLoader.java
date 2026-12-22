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

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Die Anwendung im Serverprozess: einmal je Webanwendung. Lädt die Spring-Konfiguration, erzeugt das
 * Anwendungsmodul und verwaltet die Anwendungsinstanzen der angemeldeten Personen.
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

    /** So heißen die Anwendungsinstanzen einer Person: agent1 bis agent<MaxAppInstancesPerUser>. */
    private static final Pattern APPINSTANCE = Pattern.compile("agent([1-9]\\d*)");

    /**
     * Ein Handle, wie McpMainWindow es vergibt: Name der Anwendungsinstanz, zufälliges Stück, Zähler, etwa
     * agent1-k7f-c1qf. Am zufälligen Stück erkennt der Server ein Handle einer früheren Instanz gleichen Namens.
     */
    private static final Pattern HANDLE = Pattern.compile("((agent[1-9]\\d*)-[a-z0-9]+)-c\\d+[a-z]{2}");
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Die Anwendungsinstanzen, je Person und Name (Schlüssel: Benutzername, Schrägstrich, agent<n>). Eine
     * Instanz gehört der Person, nicht einer Verbindung: Sie übersteht, dass der Client sich neu verbindet.
     */
    private final Map<String, AppInstance> instances = new ConcurrentHashMap<>();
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
            Thread thread = new Thread(runnable, "mcpme-appinstance-sweeper");
            thread.setDaemon(true);
            return thread;
        });
        sweeper.scheduleWithFixedDelay(this::closeIdleInstances, 1, 1, TimeUnit.MINUTES);

        Dux.hl(nameAndVersion + " (" + applicationFqName + ") ready on " + contextPath);
    }

    public McpAppFactory getFactory() {
        return factory;
    }

    /**
     * Meldet einen Werkzeugaufruf als Ereignis "application log" am MBean ApplicationTelemetrics, wie turkuforms
     * seine Requests.
     *
     * @param clientAndDuration wer gerufen hat und wie lange es dauerte
     * @param userAndCall       für wen, welches Werkzeug, worauf
     */
    public void logCall(String clientAndDuration, String userAndCall) {
        jmxRegistration.getAppTelemetrics().applicationLog(clientAndDuration, userAndCall);
    }

    public String getAppNameAndVersion() {
        return appUiModule.getShortAppName() + " " + appUiModule.getApplicationVersion();
    }

    /**
     * Liefert die Anwendungsinstanz, in der ein Werkzeugaufruf arbeitet. Ein Handle nennt sie selbst; ohne Handle
     * gilt 'appinstance', und eine so genannte Instanz startet, wenn es sie noch nicht gibt. Ohne beides gilt die
     * einzige Instanz der Person, und hat sie keine, startet agent1.
     *
     * @param user        Benutzername, den die Anmeldung für diesen Aufruf festgestellt hat
     * @param baseUrl     Adresse der Webanwendung, wie der Client sie in diesem Aufruf sieht
     * @param harness     wie sich der MCP-Client nennt
     * @param appInstance Name der Instanz, agent1 bis agent<MaxAppInstancesPerUser>, oder null
     * @param handle      Handle des Commands, den der Aufruf nennt, oder null
     * @throws AppInstance.Refusal wenn die Instanz des Handles beendet ist, der Name nicht gilt, oder die Person
     *                             mehrere Instanzen hat und keine nennt
     */
    public AppInstance instanceFor(String user, String baseUrl, String harness, String appInstance, String handle) {
        if (user == null) {
            throw new IllegalStateException("No signed-in person for this call.");
        }
        Matcher ofHandle = handle == null ? null : HANDLE.matcher(handle.trim().toLowerCase());
        boolean byHandle = ofHandle != null && ofHandle.matches();
        String wanted = byHandle ? ofHandle.group(2)
                : appInstance == null || appInstance.isBlank() ? null : appInstance.trim().toLowerCase();

        List<AppInstance> own = instancesOf(user);
        AppInstance instance;
        if (wanted == null) {
            if (own.size() > 1) {
                // Ein Handle ohne Namen führt zu keiner Instanz; 'appinstance' kennt ein solches Werkzeug nicht.
                throw new AppInstance.Refusal("You have " + own.size() + " appinstances: "
                        + describe(own) + ". " + (handle == null || handle.isBlank()
                        ? "Name the one to work in with 'appinstance'."
                        : "'" + handle.trim() + "' is not a handle of one of them; a handle begins with its "
                        + "appinstance, like '" + own.get(0).getHandleTag() + "-…'."));
            }
            instance = own.isEmpty() ? start(user, "agent1", harness) : own.get(0);
        } else {
            instance = instances.get(key(user, wanted));
            if (byHandle && (instance == null || !instance.getHandleTag().equals(ofHandle.group(1)))) {
                throw new AppInstance.Refusal("The handle '" + handle.trim() + "' belongs to an appinstance that "
                        + "has ended: it was ended with end_appinstance or after being idle, or the server was "
                        + "restarted or redeployed. The commands that were open in it are closed, their unsaved "
                        + "changes are lost and their handles are no longer valid. " + (own.isEmpty()
                        ? "Call get_overview to start a new appinstance."
                        : "Your appinstances now: " + describe(own) + "."));
            }
            if (instance == null) {
                Matcher name = APPINSTANCE.matcher(wanted);
                int max = factory.getMaxAppInstancesPerUser();
                if (!name.matches() || name.group(1).length() > 3 || Integer.parseInt(name.group(1)) > max) {
                    throw new AppInstance.Refusal("There is no appinstance '" + wanted + "'. The appinstances are "
                            + "named 'agent1' to 'agent" + max + "'." + (own.isEmpty() ? ""
                            : " Yours now: " + describe(own) + "."));
                }
                instance = start(user, wanted, harness);
            }
        }
        instance.setBaseUrl(baseUrl);
        return instance;
    }

    private static String key(String user, String tag) {
        return user + "/" + tag;
    }

    /** Die Instanzen einer Person, nach ihrem Namen geordnet. */
    private List<AppInstance> instancesOf(String user) {
        List<AppInstance> own = new ArrayList<>();
        for (AppInstance instance : instances.values()) {
            if (instance.getSignedInUser().equals(user)) {
                own.add(instance);
            }
        }
        own.sort((one, other) -> one.getTag().compareTo(other.getTag()));
        return own;
    }

    /**
     * Liefert die Instanz dieses Namens und startet sie, wenn es sie noch nicht gibt; ihre Handles bekommen ein
     * zufälliges Stück. Über computeIfAbsent wird aus zwei gleichzeitigen ersten Aufrufen ein einziger Start.
     */
    private AppInstance start(String user, String name, String harness) {
        return instances.computeIfAbsent(key(user, name), mapKey -> {
            String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
            StringBuilder random = new StringBuilder();
            for (int i = 0; i < 3; i++) {
                random.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
            }
            return new AppInstance(name, name + "-" + random, user, harness, factory, appUiModule, jmxRegistration,
                    serverName);
        });
    }

    private static String describe(List<AppInstance> own) {
        long now = System.currentTimeMillis();
        List<String> texts = new ArrayList<>();
        for (AppInstance instance : own) {
            texts.add("'" + instance.getTag() + "' (last call "
                    + TimeUnit.MILLISECONDS.toMinutes(now - instance.getLastUsedMillis()) + " minutes ago)");
        }
        return String.join(", ", texts);
    }

    /**
     * Der Agent beendet eine Anwendungsinstanz. Anders als {@link #instanceFor} startet das keine: Gemeint ist eine,
     * die läuft.
     *
     * @param appInstance    Name der Instanz, oder null für die einzige der Person
     * @param discardChanges ob ungespeicherte Änderungen verloren gehen dürfen
     * @throws AppInstance.Refusal wenn keine solche Instanz läuft, die Person mehrere hat und keine nennt, oder
     *                             ungespeicherte Änderungen im Weg stehen
     */
    public AppInstance.Outcome endInstance(String user, String appInstance, boolean discardChanges) {
        if (user == null) {
            throw new IllegalStateException("No signed-in person for this call.");
        }
        List<AppInstance> own = instancesOf(user);
        String wanted = appInstance == null || appInstance.isBlank() ? null : appInstance.trim().toLowerCase();
        AppInstance instance;
        if (wanted == null) {
            if (own.isEmpty()) {
                throw new AppInstance.Refusal("You have no appinstance; there is nothing to end.");
            }
            if (own.size() > 1) {
                throw new AppInstance.Refusal("You have " + own.size() + " appinstances: " + describe(own)
                        + ". Name the one to end with 'appinstance'.");
            }
            instance = own.get(0);
        } else {
            instance = instances.get(key(user, wanted));
            if (instance == null) {
                throw new AppInstance.Refusal("No appinstance '" + wanted + "' is running; there is nothing to end."
                        + (own.isEmpty() ? "" : " Yours now: " + describe(own) + "."));
            }
        }
        List<Map<String, Object>> closed = instance.end(discardChanges);
        instances.remove(key(user, instance.getTag()), instance);
        Dux.hl("appinstance " + instance.getName() + " ended by the agent, " + closed.size() + " commands closed");

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("level", "info");
        message.put("text", "The appinstance '" + instance.getTag() + "' has ended."
                + (closed.isEmpty() ? "" : " Its " + closed.size() + " open commands were closed."));
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("messages", List.of(message));
        if (!closed.isEmpty()) {
            state.put("closedCommands", closed);
        }
        List<String> remaining = new ArrayList<>();
        for (AppInstance other : instancesOf(user)) {
            remaining.add(other.getTag());
        }
        state.put("appinstances", remaining);
        return new AppInstance.Outcome(state, false);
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
     * Läuft jede Minute und fährt Instanzen ohne Aufruf herunter: eine ohne offenen Command nach
     * EmptyAppInstanceIdleMinutes, eine mit offenen Commands nach AppInstanceIdleMinutes. Sonst endet eine Instanz
     * nur, wenn der Agent sie beendet ({@link #endInstance}), oder mit dem Prozess: Ob ein Client noch da ist, sagt
     * dem Server niemand.
     */
    private void closeIdleInstances() {
        int minutes = factory.getAppInstanceIdleMinutes();
        int emptyMinutes = factory.getEmptyAppInstanceIdleMinutes();
        long limit = minutes <= 0 ? Long.MAX_VALUE : TimeUnit.MINUTES.toMillis(minutes);
        long emptyLimit = emptyMinutes <= 0 ? limit : TimeUnit.MINUTES.toMillis(emptyMinutes);
        long now = System.currentTimeMillis();
        for (AppInstance instance : new ArrayList<>(instances.values())) {
            // Vorprüfung ohne Sperre; ob wirklich Schluss ist, entscheidet die Instanz unter ihrer eigenen.
            if (now - instance.getLastUsedMillis() <= Math.min(limit, emptyLimit)) {
                continue;
            }
            boolean ended;
            try {
                ended = instance.shutdownIfIdle(emptyLimit, limit);
            } catch (RuntimeException e) {
                Dux.hl("shutting down appinstance " + instance.getName() + " failed: " + e);
                ended = true;
            }
            if (ended) {
                instances.remove(key(instance.getSignedInUser(), instance.getTag()), instance);
                Dux.hl("appinstance " + instance.getName() + " ended after being idle");
            }
        }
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
            Dux.hl("shutting down appinstance " + instance.getName() + " failed: " + e);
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
