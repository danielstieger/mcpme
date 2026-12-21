package org.modellwerkstatt.mcpme.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Verfolgt eine Mehrfachausführung: Die Runtime startet einen Command je ausgewählter Zeile einmal und
 * setzt vor jedem Lauf die Auswahl der Tabelle auf das Objekt dieses Laufs. Daran liest der Server mit,
 * welcher Lauf gerade dran ist, und ordnet ihm die Meldungen zu, die währenddessen eintreffen.
 *
 * Setzt die Runtime die Auswahl nicht je Lauf (Mehrfachausführung ohne Oberfläche), sieht der Server keinen
 * Lauf beginnen; dann gibt es keine Zuordnung.
 */
public final class RunTracker {

    private final String tableId;
    /** Die Objekte der Läufe in der Reihenfolge, in der die Runtime sie abarbeitet. */
    private final List<Object> objects;
    /** Ihre Positionen in der Tabelle beim Start. */
    private final List<Integer> positions;
    private int current = -1;

    RunTracker(String tableId, List<?> objects, List<Integer> positions) {
        this.tableId = tableId;
        this.objects = new ArrayList<>(objects);
        this.positions = new ArrayList<>(positions);
    }

    /**
     * Die Tabelle meldet eine Auswahl. Ein Lauf beginnt, wenn sie genau aus dem Objekt des nächsten Laufs
     * besteht; jede andere Auswahl, etwa eine, die der Command selbst setzt, zählt nicht.
     */
    public void selectionSeen(List<?> selected) {
        if (selected == null || selected.size() != 1 || current + 1 >= objects.size()) {
            return;
        }
        Object next = objects.get(current + 1);
        Object seen = selected.get(0);
        if (seen == next || (seen != null && seen.equals(next))) {
            current++;
        }
    }

    /** Der laufende Lauf, von 0 an gezählt, oder -1, solange keiner begonnen hat. */
    public int current() {
        return current;
    }

    public int started() {
        return current + 1;
    }

    public int total() {
        return objects.size();
    }

    public int positionOf(int run) {
        return positions.get(run);
    }

    public String tableId() {
        return tableId;
    }
}
