# Quaderno · fase grafica (D46 + D61)

La fase grafica (D46) segue il nucleo completo dell'app di note (D47). Tutte e sei le voci raccolte qui sono state implementate e verificate nel **Lotto 3 (`58f9bc8`, 14/12/2026)**; resta la sola verifica sensoriale a 120 Hz sul Tab S9 nella finestra **N7**.

| Voce | Origine | Stato (14/12/2026) |
|---|---|---|
| Animazioni uniche curate quanto quelle di Samsung Notes in tutta l'app | D46 | **Chiuso (`58f9bc8`):** sbocciatura elastica della ruota S Pen (`FluidMotion.menuOpen()`), transizione radiale GPU-only tra schede, tratteggio scorrevole del lazo a passo controllato (rispetta il movimento ridotto) |
| Menu e pannelli riconoscibili, non i componenti Fluid di serie | D46 | **Chiuso (`58f9bc8`):** intestazioni dei pannelli strumenti e menu workspace con badge circolare dell'icona attiva, vassoio punte incorniciato, griglie motivi del nastro raggruppate per famiglia |
| Carattere delle punte: penne con comportamenti da app di disegno | D46, NUCLEO 1.1 | **Chiuso (`58f9bc8`):** pennino calligrafico inclinato, grafite sensibile all'inclinazione, pennello espressivo, dettagli visivi su `PenTipStrip` (riflesso pennino, setole tinte dal colore attivo) e cursori hover S Pen differenziati per ogni punta |
| Aspetto del lazo | D41, NUCLEO 1.1 | **Chiuso (`58f9bc8`):** velatura morbida, contorno a doppio contrasto con tratteggio scorrevole adattato alla polarità carta/tema, selezione con maniglie angolari, maniglie a pillola sui lati e badge di rotazione dedicato |
| Motivi del nastro unici, disegnati da noi: fiori e foglie; cuori, stelle e lune; tessuti (tartan, vichy, pied-de-poule, lino); cancelleria (righe, quadretti, millimetrata, francobolli). Restano gli otto geometrici di oggi | D61 | **Chiuso (`58f9bc8`):** 11 nuovi motivi vettoriali originali (`FLOWERS`, `LEAVES`, `HEARTS`, `STARS_MOONS`, `TARTAN`, `GINGHAM`, `HOUNDSTOOTH`, `LINEN`, `RULED_PAPER`, `MILLIMETER`, `STAMPS`) oltre agli 8 geometrici classici, raggruppati in 4 famiglie, 100% compatibili PN v2 e `TapeCost` |
| Copertine e miniature della biblioteca | NUCLEO 1.5 | **Chiuso (`58f9bc8`):** 8 copertine vettoriali illustrate (`COAST`, `HILLS`, `NIGHT`, `SUNRISE`, `BOTANICAL`, `GEOMETRIC`, `PAPER_CRAFT`, `AURORA`) + cornice sottile GPU-safe su tessere, elenco e anteprime |
