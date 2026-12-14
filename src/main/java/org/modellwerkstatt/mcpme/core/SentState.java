package org.modellwerkstatt.mcpme.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Was der Agent zu einem offenen Command zuletzt geliefert bekam, in Blöcken: jedes Formular, jede
 * Tabelle, die Commands der Seite, HTML und Diagramme. Ein Block, der seitdem gleich geblieben ist,
 * steht im nächsten Ergebnis nicht noch einmal, sondern nur mit seiner Kennung unter 'unchanged'.
 *
 * Verglichen wird, was der Agent sieht, also die fertige Ausgabe, nicht die Daten der Runtime. Was ein
 * Ergebnis weder ausschreibt noch unter 'unchanged' nennt, gibt es auf der Seite nicht mehr.
 *
 * Bei einer Tabelle sind Auswahl und Zeilen getrennt: Ändert sich nur die Auswahl, kommt die Tabelle
 * ohne Spalten und ohne ihre ersten Zeilen, mit 'unchangedRows'.
 */
final class SentState {

    static final String COMMANDS = "commands";
    static final String HTML = "html";
    static final String CHARTS = "charts";

    private Map<String, Object> blocks = new HashMap<>();

    /**
     * Merkt sich die Blöcke des Zustands und nimmt die unveränderten heraus.
     *
     * @param state   der vollständige Zustand, wie PageView ihn beschreibt; wird verändert
     * @param maxRows Obergrenze der Zeilen je Tabelle; was in 'rows' darüber hinausgeht, sind ausgewählte Zeilen
     * @param full    nichts weglassen, nur merken
     */
    @SuppressWarnings("unchecked")
    void apply(Map<String, Object> state, int maxRows, boolean full) {
        Map<String, Object> now = new HashMap<>();
        List<String> unchanged = new ArrayList<>();

        List<Map<String, Object>> forms = (List<Map<String, Object>>) state.get("forms");
        if (forms != null) {
            List<Map<String, Object>> kept = new ArrayList<>();
            for (Map<String, Object> form : forms) {
                String id = (String) form.get("form");
                now.put("form " + id, copy(form));
                if (!full && form.equals(blocks.get("form " + id))) {
                    unchanged.add(id);
                } else {
                    kept.add(form);
                }
            }
            replace(state, "forms", kept);
        }

        List<Map<String, Object>> tables = (List<Map<String, Object>>) state.get("tables");
        if (tables != null) {
            List<Map<String, Object>> kept = new ArrayList<>();
            for (Map<String, Object> table : tables) {
                String id = (String) table.get("table");
                List<Object> rows = (List<Object>) table.get("rows");
                int first = Math.min(Math.min(maxRows, ((Number) table.get("rowCount")).intValue()), rows.size());

                // Spalten, Gesamtzahl und die ersten Zeilen ...
                Map<String, Object> content = new LinkedHashMap<>(table);
                content.remove("selection");
                content.remove("selectionBy");
                content.remove("selectionSummary");
                content.put("rows", new ArrayList<>(rows.subList(0, first)));
                // ... und getrennt davon die Auswahl mit den ausgewählten Zeilen jenseits der ersten.
                Map<String, Object> selection = new LinkedHashMap<>();
                selection.put("table", id);
                selection.put("unchangedRows", true);
                if (first < rows.size()) {
                    selection.put("rows", new ArrayList<>(rows.subList(first, rows.size())));
                }
                selection.put("selection", table.get("selection"));
                if (table.containsKey("selectionBy")) {
                    selection.put("selectionBy", table.get("selectionBy"));
                }
                if (table.containsKey("selectionSummary")) {
                    selection.put("selectionSummary", table.get("selectionSummary"));
                }

                now.put("table " + id, copy(content));
                now.put("selection " + id, copy(selection));
                if (full || !content.equals(blocks.get("table " + id))) {
                    kept.add(table);
                } else if (selection.equals(blocks.get("selection " + id))) {
                    unchanged.add(id);
                } else {
                    kept.add(selection);
                }
            }
            replace(state, "tables", kept);
        }

        for (String key : List.of(COMMANDS, HTML, CHARTS)) {
            Object block = state.get(key);
            if (block == null) {
                continue;
            }
            now.put(key, copy(block));
            if (!full && block.equals(blocks.get(key))) {
                state.remove(key);
                unchanged.add(key);
            }
        }

        if (!unchanged.isEmpty()) {
            state.put("unchanged", unchanged);
        }
        blocks = now;
    }

    private static void replace(Map<String, Object> state, String key, List<Map<String, Object>> kept) {
        if (kept.isEmpty()) {
            state.remove(key);
        } else {
            state.put(key, kept);
        }
    }

    /** Eine eigene Kopie: Listen der Formen, etwa die Einträge eines Auswahlfelds, können sich später ändern. */
    private static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(entry.getKey(), copy(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(copy(item));
            }
            return result;
        }
        return value;
    }
}
