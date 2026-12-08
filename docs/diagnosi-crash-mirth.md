# Diagnosi crash del client Mirth / BridgeLink (segnalazione Roberto Gani, FTGM)

Stato: **analisi preliminare**. Non abbiamo ancora né il log del client né un `hs_err_pid*.log`,
quindi le ipotesi sotto sono ordinate per probabilità sulla base del codice del launcher e del
messaggio del segnalante, e vanno confermate o scartate quando arriva il materiale.

## 1. Cosa dice la segnalazione (e cosa implica)

> "non ho più usato il launcher e lo stesso errore nei crash che mi danno i client Mirth me li
> danno anche se li lancio con il launcher originale"

> "ho provato a far analizzare il log a Claude e mi ha detto che poteva essere un problema di
> memoria ma anche aumentandola crashano ugualmente"

Conseguenze da tenere ferme durante tutta la diagnosi:

1. **Se il crash si ripete con il launcher ufficiale di Mirth/BridgeLink, la causa non è (solo) la
   nostra riga di comando Java.** Il nostro launcher e quello ufficiale condividono solo tre cose:
   il client scaricato dal server (JAR + estensioni), la macchina (Java, OS, antivirus, rete) e il
   server a cui si collega. La diagnosi deve quindi puntare là, non sulle opzioni JVM che passiamo noi.
2. **"Aumentare la memoria" non risolve** ⇒ l'ipotesi "heap troppo piccolo" (`-Xmx`) è già
   smentita dall'esperimento. Restano in gioco la memoria *non*-heap (metaspace, code cache, memoria
   nativa, thread, socket, JNI), un crash nativo (segfault / kill esterno), oppure un'eccezione
   Java che *sembra* un crash ma non lo è.
3. Il fatto che accada "ai client Mirth" al plurale suggerisce qualcosa di sistemico sulla postazione
   o sul server (estensioni caricate, cache locale, antivirus), non un singolo profilo salvato.

## 2. Come il launcher avvia oggi il client (mappa del codice)

Tutto il lancio passa da `ProcessLauncher.buildCommand()` / `ProcessLauncher.launch()`
(`src/main/java/com/mirto/launcher/ProcessLauncher.java`).

| Aspetto | Comportamento attuale | Riferimento |
|---|---|---|
| Eseguibile Java | `customJavaHome/bin/javaw.exe` → `jre/bin/javaw.exe` (bundled 17) → `jre8/…` → path relativo al jar → `JAVA_HOME` → `PATH` | `JavaConfig.getJavaHomeBuilder()` |
| Heap | solo `-Xmx<valore>` dal combo (256m/512m/1g/2g/4g). **Nessun `-Xms`** | `JavaConfig.getMaxHeapSizeBuilder()`, `ConnectionForm` |
| Opzioni extra | campo libero "JVM Options", splittato con regex `"([^"]*)"\|(\S+)` | `JavaConfig.getJvmOptionsList()` |
| Flag moduli JDK | `--add-opens/--add-exports/--add-modules` **solo se** il combo Java bundled vale esattamente `"Java 17"` | `ProcessLauncher:263,283` |
| Working directory | **non impostata** (`pb.directory(...)` mai chiamato) → il client eredita la CWD del launcher | `ProcessLauncher:54` |
| Variabili d'ambiente | **non toccate** → il client eredita l'ambiente del launcher (incluse `JAVA_HOME`, `PATH`, `_JAVA_OPTIONS`, `JAVA_TOOL_OPTIONS`) | — |
| stdout/stderr | `redirectErrorStream(true)` (stderr fuso nello stdout). Il flusso è **sempre** letto da un thread che lo copia su file e, se attiva, nella console | `ProcessLauncher.startOutputDrain()` |
| Cattura output | sempre su file: `data/logs/client-<nome>-<data-ora>.log`, rotazione a 10 MB, massimo 20 file; con "Show Java Console" lo stesso testo va anche nella finestra Swing | `ClientLogWriter`, `lib/JavaConsoleDialog.java` |
| Vita del processo figlio | il client non viene mai terminato né atteso; `onExit()` registra exit code e durata nel log del launcher e in coda al file del client | `ProcessLauncher.watchExit()` |
| Crash della JVM | `-XX:ErrorFile=<data>/logs/hs_err_pid%p.log`, `-XX:+HeapDumpOnOutOfMemoryError`, `-XX:HeapDumpPath=<data>/logs/java_pid%p.hprof` | `ProcessLauncher.buildCommand` |
| Uccisioni | solo il processo `ssh` del tunnel viene terminato (`destroy` + `destroyForcibly`) | `TunnelManager.stop()`, shutdown hook |
| Credenziali | username e password passati come **argomenti** dopo la main class (visibili in `ps`/Task Manager), mascherati solo nel log | `ProcessLauncher:buildCommand` |
| Log del launcher | `mirto-launcher.log` in CWD (rolling 10 MB × 7, cap 50 MB) | `src/main/resources/logback.xml` |

