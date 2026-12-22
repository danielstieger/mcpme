package org.modellwerkstatt.mcpme.core;

import org.modellwerkstatt.dataux.runtime.core.ICommandContainer;
import org.modellwerkstatt.dataux.runtime.core.ISelectionController;
import org.modellwerkstatt.dataux.runtime.extensions.IDlgt;
import org.modellwerkstatt.dataux.runtime.genspecification.AbstractAction;
import org.modellwerkstatt.dataux.runtime.genspecification.CmdAction;
import org.modellwerkstatt.dataux.runtime.genspecification.DelegateFormComponent;
import org.modellwerkstatt.dataux.runtime.genspecification.MenuAction;
import org.modellwerkstatt.dataux.runtime.genspecification.TableComponent;
import org.modellwerkstatt.mcpme.ui.McpChoiceEditor;
import org.modellwerkstatt.mcpme.ui.McpCommandUi;
import org.modellwerkstatt.mcpme.ui.McpDateEditor;
import org.modellwerkstatt.mcpme.ui.McpDelegateForm;
import org.modellwerkstatt.mcpme.ui.McpEditor;
import org.modellwerkstatt.mcpme.ui.McpForm;
import org.modellwerkstatt.mcpme.ui.McpFormContainer;
import org.modellwerkstatt.mcpme.ui.McpChartForm;
import org.modellwerkstatt.mcpme.ui.McpHtmlForm;
import org.modellwerkstatt.mcpme.ui.McpTabForm;
import org.modellwerkstatt.mcpme.ui.McpTableForm;
import org.modellwerkstatt.objectflow.runtime.IOFXProblem;
import org.modellwerkstatt.objectflow.runtime.OFXConclusionInformation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Die aktuelle Seite eines offenen Commands, wie der Agent sie sieht: Formulare mit Feldern, Tabellen,
 * die Commands, die die Seite anbietet, und die Conclusion Actions.
 *
 * Die Sicht wird bei jedem Aufruf aus den Formen neu gebildet. Dabei entstehen die Kennungen, über die
 * der Agent Felder, Tabellen und Einträge benennt; sie sind bei jedem Öffnen derselben Seite gleich.
 */
public class PageView {

    private static final class FormInfo {
        String id;
        String group;
        McpDelegateForm<?> form;
        List<String> fieldIds = new ArrayList<>();
        List<McpEditor> editors = new ArrayList<>();
    }

    private static final class TableInfo {
        String id;
        String group;
        McpTableForm<?> table;
    }

    private final McpCommandUi ui;
    private final List<FormInfo> forms = new ArrayList<>();
    private final List<TableInfo> tables = new ArrayList<>();
    private final Map<String, McpEditor> fields = new LinkedHashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private String html;
    private final List<McpChartForm<?>> charts = new ArrayList<>();

    public PageView(McpCommandUi ui) {
        this.ui = ui;
        McpForm<?> root = ui.getContent();
        if (root != null) {
            collect(root, null);
            nameTables();
            nameFields();
            collectEntries(root);
        }
    }

    public McpCommandUi getUi() {
        return ui;
    }

    /** Das Feld mit dieser Kennung, oder null. */
    public McpEditor field(String id) {
        return fields.get(id);
    }

    /** Die Tabelle mit dieser Kennung, oder null. */
    public McpTableForm<?> table(String id) {
        for (TableInfo info : tables) {
            if (info.id.equalsIgnoreCase(id.trim())) {
                return info.table;
            }
        }
        return null;
    }

    /** Die Kennung der Tabelle, die alle diese Zeilenobjekte zeigt, oder null. */
    public String tableShowing(List<?> objects) {
        for (TableInfo info : tables) {
            boolean all = !objects.isEmpty();
            for (Object object : objects) {
                all &= info.table.positionOf(object) >= 0;
            }
            if (all) {
                return info.id;
            }
        }
        return null;
    }

    public List<String> tableIds() {
        List<String> ids = new ArrayList<>();
        for (TableInfo info : tables) {
            ids.add(info.id);
        }
        return ids;
    }

