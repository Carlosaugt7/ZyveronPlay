FROM php:8.2-fpm-alpine

RUN apk add --no-cache nginx sqlite-dev sqlite-libs libpng-dev libjpeg-turbo-dev libwebp-dev freetype-dev curl-dev \
    && docker-php-ext-configure gd --with-freetype --with-jpeg --with-webp \
    && docker-php-ext-install -j$(nproc) gd pdo_sqlite

COPY Painel/ /var/www/html/
COPY docker/nginx.conf /etc/nginx/http.d/default.conf
COPY docker/php-custom.ini /usr/local/etc/php/conf.d/zyveron.ini
COPY docker/php-fpm-pool.conf /usr/local/etc/php-fpm.d/zz-zyveron.conf
COPY docker/entrypoint.sh /entrypoint.sh

RUN chmod +x /entrypoint.sh \
    && mkdir -p /data/zyveron-flix /run/nginx \
    && chown -R www-data:www-data /var/www/html /data/zyveron-flix

ENV ZYVERON_PRIVATE_DIR=/data/zyveron-flix
ENV ZYVERON_ALLOW_HTTP=1

EXPOSE 80

ENTRYPOINT ["/entrypoint.sh"]