### Cosa questo significa per il crash

- Il launcher **non uccide mai** il client: non esiste un percorso che chiami `destroy()` sul
  processo Mirth. L'unico processo terminato è `ssh` (tunnel), e solo alla chiusura del launcher o
  al fallimento del lancio. Quindi "il launcher ammazza il client" è escluso per lettura del codice.
  Attenzione però a un caso *indiretto*: se la connessione passa dal nostro tunnel SSH e l'utente
  chiude il launcher (o ha "Close after launch" attivo), il tunnel muore e il client perde la
  connessione — sembra un crash ma è un errore di rete.
- **Rischio di blocco sui pipe (corretto):** prima, senza "Show Java Console", i pipe di
  stdout/stderr del client non venivano mai letti. Su Windows/Linux il buffer è di pochi KB: quando
  il client scriveva abbastanza (log log4j su stdout, stack trace, warning `--add-opens`, estensioni
  chiacchierone) il **processo figlio si bloccava sulla write** e sembrava piantato. Ora un thread
  dedicato legge sempre il flusso e lo copia su file, anche a console chiusa o non attiva.
- Stesso problema, in piccolo, per il tunnel: `ssh` ha `redirectErrorStream(true)` e nessuno legge
  l'output; con `-v` o errori ripetuti anche `ssh` può bloccarsi.
- **Il crash log della JVM ha ora una destinazione fissa:** `-XX:ErrorFile` punta a
  `data/logs/hs_err_pid%p.log` e `-XX:HeapDumpPath` a `data/logs/java_pid%p.hprof`, quindi `hs_err`
  non dipende più dalla working directory del launcher (che resta la CWD del launcher).
- **L'uscita del client è registrata:** `onExit()` scrive nel log del launcher PID, exit code e
  durata, e chiude il file del client con la stessa riga. Manca solo l'avviso in UI.

## 3. Cosa il launcher cattura già e cosa manca

**Catturato oggi**

- `mirto-launcher.log` (logback): solo eventi del *launcher* — comando costruito con credenziali
  mascherate, esistenza/dimensione dei JAR, esito di download e tunnel, errori di lancio.
- Con "Show Java Console": stdout+stderr del client, mostrati in una finestra Swing, **non salvati
  su file**, e solo per la sessione aperta.

**Aggiunto (implementato in `ProcessLauncher` e `ClientLogWriter`)**

1. **Redirect su file di stdout/stderr del client** con rotazione, in
   `data/logs/client-<nome>-<data-ora>.log`: il thread `bridgelink-output-drain` drena *sempre* il
   flusso, anche senza console. Rotazione a 10 MB per file e massimo 20 file nella cartella. Questo
   risolve insieme: perdita dei messaggi, blocco sul pipe pieno e necessità di far "armeggiare"
   l'utente. Se l'utente chiude la finestra console la copia su file continua: l'errore di
   scrittura viene registrato una volta e ritentato al buffer successivo.
