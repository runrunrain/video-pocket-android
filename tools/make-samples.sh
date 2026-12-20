#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../app/src/main/assets"
for h in 360 720 1080; do
  w=$((h*16/9))
  ffmpeg -y -hide_banner -loglevel error -filter_threads 1 -f lavfi -i "testsrc2=size=${w}x${h}:rate=24" -t 5 \
    -vf "drawtext=text='${h}p - VIDEO POCKET TEST':x=(w-tw)/2:y=(h-th)/2:fontsize=$((h/13)):fontcolor=white:box=1:boxcolor=black@0.7:boxborderw=12" \
    -c:v libx264 -threads 2 -profile:v baseline -level 4.0 -crf 25 -pix_fmt yuv420p -movflags +faststart "sample-${h}p.mp4"
  ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height -of csv=p=0 "sample-${h}p.mp4"
done
