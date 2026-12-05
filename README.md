# Bus Track

[![Test](https://github.com/francescomarcari24-creator/Bus_Track/actions/workflows/test.yml/badge.svg)](https://github.com/francescomarcari24-creator/Bus_Track/actions/workflows/test.yml)
[![Ultima versione](https://img.shields.io/github/v/release/francescomarcari24-creator/Bus_Track?label=versione)](https://github.com/francescomarcari24-creator/Bus_Track/releases/latest)

> [!IMPORTANT]
> **Funziona solo a Roma.** Orari, fermate, dati in tempo reale e rete pedonale sono quelli di Roma (Roma Mobilità e OpenStreetMap dell'area romana): in altre città l'app non trova linee né percorsi.

App Android per muoversi a **Roma** con i mezzi pubblici: arrivi in tempo reale alle fermate, posizione dei bus sulla mappa, **treni regionali FL1–FL8**, avvisi di servizio e un **navigatore da un punto A a un punto B** che calcola i percorsi direttamente sul telefono, con le indicazioni a piedi strada per strada.

I dati sono quelli aperti di **Roma Mobilità** (orari GTFS e feed in tempo reale GTFS-Realtime) e l'orario ufficiale **Trenitalia** dei treni FL (NeTEx dal Punto di Accesso Nazionale), con ritardi e binari da ViaggiaTreno; mappe e rete pedonale vengono da **OpenStreetMap**.

> Progetto personale, non affiliato a Roma Mobilità, ATAC, Trenitalia, RFI o altri gestori del trasporto pubblico.

---

## Cosa fa

### Home
- **Ricerca** di linee (anche FL1–FL8), fermate, stazioni e numeri di palina, con le **ricerche recenti**.
- **Preferiti**: linee (in una direzione) e fermate, riordinabili tenendo premuto e trascinando.
- **Fermate vicine** alla posizione attuale, con le linee che vi passano.
- Tasti **Casa** e **Lavoro**: avviano la navigazione verso quel luogo con un tocco (si nasconde quello vicino a cui ti trovi).

### Fermata
- **Prossimi arrivi**: previsioni live (in verde) dove disponibili, altrimenti orari programmati.
- Le corse "fantasma" (in orario ma non effettuate) vengono scartate confrontando l'orario con le corse realmente in servizio.
- **Avviso di arrivo**: notifica quando il bus scelto è a pochi minuti, anche ad app chiusa.
- **Naviga fino a qui**, aggiungi ai preferiti, aggiorna.

### Stazione FL
- **Tabellone delle partenze**: linea, destinazione, orario, numero del treno, ritardo o soppressione e binario (da ViaggiaTreno); senza dati live, gli orari programmati.

### Linea
- Elenco delle fermate con il tracciato e la **posizione dei mezzi** lungo il percorso.
- **Orari di partenza** dal capolinea e **tracciato sulla mappa**.

### Mappa
- Tutti i **bus in tempo reale**, con la freccia verso il capolinea, oppure le **fermate** (raggruppate a bassa scala).
- Filtro per linea e direzione, posizione dell'utente.
- **Tenendo premuto un punto** si può scegliere come meta della navigazione.

### Navigazione da A a B
- Partenza dalla posizione attuale o da un luogo scelto; arrivo cercando una fermata, un indirizzo o un luogo, oppure scegliendolo sulla mappa.
- Percorsi calcolati **sul telefono** con l'algoritmo **RAPTOR**, usando gli orari del giorno **corretti con i ritardi in tempo reale**.
- **Tratti a piedi sulla rete pedonale reale** (OpenStreetMap), con **indicazioni strada per strada** ("Gira a destra in Via Milano e prosegui per 120 m").
- **Orario**: in partenza adesso, a un'ora scelta oppure **in arrivo entro un'ora**, oggi o un altro giorno: l'app dice a che ora uscire.
- **Preferenze**: meno tratti a piedi, meno cambi, evita la metro, evita il tram, evita i treni regionali, evita le scale (anche nei cambi a piedi tra fermate).
- **Avvisi di servizio** sulle linee e paline del percorso.
- Durante il viaggio:
  - elenco dei passi con attese, orari live e posizione del mezzo;
  - sulla mappa il percorso colorato per linea (metro A/B/C nei loro colori, verde se il mezzo è tracciato dal vivo, grigio se no);
  - **notifica fissa** con il passo attuale, espandibile con i passi successivi o le fermate fino alla discesa;
  - **avvisi con vibrazione**: "Esci ora" per non perdere il mezzo e "Scendi alla prossima";
  - **ricalcolo automatico** se si esce dal percorso o si perde il mezzo;
  - la navigazione **riprende** se il sistema chiude l'app.

### Altro
- **Avvisi** di servizio attivi, con ricerca per linea; notifiche dei nuovi avvisi su linee e fermate preferite.
- **Widget** "prossimi passaggi" di una fermata e **widget "Verso casa"** (a che ora partire e arrivare verso Casa, o verso il Lavoro se sei a casa).
- **Avviso di nuova versione**: l'app controlla le Release di GitHub e propone l'aggiornamento.
- **Scorciatoie dall'icona** dell'app: "Vai a casa" e "Vai a lavoro".
- **Funziona anche senza rete** per orari, fermate e calcolo dei percorsi (solo i dati live e la ricerca degli indirizzi richiedono la connessione).
- **Aggiornamento automatico degli orari** quando Roma Mobilità ne pubblica di nuovi (anche solo in Wi-Fi).
- Tema chiaro e scuro con i colori dinamici di Android.

---

## Scaricare l'app

L'app non è sul Play Store: si installa scaricando il pacchetto (APK) dalle **Release** di GitHub.

1. Dal telefono apri **[l'ultima versione](https://github.com/francescomarcari24-creator/Bus_Track/releases/latest)** e scarica il file `BusTrack-x.y.z.apk` (sezione *Assets*).
2. Apri il file scaricato. La prima volta Android chiede di **consentire l'installazione da questa fonte** (il browser o l'app File): consentila e torna indietro.
3. Tocca **Installa**.

Per **aggiornare**, scarica e installa la versione nuova allo stesso modo: si installa sopra quella vecchia e preferiti e impostazioni restano.

Serve Android **14** o successivo su un telefono con processore **arm64** (praticamente tutti quelli recenti). L'app è utile **solo a Roma**. Ogni versione è firmata con la stessa chiave: Android rifiuta un aggiornamento che non provenga da qui.

---

## Come funziona

| Parte | Come |
|---|---|
| Orari e fermate | GTFS statico di Roma Mobilità, trasformato in un database SQLite compatto (`app/src/main/assets/gtfs.db`) e ricostruito sul telefono quando escono nuovi orari |
| Treni FL | Orario NeTEx di Trenitalia dal NAP, ridotto alle linee FL in un piccolo database (`trains.db`) unito a quello dei bus e ricostruito sul telefono quando Trenitalia pubblica un nuovo orario; ritardi e binari da ViaggiaTreno |
| Tempo reale | Feed GTFS-Realtime di Roma Mobilità (posizioni dei mezzi, previsioni, avvisi), scaricati appena la centrale li pubblica (~ogni 30 s) |
| Calcolo dei percorsi | RAPTOR (Round-bAsed Public Transit Optimized Router) sulle corse del giorno, con cambi a piedi reali tra fermate; orari corretti con i ritardi live |
| Rete pedonale | Grafo delle strade percorribili a piedi di Roma da OpenStreetMap (~280 000 incroci, ~364 000 tratti) in un file binario compatto (`walk.bin`), letto in memoria |
| Mappa | MapLibre con gli stili vettoriali di OpenFreeMap (dati OpenStreetMap) |
| Indirizzi | Geocoder di Android, limitato all'area di Roma |

## Tecnologie

- **Kotlin** e **Jetpack Compose** (Material 3)
- **MapLibre Android** per la mappa
- **Glance** per il widget, **WorkManager** per gli aggiornamenti in background
- Servizi in primo piano per la navigazione e l'avviso di arrivo
- Nessun server e nessun account: tutto gira sul telefono, i dati live arrivano direttamente da Roma Mobilità

## Requisiti

- Usarla a **Roma**: i dati coprono solo il trasporto pubblico romano
- Android **14** o successivo, processore **arm64** (praticamente tutti i telefoni recenti)
- Permessi: posizione (fermate vicine, navigazione), notifiche (avvisi e navigazione)

## Compilare e installare

Serve **Android Studio** (o JDK 17+ e Android SDK con API 37).

```bash
# APK di prova
./gradlew :app:assembleDebug

# APK ottimizzata (più fluida)
./gradlew :app:assembleRelease
# → app/build/outputs/apk/release/app-release.apk

# Installazione su un telefono collegato
adb install -r app/build/outputs/apk/release/app-release.apk

# Test
./gradlew :app:testDebugUnitTest
```

La versione release è firmata con la chiave di debug, così si può installare sopra quella di prova; per una pubblicazione va sostituita con una chiave di rilascio.

## Rigenerare i dati

Gli strumenti in `tools/` (Python 3) ricostruiscono i dati inclusi nell'app:

```bash
# Orari e fermate dal GTFS statico di Roma Mobilità
python tools/build_gtfs_db.py <rome_static_gtfs.zip> app/src/main/assets/gtfs.db

# Treni FL dal NeTEx di Trenitalia (Punto di Accesso Nazionale, dataset 1077621)
python tools/build_trains_db.py <netex.xml.gz> app/src/main/assets/trains.db <id del file>

# Rete pedonale da un estratto OpenStreetMap (serve: pip install osmium)
python tools/build_walk_graph.py <estratto.osm.pbf> app/src/main/assets/gtfs.db <tmp>/walk.db
python tools/walk_db_to_bin.py <tmp>/walk.db app/src/main/assets/walk.bin
```

L'estratto OpenStreetMap dell'Italia centrale si scarica da [Geofabrik](https://download.geofabrik.de/europe/italy/centro.html).

## Struttura del progetto

```
app/src/main/java/com/example/bustrack/
├── gtfs/          dati statici e in tempo reale (database, feed, modelli)
├── routing/       motore dei percorsi: RAPTOR, grafo pedonale, indicazioni a piedi
├── navigation/    servizio della navigazione, notifica, scorciatoie
├── ui/            schermate Compose (Home, Mappa, Nav, Avvisi, linea, fermata)
├── widget/        widget "prossimi passaggi"
├── watch/         avviso di arrivo e notifiche degli avvisi
├── favorites/     preferiti e ricerche recenti
└── settings/      impostazioni
tools/             script Python per rigenerare orari (bus e treni) e rete pedonale
```

## Privacy

L'app non ha account, server o statistiche d'uso. La posizione si usa solo sul telefono (fermate vicine, navigazione) e non viene inviata a nessuno. Le uniche connessioni sono verso i feed di Roma Mobilità, il Punto di Accesso Nazionale e ViaggiaTreno (orari e ritardi dei treni), le mappe di OpenFreeMap, il geocoder di Android per cercare gli indirizzi e GitHub per sapere se c'è una nuova versione (al massimo ogni 12 ore, senza inviare dati).

## Dati e attribuzioni

- Orari, fermate, tempo reale e avvisi: **Roma Mobilità**, dati aperti ([romamobilita.it](https://romamobilita.it/)), secondo le loro condizioni d'uso.
- Treni FL: orario ufficiale **Trenitalia** dal [Punto di Accesso Nazionale](https://www.cciss.it/nap/) (NeTEx); ritardi e binari da **ViaggiaTreno**. I colori delle linee FL nell'app non sono quelli ufficiali.
- Mappe e rete pedonale: © **i contributori di OpenStreetMap**, dati disponibili con licenza [ODbL](https://www.openstreetmap.org/copyright).
- Stili e tile della mappa: [OpenFreeMap](https://openfreemap.org/).
- Icone: Material Icons di Google (licenza Apache 2.0).

## Licenza

Il codice dell'app è distribuito con licenza **MIT**: vedi il file [LICENSE](LICENSE). I dati inclusi (orari di Roma Mobilità e Trenitalia, rete pedonale di OpenStreetMap) restano soggetti alle rispettive condizioni, indicate sopra.