2. **`-XX:ErrorFile=<data>/logs/hs_err_pid%p.log`**, **`-XX:+HeapDumpOnOutOfMemoryError`** con
   **`-XX:HeapDumpPath=<data>/logs/java_pid%p.hprof`**: il crash log e il dump finiscono sempre
   nella stessa cartella. Le tre opzioni sono aggiunte **dopo** il campo "JVM Options", perché
   l'ultimo valore vince.
3. **Osservazione del processo figlio**: `onExit()` registra nel log del launcher PID, exit code e
   durata (`Client '<nome>' (pid N) exited with code K after T ms`) e aggiunge la stessa riga in
   coda al file del client. Con codice diverso da 0 il log ricorda dove cercare `hs_err_pid*.log`.
   Il file del client è chiuso **una volta sola** da `finishClientLog()`, dopo che il drain ha
   scritto l'ultima riga (attesa massima 5 s): l'exit code è quindi sempre dentro il file.
4. **Comando "Collect logs"** (pulsante nel rail, `DiagnosticsBundle`): crea
   `<data>/mirto-diagnostics-<data-ora>.zip` con `mirto-launcher.log` e le sue rotazioni, i log del
   client, gli `hs_err_pid*`, i `replay_pid*` e gli `.hprof` trovati nelle cartelle note, più un
   `info.txt` con versione del launcher, OS, Java del launcher, variabili `JAVA_HOME` /
   `_JAVA_OPTIONS` / `JAVA_TOOL_OPTIONS` / `JDK_JAVA_OPTIONS`, e per ogni connessione heap, opzioni
   JVM, scelta del Java ed eseguibile risolto. Username, password, note e comando del tunnel **non**
   finiscono nel file. Un `.hprof` oltre 200 MB viene elencato in `info.txt` ma non zippato.
   Mancano ancora, rispetto al progetto iniziale, l'output di `java -XshowSettings:properties
   -version` dell'eseguibile del client e il `webstart.jnlp` scaricato.

**Ancora da fare (turni successivi)**

5. **Working directory esplicita e stabile** (es. `data/work`), con controllo di scrivibilità, così
   i file relativi del client finiscono sempre nello stesso posto noto.
6. **Registrare l'ambiente del client**: `java.version`, `java.vendor`, `os.arch`,
   `sun.arch.data.model` dell'eseguibile *risolto* (oggi nel bundle c'è solo il percorso), più
   l'output di `java -XshowSettings:properties -version`.
7. **Un `-Xms` coerente con `-Xmx`** (o almeno opzionale): non è causa del crash attuale, ma rende il
   comportamento più prevedibile e i tempi di GC misurabili.
8. **Avviso in UI "il client è terminato con codice X"** sopra il riquadro di stato.

## 4. Ipotesi, ordinate per probabilità

La probabilità è valutata **dato che il crash avviene anche col launcher ufficiale** e che aumentare
l'heap non cambia nulla.

### H1 — Ambiente Java della postazione sbagliato (versione, vendor o architettura) — alta

Le due launcher possono finire sullo stesso JVM di sistema (via `JAVA_HOME`/`PATH`) o su JRE diversi
ma parimenti inadatti: JRE 8 dove il client richiede 17, JRE senza JavaFX (il client BridgeLink ha
bisogno di JavaFX: `Error initializing QuantumRenderer: no suitable pipeline found`), oppure **JVM a
32 bit** (limite pratico ~1,3–1,6 GB: `-Xmx2g`/`4g` non viene nemmeno applicato e l'aumento di
memoria "non serve a niente").
*Come verificarlo:* `java -XshowSettings:properties -version` con **lo stesso eseguibile che il
launcher ha risolto** (percorso completo dal log/`hs_err`); controllare `java.version`,
`sun.arch.data.model` (32/64), `java.vendor`, presenza di `lib/javafx.properties`. Confrontare con la
versione Mirth/BridgeLink dichiarata dal server.

### H2 — Cache/JAR del client incoerenti o estensione lato server difettosa — alta

Il client scarica `client-lib` + gli JAR delle estensioni dal server: se un'estensione (o una sua
dipendenza, es. Rhino, HAPI/FHIR, driver JDBC) è aggiornata solo sul server o resta un JAR vecchio in
cache, il client esplode durante "Loading extensions…" con `NoClassDefFoundError`,
`NoSuchMethodError`, `ClassCastException`. **Spiega benissimo il crash identico con qualunque
launcher**, perché i JAR arrivano dallo stesso server. Da considerare anche un `clearCacheJars`
disattivato che tiene in vita JAR scaricati mesi fa.
*Come verificarlo:* spuntare "Clear cached jar" e rilanciare; provare lo stesso client da un'altra
postazione o con un altro utente Windows (cache pulita); leggere la prima riga del crash (classe e
metodo) e cercare quel JAR in `cache/<versione>/extensions`.

### H3 — Antivirus / EDR / policy di gruppo che termina o interferisce con `javaw.exe` — alta

Pattern tipico: crash casuali dopo qualche minuto, **nessun `hs_err_pid`**, oppure `hs_err` con
`# Problematic frame` che punta a una DLL dell'antivirus, o ancora processo chiuso con codice
`-1073741819`/`0xC0000005` e una voce nel Visualizzatore eventi. Compatibile con "succede con
entrambi i launcher" e "la memoria non c'entra".
*Come verificarlo:* Visualizzatore eventi → Registro applicazioni, eventi "Application Error" /
"Windows Error Reporting" con timestamp del crash; esclusioni AV per la cartella del client e per
`javaw.exe` e nuovo test; confronto con un'altra macchina dello stesso cliente.

