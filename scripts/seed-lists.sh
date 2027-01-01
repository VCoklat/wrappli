#!/bin/sh
# The ad lists of AdLists.kt, worked through and put into Wrappli's assets: ads are refused from the first start on, also
# offline, and an update of Wrappli brings newer ones along. Without them (a list that does not come) Wrappli downloads
# them itself, as before.
set -eu
d=$(mktemp -d); src=manager/src/main/java/net/wzmn/wrappli/manager/AdLists.kt; to=manager/src/main/assets/adblock
rm -rf "$to"; n=0
for u in $(grep -oE 'Source\("[^"]+", "https://[^"]+"' "$src" | grep -oE 'https://[^"]+'); do
  if [ $n = 0 ]; then f=hosts; else f=rules-$n; fi
  more=; [ $n != 0 ] || more=$(sed -n '/HOSTS_ELSEWHERE/,/^    )/p' "$src" | grep -oE 'https://[^"]+')
  ok=; for x in "$u" $more; do
    curl -sSfL --retry 2 --retry-all-errors --max-time 120 "$x" -o "$d/$f" && [ "$(wc -c < "$d/$f")" -gt 1000 ] && { ok=1; echo "$x: $(wc -c < "$d/$f") bytes"; break; }
  done
  [ -n "$ok" ] || { echo "::warning::$u did not come: no lists in this package"; exit 0; }
  n=$((n + 1))
done
echo "$n lists"; [ $n -ge 8 ]
WRAPPLI_SEED="$d" ./gradlew --console=plain --no-daemon -Pwrappli.minSdk=28 :webmanifest:test --rerun --tests net.wzmn.wrappli.webmanifest.SeedLists -i | grep -E "seed:|FAILED|Exception" || true
mkdir -p "$to"; cp "$d/seed.txt" "$to/"
# (8 MB: what the phone needs in memory to unpack them, once for each version of Wrappli)
for f in domains rules; do xz -k --format=xz --check=crc32 --lzma2=preset=9e,dict=8MiB,lc=1,lp=2,pb=2 -c "$d/$f.bin" > "$to/$f.bin.xz"; xz -dc "$to/$f.bin.xz" | cmp - "$d/$f.bin"; done; ls -l "$to"
