#!/bin/sh
set -e

mkdir -p /data/zyveron-flix /run/nginx
chown -R www-data:www-data /data/zyveron-flix

php-fpm -D
exec nginx -g "daemon off;"
