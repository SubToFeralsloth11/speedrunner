#!/bin/sh
# Plays one run without a window: train.sh <seed> <ticks> [action]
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
if [ "$1" = drill ]; then
  exec ./gradlew --no-daemon runServer "-Pdrill=$2" --args=nogui
fi
exec ./gradlew --no-daemon runServer "-Ptrain=$2" ${3:+"-Paction=$3"} --args=nogui
