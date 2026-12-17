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
 * Bei einem Formular wird je Feld verglichen: Sind es dieselben Felder in derselben Reihenfolge, kommt das
 * Formular nur mit den geänderten Feldern, mit 'unchangedFields'.
 *
 * Bei einer Tabelle wird je Position verglichen: Ist ihr Kopf mit den Spalten gleich, kommt sie ohne
 * Spalten und nur mit den Zeilen, die an ihrer Position neu oder anders sind, mit 'unchangedRows'. Eine
 * verschobene Zeile ist an ihrer neuen Position anders und kommt deshalb neu; die Position bleibt die Adresse.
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
                Map<String, Object> sent = (Map<String, Object>) blocks.get("form " + id);
                now.put("form " + id, copy(form));
                if (full || sent == null) {
                    kept.add(form);
                } else if (form.equals(sent)) {
                    unchanged.add(id);
                } else {
                    kept.add(changedFields(form, sent));
                }
            }
            replace(state, "forms", kept);
        }

        List<Map<String, Object>> tables = (List<Map<String, Object>>) state.get("tables");
        if (tables != null) {
            List<Map<String, Object>> kept = new ArrayList<>();
            for (Map<String, Object> table : tables) {
                String id = (String) table.get("table");
                Map<String, Object> sent = (Map<String, Object>) blocks.get("table " + id);
                now.put("table " + id, copy(table));
                if (full || sent == null) {
                    kept.add(table);
                } else if (table.equals(sent)) {
                    unchanged.add(id);
                } else {
                    kept.add(changedRows(table, sent, maxRows));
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

    /**
     * Das Formular nur mit den Feldern, die anders sind als zuletzt geliefert. Das geht, solange es dieselben
     * Felder in derselben Reihenfolge sind und sich am Formular selbst nichts geändert hat; sonst kommt es ganz.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> changedFields(Map<String, Object> form, Map<String, Object> sent) {
        List<Map<String, Object>> fields = (List<Map<String, Object>>) form.get("fields");
        List<Map<String, Object>> sentFields = (List<Map<String, Object>>) sent.get("fields");
        if (fields.size() != sentFields.size() || !without(form, List.of("fields")).equals(without(sent, List.of("fields")))) {
            return form;
        }
        List<Map<String, Object>> changed = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            if (!fields.get(i).get("field").equals(sentFields.get(i).get("field"))) {
                return form;
            }
            if (!fields.get(i).equals(sentFields.get(i))) {
                changed.add(fields.get(i));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("form", form.get("form"));
        result.put("unchangedFields", true);
        result.put("fields", changed);
        return result;
    }

    /** Was sich an einer Tabelle ändert, solange die Seite steht; alles andere ist ihr Kopf. */
    private static final List<String> TABLE_VALUES =
            List.of("rowCount", "rows", "selection", "selectionBy", "summary", "selectionSummary");

    /**
     * Die Tabelle ohne Kopf und nur mit den Zeilen, die an ihrer Position neu oder anders sind als zuletzt
     * geliefert; dazu Gesamtzahl, Auswahl und Summenzeilen, wie sie jetzt sind. Ausgewählte Zeilen jenseits
     * der ersten stehen immer dabei. Ist der Kopf anders, etwa die Spalten, kommt die Tabelle ganz.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> changedRows(Map<String, Object> table, Map<String, Object> sent,
                                                   int maxRows) {
        if (!without(table, TABLE_VALUES).equals(without(sent, TABLE_VALUES))) {
            return table;
        }
        List<Object> rows = (List<Object>) table.get("rows");
        List<Object> sentRows = (List<Object>) sent.get("rows");
        int first = firstRows(table, maxRows);
        int sentFirst = firstRows(sent, maxRows);
        List<Object> shown = new ArrayList<>();
        for (int i = 0; i < first; i++) {
            if (i >= sentFirst || !rows.get(i).equals(sentRows.get(i))) {
                shown.add(rows.get(i));
            }
        }
        shown.addAll(rows.subList(first, rows.size()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("table", table.get("table"));
        result.put("unchangedRows", true);
        result.put("rowCount", table.get("rowCount"));
        if (!shown.isEmpty()) {
            result.put("rows", shown);
        }
        for (String key : List.of("selection", "selectionBy", "summary", "selectionSummary")) {
            if (table.containsKey(key)) {
                result.put(key, table.get(key));
            }
        }
        return result;
    }

    /** Wie viele der Zeilen die ersten der Tabelle sind; was in 'rows' danach kommt, sind ausgewählte Zeilen. */
    private static int firstRows(Map<String, Object> table, int maxRows) {
        int rowCount = ((Number) table.get("rowCount")).intValue();
        return Math.min(Math.min(maxRows, rowCount), ((List<?>) table.get("rows")).size());
    }

    private static Map<String, Object> without(Map<String, Object> map, List<String> keys) {
        Map<String, Object> rest = new LinkedHashMap<>(map);
        rest.keySet().removeAll(keys);
        return rest;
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
