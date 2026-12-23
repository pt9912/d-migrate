# Lokale GraalVM-Native-Image-Umgebung (Linux) fuer die Metadaten-Schleife des GraalVM-Slices
# (docs/planning/done/graalvm-native-image-distribution.md, Phase F).
#
# Warum ein eigenes Dockerfile und keine Stage in der Haupt-Dockerfile: dort leiten ALLE Stages vom
# Gradle-Image ab. native-image braucht eine GraalVM-Toolchain, die dieses Image nicht hat —
# eine GraalVM-basierte Stage wuerde die Toolchain-Annahme der Datei brechen. Ausserdem wuerde eine
# angehaengte Stage die "letzte Stage"-Semantik von `docker build .` verschieben.
#
# Warum ueberhaupt lokal: eine CI-Messrunde kostet ~8 min (Linux) bis ~25 min (3 OS) plus
# Dispatch-Overhead. Metadaten-Arbeit ist iterativ — lokal sind es Minuten (gemessen: 270 s gegen
# 468 s in CI, bei 20 Kernen statt ~4). CI wird damit wieder die Bestaetigung auf allen drei
# Plattformen statt das Experimentierwerkzeug.
#
# HERMETISCH wie der Haupt-Build: die Quellen werden KOPIERT, nicht gemountet. Ein Bind-Mount
# liesse Gradle `.gradle/`, `.kotlin/` und `build/` in den Arbeitsbaum schreiben; die
# Haupt-Dockerfile vermeidet das durchgaengig, und `.dockerignore` haelt den Kontext klein.

# Gradle-Quelle: dasselbe Image wie die `deps`-Stage der Haupt-Dockerfile. Ohne Default mit Absicht:
# `make native-*` liest es dort aus und reicht es durch (`GRADLE_IMAGE`). Ein eigener Wert hier
# driftete — genau so stand diese Zeile auf 8.12, waehrend der JVM-Build auf 8.14 lief. Ein Aufruf
# ohne Build-Arg scheitert laut, statt still ein anderes Gradle zu nehmen.
ARG GRADLE_IMAGE
FROM ${GRADLE_IMAGE} AS gradle-dist

# GraalVM 25 als Basis. Noetig fuer das GraalVM Reachability Metadata Repository: dessen
# vereinheitlichtes `reachability-metadata.json`-Schema kennt GraalVM 21.0.2 nicht
# ("provides a reachability-metadata schema, but your GraalVM installation does not").
FROM ghcr.io/graalvm/native-image-community:25 AS native-build

# findutils liefert `xargs`. Gradle verlangt es in SEINEM Startskript (/opt/gradle/bin/gradle,
# "xargs is not available"). Das
# gradle-Basis-Image bringt findutils mit, das minimale GraalVM-Image nicht; ohne diese Zeile
# kommt der Build gar nicht erst in Gang.
RUN microdnf install -y findutils \
    && microdnf clean all

# Gradle aus dem offiziellen Image uebernehmen: die Haupt-Dockerfile ruft ebenfalls
# `gradle --no-daemon`, und das Basis-Image bringt die Distribution fertig mit.
COPY --from=gradle-dist /opt/gradle /opt/gradle
ENV GRADLE_HOME=/opt/gradle