### H4 — Memoria non-heap: metaspace, code cache, thread, memoria nativa — media-alta

È il motivo per cui "aumentare `-Xmx`" non risolve. Con molte estensioni caricate il metaspace può
esaurirsi (`java.lang.OutOfMemoryError: Metaspace`), oppure la JVM non riesce più a fare `mmap` per
thread/stack/socket (tipico su macchine con poca RAM libera, many-core, o con limite di commit
Windows esaurito).
*Come verificarlo:* `hs_err` con `# Native memory allocation (mmap) failed` oppure `OutOfMemoryError:
Metaspace/Compressed class space`; a client vivo `jcmd <pid> VM.metaspace`, `VM.native_memory summary`
(se avviato con `-XX:NativeMemoryTracking=summary`), `jcmd <pid> Thread.print | grep -c '"'`,
Task Manager → dettagli → commit del processo; RAM totale e libera della macchina.

### H5 — Librerie native caricate dal client (JNI) — media

`sqljdbc_auth.dll` (32 vs 64 bit), smart card/PKCS#11, driver di stampa, `jacob`, librerie di
un'estensione: mismatch di architettura o DLL mancante ⇒ `UnsatisfiedLinkError` all'uso, o crash
nativo vero e proprio quando la firma non combacia.
*Come verificarlo:* cercare `UnsatisfiedLinkError` / `java.library.path` nell'output; nella prima
riga di `hs_err` il frame nativo col nome della DLL.

### H6 — Permessi/antivirus sulle cartelle di lavoro (CWD, appdata, temp) — media

La CWD del client dipende da dove è stato lanciato il launcher (nessuna `directory()` impostata) e
l'installer crea cartelle sotto `%LocalAppData%`: se il client non può scrivere log/temp/appdata
(profilo roaming, reindirizzamenti, criteri, OneDrive che sincronizza la cartella) ottiene errori che
sembrano crash — e in più **la JVM non riesce a scrivere `hs_err`**, motivo per cui il crash log
potrebbe non esistere affatto.
*Come verificarlo:* permessi effettivi sulla cartella di installazione e su `%TEMP%`; test di
creazione file con lo stesso utente; verificare se `hs_err_pid*.log` compare in `%TEMP%` o in
`/tmp` invece che nella cartella del launcher.

