#!/bin/sh
# Riassume il registro della sonda. Uso: sh tools/presence-probe/summary.sh events.csv
# Il tempo è quello dal boot: un riavvio del telefono azzera il conto e si vede come intervallo separato.
set -eu
tr -d '\r' < "$1" | awk -F';' '
  function report() {
    if (n < 2) return
    h = (last - first) / 3600000
    printf "%.2f h, %d battiti, vuoto massimo %.0f s", h, n, gap / 1000
    if (h > 0) printf ", batteria %d%% -> %d%% (%.2f punti/ora)", b0, b1, (b0 - b1) / h
    printf "\n"
  }
  function reset() { n = 0; gap = 0 }
  $1 + 0 < prev { report(); reset() }
  { prev = $1 + 0 }
  $3 ~ /^ALIVE/ {
    split($3, a, " "); level = a[2] + 0
    if (n == 0) { first = $1; b0 = level } else if ($1 - last > gap) gap = $1 - last
    last = $1; b1 = level; n++; state[a[3]]++; next
  }
  { split($3, a, " "); count[a[1]]++ }
  $3 == "SERVICE_STOPPED" { report(); reset() }
  END {
    report()
    for (s in state) printf "  %s: %d battiti\n", s, state[s]
    for (e in count) printf "  %s: %d\n", e, count[e]
  }'