# ZWEI JDKs, bewusst getrennt:
#   JAVA_HOME    = JDK 21 -> hier laufen Gradle und der Kotlin-Compiler
#   GRAALVM_HOME = GraalVM 25 -> hier laeuft native-image
#
# Grund: Kotlin 2.1.20 kann auf JDK 25 nicht STARTEN. Sein mitgeliefertes IntelliJ-`JavaVersion`
# scheitert am Parsen der Versionsnummer:
#   java.lang.IllegalArgumentException: 25.0.2
#     at org.jetbrains.kotlin.com.intellij.util.lang.JavaVersion.parse
#     at ...JavaVersionUtilsKt.isAtLeastJava9
#     at ...KotlinCoreEnvironment.<init>
# Das ist kein GraalVM-, Gradle- oder Plugin-Problem, sondern die Laufzeit-JVM des Compilers.
#
# Die Trennung ist moeglich, weil `toolchainDetection=false` gesetzt ist: das native-build-tools-
# Plugin nimmt dann GRAALVM_HOME statt einer Gradle-Toolchain ("GraalVM location read from
# environment variable: GRAALVM_HOME"). Das Projekt bleibt damit auf seinem JDK-21-Ziel — der
# Sprung auf 25 betrifft ausschliesslich den native-image-Schritt.
COPY --from=gradle-dist /opt/java/openjdk /opt/jdk21
ENV JAVA_HOME=/opt/jdk21
ENV GRAALVM_HOME=/usr/lib64/graalvm/graalvm-community-java25
ENV PATH="/opt/jdk21/bin:/opt/gradle/bin:${PATH}"

WORKDIR /src
COPY . .

# Native-Entrypoint ist die volle CLI (dev.dmigrate.cli.MainKt), fest in build.gradle.kts (der
# core/full-Schalter wurde in Phase F.1 zurueckgebaut).
# Leer = GraalVM-Default `Throw`. `Warn` ist der Diagnosemodus (s. make/native.mk), nie fuer ein
# ausgeliefertes Binary.
ARG NATIVE_MISSING_REG_MODE=

# Bau-Ressourcen, leer = die Defaults aus build.gradle.kts. Gesetzt werden sie vom lokalen
# Makefile (`make/native-build`), das damit die Maschine des Entwicklers schont: ein
# ungedrosselter Lauf nimmt sich `MaxRAMPercentage=80` UND die Kernzahl der Maschine, und
# native-image skaliert seinen Speicherbedarf mit dem Parallelismus. CI setzt beide nicht —
# sie faehrt ihren eigenen, kalibrierten Pfad (`.github/workflows/native-image.yml`).
ARG NATIVE_MAX_RAM_PERCENTAGE=
ARG NATIVE_PARALLELISM=
RUN gradle --no-daemon :adapters:driving:cli:nativeCompile \
      $(test -n "${NATIVE_MISSING_REG_MODE}" \
        && echo "-PnativeMissingRegistrationMode=${NATIVE_MISSING_REG_MODE}" || true) \
      $(test -n "${NATIVE_MAX_RAM_PERCENTAGE}" \
        && echo "-PnativeMaxRamPercentage=${NATIVE_MAX_RAM_PERCENTAGE}" || true) \
      $(test -n "${NATIVE_PARALLELISM}" \
        && echo "-PnativeParallelism=${NATIVE_PARALLELISM}" || true)

# Artefakt-Auslieferung wie die release-assets-Stage der Haupt-Dockerfile: die Stage gibt das
# Artefakt auf stdout aus, der Aufrufer leitet es um. Kein Mount, kein Schreiben in den Arbeitsbaum.
# nosemgrep: config.semgrep.missing-user -- ephemere lokale Build-Stage (cat eines Build-Artefakts), nie ein publiziertes Runtime-Image
ENTRYPOINT ["cat", "/src/adapters/driving/cli/build/native/nativeCompile/d-migrate"]

# ---- Stage: native-agent — Reachability-Metadaten per Tracing-Agent erheben (Phase F.2) --------
#
# Der Agent instrumentiert die JVM und zeichnet Reflection-, Ressourcen-, JNI- und Proxy-Zugriffe
# auf. Er ist die EINZIGE Quelle, die diese Schicht sieht: GRMR zeigte keine Wirkung, und
# `-H:MissingRegistrationReportingMode=Warn` aendert die geworfenen Fehler nicht (beides in
# F.0-Runde 1/2 gemessen).
#
# Bewusst dieselben Sonden wie der native Lauf (scripts/native-probe.sh): was der Agent nicht
# ausfuehrt, kann er nicht aufzeichnen — die erzeugten Metadaten waeren fuer die nicht beruehrte
# Flaeche still unvollstaendig.
FROM native-build AS native-agent

