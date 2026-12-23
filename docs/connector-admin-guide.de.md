# Konnektor-Plug-ins: Handbuch für Administratoren (CWBA-634)

Dieses Handbuch richtet sich an Administratoren eines Helix-Servers. Es beschreibt, wie Sie Konnektor-Plug-ins
hinzufügen, damit Verbindungen anlegen, Treiber bereitstellen, die Helix nicht mitliefern darf, und die Geheimnisse von
Verbindungen schützen. Die englische Fassung ist
[connector-admin-guide.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-admin-guide.md).
Plug-ins allgemein (Installieren, Aktualisieren, Entfernen, Zurücksetzen, plugins.yaml, Offline-Pakete) beschreibt das
[Plugin-Manager-Handbuch für Administratoren](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/admin-guide.md)
(englisch). Für Entwickler von Konnektoren gibt es den
[Leitfaden für Konnektor-Autoren](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-author-guide.md)
(englisch).

## Was ein Konnektor ist

Ein **Konnektor** verbindet Helix mit einer Art von Datenquelle: mit einer Datenbank über ihren JDBC-Treiber oder mit
einer Quelle ohne guten JDBC-Treiber (Dateien im Cloud-Speicher, REST-APIs, MongoDB) über die eigene
Konnektor-Schnittstelle von Helix.

- **Konnektoren kommen als Plug-ins.** Ein Konnektor-Plug-in ist ein gewöhnliches signiertes Plug-in-Paket (`.hpk`),
  das Sie mit dem Plugin-Manager installieren. Ein Plug-in kann eine Familie von Konnektoren mit gemeinsamem Treiber
  enthalten, zum Beispiel PostgreSQL, CockroachDB und Greenplum.
- **Keine JARs in `WEB-INF/lib` oder `tomcat/lib`.** Der Treiber jedes Konnektors wird in einem eigenen Classloader
  geladen. Er kann nicht mit den Bibliotheken des Servers kollidieren, und Sie kopieren nie einen Treiber in die
  Webanwendung. Treiber, die der Server für seine eigenen Datenbanken braucht (Repository, Scheduler, Audit), bleiben,
  wo sie sind; sie sind keine Konnektoren.
- **Eine Verbindung, überall nutzbar.** Eine Verbindung über einen Konnektor funktioniert in Datasets, Studio Models,
  Studio Reports, Dashboards und Analytics Studio wie jede andere Datenbankverbindung. Helix bietet nur an, was der
  Konnektor kann: lesen, schreiben, Tabellen durchsuchen, SQL ausführen, die Verbindung testen und so weiter.

## Wer was darf

| Aufgabe | Benötigt |
|---|---|
| Ein Konnektor-Plug-in installieren, aktualisieren, ausschalten, entfernen oder zurücksetzen | **Plug-ins verwalten** (Manage Plugins; Administratoren haben es) |
| Einen selbst bereitgestellten Treiber hochladen oder entfernen | **Plug-ins verwalten** |
| Verbindungen anlegen, ändern, testen und löschen | sowohl **Datenquellen verwalten** (Manage Data Sources) als auch **Inhalte erstellen** (Create Content) |
| Eine Verbindung in einem Bericht, Modell oder Dataset verwenden | die üblichen Berechtigungen für Datenquellen |

## Einen Konnektor installieren

1. Besorgen Sie das Paket des Konnektor-Plug-ins, zum Beispiel `connectors-postgresql-1.1.0.hpk`.
2. Öffnen Sie **Verwaltung > Plugins**, wählen Sie **Installieren oder aktualisieren…** und dann das Paket. Die Seite
   zeigt, was sich ändert, wer das Paket signiert hat und was es voraussetzt. Bestätigen Sie.
