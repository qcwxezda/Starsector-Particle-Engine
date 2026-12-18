#!/bin/sh

copy_dir="${PROJECT_NAME:-${PWD##*/}}"
rm -f "${copy_dir}.zip"
zip -r "${copy_dir}.zip" . \
  -x "*.bat" \
  -x "*.iml" \
  -x "*.gitignore" \
  -x "*.rcj" \
  -x "*.zip" \
  -x "zip.sh" \
  -x ".git/*" \
  -x ".github/*" \
  -x ".idea/*" \
  -x "screenshots/*" \
  -x "out/*"