# installDist liefert den Laufzeit-Klassenpfad, den der Agent instrumentieren soll.
RUN gradle --no-daemon :adapters:driving:cli:installDist

# Audit einschalten (LN-027, `logging.audit`, Default false). Zweck ist NICHT die Metadatenerhebung,
# sondern der DECKUNGSNACHWEIS: eine Zeile je ausgefuehrter Operation. Fehlt eine erwartete Flaeche
# im Audit-Log, wurde sie nicht getraced — und das faellt maschinell auf statt geglaubt zu werden.
# Praezedenz aus F.0: `calib-schema.yaml` liess `migrate` fachlich blocken (DB entstand, aber kein
# DDL) und `export flyway` beruehrt die echte Flyway-Library nie. Beide Male sah der Lauf richtig aus.
RUN printf 'logging:\n  audit:\n    enabled: true\n    file: /tmp/agent/audit.log\n' \
    > /src/.d-migrate.yaml \
    && mkdir -p /tmp/agent

# Wrapper: startet die CLI auf der JVM unter dem Agenten. native-probe.sh ruft sein "Binary" mit
# den Sondenargumenten auf — ein Skript erfuellt denselben Vertrag wie das native Binary.
# ${GRAALVM_HOME}/bin/java, NICHT das blosse `java`: seit der JAVA_HOME/GRAALVM_HOME-Trennung zeigt
# `java` auf JDK 21, und dort gibt es libnative-image-agent.so nicht — die Bibliothek liegt in
# GraalVM. Ohne diesen Pfad scheitert JEDE Sonde mit "Could not find agent library
# native-image-agent on the library path", und der Lauf erzeugt leere Konfiguration.
# Zum Kompilieren wird hier nichts gebraucht, nur zum Ausfuehren — GraalVM 25 ist dafuer richtig.
RUN printf '#!/usr/bin/env bash\nexec "${GRAALVM_HOME}/bin/java" \\\n  -agentlib:native-image-agent=config-merge-dir=/tmp/agent/config \\\n  -cp "/src/adapters/driving/cli/build/install/d-migrate/lib/*" \\\n  dev.dmigrate.cli.MainKt "$@"\n' \
    > /usr/local/bin/dmigrate-agent \
    && chmod +x /usr/local/bin/dmigrate-agent

# config-merge-dir braucht ein vorhandenes Verzeichnis; die Sonden mergen dann hinein.
#
# BEWUSST OHNE Saat-Dateien: ein frueherer Stand legte leere `reflect-config.json` usw. an. Unter
# GraalVM 25 schreibt der Agent das vereinheitlichte `reachability-metadata.json`, die Altdateien
# blieben also leer — wurden aber mitkopiert und ueberschrieben die committete Konfiguration mit
# `[]`. Eine davon (proxy-config.json) loeste zudem eine Veraltungs-Warnung des Builders aus.
RUN mkdir -p /tmp/agent/config

RUN /src/scripts/native-probe.sh /usr/local/bin/dmigrate-agent /tmp/agent/f0-report.md || true
RUN tar cf /tmp/agent-out.tar -C /tmp/agent config audit.log f0-report.md 2>/dev/null \
    || tar cf /tmp/agent-out.tar -C /tmp/agent config f0-report.md

# nosemgrep: config.semgrep.missing-user -- ephemere lokale Build-Stage (cat eines Build-Artefakts), nie ein publiziertes Runtime-Image
ENTRYPOINT ["cat", "/tmp/agent-out.tar"]