    /**
     * Zeilen einer Tabelle: ein Bereich nach Position, die Treffer einer Textsuche über die Zellentexte,
     * oder beides. Höchstens maxRows Zeilen; gibt es mehr, nennt das Ergebnis die Position zum Fortsetzen.
     */
    public Map<String, Object> rows(String tableId, Integer from, Integer to, String search, int maxRows,
                                    boolean showFolded) {
        McpTableForm<?> table = table(tableId);
        if (table == null) {
            throw new AppInstance.Refusal("The current page has no table '" + tableId + "'. Tables: " + tableIds());
        }
        int first = from == null ? 0 : Math.max(0, from);
        int last = to == null ? table.getRowCount() - 1 : Math.min(table.getRowCount() - 1, to);
        String needle = search == null || search.isBlank() ? null : search.trim().toLowerCase();

        List<List<Object>> rows = new ArrayList<>();
        Integer continueAt = null;
        int matches = 0;
        for (int position = first; position <= last; position++) {
            if (needle != null && !matches(table, position, needle, showFolded)) {
                continue;
            }
            matches++;
            if (rows.size() < maxRows) {
                rows.add(row(table, position, showFolded));
            } else if (continueAt == null) {
                continueAt = position;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("table", tableId);
        result.put("columns", columnLabels(table, showFolded));
        result.put("rowCount", table.getRowCount());
        if (needle != null) {
            result.put("matches", matches);
        }
        result.put("rows", rows);
        if (continueAt != null) {
            result.put("more", "Not all rows fit; continue with from=" + continueAt + ".");
        }
        result.put("selection", rowIds(table, table.selectedPositions()));
        putSelectionBy(result, table);
        return result;
    }

    /**
     * Sagt dem Agenten, wenn nicht er die ausgewählten Zeilen bestimmt hat, sondern die Anwendung: beim
     * Laden die erste Zeile, oder ein Command hat die Auswahl geändert.
     */
    private static void putSelectionBy(Map<String, Object> result, McpTableForm<?> table) {
        if (!table.getSelectedObjects().isEmpty() && !table.isSelectionFromAgent()) {
            result.put("selectionBy", "application");
        }
    }

    /**
     * Die Tabelle, in der die Anwendung Zeilen ausgewählt hat, auf die ein Start dieses Eintrags wirken
     * würde, oder null. Der Agent hat diese Zeilen nicht gewählt; er soll sie nennen.
     */
    public String tableWithInheritedSelection(Entry entry) {
        for (TableInfo info : tables) {
            McpTableForm<?> table = info.table;
            List<?> selected = table.getSelectedObjects();
            if (!table.isSelectable() || selected.isEmpty() || table.isSelectionFromAgent()) {
                continue;
            }
            if (entry.wouldRunOn(selected, otherRow(table, selected))) {
                return info.id;
            }
        }
        return null;
    }

    /** Eine Zeile der Tabelle, die nicht ausgewählt ist, oder null, wenn es keine gibt. */
    private static Object otherRow(McpTableForm<?> table, List<?> selected) {
        for (int position = 0; position < table.getRowCount(); position++) {
            Object row = table.rowAt(position);
            boolean isSelected = false;
            for (Object object : selected) {
                isSelected |= object == row;
            }
            if (!isSelected) {
                return row;
            }
        }
        return null;
    }

    /** Die Zeile als kurzer Text, für Meldungen. */
    public String rowText(String tableId, int position) {
        String text = String.join(" | ", table(tableId).cellTexts(position, false));
        return text.length() <= 80 ? text : text.substring(0, 80) + " …";
    }

    private static boolean matches(McpTableForm<?> table, int position, String needle, boolean showFolded) {
        for (String text : table.cellTexts(position, showFolded)) {
            if (text.toLowerCase().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> columnLabels(McpTableForm<?> table, boolean showFolded) {
        List<String> columns = new ArrayList<>();
        for (McpTableForm.Column column : table.getColumns()) {
            if (column.folded && !showFolded) {
                continue;
            }
            columns.add(column.label.isEmpty() ? column.property : column.label);
        }
        return columns;
    }

    public List<String> fieldIds() {
        return new ArrayList<>(fields.keySet());
    }

    /** Die Commands, die die Seite anbietet. */
    public List<Entry> getEntries() {
        return entries;
    }

    /** Ob die Seite gerade eine Fehlermeldung zeigt, etwa nach einer Eingabe, die die Runtime nicht annimmt. */
    public boolean hasErrorMessage() {
        McpForm<?> root = ui.getContent();
        if (root == null) {
            return false;
        }
        for (IOFXProblem problem : root.getProblems()) {
            if (!problem.isWarningOnly()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Die Conclusion mit dieser Kennung (conclusionName der Runtime), sofern sie für den Agenten eine
     * Conclusion Action ist. Die Update-Conclusion aktualisiert nur die Seite und ist kein eigener Schritt.
     */
    public OFXConclusionInformation conclusionAction(String id) {
        List<OFXConclusionInformation> all = ui.getConclusions();
        for (int i = 1; i < all.size(); i++) {
            OFXConclusionInformation info = all.get(i);
            if (info.conclusionName.equals(id) && !info.isUpdateConclusion()) {
                return info;
            }
        }
        return null;
    }

    public boolean isCancelable() {
        List<OFXConclusionInformation> all = ui.getConclusions();
        return !all.isEmpty() && all.get(0).enabled;
    }

    // ---- Aufbau ----------------------------------------------------------------------------------

    private void collect(McpForm<?> form, String group) {
        if (form instanceof McpDelegateForm<?> delegateForm) {
            FormInfo info = new FormInfo();
            info.id = "form" + (forms.size() + 1);
            info.group = group;
            info.form = delegateForm;
            forms.add(info);
        } else if (form instanceof McpTableForm<?> tableForm) {
            TableInfo info = new TableInfo();
            info.group = group;
            info.table = tableForm;
            tables.add(info);
        } else if (form instanceof McpHtmlForm<?> htmlForm) {
            html = htmlForm.getHtml();
        } else if (form instanceof McpChartForm<?> chartForm) {
            charts.add(chartForm);
        }
        for (McpForm<?> child : form.getChildForms()) {
            String childGroup = group;
            if (form instanceof McpTabForm<?> tabForm) {
                String label = tabForm.labelOf(child);
                childGroup = group == null ? label : group + " / " + label;
            }
            collect(child, childGroup);
        }
    }

    private void nameTables() {
        Map<String, Integer> seen = new HashMap<>();
        for (TableInfo info : tables) {
            Class<?> rowClass = info.table.getRowClass();
            String base = rowClass == null ? "table" : rowClass.getSimpleName();
            int count = seen.merge(base, 1, Integer::sum);
            info.id = count == 1 ? base : base + count;
        }
    }

    private void nameFields() {
        Map<String, Integer> occurrences = new HashMap<>();
        for (FormInfo info : forms) {
            for (McpEditor editor : info.form.getEditors()) {
                if (editor.getKind() == McpEditor.Kind.PLACEHOLDER) {
                    continue;
                }
                occurrences.merge(propertyOf(editor), 1, Integer::sum);
            }
        }
        for (FormInfo info : forms) {
            int unnamed = 0;
            for (McpEditor editor : info.form.getEditors()) {
                if (editor.getKind() == McpEditor.Kind.PLACEHOLDER) {
                    continue;
                }
                String property = propertyOf(editor);
                String id;
                if (property.isEmpty()) {
                    unnamed++;
                    id = info.id + ".field" + unnamed;
                } else if (occurrences.get(property) > 1) {
                    id = info.id + "." + property;
                } else {
                    id = property;
                }
                while (fields.containsKey(id)) {
                    id = id + "_";
                }
                fields.put(id, editor);
                info.fieldIds.add(id);
                info.editors.add(editor);
            }
        }
    }

    private static String propertyOf(McpEditor editor) {
        IDlgt delegate = editor.getDelegate();
        String property = delegate == null ? null : delegate.getPropertyName();
        return property == null ? "" : property;
    }

    private void collectEntries(McpForm<?> root) {
        if (root instanceof McpFormContainer<?> container) {
            addEntries(container.getMenu(), "page", "page");
        }
        for (TableInfo info : tables) {
            addEntries(info.table.getMenu(), info.id, "table " + info.id);
        }
    }

    private void addEntries(MenuAction menu, String idPrefix, String origin) {
        addEntries(menu, idPrefix, origin, null, new int[1]);
    }

    /**
     * Geht durch den Baum des Menüs, wie AppInstance.collect es für die Startseite tut: Ein Eintrag aus
     * einem Untermenü trägt dessen Beschriftung als Gruppe. Die Kennung zählt über alle Untermenüs hinweg.
     */
    private void addEntries(MenuAction menu, String idPrefix, String origin, String group, int[] position) {
        if (menu == null) {
            return;
        }
        for (AbstractAction item : menu.getAllItems()) {
            if (item instanceof CmdAction action) {
                position[0]++;
                entries.add(new Entry(idPrefix + "-" + position[0], action, origin, group));
            } else if (item instanceof MenuAction subMenu) {
                String label = subMenu.labelText == null || subMenu.labelText.isEmpty() ? null : subMenu.labelText;
                String subGroup = group == null ? label : (label == null ? group : group + " / " + label);
                addEntries(subMenu, idPrefix, origin, subGroup, position);
            }
            // alles andere ist ein Trennstrich
        }
    }

    // ---- Zustand für den Agenten -----------------------------------------------------------------

    /**
     * @param maxRows    Obergrenze der Zeilen je Tabelle
     * @param showFolded gefaltete Spalten liefern
     * @param fileInfo   liefert zu Kennung und Feld eines Upload- oder Bildfelds, was der Agent zum Hochladen
     *                   beziehungsweise Ansehen braucht; die Einträge kommen ins Feld
     */
    public void describeInto(Map<String, Object> state, int maxRows, boolean showFolded, boolean mustCompleteFirst,
                             BiFunction<String, McpEditor, Map<String, Object>> fileInfo) {
        ICommandContainer container = ui.getContainer();

        Map<String, Object> command = new LinkedHashMap<>();
        command.put("handle", ui.getHandle());
        command.put("title", ui.getWindowTitle());
        if (container != null) {
            command.put("readOnly", container.isReadOnly());
        }
        if (!ui.getNotification().isEmpty()) {
            command.put("notice", ui.getNotification());
        }
        if (mustCompleteFirst) {
            // Solange dieser Command offen ist, lässt sich kein anderer starten oder aktivieren.
            command.put("mustCompleteFirst", true);
        }
        state.put("command", command);

        McpForm<?> root = ui.getContent();
        if (root != null) {
            String[] titleLines = root.getTitleText().split("\\r?\\n", 2);
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("title", titleLines[0]);
            if (titleLines.length > 1 && !titleLines[1].isBlank()) {
                page.put("subtitle", titleLines[1]);
            }
            state.put("page", page);

            List<Map<String, Object>> pageMessages = new ArrayList<>();
            for (IOFXProblem problem : root.getProblems()) {
                String text = problem.getSimpleUserText();
                if (text == null || text.isBlank()) {
                    // Nur ein Eingabefehler; der Text steht am Feld.
                    continue;
                }
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("level", problem.isWarningOnly() ? "hint" : "error");
                message.put("text", text);
                pageMessages.add(message);
            }
            if (!pageMessages.isEmpty()) {
                state.put("pageMessages", pageMessages);
            }
        }

        if (html != null) {
            state.put("html", html);
        }
        if (!charts.isEmpty()) {
            List<Map<String, Object>> chartList = new ArrayList<>();
            for (McpChartForm<?> chart : charts) {
                chartList.add(chart.getData());
            }
            state.put("charts", chartList);
        }

        List<Map<String, Object>> formList = new ArrayList<>();
        for (FormInfo info : forms) {
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("form", info.id);
            putIfText(form, "title", info.form.isRoot() ? "" : info.form.getTitleText());
            putIfText(form, "group", info.group);
            putMasterOfForm(form, bindingOf(info.form));
            List<Map<String, Object>> fieldList = new ArrayList<>();
            for (int i = 0; i < info.editors.size(); i++) {
                fieldList.add(describeField(info.fieldIds.get(i), info.editors.get(i), fileInfo));
            }
            form.put("fields", fieldList);
            formList.add(form);
        }
        if (!formList.isEmpty()) {
            state.put("forms", formList);
        }

        List<Map<String, Object>> tableList = new ArrayList<>();
        for (TableInfo info : tables) {
            tableList.add(describeTable(info, maxRows, showFolded));
        }
        if (!tableList.isEmpty()) {
            state.put("tables", tableList);
        }

        List<Map<String, Object>> commandList = new ArrayList<>();
        for (Entry entry : entries) {
            commandList.add(entry.describe());
        }
        if (!commandList.isEmpty()) {
            state.put("commands", commandList);
        }

        List<Map<String, Object>> actions = new ArrayList<>();
        List<OFXConclusionInformation> all = ui.getConclusions();
        for (int i = 1; i < all.size(); i++) {
            OFXConclusionInformation info = all.get(i);
            if (info.isUpdateConclusion()) {
                continue;
            }
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("action", info.conclusionName);
            action.put("label", info.buttonTitle);
            putIfText(action, "icon", info.iconName);
            if (info.isGoConclusion()) {
                action.put("default", true);
            }
            action.put("enabled", info.enabled);
            actions.add(action);
        }
        state.put("conclusionActions", actions);
        state.put("cancelable", isCancelable());
    }

    private Map<String, Object> describeField(String id, McpEditor editor,
                                              BiFunction<String, McpEditor, Map<String, Object>> fileInfo) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("field", id);
        field.put("label", editor.getLabelText());
        putIfText(field, "description", editor.getDescription());
        field.put("value", editor.valueForAgent());

        switch (editor.getKind()) {
            case TEXT_AREA -> field.put("kind", "text, multi-line");
            case STATUS, REFERENCE -> {
                field.put("kind", "choice");
                field.put("options", ((McpChoiceEditor) editor).getItems());
            }
            case DATE -> {
                field.put("kind", "date");
                putIfText(field, "format", ((McpDateEditor) editor).getFormat());
            }
            case IMAGE -> field.put("kind", "image");
            case UPLOAD -> field.put("kind", "file");
            default -> field.put("kind", "text");
        }
        if (editor.getKind() == McpEditor.Kind.TEXT || editor.getKind() == McpEditor.Kind.TEXT_AREA) {
            // Bei Auswahl- und Datumsfeldern ist der Platzhalter ein Bedienhinweis für die Oberfläche.
            putIfText(field, "hint", editor.getPrompt());
        }

        // Ein Upload-Feld ist editierbar, wenn es eine Datei annimmt; der Weg dorthin steht in 'upload'.
        boolean editable = editor.isEnabled() && editor.getKind() != McpEditor.Kind.IMAGE;
        field.put("editable", editable);
        if (editor.getKind() == McpEditor.Kind.UPLOAD || editor.getKind() == McpEditor.Kind.IMAGE) {
            // Upload: Eine Datei kommt nicht über set_fields, sondern über HTTP an die Adresse, die hier steht.
            // Bild: Adresse des Bildes und der Hinweis auf get_image.
            field.putAll(fileInfo.apply(id, editor));
        }
        if (editable && editor.isIssuesUpdate()) {
            field.put("refreshesPage", true);
        }
        putIfText(field, "error", editor.getErrorText());
        return field;
    }

    private Map<String, Object> describeTable(TableInfo info, int maxRows, boolean showFolded) {
        McpTableForm<?> table = info.table;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("table", info.id);
        putIfText(result, "title", table.isRoot() ? "" : table.getTitleText());
        putIfText(result, "group", info.group);
        Binding binding = Binding.of(bindingOf(table));
        TableInfo master = masterOf(info, binding);
        if (master != null) {
            // Die Zeilen hängen an der Auswahl in der anderen Tabelle und laden neu, wenn sie sich ändert.
            result.put("detailOf", master.id);
        }

        result.put("columns", columnLabels(table, showFolded));
        result.put("rowCount", table.getRowCount());

        List<Integer> selection = table.selectedPositions();
        List<List<Object>> rows = new ArrayList<>();
        int shown = Math.min(maxRows, table.getRowCount());
        for (int position = 0; position < shown; position++) {
            rows.add(row(table, position, showFolded));
        }
        // Ausgewählte Zeilen stehen immer im Ergebnis, auch jenseits der Obergrenze.
        for (int position : selection) {
            if (position >= shown) {
                rows.add(row(table, position, showFolded));
            }
        }
        result.put("rows", rows);
        result.put("selection", rowIds(table, selection));
        putSelectionBy(result, table);
        putIfText(result, "summary", table.getTableSummary());
        putIfText(result, "selectionSummary", table.getSelectionSummary());
        return result;
    }

    /**
     * Die Bindung eines Elements, wie der Selection Controller der Runtime sie als Pfad nennt
     * (ISelectionController.getBindingAsString): der Typ der Seite, die Properties bis zum Element, der
     * eigene Typ, etwa Rechnung.positionen.subpositionen.SubPos. Der Pfad bleibt im Server; der Agent
     * bekommt daraus nur 'detailOf'. Die Property, über die das Element gebunden ist, nennt der Server
     * nicht: Sie ist ein Name aus dem Modell, und was das Element zeigt, sagt sein Titel.
     */
    private record Binding(String ownPath, String masterPath) {

        static final Binding NONE = new Binding("", "");

        static Binding of(String path) {
            String[] segments = path == null || path.isEmpty() ? new String[0] : path.split("\\.");
            if (segments.length < 3) {
                // Der Controller der Seite selbst, oder keine Auskunft.
                return NONE;
            }
            String ownPath = String.join(".", List.of(segments).subList(0, segments.length - 1));
            String masterPath = String.join(".", List.of(segments).subList(0, segments.length - 2));
            return new Binding(ownPath, masterPath);
        }

        /** Ob das Element an einem anderen Element der Seite hängt und nicht am Objekt der Seite. */
        boolean hasMaster() {
            return masterPath.contains(".");
        }
    }

    /** Der Pfad der Bindung einer Tabelle, oder leer, wenn die Runtime keinen nennt. */
    private static String bindingOf(McpTableForm<?> table) {
        if (table.getController() instanceof TableComponent<?> component) {
            ISelectionController controller = component.getSelectionController();
            String path = controller == null ? null : controller.getBindingAsString();
            return path == null ? "" : path;
        }
        return "";
    }

    /** Der Pfad der Bindung eines Formulars, oder leer, wenn die Runtime keinen nennt. */
    private static String bindingOf(McpDelegateForm<?> form) {
        if (form.getController() instanceof DelegateFormComponent<?> component) {
            ISelectionController controller = component.getSelectionController();
            String path = controller == null ? null : controller.getBindingAsString();
            return path == null ? "" : path;
        }
        return "";
    }

    /**
     * Trägt ein, an welcher Tabelle der Seite ein Formular hängt. Hat es denselben Pfad wie eine Tabelle,
     * ist es am selben Selection Controller angemeldet und zeigt deren ausgewählte Zeile. Sonst gilt die
     * Regel der Tabellen: Es zeigt eine Property der ausgewählten Zeile.
     */
    private void putMasterOfForm(Map<String, Object> result, String path) {
        if (path.isEmpty()) {
            return;
        }
        for (TableInfo table : tables) {
            if (bindingOf(table.table).equals(path)) {
                result.put("detailOf", table.id);
                return;
            }
        }
        Binding binding = Binding.of(path);
        TableInfo master = masterOf(null, binding);
        if (master != null) {
            result.put("detailOf", master.id);
        }
    }

    /**
     * Die Tabelle der Seite, von deren Auswahl die Zeilen dieser Tabelle abhängen, oder null. Die Runtime
     * bindet eine Detail-Tabelle an eine Property des ausgewählten Objekts im übergeordneten Selection
     * Controller; Master ist die Tabelle, deren Pfad dort endet, wo der Pfad dieser Tabelle ohne ihre
     * Property endet.
     */
    private TableInfo masterOf(TableInfo info, Binding binding) {
        if (!binding.hasMaster()) {
            return null;
        }
        for (TableInfo other : tables) {
            if (other != info && Binding.of(bindingOf(other.table)).ownPath.equals(binding.masterPath)) {
                return other;
            }
        }
        return null;
    }

    private static List<Object> row(McpTableForm<?> table, int position, boolean showFolded) {
        List<Object> row = new ArrayList<>();
        row.add(rowId(table, position));
        row.addAll(table.cellTexts(position, showFolded));
        return row;
    }

    private static final Pattern ROW_ID = Pattern.compile("row(\\d{1,9})_([a-z0-9]{4})");
    /** 36 hoch 4: so viele Prüfwerte gibt es. */
    private static final int ROW_CHECKS = 36 * 36 * 36 * 36;

    /**
     * Die Kennung einer Zeile für den Agenten: ihre Position und ein Prüfwert über ihren Inhalt, etwa
     * row5_x7k2. Die Position bleibt die Adresse; am Prüfwert erkennt der Server, ob an der Position
     * noch die Zeile steht, die der Agent gesehen hat. Der Prüfwert rechnet sich aus allen Zellentexten,
     * auch denen gefalteter Spalten, und braucht kein Gedächtnis im Server.
     */
    public static String rowId(McpTableForm<?> table, int position) {
        int hash = String.join("\u001f", table.cellTexts(position, true)).hashCode();
        hash ^= hash >>> 16;
        String check = Integer.toString(Math.floorMod(hash, ROW_CHECKS), 36);
        return "row" + position + "_" + "0000".substring(check.length()) + check;
    }

    private static List<String> rowIds(McpTableForm<?> table, List<Integer> positions) {
        List<String> ids = new ArrayList<>();
        for (int position : positions) {
            ids.add(rowId(table, position));
        }
        return ids;
    }

    /**
     * Die Positionen zu den Kennungen, die der Agent nennt. Lehnt ab, wenn eine Kennung nicht die Form
     * einer Kennung hat, oder wenn an einer Position inzwischen eine andere Zeile steht oder keine mehr.
     * Die Ablehnung nennt jede solche Zeile mit dem, was dort jetzt steht, damit der Agent nicht neu lesen muss.
     */
    public List<Integer> positionsOf(String tableId, List<String> rowIds) {
        McpTableForm<?> table = table(tableId);
        List<Integer> positions = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        for (String rowId : rowIds) {
            Matcher named = ROW_ID.matcher(rowId == null ? "" : rowId.trim().toLowerCase());
            if (!named.matches()) {
                throw new AppInstance.Refusal("'" + rowId + "' does not name a row of table '" + tableId + "'. Name a "
                        + "row by its identifier, the first cell of the row, for example 'row5_x7k2'.");
            }
            int position = Integer.parseInt(named.group(1));
            if (position >= table.getRowCount()) {
                changed.add(named.group(0) + " is gone (the table has " + table.getRowCount() + " rows)");
            } else if (!rowId(table, position).equals(named.group(0))) {
                changed.add(named.group(0) + " is now " + rowId(table, position) + " '" + rowText(tableId, position) + "'");
            }
            positions.add(position);
        }
        if (!changed.isEmpty()) {
            int shown = Math.min(changed.size(), 10);
            throw new AppInstance.Refusal("The table '" + tableId + "' has changed since you got these rows: "
                    + String.join("; ", changed.subList(0, shown))
                    + (changed.size() > shown ? "; and " + (changed.size() - shown) + " more" : "")
                    + ". Nothing was done. Name the rows you mean by their identifiers as they are now.");
        }
        return positions;
    }

    private static void putIfText(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }
}
