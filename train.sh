#!/bin/sh
# Plays one run without a window: train.sh <seed> <ticks> [action, or - for the whole run] [setup, a file in training/setups]
# Looks for good seeds instead: train.sh scout <seconds>
# Practises fights instead: train.sh drill zombie,2xzombie,skeleton
cd "$(dirname "$0")" || exit 1
rm -rf run/world
mkdir -p run
echo 'eula=true' > run/eula.txt
cat > run/server.properties <<P
level-seed=$1
online-mode=false
difficulty=normal
view-distance=8
simulation-distance=6
spawn-protection=0
pause-when-empty-seconds=0
max-tick-time=-1
server-port=0
P
if [ "$1" = scout ]; then
  exec ./gradlew --no-daemon runServer "-Pscout=$2" --args=nogui
fi
if [ "$1" = drill ]; then
  exec ./gradlew --no-daemon runServer "-Pdrill=$2" --args=nogui
fi
[ -z "$4" ] || SETUP=$(paste -sd ';' "training/setups/$4.txt") || exit 1
export SETUP
[ "$3" = - ] && set -- "$1" "$2"
exec ./gradlew --no-daemon runServer "-Ptrain=$2" ${3:+"-Paction=$3"} --args=nogui