# ---- Stage: native-runtime — lauffaehiges Image mit dem NATIVEN Binary als Entrypoint ----------
#
# Spiegelt die `runtime`-Stage der Haupt-Dockerfile (`eclipse-temurin:21-jre-noble AS runtime`)
# Zug um Zug: gleicher Entrypoint `d-migrate`, `/work`-Workdir, non-root uid 10001, `mod_spatialite`.
# Damit ist dieses Image ein DROP-IN fuer `d-migrate:dev` im Sample-DB-Compose — dieselben Mounts,
# dieselbe Env, derselbe Aufruf. Zweck: die vorhandene Shell-E2E-Harness (examples/sample-db,
# make/sample-db.mk) OHNE Skript-Aenderung gegen das native Binary fahren
# (SAMPLE_DB_DMIGRATE_IMAGE=d-migrate:native-dev) und sehen, was nativ noch bricht.
#
# Basis ubuntu:24.04 (Noble): dieselbe glibc/dieselben Systembibliotheken wie die temurin-noble-
# runtime, aber ohne die JRE, die ein natives Binary nicht braucht. Der GraalVM-25-Build (Oracle
# Linux 9, glibc 2.34) laeuft vorwaertskompatibel auf Noble (glibc 2.39). NATIVE_ENTRYPOINT bleibt
# `full` (ARG-Default oben) = die volle CLI, nicht der reduzierte core-NativeMain.
FROM ubuntu:24.04 AS native-runtime-base

# mod_spatialite wie die JVM-runtime-Stage: die Spatial-Smokes (`?spatialite=true`) laden die
# Extension zur Laufzeit ueber den Standard-Library-Pfad. Ohne das Paket schlaegt VA4 fehl.
#
# `upgrade`: die Basisimages hinken den Ubuntu-Fixes hinterher; ohne den Schritt liefert ein
# Release Befunde aus, fuer die es beim Bau schon einen Fix gibt (Issue #95).
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y \
    && apt-get install -y --no-install-recommends libsqlite3-mod-spatialite \
    && rm -rf /var/lib/apt/lists/*

# non-root, uid 10001 wie die JVM-runtime; /work gehoert diesem User. Bind-Mount-Schreibzugriff
# regelt der Aufrufer per `--user $(id -u):$(id -g)` (Sample-DB: SAMPLE_DB_DMIGRATE_USER).
RUN useradd --no-create-home --uid 10001 dmigrate \
    && mkdir -p /work && chown dmigrate:dmigrate /work

WORKDIR /work
VOLUME ["/work"]

# ---- native-runtime: kompiliert das Binary selbst (lokaler Weg, `make native-runtime-build`) ----
FROM native-runtime-base AS native-runtime

# Das native Binary aus der native-build-Stage. /usr/local/bin liegt auf dem Default-PATH, also
# loest ENTRYPOINT ["d-migrate"] es genauso auf wie die JVM-runtime (dort via /opt/d-migrate/bin).
COPY --from=native-build /src/adapters/driving/cli/build/native/nativeCompile/d-migrate /usr/local/bin/d-migrate

USER dmigrate
ENTRYPOINT ["d-migrate"]
CMD ["--help"]

# ---- native-runtime-prebuilt: verpackt ein FERTIGES Binary, ohne zu kompilieren ----------------
#
# Fuer das veroeffentlichte native Container-Image (`native-container-image.yml`): dort ist das
# Binary das `linux-x64`-Release-Asset, das `native-image.yml` gebaut, gesmoked und angehaengt hat.
# Ein zweiter Compile kostete ~10 min und ~10 GB Spitzenspeicher (Issue #70) und lieferte ein
# Binary, das nicht dasselbe war wie das geprueft veroeffentlichte.
#
# Das Binary kommt ueber den benannten Build-Kontext `prebuilt` (ein Verzeichnis mit der Datei
# `d-migrate`): `docker build --build-context prebuilt=<dir> --target native-runtime-prebuilt`.
# Ohne den Kontext versucht Docker, ein Image `prebuilt` (docker.io/library) zu ziehen, und der
# Bau scheitert; `make native-runtime-from-binary` setzt ihn deshalb immer.
FROM native-runtime-base AS native-runtime-prebuilt

COPY --from=prebuilt --chmod=0755 d-migrate /usr/local/bin/d-migrate

USER dmigrate
ENTRYPOINT ["d-migrate"]
CMD ["--help"]
