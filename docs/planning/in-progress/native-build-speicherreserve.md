# Native-Image-Bau: Speicherreserve auf dem Runner

> Status: In Progress (2026-12-23). P1 ist erledigt und auf `main` nachgewiesen (Commit `ee504b4b1`).
> P2 bis P4 sind offen.

- **Trigger**: Issue [#70](https://github.com/pt9912/d-migrate/issues/70). Der Tag-Bau von `v1.12.0`
  brach mit `OutOfMemoryError` ab.
- **Ziel**: Der native Linux-Bau behält auf dem GitHub-Runner Reserve, und es steht fest, was
  geschieht, wenn sie aufgebraucht ist.

## Ausgangslage

Bereits geliefert mit `v1.13.0`: Das native Container-Image verpackt das fertige Release-Binary, statt
ein zweites Mal zu kompilieren. [`native-image.yml`](../../../.github/workflows/native-image.yml)
meldet die Spitzen-RSS im Verhältnis zur Heap-Grenze und warnt ab 90 %.

Messungen auf dem GitHub-Runner (Linux). Die Heap-Grenze lag bei 11,92 GB, im Lauf auf `main` bei 11,71 GB:

| Stand | Threads | Spitzen-RSS | Anteil | Native-Compile |
| --- | ---: | ---: | ---: | ---: |
| `v1.13.0` | nicht angegeben | 10,39 GB | 87 % | nicht angegeben |
| [Referenzlauf](https://github.com/pt9912/d-migrate/actions/runs/48232899396) | 4 | 10,56 GB | 89 % | 5:38 min |
| [Testbranch](https://github.com/pt9912/d-migrate/actions/runs/48232844586) | 2 | 10,04 GB | 84 % | 6:41 min |
| [`main` nach dem Merge, 2026-12-23](https://github.com/pt9912/d-migrate/actions/runs/51283911393) | 2 | 10,11 GB | 86 % | 6:23 min |

Für den Vergleich von zwei und vier Threads liegt je ein Runner-Lauf vor, die Streuung ist nicht
bekannt. Zwei Läufe zu `v1.12.0` lagen 0,14 GB auseinander (10,38 und 10,24 GB).

## Arbeitspakete

### P1: Zwei Builder-Threads auf Linux

- `native-image.yml` setzt im Linux-Leg `-PnativeParallelism=2`. Windows bleibt unverändert.
- Erledigt: Der Lauf auf `main` vom 2026-12-23 ist auf Linux und Windows samt MCP-E2E grün, Linux liegt bei
  86 %. Er deckt auch die Dependabot-Hebungen #97 (GraalVM-Buildtools) und #99 (`gradle/actions`) ab.

### P2: Erreichbaren Code messen

- Größte Beiträge zum Image erheben (Build-Report von `native-image`), je Treiber und Bibliothek.
- `-H:+AddAllCharsets` einzeln messen. Die Option ist fachlich begründet (`encoding:` in
  Schema-Dateien, Nicht-UTF-8-Quellen) und fällt nur weg, wenn die unterstützten Zeichensätze anders
  gesichert sind.
- Ergebnis ist eine Tabelle mit Ersparnis je Kandidat, noch kein Umbau.

### P3: Code reduzieren

- Nur Kandidaten aus P2 mit messbarer Ersparnis und ohne Funktionsverlust.
- Bringt P2 keinen solchen Kandidaten, entfällt P3 mit Vermerk.

### P4: Größere Ressourcen, nur bei Bedarf

- **Auslöser** (Vorschlag): Die 90-%-Warnung erscheint nach P1 in zwei aufeinanderfolgenden Releases,
  oder ein Bau bricht mit Speichermangel ab.
- Erste Wahl ist ein größerer GitHub-gehosteter Runner nur für das Linux-Leg (kostenpflichtig, kein
  eigener Betrieb). Zweite Wahl ist ein ephemerer Cloud-Runner; er braucht Aufräumen auch im
  Fehlerfall und hätte Zugriff auf Secrets.
- Die Kosten entscheidet der Eigner.

## Akzeptanzkriterien

- P1: Ein Lauf auf `main` ist auf Linux und Windows samt MCP-E2E grün und bleibt auf Linux unter 90 %.
- P2: Die Messtabelle steht in diesem Plan, mit Lauf-Verweis je Wert.
- P3: `make native-e2e` und die Sonden (`make native-probe`) sind grün, die Ersparnis ist gegen den
  P1-Wert belegt.
- P4: Der Auslöser ist eingetreten und die Eigner-Entscheidung festgehalten, oder P4 ist beim
  Abschluss als nicht ausgelöst vermerkt.

## Abgrenzung

- Das Windows-Leg ist nicht betroffen; im Issue stehen dafür 80 % an `v1.12.2`.
- Kein natives macOS-Binary ([ADR 0044](../../adr/0044-kein-macos-native-binary.md)).
- Die Warnschwelle bleibt bei 90 %; bei 75 % käme die Warnung in jedem Lauf.
