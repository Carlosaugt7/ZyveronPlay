#!/bin/sh
set -e

mkdir -p /data/zyveron-music /tmp/zm_audio_cache /run/nginx
chown -R www-data:www-data /data/zyveron-music /tmp/zm_audio_cache

php-fpm -D
exec nginx -g "daemon off;"
