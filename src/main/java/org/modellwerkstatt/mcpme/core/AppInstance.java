package org.modellwerkstatt.mcpme.core;

import org.modellwerkstatt.dataux.runtime.core.ApplicationMDI;
import org.modellwerkstatt.dataux.runtime.core.BasisCmdStart;
import org.modellwerkstatt.dataux.runtime.core.ConclusionEvent;
import org.modellwerkstatt.dataux.runtime.core.ICommandContainer;
import org.modellwerkstatt.dataux.runtime.core.LoginController;
import org.modellwerkstatt.dataux.runtime.genspecification.AbstractAction;
import org.modellwerkstatt.dataux.runtime.genspecification.CmdAction;
import org.modellwerkstatt.dataux.runtime.genspecification.IGenAppUiModule;
import org.modellwerkstatt.dataux.runtime.genspecification.MenuAction;
import org.modellwerkstatt.dataux.runtime.genspecification.Tile;
import org.modellwerkstatt.dataux.runtime.telemetrics.AppJmxRegistration;
import org.modellwerkstatt.dataux.runtime.telemetrics.Dux;
import org.modellwerkstatt.dataux.runtime.toolkit.IToolkit_MainWindow;
import org.modellwerkstatt.mcpme.ui.McpCommandUi;
import org.modellwerkstatt.mcpme.ui.McpEditor;
import org.modellwerkstatt.mcpme.ui.McpTableForm;
import org.modellwerkstatt.objectflow.runtime.IOFXCmdModule;
import org.modellwerkstatt.objectflow.runtime.IOFXCommand;
import org.modellwerkstatt.objectflow.runtime.IOFXCoreReporter;
import org.modellwerkstatt.objectflow.runtime.IOFXProblem;
import org.modellwerkstatt.objectflow.runtime.MoVersion;
import org.modellwerkstatt.objectflow.runtime.OFXConclusionInformation;
import org.modellwerkstatt.objectflow.runtime.UserEnvironmentInformation;

import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Eine Anwendungsinstanz (für den Agenten: appinstance): eine angemeldete Person mit ihrer ApplicationMDI.
 * Sie gehört der Person, nicht einer Verbindung; McpAppLoader führt sie je Person und Kennung.
 *
 * Die Runtime erwartet, dass alle Aufrufe nacheinander ankommen. Deshalb sind alle öffentlichen
 * Methoden synchronisiert: Je Instanz ist höchstens ein Werkzeugaufruf in Arbeit.
 *
 * Jeder Werkzeugaufruf ist in sich abgeschlossen: Dialoge, die die Runtime dabei öffnet, werden noch
 * im selben Aufruf beantwortet, und ihr Text steht im Ergebnis.
 */
public class AppInstance {

    /** deviceName der User Environment: daran erkennen Protokoll und Anwendung den Agenten. */
    public static final String DEVICE_NAME = "MCP";

    /** Ergebnis eines Werkzeugaufrufs: der Zustand danach und ob die Runtime einen Fehler gemeldet hat. */
    public static final class Outcome {
        public final Map<String, Object> state;
        public final boolean error;

        Outcome(Map<String, Object> state, boolean error) {
            this.state = state;
            this.error = error;
        }
    }

    /** Der Aufruf wurde nicht ausgeführt; die Meldung sagt dem Agenten, warum und was stattdessen geht. */
    public static class Refusal extends RuntimeException {
        public Refusal(String message) {
            super(message);
        }
    }

    /** Die Anwendung hat die Anmeldung abgelehnt; die Meldung ist für die Person bestimmt. */
    public static class LoginRefusedException extends RuntimeException {
        public LoginRefusedException(String message) {
            super(message);
        }
    }

    /** Pfad innerhalb der Webanwendung, an den der Agent Dateien schickt; danach folgen Ticket und Dateiname. */
    public static final String UPLOAD_PATH = "/upload";

    /** Ein Upload-Feld auf der Seite eines offenen Commands, für das eine Adresse zum Hochladen ausgegeben ist. */
    private record UploadTarget(McpCommandUi ui, String fieldId, McpEditor editor) {
    }

    /** Was vor einem Aufruf offen war; daran entscheidet sich, welchen Command das Ergebnis beschreibt. */
    private final class Before {
        final List<McpCommandUi> open = allOpen();
        /** Der vordere der nebeneinander offenen Commands; über ihm liegt ein Command, der zuerst abzuschließen ist. */
        final McpCommandUi tab = mainWindow.getActiveTabUi();
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class DialogResult {
        final List<Map<String, Object>> messages = new ArrayList<>();
        /** Texte der fachlichen Probleme je Lauf einer Mehrfachausführung, nach Lauf geordnet. */
        final Map<Integer, List<String>> runErrors = new TreeMap<>();
        /** Texte der technischen Fehler (Exception, Guard) je Lauf; danach startet die Runtime keinen Lauf mehr. */
        final Map<Integer, List<String>> runFailures = new TreeMap<>();
        /** Das Ergebnis je Lauf für den Agenten, oder null ohne Mehrfachausführung. */
        Map<String, Object> runs;
        boolean error;
        boolean questionDeclined;
    }

    /** Name der Instanz unter denen ihrer Person, etwa agent1; der Agent sieht ihn als 'appinstance'. */
    private final String tag;
    /** Name und ein zufälliges Stück, etwa agent1-k7f; so beginnen die Handles dieser Instanz. */
    private final String handleTag;
    /** Der Benutzername, wie ihn die Anmeldung festgestellt hat; nur dieser Person gehört die Instanz. */
    private final String signedInUser;
    private final McpAppFactory factory;
    private final UserEnvironmentInformation userEnv;
    private final McpMainWindow mainWindow;
    private final ApplicationMDI application;
    private volatile long lastUsedMillis;
    private boolean shutDown;
    /** Adresse der Webanwendung, wie der Client sie sieht; aus dem letzten Aufruf. */
    private volatile String baseUrl;
    /** Ausgegebene Adressen zum Hochladen: Ticket -> Feld. Ein Ticket gilt für einen Upload. */
    private final Map<String, UploadTarget> uploadTickets = new LinkedHashMap<>();
    /** Je offenem Command, was der Agent zuletzt dazu bekam; daran entscheidet sich, was ein Ergebnis weglässt. */
    private final Map<McpCommandUi, SentState> sentStates = new IdentityHashMap<>();