### H7 — Rete/TLS/tunnel SSH (falso crash) — media

Timeout, reset da firewall/IDS, VPN con MTU ridotta, certificato self-signed non fidato, o **tunnel
SSH del nostro launcher chiuso alla chiusura del launcher**: il client mostra un errore e si chiude
senza un vero crash JVM.
*Come verificarlo:* il log del client deve mostrare `SocketTimeoutException`, `SSLHandshakeException`,
`Connection reset`; test senza tunnel; test con tunnel esterno (stunnel) e `tunnelDisabled`;
verificare che la sessione cada esattamente alla chiusura del launcher.

### H8 — Grafica/JavaFX su sessioni remote o GPU virtuale — media-bassa

Su RDP, VDI o macchine senza accelerazione: `Error initializing QuantumRenderer`,
`Could not initialize class javafx.scene.Scene`, crash all'avvio o al ridisegno.
*Come verificarlo:* provare lanciando in sessione console locale invece che RDP; `-Dprism.order=sw`
come test; guardare le prime righe di stderr.

### H9 — Versione Mirth/BridgeLink non supportata dal Java in uso — media-bassa

Versioni vecchie del client con Java 17+/21: `InaccessibleObjectException`, `SerializerException`,
`setRhinoLanguageVersion`. Rilevante perché il nostro launcher aggiunge `--add-opens` **solo** quando
il combo Java bundled vale esattamente `"Java 17"` (`ProcessLauncher:263,283`): con Java custom il set
di flag può non essere quello giusto.
*Come verificarlo:* confronto versione client/server; test con il JRE che usa il launcher ufficiale;
log del launcher con il comando completo (già mascherato per le credenziali).

### H10 — Bug noto di JVM/OS (es. macOS Monterey, JDK-8275723) — bassa, solo se macOS

Non pertinente su Windows/Linux. Da considerare solo se il sistema operativo del segnalante è macOS.

## 5. Dati da chiedere a chi segnala il crash

Da chiedere in blocco, con l'indicazione di *dove* trovarli (per non farlo armeggiare):

**A. Log**

1. **Un solo file: lo zip del pulsante "Collect logs"** del launcher (`<data>/mirto-diagnostics-<data-ora>.zip`).
   Dentro ci sono già il log del launcher, i log del client, gli `hs_err_pid*`, gli `.hprof` e le
   opzioni JVM usate (`info.txt`). Se lo zip non c'è, chiedere a mano l'output del client: il launcher
   lo salva in `data/logs/client-<nome>-<data-ora>.log` (o `%APPDATA%\MirtoLauncher\logs` se la
   cartella di installazione non è scrivibile), più i `.1`/`.2` se la sessione era lunga.
2. `mirto-launcher.log` (accanto al launcher, o in `%APPDATA%\MirtoLauncher`) della sessione che crasha.
3. Se ha usato il launcher **ufficiale**: il suo `launcher.log` (nella cartella del launcher ufficiale).
4. `hs_err_pid*.log` — con questa versione del launcher sta in `data/logs` (o
   `%APPDATA%\MirtoLauncher\logs`) accanto ai log del client. Con versioni precedenti cercare in:
   cartella del launcher, cartella da cui è stato lanciato, `%TEMP%`, `C:\Windows\Temp`, `/tmp`,
   home dell'utente. Se non esiste, dirlo esplicitamente (è un'informazione).
5. Eventuale `replay_pid*.log` (stessa cartella di `hs_err`) e `java_pid*.hprof`.
6. Registro eventi Windows (se Windows): Applicazione → errori "Application Error"/"Windows Error
   Reporting" con data/ora del crash, con il nome del modulo faulting.

**B. Versioni**

7. Versione esatta di Mirth Connect / BridgeLink (server e client) e dell'eventuale estensione BridgeLink.
8. Versione del nostro launcher (es. 1.9.7) e del launcher ufficiale usato per il confronto.
9. Java effettivamente usato dal client: percorso completo dell'eseguibile + output di
   `"<path>\java.exe" -XshowSettings:properties -version` (contiene versione, vendor, architettura).

