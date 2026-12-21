package org.modellwerkstatt.mcpme.core;

import org.modellwerkstatt.dataux.runtime.core.BasisCmdStart;
import org.modellwerkstatt.dataux.runtime.core.CompoundOuterCmdStart;
import org.modellwerkstatt.dataux.runtime.core.ISelectionController;
import org.modellwerkstatt.dataux.runtime.genspecification.CmdAction;

import org.modellwerkstatt.objectflow.runtime.IOFXSelection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ein Eintrag, über den sich ein Command aus dem Kontext starten lässt: der Command, seine Beschriftung
 * und die Parameter, die das Modell an dieser Stelle vorsieht. Derselbe Command kann mehrfach
 * vorkommen, auch mit gleicher Beschriftung; die Kennung aus Herkunft und Position unterscheidet sie.
 */
public final class Entry {

    public final String id;
    public final CmdAction action;
    public final String origin;
    public final String group;
    private BasisCmdStart start;
    private boolean startAsked;

    Entry(String id, CmdAction action, String origin, String group) {
        this.id = id;
        this.action = action;
        this.origin = origin;
        this.group = group;
    }

    public String label() {
        return action.labelText == null ? "" : action.labelText;
    }

    /** Fragt die Runtime, ob der Command an dieser Stelle jetzt startbar ist. */
    public boolean isStartable() {
        return action.reevalEnabled();
    }

    /**
     * Der Start, den die Runtime für diesen Eintrag auslösen würde: dieselbe Abfrage wie beim Start,
     * ohne Parameter. Null, wenn die Action ihn nicht liefern kann.
     */
    private BasisCmdStart start() {
        if (!startAsked) {
            startAsked = true;
            try {
                start = action.configCompoundOuterCmdStartOrJustBasisCmdStart(null);
            } catch (RuntimeException e) {
                // ohne Auskunft gilt der Eintrag als einfacher Start
            }
        }
        return start;
    }

    /** Der zusammengesetzte Start mit innerem Command hinter diesem Eintrag, oder null. */
    private CompoundOuterCmdStart compound() {
        return start() instanceof CompoundOuterCmdStart compound && compound.hasInnerGe() ? compound : null;
    }

    /** Ob der Eintrag seinen Command innerhalb eines anderen ausführt (im Modell: compound command). */
    public boolean isCompound() {
        return compound() != null;
    }

    /** Der Command, den der Eintrag meint: bei einem zusammengesetzten Start der innere. */
    public String command() {
        CompoundOuterCmdStart compound = compound();
        return compound == null ? action.commandFqName : compound.getInnerGeCmd();
    }

    /**
     * Ob ein Start jetzt auf diese ausgewählten Zeilen wirken würde. Gerechnet wird wie beim Start und wie
     * die Runtime es selbst für die Mehrfachauswahl prüft:
     * die Parameter, die sie aus der Auswahl bildet, enthalten eine der Zeilen; oder sie fallen anders
     * aus, wenn an Stelle der Auswahl eine andere Zeile steht (etwa weil nur die ID der Zeile eingeht);
     * oder es gibt keine Parameter, weil mehrere Zeilen ausgewählt sind und je Zeile gestartet wird.
     *
     * @param selected  die ausgewählten Zeilenobjekte einer Tabelle
     * @param otherRow  eine nicht ausgewählte Zeile derselben Tabelle zum Vergleich, oder null
     */
    public boolean wouldRunOn(List<?> selected, Object otherRow) {
        try {
            ISelectionController controller = action.getLocalSelController();
            Object[] params = action.calculateParams();
            if (params == null) {
                IOFXSelection<?> local = controller == null ? null : controller.getLocalSelection();
                return local != null && containsAny(local.getObjects(), selected);
            }
            if (containsAny(Arrays.asList(params), selected)) {
                return true;
            }
            if (otherRow == null || controller == null) {
                return false;
            }
            Object[] withOtherRow;
            try {
                controller.setSelectionObjectToReplace(otherRow);
                withOtherRow = action.calculateParams();
            } finally {
                controller.clearSelectionObjectToReplace();
            }
            return !Arrays.deepEquals(params, withOtherRow);
        } catch (RuntimeException e) {
            // ohne Auskunft gilt: wirkt nicht auf die Auswahl
            return false;
        }
    }

