package org.modellwerkstatt.mcpme.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Verfolgt eine Mehrfachausführung: Die Runtime startet einen Command je ausgewählter Zeile einmal und
 * meldet dem Hauptfenster jeden Lauf, bevor er beginnt (IToolkit_MainWindow.multiExecRunStarts). Damit
 * weiß der Server, welcher Lauf gerade dran ist, und ordnet ihm die Meldungen zu, die währenddessen
 * eintreffen.
 *
 * Der Zähler hält nur die Kennungen der Zeilen, keine Objekte der Anwendung.
 */
public final class RunTracker {

    private final String tableId;
    /** Die Kennungen der Zeilen, wie sie beim Start waren, in der Reihenfolge der Läufe. */
    private final List<String> rows;
    private int current = -1;

    RunTracker(String tableId, List<String> rows) {
        this.tableId = tableId;
        this.rows = new ArrayList<>(rows);
    }

    /**
     * Die Runtime meldet den Beginn eines Laufs.
     *
     * @param run der Lauf, von 1 an gezählt
     */
    public void runStarts(int run) {
        if (run >= 1 && run <= rows.size()) {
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
        return rows.size();
    }

    /** Die Kennung der Zeile eines Laufs, wie sie beim Start war. */
    public String rowOf(int run) {
        return rows.get(run);
    }

    public String tableId() {
        return tableId;
    }
}