3. Ein neues Plug-in, das nur Konnektoren mitbringt, ist sofort nutzbar; siehe [Ohne Neustart](#ohne-neustart). Jedes
   andere Plug-in braucht einen **Neustart des Servers**: Konnektoren werden beim Start geladen, direkt nachdem der
   Plugin-Manager wartende Änderungen angewendet hat und bevor der Rest des Servers startet. Bis zum Neustart zeigt die
   Seite „Neustart nötig“.

Sie können auch über die Kommandozeile installieren
(`helix-plugins --server <pentaho-solutions/system> install <datei.hpk>`) oder das Plug-in in `plugins.yaml`
eintragen; siehe das
[Plugin-Manager-Handbuch](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/admin-guide.md).

Sobald der Konnektor geladen ist, erscheinen die Verbindungstypen des Konnektors unter
**Datenquellen > Neue Datenbankverbindung** in der Gruppe **Konnektor-Plug-ins**.

Der Plugin-Manager lehnt ein Paket ab, dessen Konnektor-ID schon ein anderes installiertes Plug-in mitbringt.

### Ohne Neustart

Ein **neues** Konnektor-Plug-in, das Sie unter **Verwaltung > Plugins** (oder über die REST-Schnittstelle des
Plugin-Managers) installieren, wird gleich nach Ihrer Bestätigung eingerichtet und geladen, ohne Neustart (CWBA-633).
Seine Verbindungstypen stehen sofort zur Auswahl, und die Seite Plugins zeigt es als laufend (Running). Sonst ändert
sich nichts auf dem Server: bereits geladene Konnektoren und die Verbindungen, die sie nutzen, bleiben unberührt.

Das gilt nur, wenn alle folgenden Punkte zutreffen; sonst wartet die Installation wie gewohnt auf den nächsten Start,
und die Seite zeigt „Neustart nötig“:

- Es ist eine Erstinstallation, keine Aktualisierung, kein Zurücksetzen und kein Entfernen.
- Das Plug-in bringt nur Konnektoren mit: keine Seiten, Menüs, REST-Dienste, PDI-Schritte, Berechtigungen,
  Einstellungen oder Datenordner, und seine `plugin.xml` ist ein bloßes `<plugin name="..."/>`.
- Keine seiner Konnektor-IDs ist schon auf dem Server.
- Keine andere Änderung ist nur halb angewendet (nach einem Absturz schließt der nächste Start sie zuerst ab).
- In `pentaho-solutions/system/.plugin-manager/plugin-manager.properties` steht nicht `live-connectors=false`. Setzen
  Sie das, wenn jede Installation auf einen geplanten Neustart warten soll.

Installationen über die Kommandozeile oder `plugins.yaml` gelten immer ab dem nächsten Start, weil der Server dann
vielleicht nicht läuft. Ein Konnektor, dessen Treiber Sie selbst bereitstellen, wird ebenfalls sofort hinzugefügt,
bleibt aber „Wartet auf seinen Treiber“, bis der Treiber vollständig ist und der Server neu startet.

Aktualisieren, Zurücksetzen, Ausschalten und Entfernen eines Konnektors brauchen weiter einen Neustart, weil
Verbindungspools den geladenen Treiber nutzen können.

## Eine Verbindung anlegen

1. Öffnen Sie **Datenquellen** und wählen Sie **Neue Datenbankverbindung**.
2. Wählen Sie den Konnektor unter **Konnektor-Plug-ins**. Das Formular entsteht aus dem Konnektor selbst: zuerst die
   grundlegenden Einstellungen, dann **Anmeldung** (wählen Sie eine Methode, wenn er mehrere anbietet, etwa Benutzer
   und Passwort oder ein Schlüsselpaar), dann **Erweiterte Einstellungen**. Eine Einstellung mit Bedingung, etwa ein
   CA-Zertifikat für einen strengen SSL-Modus, erscheint nur, wenn sie zutrifft. Die Zeile „Kann: …“ nennt, was der
   Konnektor kann.
3. Wählen Sie **Verbindung testen**. Der Test verwendet die Werte so, wie Sie sie eingegeben haben, gibt nach der
   Zeitgrenze des Konnektors auf und antwortet mit „ok“ oder einem kurzen Grund. Er speichert nie etwas.
4. Speichern Sie.

Eine Verbindung merkt sich die ID ihres Konnektors. Berichte, Modelle und Zeitpläne verwenden sie wie bisher über
ihren Namen.

### Wenn der Konnektor einer Verbindung fehlt

Ist das Plug-in des Konnektors ausgeschaltet oder entfernt, bleibt die Verbindung mit allen Einstellungen erhalten.
Sie zeigt „Der Konnektor dieser Verbindung ist auf dem Server nicht installiert“ und ist gesperrt: Niemand kann sie
testen, ändern oder verwenden, bis das Plug-in wieder da ist.

## Geheimnisse

Einstellungen, die ein Konnektor als geheim kennzeichnet (Passwörter, Token, private Schlüssel, Schlüsseldateien),
werden wie die Geheimnisse von Cloud-Speicher-Verbindungen behandelt:

- **Mit dem Schlüssel des Servers verschlüsselt.** Sie werden mit AES-256-GCM gespeichert und an Verbindung und
  Einstellung gebunden; ein Repository-Export oder eine Sicherung enthält nur Chiffretext. Der Schlüssel ist eine Datei
  auf dem Server, `pentaho-solutions/system/data-access/secrets.key`, sofern die Systemeigenschaft
  `pentaho.datasets.secretKeyFile` keine andere nennt. Sie wird beim ersten Gebrauch angelegt und ist, wo das
  Dateisystem es erlaubt, nur für das Konto des Servers lesbar.
- **Sichern Sie die Schlüsseldatei mit dem Server, aber getrennt von Repository-Sicherungen.** Ohne sie lassen sich
  die gespeicherten Geheimnisse nicht lesen und müssen neu eingegeben werden.
- **Nur schreibbar.** Das Formular zeigt „Gespeichert. Leer lassen, um es zu behalten.“ Ein gespeichertes Geheimnis
  geht nie zurück an den Browser und steht nie in einem Log, einer Fehlermeldung, einer Audit-Zeile oder einem Export.
- **An das Ziel gebunden.** Ändern Sie Host, Konto oder Endpunkt einer Verbindung (oder den Benutzer), geben Sie das
  Geheimnis erneut ein. Ein gespeichertes Passwort wird nie an einen neuen Host geschickt.
- **Nie in einer URL.** Geheimnisse gehen als Verbindungseigenschaften an den Treiber, nicht in die JDBC-URL; eine URL
  in einem Log kann sie also nicht enthalten.

## Treiber, die Sie bereitstellen

Manche Treiber darf Helix wegen ihrer Lizenz nicht mitliefern (zum Beispiel Treiber von Datenbankherstellern). Bei
ihren Konnektoren stellt der Kunde den Treiber bereit. Der Server **lädt nie selbst einen Treiber herunter**.

1. Öffnen Sie **Verwaltung > Plugins**. Die Karte **Konnektor-Treiber** listet jeden Konnektor, dessen Treiber Sie
   bereitstellen, mit den erwarteten Dateien („Erwartet: …“), den akzeptierten Builds (ein Versionsbereich oder
   bekannte Builds) und einem Link zur Download-Seite des Herstellers.
2. Laden Sie den Treiber beim Hersteller herunter und wählen Sie **Treiber hochladen**. Der Server prüft die Datei,
   bevor er sie behält:
   - ihr Name muss zu einem der erwarteten Namen passen;
   - sie muss ein akzeptierter Build sein: Entweder steht ihre SHA-256-Prüfsumme in der Liste des Konnektors, oder die
     Version in ihrem Manifest liegt im akzeptierten Bereich. Die Prüfung liest die JAR nur; nichts von ihrem Code
     läuft;
   - sie darf höchstens 256 MB groß sein;
   - eine Datei gleichen Namens darf noch nicht vorhanden sein (entfernen Sie die alte zuerst).

   Eine Datei, die durchfällt, wird nicht behalten, und Sie sehen den Grund, zum Beispiel
   „version 1.9 is not one the connector accepts“.
3. Sind alle erwarteten Dateien da, zeigt die Karte „Der Treiber ist vollständig. Der Konnektor wird beim nächsten
   Start des Servers geladen.“ **Starten Sie den Server neu.**

Statt hochzuladen, können Sie die JAR auch selbst nach
`pentaho-solutions/system/connector-drivers/<konnektor-id>/` legen. Dieselbe Prüfung läuft bei jedem Start; eine JAR,
die durchfällt, wird nicht verwendet.

- Ein Treiber liegt außerhalb des signierten Konnektor-Pakets und übersteht daher ein Update des Konnektors und von
  Helix, solange die neue Version ihn noch akzeptiert. Wenn nicht, wartet der Konnektor wieder und nennt den Grund.
- **Treiber ersetzen** bereitet einen neuen Build vor; er ersetzt den alten beim nächsten Start, und der alte bleibt für
  ein **Zurücksetzen** erhalten. **Entfernen** geht auch, während der Konnektor geladen ist; nach dem nächsten Start
  wartet er wieder.
- Auf einem Server ohne Konsole: `helix-plugins --server <system> driver list | add | replace | rollback | remove`.
  Jede Änderung steht in `connector-drivers/.history.log` und im Audit-Log `org.pentaho.helix.audit.connectors`.
- Solange sein Treiber unvollständig ist, steht der Verbindungstyp als „Treiber erforderlich“ mit dem Download-Link des
  Herstellers in der Liste und kann für neue Verbindungen nicht gewählt werden; gespeicherte Verbindungen bleiben
  erhalten und funktionieren wieder, sobald der Treiber installiert ist.

### Auf Tray- und Carte-Workern

Ein Worker bekommt einen vom Kunden installierten Treiber **nur von dem Helix-Server, bei dem er registriert ist**, nie
aus dem Internet. Öffnet ein Lauf eine Verbindung, deren Konnektor auf dem Worker auf seinen Treiber wartet, fragt der
Worker mit der Berechtigung (Grant) des Laufs beim Server nach. Der Server gibt den Treiber nur für eine Verbindung,
die der Grant abdeckt und die für Worker freigegeben ist. Der Worker prüft die SHA-256 und dieselben Punkte wie beim
Hochladen, legt die Datei in `connector-drivers/<konnektor-id>/` ab (Quelle `server`) und lädt den Konnektor; spätere
Läufe fragen nicht erneut. Eine von Hand abgelegte JAR wird nie überschrieben: Weicht sie ab, schlägt der Lauf mit
einer Meldung fehl.

Der Server schreibt für jeden gesendeten Treiber eine Audit-Zeile (`connector driver sent to a worker`). Helix kopiert
den Treiber nur zwischen den Rechnern des Kunden, der ihn installiert hat. Prüfen Sie, ob die Lizenz des Herstellers die
Zahl Ihrer Rechner abdeckt.

## Aktualisieren, ausschalten, entfernen

| Aktion | Was passiert |
|---|---|
| **Aktualisieren** | Installieren Sie das neuere Paket. Beim nächsten Start wird die neue Version geladen; bestehende Verbindungen funktionieren weiter, weil sie den Konnektor über seine ID ansprechen. Eine vorherige Version wird zum Zurücksetzen aufbewahrt. |
| **Ausschalten** | Das Plug-in bleibt installiert, wird aber ab dem nächsten Start nicht geladen. Seine Verbindungen bleiben und zeigen „nicht installiert“, bis Sie es wieder einschalten. |
| **Entfernen** | Abgelehnt, solange eine gespeicherte Verbindung einen der Konnektoren des Plug-ins verwendet; die Ablehnung nennt die Verbindungen, die Sie sehen dürfen, und zählt die übrigen. Löschen Sie diese Verbindungen oder stellen Sie sie zuerst auf einen anderen Konnektor um. Das Entfernen eines Plug-ins löscht nie Verbindungen. |
| **Zurücksetzen** | Stellt beim nächsten Start die aufbewahrte vorherige Version wieder her. |

Verlangt `plugins.yaml` das Entfernen eines Konnektor-Plug-ins, läuft die Prüfung während des Starts, sobald der Server
alle Verbindungen lesen kann. Das Plug-in wird erst beim folgenden Start entfernt, und nur, wenn keine Verbindung es
verwendet; sonst bleibt es, und der Grund steht im Log.

## Wenn etwas schiefgeht

- **Der Verbindungstyp fehlt nach einem Neustart.** Sehen Sie unter Verwaltung > Plugins nach: Das Plug-in kann
  „Fehlgeschlagen“ (mit Grund) oder „Ausgeschaltet“ sein. Ein Konnektor mit selbst bereitgestelltem Treiber kann
  „Wartet auf seinen Treiber“ sein. Das Server-Log nennt jeden Konnektor, der nicht geladen werden konnte, und warum
  (zum Beispiel eine abgelehnte Beschreibung oder dieselbe Konnektor-ID in zwei Plug-ins); die übrigen Konnektoren
  werden trotzdem geladen.
- **„nicht installiert“.** Installieren oder schalten Sie das Plug-in mit dem Konnektor ein und starten Sie neu.
- **Der Verbindungstest schlägt fehl.** Der Grund ist absichtlich kurz, damit kein Geheimnis und keine URL mit
  Zugangsdaten erscheint. Prüfen Sie Host, Port, Netzwerkregeln und die Anmeldemethode. Ein falsches Passwort und ein
  nicht erreichbarer Host geben unterschiedliche Gründe.
- **Treiber beim Hochladen abgelehnt.** Der Grund nennt, was nicht passt. Besorgen Sie den Build, den die Karte nennt,
  von der Seite des Herstellers.

Aktionen des Plugin-Managers stehen im Logger `org.pentaho.helix.audit.plugins`, den die mitgelieferte `log4j2.xml`
auf INFO hält.