**C. Ambiente**

10. Sistema operativo e build (es. Windows 10 22H2 / 11 23H2, o distribuzione Linux), **32 o 64 bit**.
11. RAM totale e libera, dimensione del pagefile/swap, numero di core.
12. Opzioni JVM in uso: valore di "Memory" scelto, contenuto del campo "JVM Options", più le
    variabili d'ambiente `JAVA_HOME`, `_JAVA_OPTIONS`, `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`.
13. Se il client gira in RDP/VDI o in sessione locale.
14. Antivirus/EDR installato (prodotto e versione) e se è possibile escludere la cartella del client
    per una prova.
15. Permessi/scrivibilità della cartella da cui parte il launcher e di `%TEMP%`.

**D. Modalità del crash**

16. Cosa stava facendo: crash all'avvio, al login ("Loading extensions…"), dopo N minuti, su un canale
    specifico, o chiusura improvvisa senza messaggio.
17. È riproducibile? Da un'altra postazione? Verso un altro server? Prima/dopo un aggiornamento?
18. Il crash produce un messaggio a video (riportarlo/testo o screenshot) o il processo sparisce e basta.

## 6. Raccolta "pulita" da far eseguire (una volta arrivate le coordinate)

Su Windows, da un `cmd` nella cartella dell'installazione, con il JRE effettivamente usato:

```bat
jre\bin\java.exe -XshowSettings:properties -version > "%USERPROFILE%\Desktop\java-info.txt" 2>&1
jre\bin\java.exe -Xmx2g -XX:ErrorFile="%USERPROFILE%\Desktop\hs_err_pid%p.log" ^
  -cp "<classpath stampato da mirto-launcher.log>" com.mirth.connect.client.ui.Mirth ^
  > "%USERPROFILE%\Desktop\client-stdout.log" 2>&1
```

Su Linux/macOS l'equivalente con `java -XshowSettings:properties -version` e `2>&1 | tee client.log`.
Il classpath completo è già loggato dal launcher (`Full classpath: ...`): si può copiare da lì.

## 7. Le tre informazioni che decidono (quando arriva il log)

1. **La testa di `hs_err_pid*.log`** (prime ~30 righe): `# Problematic frame` / `# Native memory
   allocation` / `SIGSEGV` + la riga `JRE version` e `VM Arguments`. Da sole distinguono crash
   nativo (H3/H5), esaurimento memoria nativa (H4) e problema Java puro (H2/H9).
2. **Se il crash è riproducibile fuori dal launcher e fuori da quella postazione** (stesso server da
   un altro PC, e stesso PC verso un altro server): separa in un colpo macchina/Java (H1, H3, H4, H8)
   da server/JAR/estensioni (H2, H9). È il dato che il messaggio di Roberto non copre ancora.
3. **L'eseguibile Java esatto e la riga `VM Arguments` completa** (versione, vendor, 32/64 bit, e
   presenza di `-Xmx`/flag inattesi da `_JAVA_OPTIONS`): esclude o conferma H1 e risponde alla
   domanda "perché aumentare la memoria non serve a niente".

## 8. Cosa NON è emerso dal codice (per non perdere tempo)

- Il nostro launcher non termina, non sospende e non attende il client: nessun `kill`, nessun timeout
  sul processo Mirth.
- Non impostiamo `-Xms`, `-XX:MaxMetaspaceSize`, `-Xss` né variabili d'ambiente: non c'è un'opzione
  nostra che possa "restringere" il client rispetto al launcher ufficiale, a parte l'heap scelto
  dall'utente e i `--add-opens` (presenti solo con Java bundled 17).
- Le credenziali finiscono sulla riga di comando del processo (visibili ad altri utenti della
  macchina): problema di riservatezza, non causa di crash, da affrontare separatamente.