    /**
     * Meldet die Person an und startet die Anwendung für sie.
     *
     * @param tag       Name der Instanz, eindeutig unter denen dieser Person
     * @param handleTag womit die Handles dieser Instanz beginnen: der Name und ein zufälliges Stück
     * @param harness Name und Version des MCP-Clients, der sie gestartet hat, soweit bekannt
     * @throws LoginRefusedException wenn die Anwendung die Anmeldung ablehnt
     */
    public AppInstance(String tag, String handleTag, String userName, String harness, McpAppFactory factory,
                       IGenAppUiModule appUiModule, AppJmxRegistration jmxRegistration, String serverName) {
        this.tag = tag;
        this.handleTag = handleTag;
        this.signedInUser = userName;
        this.factory = factory;
        this.lastUsedMillis = System.currentTimeMillis();

        IOFXCoreReporter.MoWarePlatform platform = factory.getMowarePlatform();
        String connectionInfo = DEVICE_NAME + " " + tag;

        userEnv = new UserEnvironmentInformation();
        String deviceId = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        userEnv.setDevice(DEVICE_NAME, harness == null ? "" : harness, deviceId);

        LoginController login = new LoginController(factory, platform, serverName, connectionInfo);
        String refused = login.checkLoginPrepareUserEnv(userName, "", userEnv, appUiModule);
        if (refused != null) {
            throw new LoginRefusedException(refused);
        }

        mainWindow = new McpMainWindow(handleTag);
        application = new ApplicationMDI(factory, mainWindow, appUiModule, jmxRegistration, platform);
        application.initializeApplication(null, serverName, userEnv, connectionInfo, "");
        DialogResult start = runPendingDialogs(false);

        if (mainWindow.isClosed()) {
            // Die Runtime hat den Start mit einem Fehler abgebrochen und sich selbst heruntergefahren.
            shutDown = true;
            throw new IllegalStateException("Application start failed: " + start.messages);
        }
        Dux.hl("application started for user '" + userEnv.getUserName() + "' in appinstance " + getName()
                + " (" + harness + ")");
    }

    public String getTag() {
        return tag;
    }

    public String getHandleTag() {
        return handleTag;
    }

    /** Person und Kennung, für das Protokoll. */
    public String getName() {
        return signedInUser + "/" + tag;
    }

    public String getSignedInUser() {
        return signedInUser;
    }

    public long getLastUsedMillis() {
        return lastUsedMillis;
    }

    /** @param baseUrl Adresse der Webanwendung ohne Schrägstrich am Ende, wie der Client sie sieht */
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    // ---- Werkzeuge: lesen ------------------------------------------------------------------------

    /** Startseite: was sich jetzt starten lässt, und was offen ist. Ändert nichts. */
    public synchronized Outcome overview() {
        touch();
        // Beschriftungen der Startseite und Bedienbarkeit neu berechnen lassen, wie beim Anzeigen der Startseite.
        application.recalcAndShowTiles(true);
        application.reevalEnabledInMenusAndTiles();
        DialogResult dialogs = runPendingDialogs(false);

        Map<String, Object> app = new LinkedHashMap<>();
        app.put("name", mainWindow.getAppName());
        app.put("version", mainWindow.getAppVersion());
        if (!mainWindow.getDynamicTitle().isEmpty()) {
            app.put("status", mainWindow.getDynamicTitle());
        }
        app.put("user", userEnv.getUserName());
        app.put("appinstance", tag);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("appinstances", factory.getMaxAppInstancesPerUser());
        limits.put("openCommandsPerAppinstance", factory.getMaxOpenCommands());
        limits.put("rowsPerTable", factory.getMaxRowsPerTable());
        app.put("limits", limits);

        List<Map<String, Object>> commands = new ArrayList<>();
        for (Entry entry : startEntries()) {
            commands.add(entry.describe());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("application", app);
        if (blockingUi() != null) {
            result.put("note", mustCompleteFirst(blockingUi()) + " Nothing can be started from here until then.");
        }
        result.put("commands", commands);
        result.put("openCommands", openCommands());
        if (!dialogs.messages.isEmpty()) {
            result.put("messages", dialogs.messages);
        }
        return new Outcome(result, dialogs.error);
    }

    /** Zustand eines offenen Commands, vollständig. Ändert nichts. */
    public synchronized Outcome state(String handle) {
        touch();
        McpCommandUi ui = address(handle);
        return outcome(runPendingDialogs(false), ui, new Before(), true);
    }

    // ---- Werkzeuge: Commands starten -------------------------------------------------------------

    /**
     * Startet einen Command aus dem Kontext: Der Eintrag wird über Kennung oder Beschriftung gesucht,
     * mit Handle unter dem, was die Seite dieses offenen Commands anbietet, ohne Handle unter dem, was
     * die Startseite anbietet. Die Parameter ergänzt die Runtime aus der Selektion beziehungsweise aus
     * dem Modell.
     */
    public synchronized Outcome startFromContext(String handle, String entryId, String label,
                                                 String tableId, List<Integer> rows) {
        touch();
        if (handle == null && (tableId != null || rows != null)) {
            throw new Refusal("'table' and 'rows' select rows on the page of an open command; give 'handle' as well.");
        }
        McpCommandUi from = handle == null ? null : address(handle);
        Before before = new Before();
        if (tableId != null || rows != null) {
            // Erst auswählen, dann starten: Der Command nimmt seine Parameter aus der Auswahl.
            if (tableId == null || rows == null) {
                throw new Refusal("Give 'table' and 'rows' together.");
            }
            select(new PageView(from), tableId, rows);
            runPendingDialogs(false);
        }
        Entry entry = findEntry(from, entryId, label);

        boolean fromStartPage = from == null;
        if (fromStartPage && mainWindow.getOpenCommandUis().size() >= factory.getMaxOpenCommands()) {
            throw new Refusal("There are already " + mainWindow.getOpenCommandUis().size()
                    + " open commands, which is the limit. Complete or cancel one first: " + openCommands());
        }
        if (!entry.isStartable()) {
            throw new Refusal("'" + entry.label() + "' (" + entry.id + ") cannot be started right now. "
                    + "The person's permissions, the state of the data or the current selection do not allow it.");
        }
        if (from != null) {
            refuseInheritedSelection(new PageView(from), entry);
        }

        // Mehrfachausführung: Die Runtime meldet dem Hauptfenster jeden Lauf; der Zähler ordnet die Meldungen zu.
        RunTracker tracker = from == null ? null : trackRuns(new PageView(from), entry);
        try {
            mainWindow.setRunTracker(tracker);
            // Die Parameter des Starts, um danach zu fragen, ob die Runtime statt zu starten einen laufenden
            // Command nach vorn geholt hat. Sie sind Objekte der Anwendung und leben nur in diesem Aufruf.
            Object[] startParams = tracker == null ? entry.startParams() : null;
            mainWindow.takeFocusedTab();
            entry.action.startCommand();
            return outcomeAfterStart(from, before, entry.label(), entry.action.commandFqName, startParams, tracker);
        } finally {
            mainWindow.setRunTracker(null);
        }
    }

    /**
     * Würde der Start den Command je ausgewählter Zeile einmal ausführen, liefert das den Zähler dafür:
     * die Positionen der Zeilen in der Tabelle, die sie zeigt, in der Reihenfolge der Läufe. Sonst null.
     */
    private static RunTracker trackRuns(PageView page, Entry entry) {
        List<Object> objects = entry.runObjects();
        String tableId = objects == null ? null : page.tableShowing(objects);
        if (tableId == null) {
            return null;
        }
        List<Integer> positions = new ArrayList<>();
        for (Object object : objects) {
            positions.add(page.table(tableId).positionOf(object));
        }
        return new RunTracker(tableId, positions);
    }

    /**
     * Baut aus den zugeordneten Meldungen das Ergebnis je Lauf: durchgegangen, fachlich abgebrochen
     * (Problem, etwa eine Precondition), technisch gescheitert (Exception oder Guard) oder nicht mehr an die
     * Reihe gekommen. Hat der Server die Läufe nicht verfolgen können, bleibt es bei den Meldungen ohne
     * Zuordnung: wenn kein Lauf zu sehen war, oder wenn weniger Läufe begonnen haben als vorgesehen, ohne
     * dass der letzte mit einem Fehler endete.
     */
    private static void describeRuns(RunTracker tracker, DialogResult dialogs) {
        int started = tracker.started();
        boolean lastEndedWithError = started > 0
                && (dialogs.runErrors.containsKey(started - 1) || dialogs.runFailures.containsKey(started - 1));
        if (started < tracker.total() && !lastEndedWithError) {
            for (Map<Integer, List<String>> byRun : List.of(dialogs.runErrors, dialogs.runFailures)) {
                for (List<String> texts : byRun.values()) {
                    for (String text : texts) {
                        dialogs.messages.add(message("error", text));
                    }
                }
            }
            dialogs.error |= !dialogs.runErrors.isEmpty() || !dialogs.runFailures.isEmpty();
            return;
        }
        List<Integer> ok = new ArrayList<>();
        List<Map<String, Object>> cancelled = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        List<Integer> notRun = new ArrayList<>();
        for (int run = 0; run < tracker.total(); run++) {
            int position = tracker.positionOf(run);
            List<String> texts = new ArrayList<>();
            if (dialogs.runErrors.containsKey(run)) {
                texts.addAll(dialogs.runErrors.get(run));
            }
            boolean technical = dialogs.runFailures.containsKey(run);
            if (technical) {
                texts.addAll(dialogs.runFailures.get(run));
            }
            if (run >= started) {
                notRun.add(position);
            } else if (texts.isEmpty()) {
                ok.add(position);
            } else {
                Map<String, Object> ended = new LinkedHashMap<>();
                ended.put("row", position);
                ended.put("message", String.join("\n", texts));
                (technical ? failed : cancelled).add(ended);
            }
        }
        Map<String, Object> runs = new LinkedHashMap<>();
        runs.put("total", tracker.total());
        runs.put("table", tracker.tableId());
        runs.put("ok", ok);
        if (!cancelled.isEmpty()) {
            runs.put("cancelled", cancelled);
        }
        if (!failed.isEmpty()) {
            runs.put("failed", failed);
        }
        if (!notRun.isEmpty()) {
            runs.put("notRun", notRun);
        }
        dialogs.runs = runs;
        // Ein Fehler ist das Ergebnis, wenn kein Lauf durchging oder einer technisch gescheitert ist.
        dialogs.error |= ok.isEmpty() || !failed.isEmpty();
    }

    /**
     * Ein Eintrag wirkt auf die ausgewählten Zeilen. Hat die Anwendung sie ausgewählt und nicht der Agent,
     * startet der Server nicht: Der Agent soll die Zeilen nennen, statt eine Auswahl zu erben, die er
     * vielleicht nicht bemerkt hat. Mit 'table' und 'rows' im Aufruf ist die Auswahl seine.
     */
    private void refuseInheritedSelection(PageView page, Entry entry) {
        String tableId = page.tableWithInheritedSelection(entry);
        if (tableId == null) {
            return;
        }
        List<Integer> positions = page.table(tableId).selectedPositions();
        List<String> rows = new ArrayList<>();
        for (int position : positions) {
            if (rows.size() == 3) {
                rows.add("…");
                break;
            }
            rows.add(position + " '" + page.rowText(tableId, position) + "'");
        }
        throw new Refusal("'" + entry.label() + "' (" + entry.id + ") would run on the selected rows of table '"
                + tableId + "': " + String.join(", ", rows) + ". The application selected them, not you. "
                + "Nothing was started. Call start_command again with 'table' and 'rows' to name the rows you mean.");
    }

    /**
     * Die Beschreibung des Commands hinter einem Eintrag aus seinem Command-Modul, auf das gekürzt, was
     * der Agent nutzen kann (siehe documentation). Den FQ-Namen des Commands erfährt der Agent nicht.
     *
     * @param handle der offene Command, dessen Seite den Eintrag anbietet, oder null für die Startseite
     */
    public synchronized Outcome describeEntry(String handle, String entryId) {
        touch();
        McpCommandUi from = handle == null ? null : address(handle);
        List<Entry> available = from == null ? startEntries() : new PageView(from).getEntries();
        for (Entry entry : available) {
            if (entry.id.equalsIgnoreCase(entryId.trim())) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("entry", entry.id);
                result.put("label", entry.label());
                result.putAll(documentation(entry, from == null));
                result.putAll(entry.startInfo());
                return new Outcome(result, false);
            }
        }
        throw new Refusal((from == null ? "The start page" : "The page of '" + from.getHandle() + "'")
                + " has no entry '" + entryId + "' right now. " + (from == null
                ? "Call get_overview for its entries. An entry that the page of an open command offers needs "
                        + "'handle', the handle of that command."
                : "Call get_state for its entries. An entry of the start page is described without 'handle'."));
    }

