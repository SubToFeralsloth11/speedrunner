#!/bin/sh
# Cuts a clip out of a filmed run, also across its parts of 240 seconds: cut.sh <film, like /tmp/film/run1> <start in seconds> <length> <out.mp4> [second of the picture]
part=$(($2 / 240)); list=$(mktemp); from=$(($2 % 240)); left=$3
while [ "$left" -gt 0 ] && [ -f "$1-$part.mp4" ]; do
  take=$((240 - from)); [ "$take" -gt "$left" ] && take=$left
  printf "file '%s'\ninpoint %s\noutpoint %s\n" "$1-$part.mp4" "$from" "$((from + take))" >> "$list"
  left=$((left - take)); from=0; part=$((part + 1))
done
ffmpeg -y -loglevel error -f concat -safe 0 -i "$list" -c:v libx264 -preset medium -crf 25 -pix_fmt yuv420p -movflags +faststart -an "$4"
ffmpeg -y -loglevel error -ss "${5:-1}" -i "$4" -frames:v 1 -q:v 4 "${4%.mp4}.jpg"
rm "$list"
ffprobe -v error -show_entries format=duration,size -of csv=p=0 "$4"
