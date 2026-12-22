# MCP-Server für MoWare – Spezifikation

Stand: 2026-11-17. Alle Abschnitte sind entschieden, soweit nicht unter [Offen und zu erproben](#offen-und-zu-erproben) genannt. Erprobt ist noch nichts; die Aussagen über die Runtime stammen aus dem Lesen ihres Codes und des generierten Codes zweier Anwendungen.

## Ziel

Ein eigenständiger MCP-Server in Java ergänzt die MoWare-Plattform. Er macht eine modellierte Anwendung für einen Agenten bedienbar.

- Der Agent sieht, was ein Benutzer sieht, und kann, was ein Benutzer mit seinen Rechten kann – nicht mehr.
- Der Agent unterstützt einen Sachbearbeiter. Dieser hat möglicherweise gleichzeitig die Browser-Anwendung am selben Server offen; beide arbeiten in getrennten Anwendungsinstanzen.

Technisch ist der Server eine weitere Implementierung der Toolkit-Schnittstelle der DataUX-Runtime, siehe [Einstieg](toolkit-schnittstelle.md).

## Leitlinien

1. **MCP ist first-class.** Alles, was der Agent sieht – Werkzeuge, Ergebnisse, Fehlermeldungen, Begriffe –, folgt Stil und Wortwahl von MCP. Begriffe der Oberflächen-Toolkits (Tab, Tile, Prompt-Fenster, Fold, Hotkey) kommen nach außen nicht vor. Die Frage bei jedem Entwurfsschritt lautet „Wie löst MCP das?“, nicht „Wie macht es eine bestehende Oberfläche?“.
2. **Möglichst viel Information.** Der Agent erhält alles, was ein Benutzer an der Oberfläche erreichen kann, ohne es eigens anfordern zu müssen.
3. **Immer im Auftrag einer Person.** Der Agent arbeitet nie selbständig. Jeder Aufruf gehört zu einer Person, die sich selbst angemeldet hat; alles, was der Agent tut, ist dieser Person zugeordnet und als Arbeit eines Agenten erkennbar.
4. **Nichts an der Runtime vorbei.** Rechte, Bedienbarkeit, Validierung und Sperren entscheidet die Runtime. Der Server bietet keinen Zugriff auf Daten oder Aktionen, den die modellierte Oberfläche nicht bietet.

## Begriffe für den Agenten

| Begriff | Bedeutung | Entspricht in der Runtime |
| --- | --- | --- |
| Command | Ein fachlicher Vorgang der Anwendung | `Command` |
| Verfügbare Commands | Was sich jetzt starten lässt | Menüs und Tiles des `AppUI Module`s; Menüs der aktuellen Seite |
| Offene Commands | Was gerade läuft | Laufende Command-Container |
| Handle | Kennung eines offenen Commands (`agent1-k7f-c1qf`, `agent1-k7f-c2xm`, …): Name der Anwendungsinstanz, ein zufälliges Stück, ein Zähler und zwei zufällige Buchstaben, das Gröbere vorn; jedes Werkzeug, das in einem Command arbeitet, nennt sie | Tab beziehungsweise Prompt |
| Conclusion Action | Ein Schritt, der die aktuelle Seite abschließt oder weiterführt | Page Conclusion (in den Oberflächen die Buttons am unteren Rand) |

Bewusst nicht verwendet: „Context“ (in MCP mehrfach belegt), „Session“ (die MCP-Session; die Anwendungsinstanz heißt nach außen „appinstance“), „Task“ (lang laufende Requests in MCP). Die `Action` aus DataUX – ein Menüeintrag, der einen Command startet – heißt nach außen „Command“.

## Betrieb

- Je Anwendung ein WAR in Tomcat 11; MCP über Streamable HTTP, zustandslos: Der Server vergibt keine MCP-Session und hält zwischen zwei Requests nichts für das Protokoll (`HttpServletStatelessServerTransport`). GET und DELETE beantwortet er mit 405. Die Browser-Anwendung bleibt auf Tomcat 9; beide laufen auf demselben Rechner in getrennten Tomcats.
- Je Person eine Anwendungsinstanz (`ApplicationMDI`), auf Wunsch des Agenten weitere (siehe „Mehrere offene Commands“). Für den Agenten heißt sie „appinstance“. Sie hängt an keiner Verbindung und übersteht, dass der Client sich neu verbindet. Der Agent beendet sie mit `end_appinstance`; sonst endet sie nach Leerlauf (siehe „Mehrere offene Commands“) und schließt dann alle offenen Commands.
- Der Server läuft neben der Browser-Anwendung; beide teilen sich Datenbank und Konfiguration der Anwendung, aber keine Anwendungsinstanz.
- Der Server tritt gegenüber der Runtime als dieselbe Plattform auf wie turkuforms; der Wert ist einstellbar. Welche Variante eines `Page Pane`s eine Page wählt (`isPlatform(...)`), ergibt sich aus der Plattform der Konfiguration; mit der Vorgabe ist es die Desktop-Variante.

Folge: `RT.core.Shutdown` ist an `javax.servlet` gebunden und in Tomcat 11 nicht verwendbar; der Server führt die Schritte des Prozessendes selbst aus (siehe [Rahmen: Beenden](toolkit-rahmen.md#beenden)).

## Anmeldung und Nachvollziehbarkeit

### Wer angemeldet ist

- Angemeldet ist immer eine Person mit ihrem eigenen Konto. Es gibt kein eigenes Konto für den Agenten und keine Anmeldung der Anwendung selbst (Client Credentials).
- Die Anmeldung folgt dem Autorisierungsverfahren von MCP (OAuth); Zugangsdaten laufen nie durch das LLM.
- Identity Provider ist Entra ID. Google und LinkedIn werden vorerst nicht benötigt.
- Aus der Anmeldung ergibt sich der Benutzername; der Server meldet ihn mit leerem Passwort über `LoginController` an. Die Rechte bestimmt `isAuthenticated` des `AppUI Module`s.
- Der Agent hat dieselben Rechte wie die Person. Eine Anwendung, die ihn einschränken will, erkennt ihn in `isAuthenticated` an `deviceName`; der Server schränkt nichts ein.
- Der Server verlangt keine eigene Zustimmung der Person zum Speichern. Verändernde Werkzeuge sind nach MCP als solche gekennzeichnet, sodass ein Harness die Person fragen kann.
- Endet die Anmeldung der Person (Token abgelaufen und nicht erneuert, Abmeldung), kommt kein Aufruf mehr an; die Anwendungsinstanz endet nach dem Leerlauf.
- Für Entwicklung und Tests gibt es einen fest konfigurierten Benutzer; der Schalter ist im Betrieb aus.

### Kennzeichnung als Agenten-Sitzung

Die Anwendungsinstanz läuft unter dem Benutzernamen der Person. Der Server kennzeichnet sie über die Gerätedaten der User Environment (`setDevice(deviceName, deviceSwName, deviceId)`):

| Feld | Inhalt | Quelle |
| --- | --- | --- |
| `deviceName` | fest `MCP` | – |
| `deviceSwName` | Harness: wie sich der MCP-Client nennt | `User-Agent` des Requests, der die Anwendungsinstanz startet |
| `deviceId` | Zeitstempel des Session-Beginns; davor das verwendete LLM, wenn der Client es mitteilt | Server |

Harness und LLM sind Zusatzangaben nach dem Grundsatz „was einfach geht“. MCP teilt dem Server den Harness mit, das Modell nicht. Fehlt eine Angabe, bleibt sie leer; die Anmeldung scheitert daran nicht.

Die Runtime führt diese Werte in jedem Protokolleintrag, im Monitoring und in der Sperrmeldung an andere Benutzer („gehalten von Person X, Gerät MCP“). Die Anwendung kann sie über die User Environment lesen und an ihren Fachdaten festhalten.

### Ablauf mit Entra ID

Stand der Recherche vom 2026-11-17, nicht erprobt.

1. Einmalig: In Entra ID ist der Server als API registriert (App-Registrierung mit eigener Kennung und einem Scope) und der MCP-Client als Client mit seiner Redirect-Adresse. Die Client-ID wird im MCP-Client eingetragen; Entra ID erlaubt keine Selbstregistrierung von Clients. Der Client ist entweder öffentlich (ohne Geheimnis) oder vertraulich (mit Geheimnis, das dann ebenfalls im MCP-Client hinterlegt wird); im zweiten Fall kann eine einzige App-Registrierung Server und Client zugleich sein.
2. Der Client ruft den Server ohne Token auf und erhält `401` mit einem Verweis auf die Metadaten des Servers (RFC 9728).
3. Die Metadaten nennen Entra ID als Autorisierungsserver. Der Client öffnet den Browser; die Person meldet sich an (Authorization Code mit PKCE).
4. Der Client sendet jeden Request mit dem Token. Ein Filter vor dem MCP-Endpunkt prüft Signatur, Aussteller, Empfänger (unser Server) und Ablauf und liest den Benutzernamen.
5. Beim ersten Werkzeugaufruf der Person meldet der Server diesen Benutzernamen über `LoginController` an und erzeugt die Anwendungsinstanz. Lehnt `isAuthenticated` ab, entsteht keine Instanz.
6. Jeder Request muss ein gültiges Token tragen; die Person daraus bestimmt, in wessen Anwendungsinstanz er arbeitet. Läuft das Token ab, erneuert der Client es; die Instanz bleibt bestehen.

## Commands

### Mehrere offene Commands

- Mehrere Commands können gleichzeitig offen sein. Einen „aktiven“ Command gibt es für den Agenten nicht: Jedes Werkzeug, das in einem Command arbeitet, nennt dessen Handle (`handle`).
  Den Tab-Wechsel in der Runtime macht der Server vor dem Aufruf selbst.
- Aufrufe für verschiedene offene Commands können deshalb zusammen abgeschickt werden; der Server führt die Aufrufe einer Anwendungsinstanz nacheinander aus.
- Ein unbekanntes Handle wird abgewiesen; die Meldung nennt die offenen Commands.
- Die Anwendungsinstanzen einer Person heißen `agent1` bis `agent<MaxAppInstancesPerUser>`. Ein Handle beginnt mit dem Namen seiner Instanz und einem zufälligen Stück, etwa `agent1-k7f-c3qf`. Über Person und Name findet der Server die Instanz; eine MCP-Session gibt es nicht.
  - Auf den Zähler folgen zwei zufällige Buchstaben (seit 2026-12-21). Das nächste Handle lässt sich damit nicht erraten: Ein Agent, der Start und Folgeaufruf in eine Runde legt und das Handle rät, wird abgewiesen, statt vielleicht einen anderen Command zu treffen.
  - Das zufällige Stück entsteht beim Start der Instanz. Passt es nicht, stammt das Handle aus einer früheren Instanz gleichen Namens (Leerlauf, Neustart, neues Deployment). Die Ablehnung sagt das und dass die damals offenen Commands geschlossen und ungespeicherte Änderungen verloren sind.
  - Ein Aufruf ohne Handle (`get_overview`, `describe_command`, `start_command` von der Startseite oder direkt) nennt seine Instanz mit `appinstance`; sie startet, wenn es sie noch nicht gibt. Ohne die Angabe gilt die einzige Instanz der Person, und hat sie keine, startet `agent1`. Hat sie mehrere, lehnt der Server ab und zählt sie auf.
  - Gedacht ist das für Agenten, die nebeneinander arbeiten, etwa Subagents: Jeder bekommt einen eigenen Namen und damit eigene offene Commands, eine eigene Obergrenze und keine Sperre durch die anderen. `get_overview` nennt den Namen unter `application.appinstance` und die Grenzen unter `application.limits`: `appinstances`, `openCommandsPerAppinstance` und `rowsPerTable` (Zeilen je Tabelle in einem Ergebnis und je `get_rows`).
  - Die Instanz gehört der Person, nicht der Verbindung: Nach einem Reconnect sind die offenen Commands noch da, und zwei Clients derselben Person arbeiten in derselben Instanz, solange keiner eine andere nennt.
  - Eine Instanz endet auf drei Wegen. Dass ein Client geht, erfährt der Server nicht.
    - Der Agent beendet sie mit `end_appinstance`, wenn seine Arbeit darin fertig ist; ein Subagent, bevor er zurückmeldet. Bei ungespeicherten Änderungen nur mit `discard_changes`.
    - Nach Leerlauf: ohne offenen Command nach `EmptyAppInstanceIdleMinutes` (zum Testen 3, gedacht sind 10), mit offenen Commands nach `AppInstanceIdleMinutes` (60). Eine leere Instanz hat nichts, was verloren ginge; der nächste Aufruf startet sie neu.
    - Mit dem Prozess (Neustart, neues Deployment).
- Jedes Ergebnis nennt die offenen Commands (Handle, Titel, ungespeicherte Änderungen) und beschreibt höchstens einen Command im Detail, mit seinem Handle unter `command`:
  - einen Command, den der Aufruf geöffnet hat;
  - sonst den angesprochenen, solange er offen ist;
  - nach dem Ende eines Teilschritts den Command, aus dem er gestartet wurde, denn der hat sich geändert;
  - nach dem Ende eines eigenständigen Commands keinen. Das Ergebnis enthält dann nur Meldungen, `openCommands` und einen Hinweis (`note`).
- Ein Command, der einen anderen blockiert, erscheint dem Agenten als „muss zuerst abgeschlossen werden“: Er trägt im Zustand und in `openCommands` `mustCompleteFirst: true`. Das gilt für einen Teilschritt innerhalb eines Commands (`GRAPH_EDIT_CMD`) und für einen exklusiven Command (`GRAPH_OWNER_CMD(modal)`). Solange es gilt, nimmt der Server nur Aufrufe mit dessen Handle an; alle anderen und `start_command` von der Startseite oder direkt lehnt er mit einer Meldung ab, die das Handle nennt. Einen Teilschritt schließt `cancel_command` ohne `discard_changes`; die Runtime fragt dort nicht nach, die Eingaben sind verloren.
- Höchstens drei Commands sind je Anwendungsinstanz gleichzeitig offen (einstellbar). Ist die Grenze erreicht, lehnt `start_command` mit einer Meldung ab, die die offenen Commands nennt. Offene Commands halten Schreib-Sessions und Sperren.

Begründung: Nachschlagen während der Erfassung ist der Normalfall; Abbrechen würde Eingaben verwerfen.

### Starten

Grundlage aus dem Modell: Ein Menüeintrag ist ein Command-Aufruf – der FQ-Name des Commands plus Parameter. Die Parameter kommen aus der Selektion des Aufrufkontexts (`getSelected()`, `getSelectedObjects()`) oder aus Konstanten. Nur der FQ-Name eines Commands ist eindeutig, sein letztes Segment nicht.

1. **Ein Werkzeug startet Commands**, `start_command`, mit einem Eintrag als Eingabe. Es gilt für die Startseite (Tiles, Start-, Extras- und Hilfe-Menü, bis etwa 50 Einträge), für die Commands einer Seite und für den Start mit eigenen Werten.
2. **Start aus dem Kontext.** Der Server ergänzt die Parameter: Die Objekte, die der Command braucht, kommen wie im Modell aus der aktuellen Selektion oder aus den Konstanten des Eintrags. Der Agent übergibt keine Objekte. Er kann die Zeilen, auf die sich der Command bezieht, im selben Aufruf auswählen.
3. **Start mit eigenen Werten** (bisher: direkter Start). Der Agent nennt einen Eintrag der Startseite und übergibt die vollständige Parameterliste seines Commands in der Reihenfolge der Deklaration. Die Liste tritt an die Stelle der Parameter, die der Eintrag vorsieht. Zulässig sind ganze Zahlen, Zeichenketten und `null` für „nicht vorhanden“. Beispiel: Das Tile „Bestellung öffnen“ startet einen Command, der `int bestellungId`, `Bestellung bestellung`, `BestellJournalEintrag journal` deklariert, und wird mit `[4711, null, null]` gestartet; sein `command init` lädt die Bestellung dann über die ID.
   - Der Server reicht die Liste unverändert an die Runtime; ganze Zahlen übergibt er als `Integer`, weil der generierte Code sie so ausliest. Er ergänzt nichts und rät nichts. Eine Konvention über Reihenfolge oder Bedeutung der Parameter gibt es nicht; sie ist je Command verschieden.
   - Das geht nur für Einträge der Startseite, deren Command eine eigene Session hat (`SEARCH_CMD`, `GRAPH_OWNER_CMD`). Ein Eintrag einer Seite nimmt seine Parameter aus der Auswahl; `params` zusammen mit `handle`, `table` oder `rows` lehnt der Server ab. Ein zusammengesetzter Start (compound command) nimmt keine Liste.
   - Der Server startet wie über den Eintrag, nur mit dieser Liste (`CmdAction.configCompoundOuterCmdStartOrJustBasisCmdStart(args)`). Die Absicherung über die Beschriftung gilt mit: Heißt der Eintrag nicht mehr so, startet nichts.
   - Welche Liste ein Command erwartet, erfährt der Agent aus dem Beschreibungstext (`describe_command` zum Eintrag), aus einem Skill oder von der Person („Du kannst Tile 1, Bestellung öffnen, mit 4711, null, null starten“).
   - Bis zum 2026-12-21 ging der Start mit Werten über den FQ-Namen und damit für jeden Command der Anwendung mit eigener Session, auch für einen, den kein Menü der Person anbietet. Seither ist so nur startbar, was die Startseite der Person anbietet. Die Werte wählt der Agent weiter frei; die Runtime prüft sie (Punkt 4).
4. **Die Runtime prüft jeden Start.** Ob die Person den Command mit diesen Parametern starten darf, entscheidet die Runtime (`IOFXCmdModule.getCommandPermission`: Rollen, `generally enabled`), beim Start aus dem Kontext wie beim Start mit eigenen Werten. Das Command-Modul prüft beim Start selbst noch einmal und wirft, wenn die Berechtigung fehlt.
5. **Einträge und ihre Kennung.** Was sich aus dem Kontext starten lässt, ist ein Eintrag: ein Command mit Beschriftung und den Parametern, die das Modell an dieser Stelle vorsieht. Derselbe Command kann mehrfach vorkommen, auch mit gleicher Beschriftung („Reset Order“ viermal im selben Menü). Jeder Eintrag hat deshalb eine Kennung aus Herkunft und Position: `start-1` (Startseite), `menu-2`, `extras-1`, `help-1`, auf einer Seite `page-1` und `<Tabelle>-1`. Die Position ändert sich nicht mit den Rechten; nicht startbare Einträge bleiben in der Liste.
   - `start_command` findet den Eintrag über die Kennung (`entry`) oder die Beschriftung (`label`).
   - FQ-Namen gibt der Server nicht aus und nimmt sie nicht an (seit 2026-12-21): nicht an den Einträgen (seit 2026-12-11), nicht im Kopf des Zustands, nicht bei `describe_command` und nicht als Eingabe von `start_command`. Ein Benutzer der Oberflächen sieht die Namen auch nicht, und wer sie nicht kennt, kann nichts über sie ansprechen, was die Oberfläche nicht anbietet.
   - Die Beschriftung allein genügt, wenn sie unter den gerade angebotenen Einträgen eindeutig ist; Groß- und Kleinschreibung spielt keine Rolle. Ist sie es nicht, lehnt der Server ab und nennt die passenden Einträge mit ihren Kennungen.
   - Ein Eintrag aus einem Untermenü trägt dessen Beschriftung als `group`, bei geschachtelten Untermenüs mit „ / “ verbunden. Das gilt für die Menüs der Startseite und (seit 2026-12-21) für die Menüs von Seiten und Tabellen. Die Kennung zählt über alle Untermenüs eines Menüs hinweg.
   - Kennung und Beschriftung zusammen sind eine Absicherung: Heißt der Eintrag nicht mehr so, lehnt der Server ab und nennt den aktuellen Namen. So lässt sich in einem Skill „starte `menu-2`, Search Orders“ schreiben, ohne dass nach einer Änderung des Menüs stillschweigend etwas anderes startet.
6. **Was startbar ist, steht in den Ergebnissen.** Jedes Ergebnis nennt die Commands, die die aktuelle Seite anbietet; `get_overview` nennt die der Startseite, samt den dynamischen Beschriftungen der Tiles (etwa Zähler offener Vorgänge).
7. **Ob ein Start eine Seite öffnet, steht nicht am Eintrag** (seit 2026-12-21). Die Runtime kann einen Command beim Start ohne Seite ausführen und sofort abschließen, und sie kann ihn in einem äußeren Command ausführen, den sie dafür öffnet und danach abschließt (im Modell: compound command). Beides gibt der Eintrag fest vor, und ein Benutzer der Oberflächen sieht es vor dem Klick auch nicht. Das Ergebnis des Starts zeigt es: ohne neue Seite den Zustand des Commands, aus dem gestartet wurde.
   - Vom 2026-12-11 bis zum 2026-12-21 trug der Eintrag dazu `runsWithoutPage`, `autoConclusion`, `within` und `withinAutoConclusion`. Die Namen der Conclusions waren die des Modells und passten zu keiner Conclusion Action, die der Agent auf einer Seite sieht. `runsWithoutPage` stand nur bei einer automatischen Conclusion, nicht bei einem Command ohne Page; sein Fehlen sagte deshalb nichts.
   - Den gemeinten Command eines zusammengesetzten Starts liest der Server weiter aus, für `describe_command`: mit `CmdAction.configCompoundOuterCmdStartOrJustBasisCmdStart(null)` (seit 2026-12-11 öffentlich).
8. **Mehrfachausführung steht am Eintrag** (seit 2026-12-11). Sieht ein Eintrag sie vor (`CmdAction.isMultiExec()`), trägt er `perRow`: Sind mindestens zwei Zeilen ausgewählt, startet die Runtime den Command je Zeile einmal, nacheinander, jeden Lauf für sich und ohne gemeinsame Transaktion.
   - `runs`: Zahl der Läufe, die ein Start jetzt auslösen würde (ab zwei ausgewählten Zeilen).
   - `afterCancelledRun`: `continue`, wenn nach einem abgebrochenen Lauf die übrigen Zeilen noch laufen, sonst `stop`.
   - **Das Ergebnis eines solchen Starts nennt je Lauf, was aus ihm wurde** (seit 2026-12-21), unter `runs`: `total`, die Tabelle (`table`), `ok` mit den Kennungen der Zeilen, deren Lauf durchging, `cancelled` mit Kennung (`row`) und Meldung (`message`) je Lauf, den die Anwendung abgebrochen hat (ein Problem, etwa eine Precondition), `failed` ebenso je Lauf, der technisch gescheitert ist (Exception oder Guard), und `notRun` mit den Zeilen, die nicht mehr an die Reihe kamen. Nach einem gescheiterten Lauf startet die Runtime keinen weiteren. Die Kennungen sind die beim Start, in der Reihenfolge der Läufe. Beispiel: `{"total": 5, "table": "FahrzeugTreffer", "ok": ["row1_k2p9", "row3_x7k2", "row5_1o7q"], "cancelled": [{"row": "row2_z3rt", "message": "…"}, {"row": "row4_drp9", "message": "…"}]}`.
     - Ein Fehler (`isError`) ist das Ergebnis, wenn kein Lauf durchging oder ein Lauf technisch gescheitert ist; ein abgebrochener Lauf allein macht es nicht dazu. Vorher war es das bei jedem abgebrochenen Lauf, und ein Agent, der daraufhin den ganzen Aufruf wiederholte, führte die gelungenen Läufe noch einmal aus.
     - Die Fehlermeldungen der Läufe stehen nur unter `runs`, nicht noch einmal unter `messages`. Die Meldung „ran without opening a page“ entfällt neben `runs`.
     - Zuordnung: Die Runtime meldet dem Hauptfenster jeden Lauf, bevor er beginnt (`IToolkit_MainWindow.multiExecRunStarts(run, total)`, seit 2026-12-21, aufgerufen in `WindowController.handleMultiStartEvent`). Der Server zählt mit (`RunTracker`), und das Hauptfenster vermerkt an jedem Dialog, in welchem Lauf er kam. Ein Problemdialog (`showProblemsDialog`) zählt als abgebrochen, ein Fehlerdialog (`showDialog` mit `ERROR_SMALL` oder `ERROR_LARGE`, so meldet die Runtime Exception und Guard) als gescheitert. Zuerst las der Server die Läufe an der Auswahl der Tabelle mit, die die Runtime vor jedem Lauf setzt; das deckte die Mehrfachausführung ohne Oberfläche nicht ab.
     - Ohne `runs` kommen die Meldungen wie bisher ohne Zuordnung, mit `isError` bei jedem Fehler. Das ist so, wenn ein Lauf eine Seite öffnet und die übrigen erst mit späteren Aufrufen folgen, oder wenn weniger Läufe begonnen haben als vorgesehen, ohne dass der letzte mit einem Fehler endete.
     - Bei nur einer ausgewählten Zeile gibt es keine Mehrfachausführung und kein `runs`.
9. **Keine geerbte Auswahl** (seit 2026-12-11). Würde ein Eintrag auf Zeilen wirken, die die Anwendung ausgewählt hat und nicht der Agent, startet der Server nicht. Die Ablehnung nennt Tabelle und Zeilen; mit `table` und `rows` im Aufruf ist die Auswahl die des Agenten.
   - Ob ein Eintrag auf die Auswahl einer Tabelle wirkt, rechnet der Server wie die Runtime: Die Parameter (`CmdAction.calculateParams()`) enthalten eine der ausgewählten Zeilen, oder sie fallen anders aus, wenn an Stelle der Auswahl eine andere Zeile der Tabelle steht (`setSelectionObjectToReplace`, wie die Runtime es für die Mehrfachauswahl prüft). Das zweite erfasst Einträge, die nur die ID der Zeile übernehmen.
   - Einträge, die die Auswahl nicht verwenden, starten wie bisher, auch aus dem Menü einer Tabelle mit fremder Auswahl (in `fuhrpark` „Kilometerstand erfassen“).
   - Hat die Tabelle nur eine Zeile, gibt es keine Vergleichszeile; übernimmt der Eintrag dann nur die ID, startet er.
10. **Ein Command läuft mit denselben Parametern nur einmal** (seit 2026-12-14). Die Runtime startet ihn kein zweites Mal, sondern holt den laufenden nach vorn (`isSameInstanceRunningThenFocus`). Der Server erkennt das am `focusTab` der Runtime, fragt den nach vorn geholten Command mit `ICommandContainer.isSameCommandInstance` (seit 2026-12-21; vorher verglich er den Namen über `toString()` des Containers) und meldet es: Die Antwort sagt, dass nicht gestartet wurde, nennt das Handle des laufenden Commands und liefert dessen Zustand vollständig. Vorher stand dort „ran without opening a page“.

### Beschreibung

- Zu jedem Command gibt es einen Beschreibungstext mit drei Teilen: Parameter, `user doc`, `tec doc`. Der Agent ruft ihn mit `describe_command` ab, über einen Eintrag (`entry`, mit `handle` für den Eintrag einer Seite). Den FQ-Namen nennt das Ergebnis nicht (seit 2026-12-21). Der Text steht nicht in jedem Ergebnis.
- **Der Agent bekommt davon, was er nutzen kann** (seit 2026-12-21, vorher den ganzen Text unter `description`):
  - `userDoc` zu jedem Eintrag, der eines hat.
  - `parameters` und `tecDoc` nur zu einem Eintrag der Startseite, der sich mit eigenen Werten starten lässt (siehe „Starten“, Punkt 3). Nur dafür braucht der Agent die Liste. Ein Eintrag einer Seite nimmt seine Parameter aus der Auswahl; dort stünden nur Ausdrücke aus dem Modell wie `getSelected(FahrzeugTreffer).id`. Ein Command ohne Parameter liefert kein `parameters`.
  - Bleibt nichts, kommt ein Hinweis (`note`), dass die Anwendung den Command nicht dokumentiert.
  - Bei einem zusammengesetzten Start beschreibt das Ergebnis den inneren Command, den die Beschriftung meint. Die Runtime nennt ihn am Eintrag (`CmdAction.getInnerGeCmdOrNull()`, seit 2026-12-21); vorher fragte der Server den Start selbst ab und prüfte dessen Klasse.
  - Geprüft an `simpleone`: Für die 36 Einträge der Startseite stimmen `parameters` und `userDoc` mit den Teilen des Texts von vorher überein (15 mit Parametern, 4 mit `userDoc`, 21 nur mit Hinweis); die 86 Einträge von „Cmd flow tests“ liefern weder Parameter noch `tecDoc`. Mit einem `user doc` am inneren Command `Complete_Order` liefern genau die sieben zusammengesetzten Einträge, die ihn meinen (`Order-43` bis `Order-49`), dieses `userDoc`; der äußere Command hat keine Dokumentation. Ein `tecDoc` kam nicht vor.
- Der Text kommt als ein Stück aus dem Command-Modul (siehe [Zulieferung](#zulieferung-aus-generator-und-runtime)). Der Server zerlegt ihn an den Überschriften `Parameter:`, `User doc:` und `Tec doc:` und ändert die Teile nicht.
- Der Text ist in der Sprache der Entwickler verfasst, also deutsch, und wird nicht übersetzt.
- Ohne die Zulieferung kennt die Runtime zu einem Command nur FQ-Name, Beschriftung, Typ, Icon, Farbe und einen Tooltip mit den Berechtigungen (etwa „RW 'Fuhrparkleiter' RW 'Disponent'“); Namen, Typen und Anzahl der Parameter kennt sie nicht.

### Skills

- Es gibt keinen Generator, der aus dem Modell einen Command-Katalog oder Skills erzeugt.
- Skills entstehen, wenn überhaupt, von Hand je Anwendung. Sie beschreiben Abläufe und nennen Commands, Felder und Tabellen mit ihren Kennungen.
- Der Server liefert vorerst keine Skills aus. MCP kennt dafür eine Erweiterung über Resources (SEP-2640, `io.modelcontextprotocol/skills`); sie bleibt außen vor, bis sie gebraucht wird.

## Seiten

### Felder und Formulare

- Der Agent erhält alle Felder eines Formulars und alle Spalten einer Tabelle, unabhängig von der Option `FOLD`; ein Begriff für „gefaltet“ existiert für ihn nicht. Die Einstellung `ShowFolded` (Vorgabe `true`) steuert das: Mit `false` lässt der Server gefaltete Spalten und Felder weg – ein Ausweg, falls sehr breite Tabellen den Kontext des Agenten sprengen.
- Werte nimmt und liefert der Server als Text im Format des Feldes; das Format steht im Zustand. Auswahlfelder nennen ihre Einträge.
- **Felder, die die Seite aktualisieren** (`ISSUE UPDATE/SCANABLE`): Setzt `set_fields` ein solches Feld, trägt der Server erst alle Werte des Aufrufs ein und löst dann einmal die Aktualisierung aus. Das Ergebnis zeigt die nachgeladenen Werte und sagt, dass aktualisiert wurde. Einen eigenen Schritt dafür gibt es nicht.

### Tabellen

- Ein Ergebnis enthält je Tabelle höchstens 100 Zeilen (einstellbar) und nennt die Gesamtzahl. Grund für die Grenze ist der Kontext des LLM, nicht die Datenmenge. Bis zum 2026-12-11 waren es 20: Der Zustand stand damals in jedem Ergebnis, und eine Tabelle mit 99 Zeilen kostete jedes Mal mehrere tausend Token. Seit unveränderte Blöcke wegfallen, kommt eine Tabelle nur noch, wenn sie sich ändert, und mit 100 Zeilen braucht der Agent weniger Aufrufe von `get_rows`. Der Preis: Ändert sich eine Zeile, kommen alle bis zu 100 neu.
- Jede Zeile trägt eine Kennung aus ihrer Position in der geladenen Liste und einem Prüfwert über ihren Inhalt, etwa `row5_x7k2` (seit 2026-12-21, vorher nur die Position). Über sie wählt der Agent aus (`rows` bei `select_rows` und `start_command`); `selection` und `runs` nennen Zeilen ebenso.
  - Steht an der Position nicht mehr die Zeile mit diesem Prüfwert, lehnt der Server ab und nennt, was dort jetzt steht. Ein Aufruf trifft damit nie eine andere Zeile als die, die der Agent gesehen hat, auch wenn sich die Liste zwischen zwei Aufrufen einer Runde verschoben hat.
  - Der Prüfwert hat vier Zeichen und rechnet sich aus allen Zellentexten der Zeile, auch denen gefalteter Spalten; der Server merkt sich dafür nichts. Ändert sich der Inhalt einer Zeile, ändert sich ihre Kennung, und die alte gilt nicht mehr.
  - Eine bloße Zahl nimmt `rows` nicht mehr an.
- Ausgewählte Zeilen stehen immer im Ergebnis, auch jenseits der Obergrenze.
- **Wer ausgewählt hat** (seit 2026-12-11): Die Anwendung kann die Auswahl jederzeit setzen, beim Laden die erste Zeile, und jeder Command kann sie ändern. Stammt die aktuelle Auswahl einer Tabelle nicht vom Agenten, trägt die Tabelle `selectionBy: "application"`. Der Server merkt sich dazu die Zeilenobjekte, die der Agent zuletzt selbst ausgewählt hat (`select_rows` oder `rows` an `start_command`), und vergleicht sie mit der Auswahl der Runtime.
- Format: Spaltennamen einmal, jede Zeile als Liste – zuerst die Kennung, dann die Zellentexte in der Reihenfolge der Spalten. Die Erklärung steht in der Beschreibung der Werkzeuge, nicht in jedem Ergebnis.
- `get_rows` liefert einen Bereich (`from`, `to`) oder die Treffer einer Textsuche über die Spaltentexte, jeweils mit Kennung und mit derselben Obergrenze je Aufruf. Die Suche filtert nur, was der Agent sieht; Daten und Auswahl in der Runtime bleiben unberührt.
- Sortieren bietet der Server nicht an.
- **Master und Detail** (seit 2026-12-11): Hängen die Zeilen einer Tabelle an der Auswahl in einer anderen Tabelle der Seite, nennt sie diese unter `detailOf`. Der Server liest das aus der Runtime: Die Tabelle ist an einem Selection Controller angemeldet, und der nennt seine Bindung als Pfad (`ISelectionController.getBindingAsString()`, seit 2026-12-21), etwa `Rechnung.positionen.subpositionen.SubPos`: der Typ der Seite, die Properties bis zum Element, der eigene Typ. Master ist die Tabelle, deren Pfad dort endet, wo der Pfad des Elements ohne seine letzte Property und seinen Typ endet. Der Pfad selbst geht nicht an den Agenten. Bis zum 2026-12-21 nannte der Server die letzte Property zusätzlich unter `via`; sie ist ein Name aus dem Modell, und was die Tabelle zeigt, sagt ihr Titel. Geprüft an `simpleone`, „Complex Edit Order“ (beide Detail-Tabellen nennen `OrderPosition` wie zuvor), und an `fuhrpark`, „Fahrzeug bearbeiten“ (Tabellen am Objekt der Seite, weiter ohne Angabe).
  - **Formulare** nennen ihren Master ebenso (seit 2026-12-21). Ein Formular, das die ausgewählte Zeile einer Tabelle zeigt, ist am selben Selection Controller angemeldet und hat denselben Pfad wie die Tabelle; es trägt `detailOf` wie ein Formular zu einer Property der ausgewählten Zeile. Das Formular des Toolkits bekommt dafür seine Komponente (`IToolkit_DelegateForm.setFormController`). Geprüft an `simpleone`, „Derived Selection Experiment“: Das Formular „Doc“ nennt die Tabelle `Doc`, und nach `select_rows` dort kommen seine Felder mit den Werten der neuen Zeile. Ein Formular zu einer Property der ausgewählten Zeile kam in beiden Anwendungen nicht vor.

### Conclusion Actions

- Jede Conclusion Action hat eine Kennung, die die Runtime liefert (`conclusionName`) und unter der sie ausgelöst wird; turkuforms verfährt genauso.
- Die Kennung ist ein Text aus der Position auf der Seite und der Beschriftung, z. B. `CONC_1_Speichern___Schlie_en` oder `CONC_1_OK`.
  Sie ist innerhalb einer Seite eindeutig und bei jedem Öffnen derselben Seite gleich, auch über Sessions hinweg.
  Sie ändert sich, wenn sich Position oder Beschriftung ändern; die Beschriftung hängt von der Sprache der Session ab.
- Zu jeder nennt das Ergebnis Kennung, Beschriftung, Icon-Namen, ob sie jetzt ausführbar ist und ob sie die Standardaktion der Seite ist (`GO/OK`).
- Eine Conclusion Action hat eine lesbare Beschriftung oder, selten, nur ein Icon. Im zweiten Fall erschließt der Agent die Bedeutung aus dem Icon-Namen.
- Nicht in der Liste stehen Abbrechen – das ist das Werkzeug `cancel_command`; ob es möglich ist, sagt `cancelable` – und die Aktualisierung (`SCAN/UPDATE`), die in den Oberflächen ebenfalls kein Button ist.

### Meldungen

Für den Agenten gibt es keine offenen Dialoge; jeder Aufruf ist in sich abgeschlossen.

- Hinweise und Problemlisten stehen einmal im Ergebnis des Aufrufs, der sie ausgelöst hat.
- Eine Fehlermeldung der Runtime quittiert der Server selbst und liefert ihren Text als Fehler; der betroffene Command ist danach geschlossen.
- Die einzige Rückfrage der Runtime („Änderungen verwerfen?“) beantwortet der Server anhand der Eingabe `discard_changes` von `cancel_command`.
- Die Person wird vom Server nicht gefragt.

### Dokumente, Bilder und Links

Dateien holt der Agent nicht über MCP ab, sondern über HTTP(S), wie in turkuforms. Der Server liefert Adressen.

- **Dokumente.** Erzeugt ein Command ein Dokument und verlangt Anzeigen oder Drucken (`view`, `print` am Druckdienst), steht im Ergebnis des Aufrufs dessen Adresse, mit der Angabe, was verlangt war. Einen Drucker hat der Server nicht; drucken kann die Person. Die Adresse entsteht wie in turkuforms aus einem konfigurierten HTTP-Pfad, unter dem ein Webserver das Ausgabeverzeichnis ausliefert.
- **Links.** Verlangt ein Command, eine Adresse zu öffnen (`openUrl`), steht sie im Ergebnis des Aufrufs.
- **Bilder.** Ein Bildfeld (`kind: image`) steht im Zustand mit Beschriftung, Dateiname (`value`) und Adresse des Bildes (`url`): die vollständige Adresse aus dem Feldwert oder der konfigurierte Adresspräfix (`UploadLocationRetrieve`) plus Dateiname. Damit das Modell das Bild selbst sieht, etwa um es zu beschreiben oder zu klassifizieren, liefert `get_image` es als Bildinhalt im Ergebnis des Aufrufs. Der Server liest die Datei dazu aus `UploadFsLocationStore` plus Dateiname, also von dort, wo ein Upload sie abgelegt hat, nicht über die Adresse. Bilder mit mehr als 1568 Pixeln an der längsten Kante oder mehr als 1,5 MB werden verkleinert und als JPEG geliefert; gelesen werden JPEG, PNG und GIF (WebP nur unverändert bis 1,5 MB). Steht im Feld eine vollständige Adresse oder ist kein Verzeichnis eingestellt, lehnt `get_image` ab und verweist auf die Adresse.
- **Diagramme.** Der Agent erhält die Rohdaten des Diagramms als Tabelle und wertet sie selbst aus. Der Server bringt dafür die beiden Klassen mit, die die Runtime unter festem Namen sucht (`org.modellwerkstatt.addons.components.PieChartUxElement`, `LineChartUxElement`); ohne sie scheitert das Öffnen einer Seite mit Diagramm.
- **HTML-Seiten** (`PASSIVE_HTML_FULLSCREEN`). Der Server liefert das HTML als Text im Zustand.
- **Upload.** Auch eine Datei schickt der Agent über HTTP(S), nicht über MCP. Ein bedienbares Upload-Feld (`kind: file`) trägt im Zustand den Eintrag `upload` mit einer Adresse (`url`), der Obergrenze (`maxBytes`, aus `UploadMaxSize`) und einem Bedienhinweis. Der Agent sendet die Datei als Inhalt eines `PUT` (oder `POST`) an diese Adresse plus Dateiname, etwa `curl -T <Datei> '<url>'`. Der Server legt sie ab wie turkuforms: unter `UploadFsLocationStore`, das Feld erhält den Dateinamen; ohne eingestelltes Verzeichnis im temporären Verzeichnis, das Feld erhält den vollständigen Pfad. Eine Datei gleichen Namens wird ersetzt. Gespeichert wird der Wert wie jeder andere mit einer Conclusion Action. Über `set_fields` lässt sich ein Upload-Feld nicht setzen.
  - Die Adresse lautet `<Adresse der Webanwendung>/upload/<Ticket>/` und folgt damit der Adresse, unter der der Client den MCP-Endpunkt erreicht (`PublicUrl` oder Request): https, wenn der Endpunkt über https läuft, sonst http.
  - Der Request trägt kein Zugriffstoken; das Ticket weist ihn aus. Es ist zufällig, an die Session und das Feld gebunden und gilt für eine Datei. Danach, und sobald der Agent eine andere Seite sieht, ist es ungültig; der nächste Zustand nennt ein neues.
  - Die Antwort auf den Upload nennt Feld und neuen Wert, im Fehlerfall als Text den Grund (`404` Adresse ungültig oder verbraucht, `400` Dateiname fehlt oder unbrauchbar, `413` zu groß).

### Kennungen

- **Feld:** der Pfad seiner Property, wie ihn das Modell angibt (`datBeleg`, `menge.mengeLeh`). Kommt derselbe Pfad auf einer Seite in zwei Formularen vor, wird er mit der Kennung des Formulars ergänzt.
- **Tabelle:** der Name des Zeilentyps (`BestellPosition`). Zeigen zwei Tabellen einer Seite denselben Typ, wird durchnummeriert.
- **Formular:** eine fortlaufende Kennung (`form1`, `form2`); das Formular erfährt über die Schnittstelle weder Typ noch Namen.
- Die Kennungen sind bei jedem Öffnen derselben Seite gleich und in Skills verwendbar.

Geprüft an einer Anwendung mit 373 `Page Pane`s (Zählung über den generierten Code, ungefähr): Pfade mit Punkt kommen in 69 vor; 14 haben mehrere Formulare, davon 7 mehrere ohne Titel und 3 denselben Property-Pfad in zwei Formularen; 8 haben zwei Tabellen desselben Zeilentyps. Die Sonderregeln werden also gebraucht, aber selten.

## Werkzeuge

Der Satz ist klein, fest und für jede Anwendung gleich. Namen und Beschreibungen der Werkzeuge sind englisch, wie in MCP üblich; Inhalte der Anwendung (Beschriftungen, Meldungen, Doku) bleiben in ihrer Sprache. Name, Zweck und Arbeitsweise der Anwendung stehen im Feld `instructions`, das der Server beim Verbinden mitgibt; dort steht auch, dass Conclusion Actions den Page Conclusions des Modells entsprechen.

| Werkzeug | Eingaben | Wirkung | Verändert |
| --- | --- | --- | --- |
| `get_overview` | optional `appinstance` (Name der Anwendungsinstanz, `agent1` bis `agent6`; sie startet, wenn es sie noch nicht gibt) | Startseite: verfügbare Commands mit ihren aktuellen Beschriftungen, dazu die offenen Commands | nein |
| `describe_command` | `entry` (Kennung des Eintrags; mit `handle`, wenn die Seite eines offenen Commands ihn anbietet); ohne `handle` optional `appinstance` | `userDoc` des Commands hinter dem Eintrag; für einen Eintrag der Startseite, der eigene Werte nimmt, dazu `parameters` und `tecDoc` | nein |
| `start_command` | `entry` (Kennung des Eintrags) oder `label` (Beschriftung), auch beide; `handle`, wenn die Seite eines offenen Commands den Eintrag anbietet, ohne `handle` gilt die Startseite; optional `params` (Liste) für den Start eines Eintrags der Startseite mit eigenen Werten; optional `table` und `rows` (erst auswählen, dann starten; nur mit `handle`); ohne `handle` optional `appinstance` | Startet aus dem Kontext, von der Startseite auch mit eigenen Werten; ein Command mit Seite bekommt ein Handle | ja |
| `get_state` | `handle` | Zustand eines offenen Commands | nein |
| `get_rows` | `handle`, `table`; optional `from` und `to` (Positionen); optional `search` (Text) | Zeilen einer Tabelle: ein Bereich, die Treffer einer Textsuche, oder beides | nein |
| `get_image` | `handle`, `field` (Kennung eines Bildfelds) | Das Bild des Felds als Bildinhalt, verkleinert, wenn es groß ist | nein |
| `set_fields` | `handle`, `fields` (Feld → Wert) | Trägt Werte in Formularfelder ein; aktualisiert die Seite, wenn eines der Felder das verlangt | ja |
| `select_rows` | `handle`, `table`, `rows` (Liste von Zeilenkennungen) | Setzt die Auswahl in einer Tabelle; abhängige Tabellen und Formulare laden neu | ja |
| `conclude` | `handle`, `action` (Kennung); optional `fields` (erst eintragen, dann auslösen) | Löst eine Conclusion Action der aktuellen Seite aus | ja |
| `cancel_command` | `handle`; optional `discard_changes` | Bricht einen offenen Command ab. Bei ungespeicherten Änderungen nur mit `discard_changes`; sonst ein Fehler, der das sagt. | ja, verwerfend |
| `end_appinstance` | optional `appinstance` (Name der Anwendungsinstanz; ohne Angabe die einzige der Person); optional `discard_changes` | Beendet eine Anwendungsinstanz: schließt ihre offenen Commands und fährt sie herunter. Bei ungespeicherten Änderungen nur mit `discard_changes`. Startet keine Instanz | ja |

Grundsätze:

- **Ein Ergebnis, eine Form.** Jedes Werkzeug außer `get_overview`, `describe_command` und `get_rows` liefert den Zustand nach dem Aufruf, in derselben Struktur wie `get_state`. Der Agent muss nach einer Aktion nicht eigens lesen.
- **Nur was sich geändert hat.** Ein veränderndes Werkzeug lässt weg, was der Agent zu diesem Command schon bekommen hat und was seitdem gleich ist, siehe [Zustand](#zustand). `get_state` liefert immer alles.
- **Lesen hat keine Nebenwirkung.** `get_overview`, `get_state`, `get_rows` und `describe_command` ändern nichts und sind entsprechend gekennzeichnet (`readOnlyHint`). `cancel_command` ist als verwerfend gekennzeichnet (`destructiveHint`).
- **Fehler sind Ergebnisse.** Was der Agent korrigieren kann – Feld unbekannt, Conclusion Action nicht ausführbar, Command nicht startbar –, kommt als Ergebnis mit `isError` und einer Meldung, die sagt, was stattdessen möglich ist.
- **Die Werkzeugliste ändert sich während einer Session nicht.**

## Zustand

Aufbau des Ergebnisses von `get_state` und der verändernden Werkzeuge:

| Teil | Inhalt |
| --- | --- |
| `openCommands` | Handle, Titel, ungespeicherte Änderungen, muss zuerst abgeschlossen werden |
| `command` | Handle, Titel, nur lesend ja/nein, Hinweis auf eine Sperre durch andere |
| `page` | Titel, Untertitel |
| `messages` | Meldungen der Seite (Fehler, Hinweise), mit Korrektur-Command, falls angeboten; einmalige Hinweise und Fehlermeldungen aus dem letzten Aufruf |
| `runs` | nach einer Mehrfachausführung: je Lauf, ob er durchging, abgebrochen wurde oder nicht mehr an die Reihe kam (siehe „Starten“, Punkt 8) |
| `documents` | Dokumente und Links aus dem letzten Aufruf: Adresse, Dateiname, ob Anzeigen, Drucken oder Öffnen verlangt war |
| `forms` | je Formular: Kennung, Titel, Master-Tabelle (`detailOf`), Felder mit Kennung, Beschriftung, Beschreibung, Wert, Art (Text, Datum mit Format, Auswahl mit Einträgen, Bild mit Adresse), editierbar, Fehlertext |
| `charts` | je Diagramm: Titel und Rohdaten als Tabelle |
| `html` | Inhalt einer HTML-Seite, falls die Seite eine ist |
| `tables` | je Tabelle: Kennung, Titel, Master-Tabelle (`detailOf`), Spalten, Gesamtzahl der Zeilen, Zeilen als Texte mit ihrer Kennung, Auswahl, Summenzeile |
| `commands` | Einträge, die die Seite anbietet: Kennung, Beschriftung, Untermenü (`group`), Beschreibung, ausführbar; dazu, ob er je ausgewählter Zeile läuft (`perRow`). Der Typ des Commands (`SEARCH_CMD`, `GRAPH_OWNER_CMD`, …) steht nicht dabei: Was daraus folgt, zeigt der Zustand nach dem Start. |
| `conclusionActions` | Kennung, Beschriftung, Icon, Standardaktion ja/nein, ausführbar |
| `cancelable` | ob `cancel_command` jetzt möglich ist |
| `unchanged` | Kennungen der Blöcke, die gleich sind wie im letzten Ergebnis zu diesem Command und deshalb fehlen |

### Unveränderte Blöcke

Der Zustand stand bisher in jedem Ergebnis vollständig. Seit 2026-12-11 merkt sich der Server je offenem Command, was er zuletzt geliefert hat (`SentState`), und lässt in den Ergebnissen der verändernden Werkzeuge weg, was gleich geblieben ist.

- **Blöcke** sind jedes Formular, jede Tabelle, `commands`, `html` und `charts`. Verglichen wird die fertige Ausgabe, also was der Agent sieht.
- Ein unveränderter Block fehlt im Ergebnis; seine Kennung steht unter `unchanged`, etwa `["form1", "Zuordnung", "commands"]`.
- **Formulare:** Innerhalb eines Formulars wird je Feld verglichen (seit 2026-12-17). Sind es dieselben Felder in derselben Reihenfolge und ist der Kopf des Formulars (Titel, Gruppe) gleich, kommt das Formular mit `unchangedFields: true` und nur den geänderten Feldern, jedes vollständig beschrieben. Kommt ein Feld dazu oder fällt eines weg, kommt das Formular ganz.
- **Tabellen:** Innerhalb einer Tabelle wird je Position verglichen (seit 2026-12-17). Ist der Kopf der Tabelle gleich (Titel, Gruppe, `detailOf`, Spalten), kommt sie mit `unchangedRows: true`, ohne Spalten und nur mit den Zeilen, die an ihrer Position neu oder anders sind; dazu immer `rowCount`, die Auswahl, die Summenzeilen und die ausgewählten Zeilen jenseits der ersten Zeilen. Für den Agenten heißt das: Eine gezeigte Zeile ersetzt die an derselben Position, Positionen ab `rowCount` gibt es nicht mehr, alles andere ist wie zuletzt geliefert.
  - Eine geänderte Zelle oder eine am Ende angehängte Zeile kostet eine Zeile. Eine in der Mitte eingefügte oder gelöschte Zeile bringt alle Zeilen dahinter neu, weil sie an einer anderen Position stehen. Lädt die Anwendung die Liste neu, kommen alle Zeilen, deren Position sich ändert.
  - Ändert sich nur die Auswahl, kommt die Tabelle ebenso, ohne `rows` (außer ausgewählten Zeilen jenseits der ersten).
  - Die Position bleibt die Adresse einer Zeile; der Prüfwert in ihrer Kennung sichert sie ab.
- Was ein Ergebnis weder ausschreibt noch unter `unchanged` nennt, gibt es auf der Seite nicht mehr.
- Immer vollständig sind das erste Ergebnis zu einem Handle und jedes Ergebnis von `get_state`. Das ist der Weg für einen Agenten, der die weggelassenen Teile nicht mehr hat (gekürzter Kontext) oder nie hatte (zweiter Agent in derselben Anwendungsinstanz).
- `command`, `page`, Meldungen, `openCommands`, `conclusionActions` und `cancelable` stehen immer da.
- Eine feste Kennung je Zeile, die die Position als Adresse ersetzt, gibt es nicht. Sie würde das Einfügen in der Mitte auf eine Zeile verkleinern; zurückgestellt, siehe `feedback.md`.

Gemessen an `fuhrpark` (2026-12-11, Größe des JSON-Texts): `select_rows` in der Trefferliste 3110 → 662 Bytes, OK in „Kilometerstand erfassen“ (Zustand von „Fahrzeug bearbeiten“) 4861 → 821 Bytes.

## Einstellungen an der AppFactory

Die AppFactory des Servers ist eine Spring-Bean der Anwendungskonfiguration, wie bei den anderen Toolkits. Eigene Einstellungen:

| Einstellung | Vorgabe | Wirkung |
| --- | --- | --- |
| `ShowFolded` | `true` | Gefaltete Spalten und Felder liefern |
| Plattform | wie turkuforms | Als welche Plattform der Server gegenüber der Runtime auftritt |
| Zeilen je Tabelle (`MaxRowsPerTable`) | `100` | Obergrenze der Zeilen je Tabelle in einem Ergebnis und je `get_rows` |
| Offene Commands (`MaxOpenCommands`) | `3` | Obergrenze gleichzeitig offener Commands je Anwendungsinstanz |
| `MaxAppInstancesPerUser` | `6` | Zahl der Anwendungsinstanzen, die eine Person nebeneinander haben kann (`agent1` bis `agent6`) |
| `AppInstanceIdleMinutes` | `60` | Minuten ohne Werkzeugaufruf, nach denen eine Anwendungsinstanz mit offenen Commands endet; 0 oder weniger: nie |
| `EmptyAppInstanceIdleMinutes` | `3` | dasselbe für eine Anwendungsinstanz ohne offenen Command; 0 oder weniger: wie mit offenen Commands |
| Fester Benutzer | aus | Anmeldung ohne OAuth, nur für Entwicklung und Tests |
| `TraceCalls` | `false` | Jeden Werkzeugaufruf mit Argumenten und gekürzter Antwort ins `mcpme.log` schreiben |

Dazu kommt die Druckfabrik des Servers als eigene Bean, mit denselben Angaben wie die von turkuforms: Ausgabeverzeichnis und HTTP-Pfad, unter dem es ausgeliefert wird. Den Adresspräfix für Bilder liefert die vorhandene Einstellung `UploadLocationRetrieve`.

Außer `ShowFolded` stehen die Namen der Einstellungen noch nicht fest.

## Umsetzung

### Bibliotheken

- **MCP:** das offizielle MCP-Java-SDK (`io.modelcontextprotocol.sdk`, Stand 2.2.0), nicht selbst geschrieben. Es bringt Jackson 3, Project Reactor und einen JSON-Schema-Validator mit und setzt `jakarta.servlet` voraus, also Tomcat 10 oder neuer; verwendet wird Tomcat 11. Anmeldung enthält es nicht; die prüft ein eigener Filter vor dem MCP-Endpunkt.
- **Runtime und Basis:** wie turkuforms aus `mowarePluginHome` (Eintrag in `gradle.properties`): `org.modellwerkstatt.dataux.runtime.jar`, `…objectflow.runtime.jar`, `…manmap.runtime.jar`, dazu Spring 5.3.27 und Joda-Time aus `jars/basis`. Die Runtime ist für Java 21 übersetzt.
- **Erst im WAR der Anwendung:** Druckbibliotheken, Datenbanktreiber, die MPS-Bibliotheken und die generierten Klassen der Anwendung.
- **Build:** Gradle für `mcpme.war`. Das WAR einer Anwendung baut ant in moware (`mcpme/assembly/build.xml`, Target `mcpme` in `moware.xml`); Gradle bindet das Skript ein (`./gradlew deploy`).

### Umgebung

- **Tomcat:** Tomcat 11.0.29 unter `~/stuff/red11`, HTTP auf Port 8180 (Shutdown 8105, HTTPS 8543). Protokollierung über log4j2 wie im Tomcat 9 unter `~/stuff/green`; Manager-Zugang wie dort.
- **Servlet-API der Runtime:** Die Runtime verwies an zwei Stellen auf `javax.servlet`, die den Server betreffen könnten. Die Protokollklasse `Dux` ist davon bereinigt. `Shutdown` verwendet der Server nicht. Die übrigen Stellen (`httpapi`, `IRemoteIpNginx`, Batchjob-Servlets) lädt der Server nicht.
- **Testanwendung:** `simpleone`.

### Start des Servers

Der Start folgt `TurkuServlet.servletInitialized()` von turkuforms, ohne Vaadin:

- Init-Parameter `xmlConfigFile` und `applicationFqName` aus der `web.xml`, mit denselben Platzhaltern in der Vorlage; Version aus dem `##` im Bereitstellungspfad.
- Reihenfolge: `AppJmxRegistration`, Spring-Kontext, Anwendungsmodul über `createBean`, AppFactory aus dem Kontext, `registerAppTelemetrics`.
- Protokoll über `Dux` in die Datei `mcpme.log`.
- Die Anwendung bekommt für den Server eine eigene `OFXConfig`, in der seine AppFactory und seine Druckfabrik eingetragen sind.

Abweichungen von turkuforms:

- Die Anwendungsinstanzen hängen nicht an der HTTP-Session; MCP-Clients halten keine Cookies. Der Server führt eine eigene Liste mit Zeitüberschreitung.
- `Shutdown.shutdownAppAndContext` ist an `javax.servlet` gebunden; der Server führt die Schritte des Prozessendes selbst aus.
- Eine eigene Druckfabrik; die von turkuforms ruft Vaadin auf.

### Stufen

Jede Stufe endet mit etwas, das sich von einem MCP-Client aus an der Testanwendung `simpleone` prüfen lässt.

| Stufe | Inhalt | Test |
| --- | --- | --- |
| 0 | Gradle-Projekt, WAR in Tomcat 11, SDK eingebunden, die zehn Werkzeuge als leere Hüllen | Client verbindet sich und sieht die Werkzeugliste |
| 1 | Spring-Konfiguration laden, AppFactory, Anmeldung mit festem Benutzer, `ApplicationMDI`, `get_overview` | Übersicht zeigt Menü und Tiles von `simpleone` |
| 2 | `start_command`, `get_state` mit Formularen (Text, Status), `conclude`, `cancel_command` | Einen Command öffnen, ein Formular ausfüllen, speichern, abbrechen |
| 3 | Tabellen, `select_rows`, `get_rows`, Commands der Seite, mehrere offene Commands, `switch_command` | Suchen, Zeile wählen, Bearbeiten aus der Trefferliste, nebenher nachschlagen |
| 4 | Übrige Felder (Reference, Datum), Aktualisierung über ein Feld, Meldungen und Fehler, direkter Start mit Parameterliste, `describe_command` | Die Punkte „zu erproben“ |
| 5 | Dokumente, Links, Bilder, Diagramme, HTML, `ShowFolded` | Ein Dokument drucken lassen, eine Seite mit Diagramm öffnen |
| 6 | OAuth mit Entra ID, Kennzeichnung als Agenten-Sitzung, Sitzungsende, Herunterfahren | Anmeldung als Person, Protokoll zeigt „Gerät MCP“ |

### Stand

- **Stufe 0** erledigt (2026-11-18): Der Server läuft in Tomcat 11, ein Client sieht die zehn Werkzeuge.
- **Stufe 1** erledigt (2026-11-18): `simpleone` startet unter `http://localhost:8180/simpleone/mcp` mit festem Benutzer; `get_overview` liefert die 35 Commands von Startseite und Menüs. Geprüft mit `curl`, nicht mit einem Harness.
- **Stufe 2** erledigt (2026-11-18): `start_command` (aus dem Kontext über Kennung, Beschriftung oder FQ-Namen; direkt mit Parameterliste), `get_state`, `set_fields`, `conclude`, `cancel_command`. Durchgespielt an `simpleone`: Suche öffnen, Filter setzen (die Seite aktualisiert sich), Bestellung aus der Trefferliste öffnen, Kopf in einem Bearbeitungs-Command ändern und abschließen, Bestellung speichern; Abbrechen mit und ohne ungespeicherte Änderungen; direkter Start mit passender und unpassender Liste. Geprüft mit einem Skript (`testclient.py`) und danach mit Claude Code als Harness (Übersicht, Suche öffnen, Filter setzen, abgelehnter Start, Abbrechen); Öffnen und Speichern einer Bestellung nur mit dem Skript.

- **Stufe 3** erledigt (2026-11-18): `get_rows` (Bereich `from`/`to`, Suche über die Zellentexte ohne Groß-/Kleinschreibung, beides zusammen; höchstens `MaxRowsPerTable` Zeilen je Aufruf, sonst Hinweis mit der Position zum Fortsetzen; bei Suche `matches`), `select_rows` (leere Liste hebt die Auswahl auf; die Commands der Seite werden danach neu als startbar oder nicht gemeldet), `table`/`rows` an `start_command` (nur gemeinsam), `switch_command` über den Handle, `mustCompleteFirst`. Geprüft mit dem Skript an `simpleone`: Zeile 8 von 99 auswählen und „Order MainDoc“ in einem Aufruf starten, drei Commands nebeneinander und Wechsel zwischen ihnen, Wechsel bei offenem Teilschritt abgelehnt, Teilschritt ohne Rückfrage abgebrochen. Mit dem Harness noch nicht geprüft.
- **Stufe 4** angeschlossen (2026-11-18): `describe_command` liefert den Text aus `IOFXCmdModule.getCommandDescription(fqName)`; die Ablehnung beim direkten Start hängt den Parameterteil (alles bis zur ersten Leerzeile) an. Der Build packt vor dem Übersetzen die Jars der Runtime neu ins Plugin, wie turkuforms: Er bindet `objectflow/assembly/bmoware.xml` ein und ruft `mowarePluginAdoption` und `mowareUpdatePluginForTukru` auf (`mowareHome` in `gradle.properties`). Der Text aus dem Generator nennt je Parameter Typ, Name und den Ausdruck, mit dem das Modell ihn üblicherweise belegt (`getSelected(Order)`, `getSelected(Order).id`, `"false"`); Zählung ab 0. Konstanten stehen als Wert (`false`, `OrderStat.completed`), leere Abschnitte entfallen samt Überschrift, ein Command ohne Parameter hat `<none>`.
- **Stufe 5** erledigt (2026-11-18): Dokumente, Links und Diagramme. Der Druckdienst erzeugt das PDF wie in turkuforms ins Ausgabeverzeichnis; das Ergebnis des Aufrufs nennt es unter `documents` (`kind: document`, `name`, `url`), ebenso Links der Anwendung (`kind: link`). Drucken und Ansehen sind für den Agenten dasselbe. Die URL ist nicht geschützt; den Schutz des Verzeichnisses regelt der Betrieb (Entscheidung 2026-11-18). Diagramme stehen im Zustand unter `charts`: Torte als `items` aus `[Bezeichnung, Wert]`, Linie als `x` und `series` mit `name` und `values`; dafür bringt der Server `PieChartUxElement` und `LineChartUxElement` unter den Namen der Oberflächen mit. HTML-Seiten stehen unverändert unter `html`. Geprüft mit dem Skript an `simpleone`: „Print Order“ aus der Suche (PDF per HTTP abrufbar), „Open Sensor“ (Linie, drei Reihen), „Open Article“ (Torte), „View external“ (HTML). Nicht geprüft: Bildfelder und Links, weil `simpleone` dafür keinen startbaren Fall bot.
- **Stufe 6** Anmeldung erprobt (2026-11-18) mit Entra ID (Test-Tenant) und Claude Code: Der Server prüft das Zugriffstoken (Signatur über die Schlüssel des Ausstellers, Aussteller, Audience, Ablauf), antwortet ohne Token mit `401` und `WWW-Authenticate: Bearer resource_metadata=…`, liefert die Angaben nach RFC 9728 unter `/.well-known/oauth-protected-resource` und bindet die MCP-Session an die Person aus dem Token. Konfiguriert wird die Anmeldung wie bei den Oberflächen über einen eigenen Baustein in einer eigenen Section der Konfiguration (dort `IExtAuthProvider`/`EntraIdOAuth2`, hier `IMcpAuthProvider`/`org.modellwerkstatt.mcpme.auth.EntraIdMcpAuth`), damit Kennungen und Geheimnisse an einer Stelle stehen und per `include section` eingebunden werden. Konstruktor: Tenant, Client-ID der App-Registrierung des Servers, ihr Geheimnis, Name des Bereichs, Abfrage für den Benutzernamen, Feld mit dem Benutzernamen; dazu `ExpirationDate` (yyyy-MM-dd, Warnung im Protokoll ab 30 Tagen vor Ablauf) und `Relay` (Vorgabe ein). Benutzername wie in turkuforms: Ist eine Abfrage angegeben (üblich `https://graph.microsoft.com/v1.0/me?$select=onPremisesSamAccountName`), tauscht der Server das Token des Clients mit dem Geheimnis gegen eines für die Abfrage im Namen derselben Person (On-Behalf-Of) und liest das Feld aus der Antwort; ohne Abfrage liest er das Feld als Claim aus dem Token und braucht kein Geheimnis. Je Token wird der Benutzername einmal ermittelt. Die Anmeldung ist aktiv, sobald `FixedUser` an der AppFactory leer ist; dort bleibt nur `PublicUrl`. Erprobt ist die Variante ohne Abfrage; die Abfrage über Graph ist gebaut, aber nicht erprobt (braucht ein Geheimnis und die delegierte Berechtigung `User.Read` der App-Registrierung des Servers). Befunde: (1) Entra lehnt den Parameter `resource` ab, den MCP-Clients mitschicken, solange er nicht zur Anwendungs-ID-URI des Bereichs passt (`AADSTS9010010`). Mit `Relay` nennt sich der Server dem Client selbst als Stelle für die Anmeldung und reicht Anmeldung (`/oauth/authorize`) und Tokenabruf (`/oauth/token`) ohne `resource` an Entra weiter; er stellt nichts aus. Alternative für den Betrieb, nicht erprobt: Anwendungs-ID-URI = öffentliche Adresse des MCP-Endpunkts (verifizierte Domain nötig). (2) Entra kennt keine dynamische Registrierung; der Client braucht eine vorab registrierte Client-ID (`claude mcp add --client-id … --callback-port …`), Umleitungs-URI `http://localhost/callback` unter „Mobile and desktop applications“, „Allow public client flows“ eingeschaltet (sonst `AADSTS7000218`). (3) PKCE: Entra nennt `code_challenge_methods_supported` nicht; Claude Code meldet sich trotzdem an. (4) Clients fragen die Angaben auch auf oberster Ebene des Hosts ab (`/.well-known/<art>/<anwendung>[/mcp]`); das liegt außerhalb der Webanwendung und braucht eine Weiterleitung im Tomcat (RewriteValve) oder im Reverse Proxy. (5) Claude Code merkt sich den Stand der Erkennung; nach Änderungen am Server den Eintrag entfernen und neu anlegen. (6) `preferred_username` ist im Test die E-Mail-Adresse der Person. (7) Client mit Geheimnis, erprobt am 2026-11-30 in einem zweiten Tenant mit Claude Code und `fuhrpark`: Dort gibt es nur eine App-Registrierung mit Geheimnis; sie ist zugleich Server (Client-ID in `EntraIdMcpAuth`) und Client (dieselbe Client-ID im MCP-Client). Entra verlangt dann beim Tokenabruf das Geheimnis, sonst `AADSTS7000218`; das ist das Verhalten einer Umleitungs-URI unter der Plattform „Web“. Der MCP-Client bekommt das Geheimnis mit `claude mcp add --client-id … --client-secret --callback-port …` (wird abgefragt und im Schlüsselbund abgelegt). Damit er es mitschickt, nennt das Relay in seinen Angaben unter `token_endpoint_auth_methods_supported` neben `none` auch `client_secret_post`; das Geheimnis steht dann im Formular des Tokenabrufs und geht wie alle Parameter an Entra weiter. `client_secret_basic` nennt das Relay nicht, weil es den Header `Authorization` nicht weiterreicht. Der Server selbst braucht das Geheimnis dafür nicht; in `EntraIdMcpAuth` bleibt es der Abfrage über Graph vorbehalten. Offen: Sitzungsende und Herunterfahren prüfen, Zuordnung des Benutzernamens zur Anwendung, Aufräumen der Regeln am Test-Tomcat.
- **Upload** umgesetzt (2026-11-27), siehe „Dokumente, Bilder und Links“. Durchgespielt an `fuhrpark` mit `curl` (2026-11-27): „Fahrzeugdaten bearbeiten“, Datei an die Adresse des Felds „Bild“ geschickt, mit OK und „Speichern & Schließen“ gespeichert; das Fahrzeug zeigt danach den Dateinamen, die Datei ist über `UploadLocationRetrieve` abrufbar. Fehlerfälle (kein Dateiname, zu groß, Adresse zweimal benutzt) antworten wie beschrieben. Mit einem Harness noch nicht erprobt.
- **`get_image`** umgesetzt (2026-11-27) als elftes Werkzeug. Durchgespielt an `fuhrpark` mit `curl` (2026-11-27): „Bild ansehen“ zeigt das Bildfeld mit `url` und Hinweis, `get_image` liefert das zuvor hochgeladene Bild unverändert als `image/jpeg`. Das Verkleinern ist nur für sich geprüft; mit einem Harness noch nicht erprobt.
- **Zusammengesetzter Start** (2026-11-18): Ein Eintrag kann einen Command innerhalb eines anderen ausführen (im Modell: compound command; die Runtime öffnet den äußeren, führt den inneren aus und schließt den äußeren mit einer automatischen Conclusion). Der Eintrag nennt dann unter `command` den inneren Command, den seine Beschriftung meint, und unter `within` den äußeren; `start_command` findet ihn über den inneren FQ-Namen. Beispiel `simpleone`: „Print Order“ in der Suche ist `Print_Order` within `Order_MainDoc`. Die Runtime bietet dafür keine Abfrage; der Server ruft per Reflection `CmdAction.configCompoundOuterCmdStartOrJustBasisCmdStart(null)` auf. Wunsch an die Runtime: eine öffentliche Abfrage. Liefert ein Aufruf ein Dokument oder einen Link, entfällt die Meldung „ran without opening a page“. Mit Claude Code geprüft: suchen, Bestellung öffnen, Position ändern, drucken, speichern; Drucken aus der Suche über den inneren FQ-Namen.
- **Unveränderte Blöcke, Handle mit Instanzkennung, Einträge ohne FQ-Namen** (2026-12-11): siehe „Unveränderte Blöcke“, „Mehrere offene Commands“ und „Starten“. Durchgespielt an `fuhrpark` mit einem Skript: Suche, Auswahl ändern, „Fahrzeug bearbeiten“, „Kilometerstand erfassen“ mit OK, `get_state`, `describe_command` über einen Eintrag, ein Handle mit fremder Instanzkennung, Abbruch ohne Speichern.
- **Anwendungsinstanz je Person** (2026-12-14): Die Instanz hängt an Person und Kennung statt an der MCP-Session (siehe „Mehrere offene Commands“), und der Transport ist zustandslos (`HttpServletStatelessServerTransport` statt `HttpServletStreamableServerTransportProvider`). Das Servlet gibt Benutzer, Adresse und `User-Agent` mit jedem Request über den Transport-Kontext des SDK (`contextExtractor`) an den Werkzeugaufruf. Der Hinweis nach dem Ende wegen Leerlaufs ist entfallen, die Einstellung heißt `AppInstanceIdleMinutes` statt `SessionIdleMinutes` und hat die Vorgabe 30 statt 60. Durchgespielt an `fuhrpark` mit einem Skript und mit Claude Code: zwei gleichzeitige erste Aufrufe aus zwei MCP-Sessions landen in einer Instanz; ein Command ist von einem zweiten Client aus zu sehen und zu bedienen; `appinstance: "new"`, die Ablehnung ohne `appinstance` bei mehreren Instanzen, die Obergrenze, eine unbekannte Kennung und ein Handle mit fremder Kennung; Claude Code arbeitet nach einem neuen Deployment ohne Zutun weiter, auch über den Wechsel auf den zustandslosen Transport. Nicht erprobt: das Ende nach Leerlauf und die Adresse in Links zu Dokumenten und Uploads.
- **Benannte Anwendungsinstanzen** (2026-12-14): `agent1` bis `agent6` statt zufälliger Kennung und `new`; das Handle heißt `agent1-k7f-c1` statt `c1-k7f`; `MaxAppInstancesPerUser` 6, `MaxOpenCommands` 3. Durchgespielt an `fuhrpark` mit einem Skript: sechs Instanzen, drei davon gleichzeitig bedient, Handle mit fremdem zufälligem Stück, ungültiger Name, vierter Command abgelehnt. Mit Claude Code und drei Subagents durchgespielt: Jeder arbeitete in seiner Instanz (`agent1` bis `agent3`), gab den Namen bei Aufrufen ohne Handle mit und ließ seine Commands offen; keine Ablehnung, kein Command in der falschen Instanz.
- **`end_appinstance` und zwei Fristen** (2026-12-14): Der Agent beendet seine Anwendungsinstanz selbst; leere Instanzen enden nach wenigen Minuten ohne Aufruf (zum Testen 3, gedacht sind 10), solche mit offenen Commands nach 60. Durchgespielt an `fuhrpark` mit einem Skript: Beenden mit und ohne Namen, bei keiner und bei mehreren Instanzen, mit offenen Commands, mit ungespeicherten Änderungen (abgelehnt, dann mit `discard_changes`; gespeichert wurde nichts), altes Handle danach abgewiesen.
- **Werkzeugaufrufe im JMX** (2026-12-14): Jeder Werkzeugaufruf erscheint als Ereignis „application log“ am MBean `ApplicationTelemetrics` (`ToolHandlers.call` über `McpAppLoader.logCall`): Client und Dauer, Benutzer, Werkzeug und worauf es zielt (Handle, Eintrag, Aktion, Tabelle), keine Feldwerte. Geprüft an `fuhrpark` mit einem JMX-Lauscher. Die Request-Zähler des MBeans füllt der Server nicht (`servedRequest`).
- **Automatischer Abschluss am Eintrag** (2026-12-11): siehe „Starten“, Punkt 7. Geprüft an `simpleone`, „Cmd flow tests“, an den Einträgen und mit `describe_command`; gestartet wurde keiner davon. Der zusammengesetzte Start ohne inneren Command erschien bisher als einfacher Eintrag.
- **Ablauf nicht mehr am Eintrag** (2026-12-21): `autoConclusion`, `withinAutoConclusion`, `within`, `runsWithoutPage` und `perRow.withoutPage` sind entfallen; siehe „Starten“, Punkt 7. Geprüft an `simpleone`, „Cmd flow tests“, mit einem Skript gegen den Stand vom 2026-12-11: Die 86 Einträge sind bis auf diese Angaben gleich, `perRow` steht an denselben 28 Einträgen, `describe_command` zu einem Eintrag nennt den gemeinten Command wie zuvor; `commands` hat 9,6 statt 13,8 KB. `perRow.withoutPage` trug dort kein Eintrag. Gestartet wurde keiner der Einträge.
- **Keine FQ-Namen, Start mit Werten über einen Eintrag, Untermenüs auf Seiten** (2026-12-21): siehe „Starten“, Punkte 3 und 5. Geprüft an `simpleone` mit einem Skript gegen den Stand davor: Kein Ergebnis und keine Werkzeugbeschreibung nennt einen FQ-Namen; `command` als Eingabe weist schon das Schema ab; `describe_command` liefert zu den 36 Einträgen der Startseite denselben Text wie zuvor. „Complex Edit Order“ (`start-3`) mit `[null, 3]` öffnet denselben Auftrag mit demselben Zustand wie zuvor der Start über den FQ-Namen; geprüft sind auch der Start nur über die Beschriftung, die falsche Beschriftung, die unpassende Liste (Ablehnung mit dem Parameterteil), derselbe Start ein zweites Mal und `params` zusammen mit `handle`. In „Cmd flow tests“ tragen alle 86 Einträge der Tabelle ihr Untermenü als `group` (12 Untermenüs), sonst sind sie unverändert. Ein zusammengesetzter Eintrag auf der Startseite kam nicht vor; diese Ablehnung ist ungeprüft.
- **Ergebnis je Lauf der Mehrfachausführung** (2026-12-21): siehe „Starten“, Punkt 8. Geprüft an `fuhrpark` mit einem Skript, an „Fahrzeug nicht verwendbar setzen“ auf der Trefferliste (`CANMULTI_GO_ON_WHEN_CANCELED`, ohne Seite, Precondition im `command init`): zwei Zeilen, beide in Ordnung; fünf Zeilen, davon zwei mit verletzter Precondition (kein Fehler, `ok` und `cancelled` stimmen mit den geänderten Zeilen überein); drei Zeilen, alle verletzt (Fehler); Zeilen in anderer Reihenfolge als in der Tabelle; eine eigene Auswahl vor dem Start statt `rows`; eine Zeile (kein `runs`, wie bisher). Mit einer Exception im `command init` (seit demselben Tag im Command): Bei fünf Zeilen mit der Exception im zweiten Lauf steht die erste unter `ok`, die zweite mit dem Text der Exception unter `failed`, die übrigen drei unter `notRun`, und das Ergebnis ist ein Fehler; eine verletzte Precondition und eine Exception im selben Start erscheinen je an ihrer Zeile unter `cancelled` und `failed`. Der Command speichert nichts. Der Text der Exception kam dabei mit dem ganzen Stacktrace (2,7 KB), weil die Konfiguration der Testanwendung `SilentExLogging` nicht setzt; mit `SilentExLogging`, wie Anwendungen üblicherweise deployed werden, liefert die Runtime nur den allgemeinen Text für den Benutzer. Nicht geprüft: ein Eintrag mit `stop`, `CANMULTI_FASTEXEC_NOUI`, Läufe mit Seite und eine Liste, die zwischen den Läufen neu geladen wird.
- **Läufe über die Meldung der Runtime** (2026-12-21): `RunTracker` zählt über `multiExecRunStarts` statt über die Auswahl der Tabelle; der Zuhörer an `McpTableForm` ist entfallen, und der Zähler hält nur noch Positionen, keine Objekte der Anwendung. Geprüft an `fuhrpark` mit denselben Fällen wie zuvor (in Ordnung, Precondition, Exception, beides in einem Start, andere Reihenfolge, eigene Auswahl): `runs` ist jeweils dasselbe. `CANMULTI_FASTEXEC_NOUI` sollte damit ebenfalls `runs` liefern; einen solchen Eintrag gibt es in `fuhrpark` nicht, das ist ungeprüft.
- **Speicher: Anwendungsinstanzen werden ganz abgeräumt** (2026-12-21): gemessen an `fuhrpark` über JMX (GC auslösen, Klassen-Histogramm, alle Klassen unter `org.modellwerkstatt`). Ein Durchlauf: Suche mit 110 Treffern, „Fahrzeug bearbeiten“ (GO), darin „Fahrzeugdaten bearbeiten“ mit geändertem Feld und OK, „Kilometerstand erfassen“ abgebrochen, „Lenkerauskunft“ mit OK, „Fahrzeug stilllegen“ ohne Seite, Mehrfachausführung mit drei Läufen und mit einer Exception, eine zweite Instanz daneben; abwechselnd alles abgebrochen oder die Instanz mit offenem GO und GE beendet. Ergebnis: Mit offener Instanz stehen im Heap 1 `AppInstance`, 1 `ApplicationMDI`, 3 Command-Container und die 110 Treffer; nach `end_appinstance` ist von allen diesen Klassen nichts mehr da. Zwischen dem ersten und dem neunten Durchlauf ändert sich die Zahl keiner Klasse. In einer lebenden Instanz ist nach einer und nach neun Runden mit geschlossenen Commands ebenfalls alles gleich; es bleiben nur die Instanz selbst und die Einträge der Startseite. Auch das Ende nach 3 Minuten Leerlauf räumt alles ab. Gespeichert wurde nichts. Nicht gemessen und in `feedback.md` vermerkt: das Ende nach 60 Minuten mit offenen Commands, `simpleone`, ein Dauerlauf.
- **Speicher: Redeploy** (2026-12-21): Nach den Redeploys eines Tages lebten im Tomcat 27 Classloader von Webanwendungen statt 6, dazu 23 Threads `boundedElastic-evictor`. Das sind Threads von Reactor aus dem MCP-SDK; sie entstehen mit dem ersten Aufruf, liefen nach dem Undeploy weiter und hielten den Classloader der alten Version. `McpmeServlet.destroy()` beendet die Scheduler jetzt (`Schedulers.shutdownNow()`). Nachgemessen nach einem Neustart des Tomcat, über JMX (GC auslösen, Klassen-Histogramm, Liste der Threads), die Anwendungen vor jedem Redeploy einmal benutzt: Beim Entladen der Version ohne die Änderung steigt die Zahl der Classloader von 6 auf 8; über drei weitere Redeploys der Version mit der Änderung bleibt sie bei 8, und die Threads der entladenen Version verschwinden jeweils (4 auf 2; die zwei verbliebenen gehören zur Version davor). Die Zahl der geladenen Klassen bleibt gleich. `fakereko` im selben Tomcat ist nicht aus diesem Projekt gebaut und hat die Änderung nicht.
- **Zusammengesetzte Starts, von Agenten bedient** (2026-12-21): Drei Subagents von Claude Code, jeder in eigener Instanz (`agent1` bis `agent3`) und nur über die MCP-Werkzeuge, haben in `simpleone`, „Cmd flow tests“, 32 der 33 zusammengesetzten Einträge gestartet (`Order-42` bis `Order-74` ohne den als Absturzfall markierten `Order-71`), je auf einer eigenen Zeile. Ergebnis: Kein Command blieb hängen; nach jedem Eintrag war nur die Suche offen. Ohne Störung läuft der Start durch und bringt die Meldung der Anwendung. Eine Precondition (im `command init`, in der Conclusion, im `child term`) kommt als Fehler mit ihrem Text, ein Guard als Fehler mit dem Text der Exception; in beiden Fällen beschreibt das Ergebnis die Suche. Bei den Einträgen, deren innerer Command eine Seite zeigt, öffnet sich diese als eigener Command, der zuerst abzuschließen ist; nach „Ok“ schließt die Runtime den äußeren Command von selbst, und das Ergebnis beschreibt die Suche mit einer `note`. Scheitert dieser Abschluss, ist der Command trotzdem geschlossen; nur eine Precondition in der Conclusion der Seite selbst lässt sie offen (Meldung unter `pageMessages`). Abbrechen der Seite schließt sie ohne Rückfrage. Ein zusammengesetzter Eintrag auf drei Zeilen lieferte `runs` mit drei durchgegangenen Läufen. Die drei Einträge der Mehrfachausführung (`Order-39` bis `Order-41`) wurden abgelehnt, weil sie mit den gewählten Zeilen nicht startbar waren; nicht geprüft. Was den Agenten unklar war, steht in `feedback.md`, Abschnitt 4.
- **Trennung zwischen Personen** (2026-12-21): `DemoMcpAuth` nimmt den Benutzer jetzt aus dem Header `X-Demo-User`, wenn ein Request ihn nennt, sonst den konfigurierten. Den Namen prüft es nicht; ob die Anwendung ihn annimmt, entscheidet ihr AppUI Module (`isAuthenticated`). Weiter nur für Entwicklung und Tests. Geprüft an `fuhrpark` mit einem Skript als zwei Personen: `fuhrparkleiter` und `disponent` werden angenommen, andere Namen lehnt die Anwendung ab („Sign-in refused by the application“). Jede Person hat ihre eigene `agent1` mit eigenen Rechten (für `disponent` ist „Fahrzeug anlegen“ nicht startbar). Die zweite Person sieht die offenen Commands der ersten nicht; `get_state`, `get_rows`, `set_fields`, `cancel_command` und `start_command` mit einem Handle der anderen Person werden abgelehnt, in beide Richtungen; `end_appinstance` beendet nur die eigene Instanz. Die Ablehnung lautet wie bei einem Handle einer beendeten Instanz und verrät nicht, dass es das Handle bei einer anderen Person gibt. Nicht geprüft: die Adressen erzeugter PDF-Dokumente (keine Anmeldung, es hängt am Dateinamen der Runtime) und alles, was an Entra hängt.
- **Handle nicht erratbar** (2026-12-21): Das Handle endet auf zwei zufällige Buchstaben (`agent1-5ie-c1za`). Geprüft an `fuhrpark` mit einem Skript: Geratene Handles (der nächste Zähler mit und ohne Buchstaben, ein offenes Handle ohne seine Buchstaben) werden abgewiesen, und die Ablehnung nennt die offenen Commands; die übrigen Abläufe (Teilschritt, „läuft schon“, Mehrfachausführung) laufen wie zuvor.
- **Zeilenkennung mit Prüfwert** (2026-12-21): Zeilen heißen `row<Position>_<Prüfwert>`; siehe „Tabellen“. Geprüft an `fuhrpark` und `simpleone` mit einem Skript: Alle 100 gezeigten Zeilen einer Trefferliste haben verschiedene Prüfwerte; Auswahl, Start und Mehrfachausführung mit Kennungen laufen, `selection` und `runs` nennen Kennungen. Eine Kennung mit falschem Prüfwert, eine veraltete (der Inhalt der Zeile hat sich inzwischen geändert), eine jenseits der Tabelle und eine ohne Prüfwert werden abgelehnt; die Ablehnung nennt, was an der Position jetzt steht. Nach „Aktualisieren“ gelten die Kennungen der Zeilen wieder, deren Inhalt wie am Anfang ist. Eine bloße Zahl weist schon das Schema ab. Nicht geprüft: eine Liste, in der sich Zeilen wirklich verschieben; in beiden Testanwendungen gibt es keine. Danach von zwei Subagents bedient, je einer an `simpleone` und `fuhrpark`, nur über die MCP-Werkzeuge: Beide benannten Zeilen und Handles ohne Raten. Ein Stapel auf drei Zeilen lief durch; derselbe Aufruf mit den dann veralteten Kennungen wurde abgelehnt, und beide kamen mit den Kennungen aus dem Ergebnis davor weiter. In `simpleone` liefen die drei Einträge „MultiExec single GO“ auf je drei Zeilen: ohne Störung alle unter `ok`; mit Precondition alle unter `cancelled` (Fehler, weil kein Lauf durchging); mit Exception die erste unter `failed`, die übrigen unter `notRun`. In `fuhrpark` ein gemischter Stapel mit einer Zeile, die die Precondition verletzt: zwei unter `ok`, eine unter `cancelled`, kein Fehler. Dazu ein Fahrzeug geöffnet, ein Feld in einem Teilschritt geändert und ohne Speichern abgebrochen. Nach ihren Berichten geändert: Die Ablehnung nennt jetzt jede veraltete Zeile mit dem, was an ihrer Position steht, nicht nur die erste; und ein Dateifeld, das eine Datei annimmt, trägt `editable: true` (vorher immer `false`, obwohl es einen `upload`-Eintrag hatte). Beides mit einem Skript an `fuhrpark` geprüft. Was sonst unklar war, steht in `feedback.md`, Abschnitt 4.
- **Keine geerbte Auswahl** (2026-12-11): siehe „Tabellen“ und „Starten“, Punkt 9. Geprüft an `fuhrpark`: „Fahrzeug bearbeiten“ ohne `rows` wird nach dem Öffnen der Trefferliste und nach „Aktualisieren“ abgelehnt, mit `rows` oder nach eigenem `select_rows` gestartet; „Kilometerstand erfassen“ und „Fahrzeugdaten bearbeiten“ starten ohne `rows`. An `simpleone`: Ein Eintrag ohne Seite aus „Cmd flow tests“ wird ohne `rows` abgelehnt.
- **100 Zeilen je Tabelle** (2026-12-11): Vorgabe von 20 auf 100 gehoben und an beiden Anwendungen gemessen: Alles zu lesen kostet weniger Runden und nicht mehr Bytes (110 Zeilen in `fuhrpark`: 2 Aufrufe mit 12,2 KB statt 6 mit 13,1 KB).
- **Master und Detail an Tabellen** (2026-12-11): siehe „Tabellen“. Geprüft an `simpleone`, „Complex Edit Order“: „Account Positions“ und „History“ nennen `OrderPosition`; nach `select_rows` dort lädt „History“ neu.
- **Mehrfachausführung am Eintrag** (2026-12-11): siehe „Starten“, Punkt 8. Geprüft an `simpleone`, „Cmd flow tests“, an den Einträgen mit einer und mit drei ausgewählten Zeilen; gestartet wurde keiner davon.
- **Conclusion-Kennungen und Handle** (2026-12-10): `action` ist der `conclusionName` der Runtime statt eines Hashes. Jedes Werkzeug, das in einem Command arbeitet, nennt dessen Handle; `switch_command` und der aktive Command sind entfallen, es bleiben zehn Werkzeuge. Durchgespielt an `fuhrpark` mit dem Skript: drei Commands nebeneinander, Aufrufe für verschiedene Handles gleichzeitig abgeschickt, Teilschritt sperrt die übrigen und nennt sein Handle, Abbruch des Teilschritts liefert den Zustand des Ausgangs-Commands, Abbruch eines eigenständigen Commands nur Meldung und `openCommands`. Gespeichert wurde dabei nichts.

Befunde aus den Stufen:

- **Session:** Eine MCP-Session gibt es seit dem 2026-12-14 nicht mehr; der zustandslose Transport des SDK reicht dem Werkzeug nur, was das Servlet an den Request hängt. Die Anwendungsinstanz gehört der Person; der Agent beendet sie mit `end_appinstance`, sonst endet sie nach Leerlauf (ohne offenen Command nach wenigen Minuten, mit nach 60).
- **Beschreibung eines Commands in der Übersicht:** Der Tooltip, den die Runtime liefert, ist ein Kommentar aus dem Modell oder, wenn keiner da ist, die Berechtigungen. Das Feld heißt deshalb `description`, nicht „Berechtigungen“.
- **Mehrdeutigkeit:** In `simpleone` steht derselbe Command mehrfach im selben Menü mit gleicher Beschriftung und verschiedenen Parametern („Reset Order“ viermal, „Search Orders“ zweimal). Daraus ist die Kennung je Eintrag entstanden, siehe „Commands – Starten“.
- **Konfiguration der Testanwendung:** `simpleone` hat im Modell `org.modellwerkstatt.simple.infra.configs` eine eigene `OFXConfig` namens `McpConfig`, kopiert von `TurkuConfig`: AppFactory `org.modellwerkstatt.mcpme.core.McpAppFactory` mit `FixedUser`, `ShowFolded` und `MaxOpenCommands`, Druckfabrik `org.modellwerkstatt.mcpme.print.McpPrintFactory` mit Pfaden für `red11`. Der Build nimmt die daraus generierte `McpConfig.xml`.
- **Datenbank:** `simpleone` braucht MariaDB/MySQL auf `localhost` (Datenbank `test`, Benutzer `dan`). Ohne sie startet die Anwendung und liefert die Übersicht; Commands lassen sich nicht sinnvoll öffnen.
- **Dialoge:** Der Server führt die Fortsetzung eines Dialogs aus, nachdem der Aufruf der Runtime zurückgekehrt ist. Erprobt für alle drei Arten: die Rückfrage „Änderungen verwerfen?“ (ohne `discard_changes` bleibt der Command offen), Hinweise nach dem Abschluss eines Commands, und die Fehlermeldung nach einer Exception in einer Conclusion (der Command ist danach geschlossen, das Ergebnis ist ein Fehler und enthält den Text samt Stacktrace, wie ihn die Runtime liefert).
- **Abgelehnte Eingabe:** Zeigt die Seite nach `conclude` oder `set_fields` eine Fehlermeldung, ist das Ergebnis als Fehler gekennzeichnet; der Zustand steht trotzdem darin.
- **Pflichtfeld:** Der Zustand sagt nicht, ob ein Feld einen Wert verlangt. Das prüft die Runtime beim Auslösen einer Conclusion Action: Fehlt ein Wert oder passt er nicht, bleibt die Seite stehen, und der Fehlertext steht am Feld und als Meldung der Seite („Zahl muss im Format #.##0,00 eingegeben werden …“). Erprobt.
- **Texte der Anwendung:** Der Server reicht Texte unverändert weiter. Dass `simpleone` die Einträge einer Reference mit HTML-Auszeichnung liefert, ist eine Eigenheit dieser Testanwendung und wird nicht behandelt.
- **Platzhalter:** Bei Auswahl- und Datumsfeldern ist der Platzhalter der Runtime ein Bedienhinweis für die Oberfläche („<crtl-space> oder <mouse-click>“, „__.__.__“); der Agent erhält ihn nur bei Textfeldern, bei Datumsfeldern das Format.
- **Ungespeicherte Änderungen:** Als solche gilt, was die Session eines Commands meldet, der selbst speichert. In `simpleone` setzt „Master Doc Editor“ das im `command init` absichtlich, um die Rückfrage zu erzwingen.
- **Protokoll des SDK:** Das SDK protokolliert über SLF4J 2; in `red11` fehlt dafür die Anbindung, seine Meldungen gehen verloren. Das eigene Protokoll steht in `red11/logs/mcpme.log`.

## Zulieferung aus Generator und Runtime

Außerhalb dieses Projekts, aber vom Server verwendet, sobald vorhanden. Der Server funktioniert auch ohne diese Angaben; jede davon ersetzt Wissen, das der Agent sonst aus einem Skill oder von der Person braucht.

Ort der Ergänzung ist das generierte Command-Modul je Unit (`CmdModule<Unit>`, abgeleitet von `OFXCmdModule`). Es trägt heute je Command einen Eintrag `CmdDefaults` mit Klasse, FQ-Name, Typ, Beschriftung, Icon, Hotkey, Farbe, Tooltip (Berechtigungen) und der Funktion für die Parameter aus der Selektion; `OFXCmdModule` bietet dazu Abfragen über den FQ-Namen (`getCommandToolTip`, `getCommandDefaultLabel`, …). Neue Angaben folgen demselben Muster: ein weiteres Feld in `CmdDefaults`, eine weitere Abfrage in `IOFXCmdModule`.

Die Erweiterung hat zwei Teile: in der Runtime ein Feld in `CmdDefaults` und eine Abfrage in `IOFXCmdModule` und `OFXCmdModule`; im Generator die Vorlage, die das `CmdModule<Unit>` erzeugt. Sie wird zu Stufe 4 gebraucht und kann dann über MPS vorgenommen werden. Die `OFXConfig` der Testanwendung für den Server entsteht in Stufe 1.

Zugesagt:

- **Ein Beschreibungstext je Command**, zur Laufzeit über den FQ-Namen abrufbar. Er enthält in einem Stück die Parameter des Commands, `user doc` und `tec doc`. Aufbau, die Parameter so, wie sie im Modell stehen, als erster Teil und mit einer Leerzeile abgeschlossen:

  ```text
  Parameter:
  1. int bestellungId = 0
  2. Bestellung bestellung = getSelected(Bestellung)
  3. BestellJournalEintrag journal = null

  User doc:
  …

  Tec doc:
  …
  ```

  Damit erklärt sich `[4711, null, null]` weitgehend von selbst. Dass ein Command mit fehlendem Objekt umgehen kann, steht in seinem `command init`, nicht in der Parameterliste; ein Satz im `tec doc` macht daraus Wissen, etwa „Direkt startbar mit `bestellungId`; `bestellung` und `journal` dürfen `null` sein.“

Wünsche, nach Nutzen geordnet:

1. **Liste der Commands eines Moduls.** `OFXCmdModule` hält die Einträge, gibt sie aber nicht heraus. Mit einer Abfrage dafür kann der Server alle Commands der Anwendung aufzählen und durchsuchbar machen.
2. **Commands je Page:** welche Commands die `Page Pane`s einer Page anbieten (im Editor als „branching commands“ sichtbar). Der Agent kann damit einen Weg planen, ohne Seiten probeweise zu öffnen.
3. **Dokumentation je Page und je Conclusion**, soweit das Modell sie hat.
4. **Technischer Name der Conclusion** in dem, was die Runtime dem Toolkit übergibt (`OFXConclusionInformation`). Der Name steht im generierten Command (`SpeichernUndSchliessen`, `SaveIcon`). Zum Auslösen ist er nicht nötig; er gäbe Skills einen Namen, der über Sessions und Sprachen hinweg gilt.
5. **`generally enabled` als Text:** Die Runtime sagt nur, dass ein Command nicht ausführbar ist, nicht warum. Der Ausdruck als Text gäbe dem Agenten einen Hinweis.

## Offen und zu erproben

Offen:

- **Zugriffsschutz der Adressen:** Dokumente und Bilder liegen unter HTTP-Adressen außerhalb der MCP-Session. Wer sie abrufen darf, regelt der Webserver wie bei turkuforms, nicht der MCP-Server.

Zu erproben:

- **Anmeldung:** ob Entra ID den von MCP verlangten Parameter `resource` annimmt. Metadaten und `401`-Antwort liefert das SDK nicht; sie gehören in den vorgeschalteten Filter.
- **Start mit eigenen Werten, Fehlermeldung:** Erprobt: Eine unpassende Liste zeigt sich als falscher Typ oder als „nicht ausführbar“, genau wie eine fehlende Berechtigung; der Server kann die Fälle nicht unterscheiden und sagt das in seiner Meldung. Noch offen: den Parameterteil des Beschreibungstexts an die Meldung anhängen, sobald es ihn gibt.
- **Start mit eigenen Werten und fehlendem Objekt:** Greift erst das `command init` auf ein Objekt zu, das `null` ist, sollte der Command mit einer Fehlermeldung abbrechen und seine Session verwerfen.
- **Aktualisierung über ein Feld:** Sie läuft in der Runtime wie eine speichernde Conclusion, mit Prüfung aller Formularfelder. Sind andere Pflichtfelder leer, meldet die Seite vermutlich einen Eingabefehler, und die Aktualisierung läuft nicht.

## Verworfen

- **Nur das oberste Fenster bedienbar** (wie h2forms): Nachschlagen würde Abbrechen und damit den Verlust der Eingaben verlangen.
- **Je Einstiegs-Command ein eigenes Werkzeug:** bis 50 Werkzeuge, eine Namensregel für nicht eindeutige Kurznamen und zwei Wege zum Starten.
- **Commands mit der Option `URL` als Werkzeuge mit Eingaben.**
- **Generator für einen Command-Katalog oder für Skills.**
- **Eigenes Konto für den Agenten; Anmeldung ohne Person.**
- **Google und LinkedIn als Identity Provider:** vorerst nicht benötigt. Der Server müsste dafür vermutlich selbst als Autorisierungsserver auftreten und die Anmeldung über `IExtAuthProvider` weiterreichen.
- **Auslieferung von Skills über MCP:** vorerst nicht benötigt.
- **Upload von Dateien als Werkzeug-Argument (Base64):** teuer und nur für kleine Dateien verlässlich; Dateien kommen über HTTP(S).
- **Ein Werkzeug zum Abholen von Dokumenten über MCP:** Dokumente kommen über HTTP(S). Für Bilder gibt es `get_image`, weil das Modell sie nur als Bildinhalt sieht.
- **Offene Dialoge mit einem Werkzeug zum Beantworten;** Rückfragen über den Client an die Person.
- **Paging mit Cursor** und Sortieren in Tabellen.
- **Das MCP-Protokoll selbst schreiben** (ohne SDK, auf Tomcat 9 neben turkuforms): Es wird das offizielle SDK verwendet.
- **Der Begriff „Context“** für offene Commands.