    private static final String PARAMETERS = "Parameter:";
    private static final String USER_DOC = "User doc:";
    private static final String TEC_DOC = "Tec doc:";

    /**
     * Was der Agent von der Beschreibung eines Commands nutzen kann. Das 'user doc' immer. Parameter und
     * 'tec doc' nur für einen Eintrag der Startseite, der sich mit eigenen Werten starten lässt: Nur
     * dafür braucht der Agent die Liste. Ein Eintrag einer Seite nimmt seine Parameter aus der Auswahl;
     * dort stünden nur Ausdrücke aus dem Modell.
     */
    private Map<String, Object> documentation(Entry entry, boolean fromStartPage) {
        Map<String, String> sections = sections(descriptionOf(entry.command()));
        Map<String, Object> result = new LinkedHashMap<>();
        boolean takesParams = fromStartPage && !entry.isCompound();
        String parameters = sections.getOrDefault(PARAMETERS, "");
        if (takesParams && !parameters.isEmpty() && !parameters.equals("<none>")) {
            result.put("parameters", parameters);
        }
        if (!sections.getOrDefault(USER_DOC, "").isEmpty()) {
            result.put("userDoc", sections.get(USER_DOC));
        }
        if (takesParams && !sections.getOrDefault(TEC_DOC, "").isEmpty()) {
            result.put("tecDoc", sections.get(TEC_DOC));
        }
        if (result.isEmpty()) {
            result.put("note", "The application provides no documentation for this command.");
        }
        return result;
    }

    /**
     * Zerlegt den Beschreibungstext des Command-Moduls in seine Teile. Jeder beginnt mit seiner
     * Überschrift in einer eigenen Zeile: 'Parameter:', 'User doc:', 'Tec doc:'.
     */
    private static Map<String, String> sections(String description) {
        Map<String, StringBuilder> texts = new LinkedHashMap<>();
        StringBuilder current = null;
        for (String line : (description == null ? "" : description).split("\\r?\\n")) {
            String heading = line.strip();
            if (heading.equals(PARAMETERS) || heading.equals(USER_DOC) || heading.equals(TEC_DOC)) {
                current = texts.computeIfAbsent(heading, key -> new StringBuilder());
            } else if (current != null) {
                current.append(line.stripTrailing()).append('\n');
            }
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> text : texts.entrySet()) {
            result.put(text.getKey(), text.getValue().toString().strip());
        }
        return result;
    }

