#!/bin/sh
set -e

mkdir -p /data/zyveron-music /run/nginx
chown -R www-data:www-data /data/zyveron-music

php-fpm -D
exec nginx -g "daemon off;"