    /** Ob eines der Objekte, auch innerhalb einer Liste, eine der Zeilen ist (dasselbe Objekt). */
    private static boolean containsAny(List<?> objects, List<?> rows) {
        for (Object object : objects) {
            if (object instanceof List<?> list) {
                if (containsAny(list, rows)) {
                    return true;
                }
                continue;
            }
            for (Object row : rows) {
                if (object == row) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Die Parameter, mit denen ein Start jetzt liefe: dieselbe Rechnung wie in CmdAction.startCommand().
     * Null, wenn sie sich nicht bilden lassen. Der Aufrufer hält sie nicht über seinen Aufruf hinaus.
     */
    public Object[] startParams() {
        try {
            return action.calculateParams();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Die Objekte, für die ein Start jetzt je einen Lauf auslösen würde, in der Reihenfolge der Läufe: die
     * Auswahl, die die Runtime dafür abarbeitet. Null ohne Mehrfachausführung.
     */
    public List<Object> runObjects() {
        if (!action.isMultiExec()) {
            return null;
        }
        try {
            ISelectionController controller = action.getLocalSelController();
            IOFXSelection<?> selection = controller == null ? null : controller.getLocalSelection();
            return selection == null || selection.size() < 2 ? null : new ArrayList<Object>(selection.getObjects());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Wie viele Zeilen dort ausgewählt sind, wo der Eintrag seine Parameter hernimmt. */
    private int selectedRows() {
        try {
            ISelectionController controller = action.getLocalSelController();
            IOFXSelection<?> selection = controller == null ? null : controller.getLocalSelection();
            return selection == null ? 0 : selection.size();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * Mehrfachausführung: Sind mindestens zwei Zeilen ausgewählt, startet die Runtime den Command je Zeile
     * einmal, nacheinander und jeden Lauf für sich. Null, wenn der Eintrag das nicht vorsieht.
     */
    private Map<String, Object> perRow() {
        if (!action.isMultiExec()) {
            return null;
        }
        Map<String, Object> perRow = new LinkedHashMap<>();
        int rows = selectedRows();
        if (rows >= 2) {
            perRow.put("runs", rows);
        }
        // Nach einem abgebrochenen Lauf: mit der nächsten Zeile weitermachen oder aufhören.
        perRow.put("afterCancelledRun", action.isMultiGoOnWhenCanceled() ? "continue" : "stop");
        return perRow;
    }

    /**
     * Was der Agent über den Ablauf wissen muss, bevor er startet: ob der Command je ausgewählter Zeile
     * läuft. Leer bei einem einfachen Start. Ob ein Start eine Seite öffnet, steht nicht am Eintrag: Ein
     * Benutzer der Oberflächen sieht es vorher auch nicht, und das Ergebnis des Starts zeigt es.
     */
    public Map<String, Object> startInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        Map<String, Object> perRow = perRow();
        if (perRow != null) {
            info.put("perRow", perRow);
        }
        return info;
    }

    /**
     * Der Eintrag für den Agenten. Den FQ-Namen des Commands nennt er nicht: Gestartet wird über die
     * Kennung, und ein Benutzer der Oberflächen sieht den Namen auch nicht.
     */
    public Map<String, Object> describe() {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("entry", id);
        entry.put("label", label());
        entry.putAll(startInfo());
        entry.put("from", origin);
        if (group != null) {
            entry.put("group", group);
        }
        // Der Tooltip des Commands: ein Kommentar aus dem Modell oder, ohne Kommentar, seine Berechtigungen.
        String description = action.getToolTip();
        if (description != null && !description.isBlank()) {
            entry.put("description", description.trim());
        }
        entry.put("startable", isStartable());
        return entry;
    }
}
