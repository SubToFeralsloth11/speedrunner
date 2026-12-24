#!/bin/sh
# Plays many runs on GitHub and brings the logs back: online.sh <folder> [seeds=..] [ticks=..] [action=..] [setup=..] [drill=..]
cd "$(dirname "$0")/.." || exit 1
out=$1; shift
branch=$(git branch --show-current)
for pair in "$@"; do set -- "$@" -f "$pair"; shift; done
url=$(gh workflow run training.yml --ref "$branch" "$@" 2>&1) || { echo "$url"; exit 1; }
id=$(echo "$url" | grep -oE 'runs/[0-9]+' | cut -d/ -f2)
if [ -z "$id" ]; then sleep 8; id=$(gh run list -w training.yml -L 1 --json databaseId -q '.[0].databaseId'); fi
echo "run $id"
gh run watch "$id" -i 20 > /dev/null 2>&1
rm -rf "$out"; mkdir -p "$out"
gh run download "$id" -D "$out" -p 'logs-*'
python3 training/report.py "$out"