    /** Der Beschreibungstext, leer, wenn das Modul keinen liefert, oder null bei unbekanntem Command. */
    private String descriptionOf(String commandFqName) {
        try {
            IOFXCmdModule module = factory.getModuleByInstanceName(MoVersion.getCmdModuleInstanceName(commandFqName));
            String description = module.getCommandDescription(commandFqName);
            return description == null ? "" : description;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Der Parameterteil der Beschreibung: alles bis zur ersten Leerzeile. Leer, wenn es keinen gibt. */
    private String parametersOf(String commandFqName) {
        String description = descriptionOf(commandFqName);
        if (description == null || !description.startsWith("Parameter:")) {
            return "";
        }
        int end = description.indexOf("\n\n");
        return (end < 0 ? description : description.substring(0, end)).strip();
    }

    /**
     * Startet den Command eines Eintrags der Startseite mit einer eigenen, vollständigen Parameterliste
     * an Stelle der Parameter, die der Eintrag vorsieht. Der Server reicht die Liste unverändert weiter;
     * ob die Person den Command so starten darf, entscheidet die Runtime.
     */
    public synchronized Outcome startWithParams(String entryId, String label, List<Object> params) {
        touch();
        Entry entry = findEntry(null, entryId, label);
        String name = "'" + entry.label() + "' (" + entry.id + ")";
        if (mainWindow.getOpenCommandUis().size() >= factory.getMaxOpenCommands()) {
            throw new Refusal("There are already " + mainWindow.getOpenCommandUis().size()
                    + " open commands, which is the limit. Complete or cancel one first: " + openCommands());
        }
        if (entry.isCompound()) {
            throw new Refusal(name + " runs its command within another one and takes no parameter list. "
                    + "Start it without 'params'.");
        }

        String commandFqName = entry.command();
        IOFXCmdModule module;
        boolean ownSession;
        try {
            module = factory.getModuleByInstanceName(MoVersion.getCmdModuleInstanceName(commandFqName));
            ownSession = module.isCommandType(commandFqName, IOFXCommand.OFXCmdTyp.SEARCH_CMD,
                    IOFXCommand.OFXCmdTyp.GRAPH_OWNER_CMD, IOFXCommand.OFXCmdTyp.GRAPH_OWNER_CMD_MODAL);
        } catch (RuntimeException e) {
            throw new Refusal(name + " cannot be started with a parameter list. Start it without 'params'.");
        }
        if (!ownSession) {
            throw new Refusal(name + " works on the data of the command it is started from and takes no "
                    + "parameter list. Start it without 'params'.");
        }

        Object[] args = new Object[params.size()];
        for (int i = 0; i < args.length; i++) {
            Object value = params.get(i);
            // Der generierte Code liest ganze Zahlen als Integer aus.
            args[i] = value instanceof Number number ? Integer.valueOf(number.intValue()) : value;
        }

        // Die Runtime kennt die Parameter eines Commands nicht als Beschreibung. Eine unpassende Liste zeigt
        // sich als falscher Typ oder, bei falscher Länge oder fehlendem Wert, als "nicht ausführbar" - genau
        // wie eine fehlende Berechtigung. Der Server kann die Fälle nicht unterscheiden.
        String mismatch = name + " cannot be started with the parameter list " + params + ". Either the "
                + "list does not match the declared parameters (length, order, type, or null where a value is "
                + "needed), or the person's permissions or the state of the data do not allow it. "
                + "Call describe_command for the full description."
                + (parametersOf(commandFqName).isEmpty() ? "" : "\n\n" + parametersOf(commandFqName));
        IOFXCmdModule.CommandPermission permission;
        try {
            permission = module.getCommandPermission(IOFXCmdModule.CmdExecStrategy.SINGLE, commandFqName, args,
                    application.getMainWindowEvalSession());
        } catch (ClassCastException e) {
            throw new Refusal(mismatch);
        }
        if (permission == IOFXCmdModule.CommandPermission.DISABLED) {
            throw new Refusal(mismatch);
        }

        Before before = new Before();
        mainWindow.takeFocusedTab();
        // Derselbe Start wie über den Eintrag, nur mit dieser Liste an Stelle seiner Parameter.
        BasisCmdStart start = entry.action.configCompoundOuterCmdStartOrJustBasisCmdStart(args);
        start.setLabelText(entry.label());
        application.receiveAndProcess(start);
        return outcomeAfterStart(null, before, entry.label(), commandFqName, args, null);
    }

    /**
     * @param what          wie der Agent das Gestartete genannt bekommt: die Beschriftung
     * @param commandFqName der Command, den der Start ausgelöst hat
     * @param startParams   seine Parameter, oder null, wenn sie nicht feststehen (Mehrfachausführung)
     * @param tracker       der Zähler einer Mehrfachausführung, oder null
     */
    private Outcome outcomeAfterStart(McpCommandUi from, Before before, String what, String commandFqName,
                                      Object[] startParams, RunTracker tracker) {
        DialogResult dialogs = runPendingDialogs(false);
        if (tracker != null) {
            describeRuns(tracker, dialogs);
        }
        McpCommandUi front = mainWindow.getActiveCommandUi();
        boolean opened = front != null && !before.open.contains(front);
        McpCommandUi focused = mainWindow.takeFocusedTab();
        if (!opened && focused != null && focused != from && before.open.contains(focused)
                && allOpen().contains(focused) && isSameInstance(focused, commandFqName, startParams)) {
            // Die Runtime startet einen Command mit denselben Parametern kein zweites Mal (isSameInstanceRunningThenFocus);
            // sie holt den laufenden nach vorn. Der Agent bekommt dessen Handle und Zustand.
            dialogs.messages.add(message("info", "'" + what + "' was not started again: it is already open as '"
                    + focused.getHandle() + "', and a command runs only once with the same parameters. This is "
                    + "its state."));
            return outcome(dialogs, focused, before, true);
        }
        if (!opened && dialogs.messages.isEmpty() && dialogs.runs == null && !mainWindow.hasDocuments()) {
            dialogs.messages.add(message("info", "'" + what + "' ran without opening a page."));
        }
        return outcome(dialogs, from, before);
    }

    /**
     * Ob dieser offene Command der ist, den ein Start mit diesen Parametern meint. Gefragt wird mit der
     * Methode, mit der die Runtime selbst entscheidet, ob sie ein zweites Mal startet. Die Runtime holt
     * einen Command auch aus anderen Gründen nach vorn, etwa nach dem Schließen eines anderen.
     */
    private static boolean isSameInstance(McpCommandUi ui, String commandFqName, Object[] startParams) {
        try {
            ICommandContainer container = ui.getContainer();
            return container != null && startParams != null
                    && container.isSameCommandInstance(commandFqName, startParams);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- Werkzeuge: in einem offenen Command arbeiten --------------------------------------------

    /** Trägt Werte in Formularfelder ein und aktualisiert die Seite, wenn eines der Felder das verlangt. */
    public synchronized Outcome setFields(String handle, Map<String, Object> values) {
        touch();
        McpCommandUi ui = address(handle);
        Before before = new Before();
        PageView page = new PageView(ui);
        McpEditor refreshing = applyFields(page, values);

        DialogResult dialogs = new DialogResult();
        if (refreshing != null && refreshing.getDelegate() != null) {
            refreshing.getDelegate().issueUpdateConclusionAfterContentChange();
            dialogs = runPendingDialogs(false);
            dialogs.messages.add(0, message("info", "The page was refreshed after the change."));
        }
        return outcomeOfChange(dialogs, ui, before);
    }

    /** Zeilen einer Tabelle eines offenen Commands. Ändert nichts. */
    public synchronized Outcome rows(String handle, String tableId, Integer from, Integer to, String search) {
        touch();
        McpCommandUi ui = address(handle);
        return new Outcome(new PageView(ui).rows(tableId, from, to, search, factory.getMaxRowsPerTable(),
                factory.isShowFolded()), false);
    }

    /** Setzt die Auswahl in einer Tabelle; abhängige Tabellen und Formulare laden neu. */
    public synchronized Outcome selectRows(String handle, String tableId, List<Integer> rows) {
        touch();
        McpCommandUi ui = address(handle);
        Before before = new Before();
        select(new PageView(ui), tableId, rows);
        return outcome(runPendingDialogs(false), ui, before);
    }

    private void select(PageView page, String tableId, List<Integer> rows) {
        McpTableForm<?> table = page.table(tableId);
        if (table == null) {
            throw new Refusal("The current page has no table '" + tableId + "'. Tables: " + page.tableIds());
        }
        if (table.isEditPreview() || table.getController() == null) {
            throw new Refusal("The table '" + tableId + "' only displays data; its rows cannot be selected.");
        }
        for (int position : rows) {
            if (position < 0 || position >= table.getRowCount()) {
                throw new Refusal("The table '" + tableId + "' has no row at position " + position
                        + "; it has " + table.getRowCount() + " rows, positions start at 0.");
            }
        }
        table.pushSelectionFromAgent(rows);
    }

    /** Löst eine Conclusion Action der aktuellen Seite eines offenen Commands aus; Feldwerte werden vorher eingetragen. */
    public synchronized Outcome conclude(String handle, String actionId, Map<String, Object> values) {
        touch();
        McpCommandUi ui = address(handle);
        Before before = new Before();
        PageView page = new PageView(ui);
        OFXConclusionInformation action = page.conclusionAction(actionId);
        if (action == null) {
            throw new Refusal("The current page has no conclusion action '" + actionId
                    + "'. Available: " + describeActions(page));
        }
        if (!action.enabled) {
            throw new Refusal("The conclusion action '" + action.buttonTitle + "' is not enabled right now.");
        }
        if (values != null && !values.isEmpty()) {
            applyFields(page, values);
        }

        page.getUi().getContainer().receiveAndProcess(new ConclusionEvent(action.conclusionName, action.buttonTitle));
        return outcomeOfChange(runPendingDialogs(false), ui, before);
    }

    /** Bricht einen offenen Command ab. Ungespeicherte Änderungen gehen nur mit discardChanges verloren. */
    public synchronized Outcome cancel(String handle, boolean discardChanges) {
        touch();
        McpCommandUi ui = address(handle);
        Before before = new Before();
        PageView page = new PageView(ui);
        if (!page.isCancelable()) {
            throw new Refusal("This command cannot be cancelled; it has to be completed with one of its "
                    + "conclusion actions: " + describeActions(page));
        }
        String title = page.getUi().getWindowTitle();

        page.getUi().getContainer().receiveAndProcess(new ConclusionEvent(OFXConclusionInformation.escConcName(), "cancel"));
        DialogResult dialogs = runPendingDialogs(discardChanges);

        if (dialogs.questionDeclined) {
            throw new Refusal("'" + title + "' has unsaved changes. Call cancel_command with discard_changes "
                    + "set to true to discard them, or save with a conclusion action.");
        }
        if (page.getUi().isClosed()) {
            dialogs.messages.add(0, message("info", "'" + title + "' was cancelled."));
        }
        return outcome(dialogs, ui, before);
    }

    // ---- Upload ----------------------------------------------------------------------------------

    public synchronized boolean hasUploadTicket(String ticket) {
        return uploadTickets.containsKey(ticket);
    }

    /**
     * Nimmt eine Datei für ein Upload-Feld der aktuellen Seite entgegen, legt sie ab und trägt sie ins
     * Feld ein. Das Ticket ist danach verbraucht, auch wenn die Ablage scheitert; der nächste Zustand
     * nennt eine neue Adresse.
     *
     * @return Feld und neuer Wert
     * @throws Refusal                  wenn das Ticket nicht mehr gilt
     * @throws IllegalArgumentException wenn Dateiname oder Inhalt nicht verwendbar sind
     */
    public synchronized Map<String, Object> upload(String ticket, String fileName, InputStream content)
            throws IOException {
        touch();
        UploadTarget target = uploadTickets.remove(ticket);
        if (target == null || !allOpen().contains(target.ui())
                || new PageView(target.ui()).field(target.fieldId()) != target.editor()
                || !target.editor().isEnabled()) {
            throw new Refusal("This upload address is no longer valid. Call get_state for a current one.");
        }

        String value = UploadStore.store(fileName, content, factory.getUploadFsLocationStore(),
                factory.getUploadMaxSize());
        target.editor().setValueFromAgent(value);
        Dux.hl("file '" + fileName + "' uploaded for field '" + target.fieldId() + "' in appinstance " + getName());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("field", target.fieldId());
        result.put("value", value);
        result.put("note", "The file is stored and set as the value of the field. "
                + "A conclusion action of the page saves it with the other fields.");
        return result;
    }

    /** Was der Agent für ein Upload- oder Bildfeld auf der Seite eines offenen Commands zusätzlich braucht. */
    private Map<String, Object> fileInfo(McpCommandUi ui, String fieldId, McpEditor editor) {
        Map<String, Object> info = new LinkedHashMap<>();
        if (editor.getKind() == McpEditor.Kind.UPLOAD) {
            Map<String, Object> upload = editor.isEnabled() ? uploadInfo(ui, fieldId, editor) : null;
            if (upload != null) {
                info.put("upload", upload);
            }
        } else if (editor.getKind() == McpEditor.Kind.IMAGE && !editor.valueForAgent().isBlank()) {
            String value = editor.valueForAgent().trim();
            if (isAddress(value)) {
                info.put("url", value);
            } else {
                if (hasText(factory.getUploadLocationRetrieve())) {
                    String prefix = factory.getUploadLocationRetrieve();
                    info.put("url", prefix + (prefix.endsWith("/") ? "" : "/") + value);
                }
                if (hasText(factory.getUploadFsLocationStore())) {
                    info.put("note", "Call get_image with this field to look at the picture.");
                }
            }
        }
        return info;
    }

    private static boolean isAddress(String value) {
        return value.startsWith("http://") || value.startsWith("https://");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Das Bild eines Bildfelds der aktuellen Seite, gelesen aus dem Verzeichnis der hochgeladenen Dateien.
     * Ändert nichts.
     */
    public synchronized ImageStore.Image image(String handle, String fieldId) throws IOException {
        touch();
        PageView page = new PageView(address(handle));
        McpEditor editor = page.field(fieldId);
        if (editor == null) {
            throw new Refusal("The current page has no field '" + fieldId + "'. Fields: " + page.fieldIds());
        }
        if (editor.getKind() != McpEditor.Kind.IMAGE) {
            throw new Refusal("The field '" + fieldId + "' is not an image field (kind 'image').");
        }
        String value = editor.valueForAgent().trim();
        if (value.isEmpty()) {
            throw new Refusal("The field '" + fieldId + "' has no picture.");
        }
        if (isAddress(value)) {
            throw new Refusal("The picture of the field '" + fieldId + "' is not in the server's file store. "
                    + "Fetch it from its address: " + value);
        }
        if (!hasText(factory.getUploadFsLocationStore())) {
            throw new Refusal("This server has no file store configured, so it cannot return pictures.");
        }
        try {
            return ImageStore.load(value, factory.getUploadFsLocationStore());
        } catch (IllegalArgumentException e) {
            throw new Refusal(e.getMessage());
        }
    }

    /** Die Angaben zum Hochladen für ein Upload-Feld der aktuellen Seite; je Feld ein Ticket, bis es verbraucht ist. */
    private Map<String, Object> uploadInfo(McpCommandUi ui, String fieldId, McpEditor editor) {
        if (baseUrl == null) {
            return null;
        }
        String ticket = null;
        for (Map.Entry<String, UploadTarget> entry : uploadTickets.entrySet()) {
            if (entry.getValue().editor() == editor) {
                ticket = entry.getKey();
            }
        }
        if (ticket == null) {
            byte[] random = new byte[24];
            RANDOM.nextBytes(random);
            ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            uploadTickets.put(ticket, new UploadTarget(ui, fieldId, editor));
        }
        String url = baseUrl + UPLOAD_PATH + "/" + ticket + "/";
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("url", url);
        upload.put("maxBytes", factory.getUploadMaxSize());
        upload.put("howTo", "Send the file as the body of an HTTP PUT to this url followed by the file name, "
                + "for example: curl -T <file> '" + url + "'. The file name becomes the value of this field. "
                + "The url works once; the state shows a new one afterwards.");
        return upload;
    }

    // ---- Ende ------------------------------------------------------------------------------------

    /** Beendet alle offenen Commands ohne Rückfrage und fährt die Instanz herunter. */
    /** Ob ein Command offen ist. Ohne Sperre lesbar: Der Aufräumer fragt nur vorab, ob es etwas zu verlieren gibt. */
    public boolean hasOpenCommands() {
        return !mainWindow.getOpenCommandUis().isEmpty() || mainWindow.getPromptUi() != null;
    }

    /**
     * Fährt die Instanz herunter, wenn sie länger ohne Aufruf ist, als für ihren Zustand gilt. Die Entscheidung
     * fällt unter der Sperre der Instanz, also nicht mitten in einem Aufruf.
     *
     * @param emptyLimitMillis Frist ohne offenen Command
     * @param limitMillis      Frist mit offenen Commands
     * @return ob die Instanz jetzt heruntergefahren ist
     */
    public synchronized boolean shutdownIfIdle(long emptyLimitMillis, long limitMillis) {
        long idle = System.currentTimeMillis() - lastUsedMillis;
        if (!shutDown && idle > (hasOpenCommands() ? limitMillis : emptyLimitMillis)) {
            shutdown();
        }
        return shutDown;
    }

    /**
     * Der Agent beendet die Instanz: schließt ihre offenen Commands und fährt sie herunter.
     *
     * @param discardChanges ob ungespeicherte Änderungen verloren gehen dürfen
     * @return die Commands, die dabei geschlossen wurden
     * @throws Refusal wenn ein Command ungespeicherte Änderungen hat und discardChanges fehlt
     */
    public synchronized List<Map<String, Object>> end(boolean discardChanges) {
        List<String> unsaved = new ArrayList<>();
        for (McpCommandUi ui : allOpen()) {
            if (hasUnsavedChanges(ui)) {
                unsaved.add(ui.getHandle() + " '" + ui.getWindowTitle().strip() + "'");
            }
        }
        if (!unsaved.isEmpty() && !discardChanges) {
            throw new Refusal("The appinstance '" + tag + "' has open commands with unsaved changes: "
                    + String.join(", ", unsaved) + ". Save them first, or end it with 'discard_changes' set to "
                    + "true; the changes are then lost.");
        }
        List<Map<String, Object>> closed = openCommands();
        shutdown();
        return closed;
    }

    public synchronized void shutdown() {
        if (shutDown) {
            return;
        }
        shutDown = true;
        try {
            if (!application.inShutdownMode()) {
                application.internal_immediatelyShutdown();
            }
        } finally {
            userEnv.gcClean();
        }
        Dux.hl("appinstance " + getName() + " shut down");
    }

    // ---- Zustand ---------------------------------------------------------------------------------

    /**
     * Das Ergebnis eines Aufrufs: Meldungen, Dokumente, die offenen Commands und der Zustand eines
     * Commands. Beschrieben wird ein Command, den der Aufruf geöffnet hat; sonst der angesprochene,
     * solange er offen ist. Lag der angesprochene über seinem Ausgangs-Command und ist jetzt zu, wird
     * dieser beschrieben, denn er hat sich geändert. Nach dem Ende eines eigenständigen Commands wird
     * keiner beschrieben.
     *
     * @param addressed der Command, den der Aufruf angesprochen hat, oder null bei einem Start von der Startseite
     */
    private Outcome outcome(DialogResult dialogs, McpCommandUi addressed, Before before) {
        return outcome(dialogs, addressed, before, false);
    }

    /**
     * @param full den Zustand vollständig liefern; sonst steht, was der Agent zu diesem Command schon
     *             bekommen hat und was seitdem gleich ist, nur unter 'unchanged' (siehe {@link SentState})
     */
    private Outcome outcome(DialogResult dialogs, McpCommandUi addressed, Before before, boolean full) {
        List<McpCommandUi> open = allOpen();
        McpCommandUi front = mainWindow.getActiveCommandUi();
        boolean addressedClosed = addressed != null && !open.contains(addressed);
        String note = addressedClosed ? "'" + addressed.getHandle() + "' is closed." : "";
        McpCommandUi subject;
        if (front != null && !before.open.contains(front)) {
            subject = front;
            note += addressedClosed ? " This is the state of '" + front.getHandle() + "', which the call opened." : "";
        } else if (addressed != null && !addressedClosed) {
            subject = addressed;
        } else if (addressedClosed && !addressed.isTabWindow() && open.contains(before.tab)) {
            subject = before.tab;
            note += " This is the state of '" + before.tab.getHandle() + "', the command it was started from.";
        } else {
            subject = null;
        }

        Map<String, Object> state = new LinkedHashMap<>();
        if (!dialogs.messages.isEmpty()) {
            state.put("messages", dialogs.messages);
        }
        if (dialogs.runs != null) {
            state.put("runs", dialogs.runs);
        }
        List<Map<String, Object>> documents = mainWindow.takeDocuments();
        if (!documents.isEmpty()) {
            // Was die Anwendung in diesem Aufruf zum Öffnen übergeben hat: PDF-Dokumente und Links.
            state.put("documents", documents);
        }
        state.put("openCommands", openCommands());

        // Adressen zum Hochladen gelten, solange ihr Command offen ist und seine Seite das Feld noch zeigt.
        uploadTickets.values().removeIf(target -> !open.contains(target.ui()));
        sentStates.keySet().removeIf(ui -> !open.contains(ui));

        if (subject != null) {
            PageView page = new PageView(subject);
            uploadTickets.values().removeIf(target -> target.ui() == subject
                    && page.field(target.fieldId()) != target.editor());
            page.describeInto(state, factory.getMaxRowsPerTable(), factory.isShowFolded(),
                    subject == blockingUi(), (fieldId, editor) -> fileInfo(subject, fieldId, editor));
            sentStates.computeIfAbsent(subject, ui -> new SentState())
                    .apply(state, factory.getMaxRowsPerTable(), full);
        } else if (open.isEmpty()) {
            note += " No command is open. Call get_overview to see what can be started.";
        }
        if (!note.isBlank()) {
            state.put("note", note.strip());
        }
        return new Outcome(state, dialogs.error);
    }

    /**
     * Ergebnis eines Aufrufs, der etwas an der Seite bewirken sollte. Zeigt die Seite danach eine
     * Fehlermeldung, hat die Runtime die Eingabe nicht angenommen; das Ergebnis ist dann ein Fehler.
     */
    private Outcome outcomeOfChange(DialogResult dialogs, McpCommandUi addressed, Before before) {
        if (allOpen().contains(addressed) && new PageView(addressed).hasErrorMessage()) {
            dialogs.error = true;
        }
        return outcome(dialogs, addressed, before);
    }

    private List<Map<String, Object>> openCommands() {
        List<Map<String, Object>> list = new ArrayList<>();
        McpCommandUi blocking = blockingUi();
        for (McpCommandUi ui : allOpen()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("handle", ui.getHandle());
            entry.put("title", ui.getWindowTitle());
            entry.put("unsavedChanges", hasUnsavedChanges(ui));
            if (ui == blocking) {
                entry.put("mustCompleteFirst", true);
            }
            list.add(entry);
        }
        return list;
    }

    /** Alle offenen Commands: die nebeneinander offenen und der, der über seinem Ausgangs-Command liegt. */
    private List<McpCommandUi> allOpen() {
        List<McpCommandUi> all = new ArrayList<>(mainWindow.getOpenCommandUis());
        if (mainWindow.getPromptUi() != null) {
            all.add(mainWindow.getPromptUi());
        }
        return all;
    }

    /** Der Command, der zuerst abgeschlossen werden muss, oder null, wenn keiner die übrigen blockiert. */
    private McpCommandUi blockingUi() {
        return mainWindow.isBlockedByActiveCommand() ? mainWindow.getActiveCommandUi() : null;
    }

    private static String mustCompleteFirst(McpCommandUi blocking) {
        return "'" + blocking.getHandle() + "' (" + blocking.getWindowTitle().strip()
                + ") must be completed or cancelled first.";
    }

    /**
     * Der offene Command mit diesem Handle. Liegt er nicht vorn, holt ihn der Server in der Runtime nach
     * vorn, denn Auswahl und Bedienbarkeit rechnet sie für den vorderen Command.
     *
     * @throws Refusal wenn es den Command nicht gibt oder ein anderer zuerst abgeschlossen werden muss
     */
    private McpCommandUi address(String handle) {
        if (handle == null || handle.isBlank()) {
            throw new Refusal("Name the open command with 'handle'. " + openHint());
        }
        McpCommandUi addressed = null;
        for (McpCommandUi ui : allOpen()) {
            if (ui.getHandle().equalsIgnoreCase(handle.trim())) {
                addressed = ui;
            }
        }
        if (addressed == null) {
            // Ein Handle einer anderen oder beendeten Instanz kommt hier nicht an: McpAppLoader ordnet zu.
            throw new Refusal("There is no open command '" + handle + "'. " + openHint());
        }
        McpCommandUi blocking = blockingUi();
        if (blocking != null && blocking != addressed) {
            throw new Refusal(mustCompleteFirst(blocking) + " Until then no other command can be operated.");
        }
        if (blocking == null && addressed != mainWindow.getActiveTabUi()) {
            mainWindow.activateTab(addressed);
            // Die Runtime führt die nebeneinander offenen Commands in derselben Reihenfolge.
            application.onTabChangeEvent(mainWindow.getOpenCommandUis().indexOf(addressed));
        }
        return addressed;
    }

    private String openHint() {
        List<String> handles = new ArrayList<>();
        for (McpCommandUi ui : allOpen()) {
            handles.add(ui.getHandle() + " '" + ui.getWindowTitle().strip() + "'");
        }
        return handles.isEmpty() ? "No command is open. Call get_overview to see what can be started."
                : "Open commands: " + String.join(", ", handles) + ".";
    }

    private static boolean hasUnsavedChanges(McpCommandUi ui) {
        try {
            ICommandContainer container = ui.getContainer();
            // Nur ein Command, der seine Session selbst speichert, kann ungespeicherte Änderungen haben.
            return container != null && container.hasRwSessionToCommit() && container.getSession() != null
                    && container.getSession().isDirty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String describeActions(PageView page) {
        List<String> actions = new ArrayList<>();
        List<OFXConclusionInformation> all = page.getUi().getConclusions();
        for (int i = 1; i < all.size(); i++) {
            OFXConclusionInformation info = all.get(i);
            if (!info.isUpdateConclusion()) {
                actions.add(info.conclusionName + " '" + info.buttonTitle + "'" + (info.enabled ? "" : " (not enabled)"));
            }
        }
        return actions.isEmpty() ? "none" : String.join(", ", actions);
    }

    // ---- Felder ----------------------------------------------------------------------------------

    /**
     * Prüft alle Werte und trägt sie erst dann ein, wenn alle annehmbar sind.
     *
     * @return ein geändertes Feld, das die Seite aktualisiert, oder null
     */
    private McpEditor applyFields(PageView page, Map<String, Object> values) {
        Map<McpEditor, String> accepted = new LinkedHashMap<>();
        for (Map.Entry<String, Object> value : values.entrySet()) {
            McpEditor editor = page.field(value.getKey());
            if (editor == null) {
                throw new Refusal("The current page has no field '" + value.getKey() + "'. Fields: " + page.fieldIds());
            }
            if (editor.isEnabled() && editor.getKind() == McpEditor.Kind.UPLOAD) {
                throw new Refusal("The field '" + value.getKey() + "' takes a file. Send the file to the url in the "
                        + "field's 'upload' entry (see get_state); that sets the value.");
            }
            if (!editor.isEnabled() || editor.getKind() == McpEditor.Kind.IMAGE) {
                throw new Refusal("The field '" + value.getKey() + "' is not editable.");
            }
            String text = value.getValue() == null ? "" : String.valueOf(value.getValue());
            String problem = editor.checkValueFromAgent(text);
            if (problem != null) {
                throw new Refusal("Field '" + value.getKey() + "': " + problem);
            }
            accepted.put(editor, text);
        }

        McpEditor refreshing = null;
        for (Map.Entry<McpEditor, String> value : accepted.entrySet()) {
            McpEditor editor = value.getKey();
            String before = editor.valueForAgent();
            editor.setValueFromAgent(value.getValue());
            if (editor.isIssuesUpdate() && !value.getValue().equals(before)) {
                refreshing = editor;
            }
        }
        return refreshing;
    }

    // ---- Einträge --------------------------------------------------------------------------------

    /** Die Einträge der Startseite: hervorgehobene Commands und die drei Menüs. */
    private List<Entry> startEntries() {
        List<Entry> entries = new ArrayList<>();
        int position = 0;
        for (Tile tile : mainWindow.getTiles()) {
            position++;
            entries.add(new Entry("start-" + position, tile.getCmdAction(), "start page", null));
        }
        collect(mainWindow.getStartMenu(), "menu", "start menu", null, entries, new int[1]);
        collect(mainWindow.getExtraMenu(), "extras", "extras menu", null, entries, new int[1]);
        collect(mainWindow.getHelpMenu(), "help", "help menu", null, entries, new int[1]);
        return entries;
    }

    private void collect(MenuAction menu, String idPrefix, String origin, String group, List<Entry> into, int[] position) {
        if (menu == null) {
            return;
        }
        for (AbstractAction item : menu.getAllItems()) {
            if (item instanceof CmdAction action) {
                position[0]++;
                into.add(new Entry(idPrefix + "-" + position[0], action, origin, group));
            } else if (item instanceof MenuAction subMenu) {
                String label = subMenu.labelText == null || subMenu.labelText.isEmpty() ? null : subMenu.labelText;
                String subGroup = group == null ? label : (label == null ? group : group + " / " + label);
                collect(subMenu, idPrefix, origin, subGroup, into, position);
            }
            // alles andere ist ein Trennstrich
        }
    }

    /**
     * @param from der offene Command, dessen Seite den Eintrag anbietet, oder null für die Startseite
     */
    private Entry findEntry(McpCommandUi from, String entryId, String label) {
        if (from == null && blockingUi() != null) {
            throw new Refusal(mustCompleteFirst(blockingUi()) + " Nothing can be started from the start page until then.");
        }
        List<Entry> available = from == null ? startEntries() : new PageView(from).getEntries();
        String where = from == null ? "The start page" : "The page of '" + from.getHandle() + "'";
        String hint = from == null
                ? "Call get_overview for its entries. An entry that the page of an open command offers needs "
                        + "'handle', the handle of that command."
                : "Call get_state for its entries. An entry of the start page is started without 'handle'.";

        if (entryId != null) {
            for (Entry entry : available) {
                if (entry.id.equalsIgnoreCase(entryId.trim())) {
                    if (label != null && !entry.label().equalsIgnoreCase(label.trim())) {
                        throw new Refusal("Entry " + entry.id + " is now '" + entry.label() + "', not '" + label
                                + "'. Nothing was started.");
                    }
                    return entry;
                }
            }
            throw new Refusal(where + " has no entry '" + entryId + "' right now. " + hint);
        }

        List<Entry> matches = new ArrayList<>();
        for (Entry entry : available) {
            if (entry.label().equalsIgnoreCase(label.trim())) {
                matches.add(entry);
            }
        }
        String wanted = "'" + label + "'";
        if (matches.isEmpty()) {
            throw new Refusal(where + " offers nothing named " + wanted + " right now. " + hint);
        }
        if (matches.size() > 1) {
            List<String> candidates = new ArrayList<>();
            for (Entry entry : matches) {
                candidates.add(entry.id + " '" + entry.label() + "' (" + entry.origin
                        + (entry.group == null ? "" : ", " + entry.group) + ")");
            }
            throw new Refusal(wanted + " matches " + matches.size() + " entries: " + String.join("; ", candidates)
                    + ". Name the one you mean by 'entry'.");
        }
        return matches.get(0);
    }

    // ---- Dialoge ---------------------------------------------------------------------------------

    /**
     * Führt die Fortsetzungen der Dialoge aus, die die Runtime im laufenden Aufruf geöffnet hat, und
     * sammelt deren Texte. Das geschieht erst hier, wenn der Aufruf an die Runtime zurückgekehrt ist.
     * Eine Fortsetzung kann weitere Dialoge öffnen; die Schleife läuft, bis keiner mehr aussteht.
     *
     * @param discardChanges Antwort auf die Rückfrage der Runtime, ob Änderungen verworfen werden sollen
     */
    private DialogResult runPendingDialogs(boolean discardChanges) {
        DialogResult result = new DialogResult();
        for (int round = 0; round < 20; round++) {
            List<McpMainWindow.PendingDialog> dialogs = mainWindow.takePendingDialogs();
            if (dialogs.isEmpty()) {
                break;
            }
            for (McpMainWindow.PendingDialog dialog : dialogs) {
                boolean confirm = true;
                if (dialog.problems != null) {
                    for (IOFXProblem problem : dialog.problems) {
                        if (!problem.isWarningOnly() && dialog.run >= 0) {
                            // Ein Fehler in einem Lauf einer Mehrfachausführung: gehört zu diesem Lauf.
                            result.runErrors.computeIfAbsent(dialog.run, run -> new ArrayList<>())
                                    .add(problem.getSimpleUserText());
                            continue;
                        }
                        result.messages.add(message(problem.isWarningOnly() ? "hint" : "error", problem.getSimpleUserText()));
                        result.error |= !problem.isWarningOnly();
                    }
                } else if (dialog.type == IToolkit_MainWindow.DlgType.QUESTIONCLOSE_SMALL) {
                    confirm = discardChanges;
                    result.questionDeclined |= !discardChanges;
                } else {
                    boolean isError = dialog.type == IToolkit_MainWindow.DlgType.ERROR_SMALL
                            || dialog.type == IToolkit_MainWindow.DlgType.ERROR_LARGE;
                    if (isError && dialog.run >= 0) {
                        // Ein Fehlerdialog der Runtime (Exception, Guard) in einem Lauf: technisch gescheitert.
                        result.runFailures.computeIfAbsent(dialog.run, run -> new ArrayList<>())
                                .add(dialog.text == null ? "" : dialog.text);
                    } else {
                        result.messages.add(message(isError ? "error" : "info", dialog.text));
                        result.error |= isError;
                    }
                }
                if (dialog.callback != null) {
                    dialog.callback.run(confirm);
                }
            }
        }
        for (String toast : mainWindow.takeToasts()) {
            result.messages.add(message("info", toast));
        }
        return result;
    }

    private static Map<String, Object> message(String level, String text) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("level", level);
        message.put("text", text == null ? "" : text);
        return message;
    }

    private void touch() {
        if (shutDown) {
            // Die Instanz ist zwischen dem Nachschlagen und diesem Aufruf zu Ende gegangen.
            throw new Refusal("The appinstance '" + tag + "' has just ended. Call again to work in a new one.");
        }
        lastUsedMillis = System.currentTimeMillis();
    }
}
