# Runtime-Images: behebbare OS-Pakete beim Bau anheben

> Status: Abgeschlossen (2026-12-23, vom Eigner abgenommen). Ausgeliefert mit `v1.18.1`, siehe „Closure".

- **Trigger**: Issue [#95](https://github.com/pt9912/d-migrate/issues/95), Befund des nächtlichen
  Image-Scans gegen die publizierten Images.
- **Ziel**: Ein Release enthält keine CRITICAL-/HIGH-Befunde, für die Ubuntu zum Bauzeitpunkt schon
  einen Fix anbietet, auch wenn das Basisimage ihn noch nicht enthält.

## Ausgangslage (gemessen 2026-12-22/23)

Der Scan vom 2026-12-22
([Lauf 51030110654](https://github.com/pt9912/d-migrate/actions/runs/51030110654)) meldet 5 HIGH in
`:latest` und 4 HIGH in `:native`, keine CRITICAL. Der Text des Issues nennt noch den Stand vom
2026-12-09 (3 und 2).

| CVE | Pakete | Im publizierten Image | Fix | In den Basisimages (2026-12-23) |
| --- | --- | --- | --- | --- |
| CVE-2026-136270 (glibc) | `libc6`, `libc-bin`, in `:latest` auch `locales` | `2.39-0ubuntu8.12` | `2.39-0ubuntu8.13` | behoben |
| CVE-2026-150246 (shadow-utils) | `login`, `passwd` | `1:4.13+dfsg1-4ubuntu3.2` | `1:4.13+dfsg1-4ubuntu3.4` | **nicht behoben** |

Geprüft wurden beide Basisimages: `eclipse-temurin:21-jre-noble` (Stage `runtime` im
[`Dockerfile`](../../../Dockerfile)) und `ubuntu:24.04` (Stage `native-runtime-base` in
[`docker/native-image.Dockerfile`](../../../docker/native-image.Dockerfile)). Im Temurin-Image bietet
`apt` die behobene Version von `login` und `passwd` bereits an.

Ein Release ohne Änderung behebt also nur den glibc-Befund, und #95 bliebe offen. Beide Stages rufen
heute `apt-get update` und `apt-get install` für SpatiaLite auf, heben vorhandene Pakete aber nicht
gezielt an.

## Richtung

**Empfehlung: `apt-get upgrade -y` in beiden Stages**, im selben `RUN` wie die SpatiaLite-Installation.

- Verworfen: nur `login` und `passwd` anheben. Das behebt diesen Befund, der nächste braucht wieder
  eine Änderung am Dockerfile.
- Verworfen: auf neue Basisimages warten. Der Zeitpunkt liegt nicht in unserer Hand.
- Verworfen: Eintrag in `.trivyignore.yaml`. Die Datei schließt behebbare Befunde ausdrücklich aus.

Preis: Das Image wächst um die ersetzten Pakete, und der Paketstand hängt vom Bautag ab. Das Zweite
gilt schon heute, weil beide Basis-Tags beweglich sind. Den Größenzuwachs misst P1.

## Arbeitspakete

### P1: Pakete anheben

- `apt-get upgrade -y` in `runtime` und `native-runtime-base`; ein Kommentar begründet den Schritt.
- Bildgröße vorher und nachher festhalten.
- Prüfen, dass der Release-Bau die apt-Schicht nicht aus einem Cache nimmt. Eine gecachte Schicht
  bliebe auf altem Paketstand, ohne dass der Bau es meldet.

### P2: Vor der Veröffentlichung scannen

Heute fällt ein behebbarer Befund erst im Nightly nach dem Release auf.

- [`scripts/image-scan.sh`](../../../scripts/image-scan.sh) kann zusätzlich ein lokal gebautes Image
  prüfen, über `docker save` und `trivy image --input`. Der Docker-Socket wird weiterhin nicht gemountet.
- Eigenes Make-Target dafür; die Policy (rot nur bei CRITICAL/HIGH mit Fix) bleibt dieselbe.
- [`releasing.md`](../../user/releasing.md) nennt den Schritt vor dem Tag.

### P3: Ausliefern und Issue schließen

- Release mit P1, danach `image-scan.yml` per Dispatch starten.
- Bei sauberem Scan schließt der Workflow #95 selbst.
- Erledigt am 2026-12-23: `v1.18.1` ist veröffentlicht, der [Scan](https://github.com/pt9912/d-migrate/actions/runs/51305554793)
  meldet für `:latest` und `:native` 0 behebbare CRITICAL/HIGH, #95 ist geschlossen.

## Ergebnis P1 und P2 (lokal, 2026-12-23)

| Image | Behebbare HIGH/CRITICAL vorher (`1.18.0`) | nachher | Größe vorher | Größe nachher |
| --- | ---: | ---: | ---: | ---: |
| JVM | 5 | 0 | 759,9 MB | 772,6 MB |
| nativ | 4 | 0 | 565,8 MB | 582,6 MB |

- `libc6` steht in beiden Images auf `2.39-0ubuntu8.13`, `login` und `passwd` auf
  `1:4.13+dfsg1-4ubuntu3.4`.
- Der Größenvergleich stellt den Arbeitsstand dem publizierten `1.18.0` gegenüber. Er enthält damit
  auch neuere Basisimages, nicht nur `apt-get upgrade`.
- Das native Image verpackt das Binary von `1.18.0`; geprüft ist damit der Paketstand, nicht neuer Code.
- Beide Images laufen als uid 10001, und `schema reverse` gegen `?spatialite=true` endet mit Exit 0.
- Ein lokal nicht vorhandenes Image meldet der Scan mit Exit 2 als gescheitert, nicht als sauber.
- Die Jobs, die Images veröffentlichen, nutzen keinen Layer-Cache: `docker-deps-cache` hängt nur an
  Prüf-Jobs. Lokal ist die apt-Schicht dagegen gecacht, deshalb nennt `releasing.md` dort
  `--no-cache-filter`.

## Akzeptanzkriterien

- In beiden lokal gebauten Images zeigt `dpkg-query -W login passwd libc6` mindestens die Fix-Versionen
  aus der Tabelle.
- Der Scan aus P2 meldet für beide Images 0 behebbare CRITICAL/HIGH. Gegenprobe: gegen das
  publizierte `1.18.0` wird er rot.
- Beide Images starten, laufen als uid 10001 und laden SpatiaLite.
- Nach dem Release ist der Lauf von `image-scan.yml` grün und #95 geschlossen.

## Entscheidungen (Eigner, 2026-12-23)

- **Release-Zeitpunkt**: eigenes Patch-Release, nicht erst mit 1.19.0.
- **P2 ist ein Schritt der Release-Anleitung, kein CI-Gate.** Als Gate könnte eine neu veröffentlichte
  CVE einen laufenden Release-Bau ohne eigene Änderung stoppen.

## Vorbedingungen

Keine technischen. P1 und P2 sind unabhängig voneinander, P3 braucht P1.

## Abgrenzung

- MEDIUM- und LOW-Befunde sowie Befunde ohne Fix bleiben außen vor.
- Kein Wechsel des Basisimages.
- Zeitgesteuerte Neubauten zwischen Releases sind nicht Teil dieses Plans.

## Closure (2026-12-23)

- **Geliefert:** `apt-get upgrade` in beiden Runtime-Images, `make image-scan-local` und der Schritt 3.7 in
  [`releasing.md`](../../user/releasing.md); ausgeliefert mit `v1.18.1`. Der Scan der publizierten Images meldet
  0 behebbare CRITICAL/HIGH, #95 ist geschlossen. Abnahme durch den Eigner am 2026-12-23.
- **Offen:** nichts.
