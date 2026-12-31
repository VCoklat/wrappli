#!/bin/sh
# The ad lists of AdLists.kt, worked through and put into Wrappli's assets: ads are refused from the first start on, also
# offline, and an update of Wrappli brings newer ones along. Without them (a list that does not come) Wrappli downloads
# them itself, as before.
set -eu
d=$(mktemp -d); src=manager/src/main/java/net/wzmn/wrappli/manager/AdLists.kt; to=manager/src/main/assets/adblock
rm -rf "$to"; n=0
for u in $(grep -oE 'Source\("[^"]+", "https://[^"]+"' "$src" | grep -oE 'https://[^"]+'); do
  if [ $n = 0 ]; then f=hosts; else f=rules-$n; fi
  curl -sSfL --retry 4 --retry-all-errors --max-time 120 "$u" -o "$d/$f" || { echo "::warning::$u did not come: no lists in this package"; exit 0; }
  n=$((n + 1))
done
echo "$n lists"; [ $n -ge 8 ]
WRAPPLI_SEED="$d" ./gradlew --console=plain --no-daemon -Pwrappli.minSdk=28 :webmanifest:test --rerun --tests net.wzmn.wrappli.webmanifest.SeedLists -i | grep -E "seed:|FAILED|Exception" || true
mkdir -p "$to"; cp "$d/domains.bin" "$d/rules.bin" "$d/seed.txt" "$to/"; ls -l "$to"
