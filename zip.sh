#!/bin/sh

copy_dir="${PWD##*/}"
rm -f "${copy_dir}.zip"
zip -r "${copy_dir}.zip" . \
  -x "*.bat" \
  -x "*.iml" \
  -x "*.gitignore" \
  -x "*.rcj" \
  -x ".git/*" \
  -x ".idea/*" \
  -x "screenshots/*" \
  -x "out/*" \
  -x "${copy_dir}.zip"