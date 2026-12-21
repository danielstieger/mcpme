package org.modellwerkstatt.mcpme.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Verfolgt eine Mehrfachausführung: Die Runtime startet einen Command je ausgewählter Zeile einmal und
 * meldet dem Hauptfenster jeden Lauf, bevor er beginnt (IToolkit_MainWindow.multiExecRunStarts). Damit
 * weiß der Server, welcher Lauf gerade dran ist, und ordnet ihm die Meldungen zu, die währenddessen
 * eintreffen.
 *
 * Der Zähler hält nur Positionen, keine Objekte der Anwendung.
 */
public final class RunTracker {

    private final String tableId;
    /** Die Positionen der Zeilen in der Tabelle beim Start, in der Reihenfolge der Läufe. */
    private final List<Integer> positions;
    private int current = -1;

    RunTracker(String tableId, List<Integer> positions) {
        this.tableId = tableId;
        this.positions = new ArrayList<>(positions);
    }

    /**
     * Die Runtime meldet den Beginn eines Laufs.
     *
     * @param run der Lauf, von 1 an gezählt
     */
    public void runStarts(int run) {
        if (run >= 1 && run <= positions.size()) {
            current = run - 1;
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
        return positions.size();
    }

    public int positionOf(int run) {
        return positions.get(run);
    }

    public String tableId() {
        return tableId;
    }
}
