FROM ghcr.io/roadrunner-server/roadrunner:3.2.0 AS roadrunner
FROM composer:2 AS composer
FROM php:8.4-cli-alpine3.23 AS base
RUN apk add --no-cache --virtual .sockets-build linux-headers \
    && docker-php-ext-install sockets \
    && apk del .sockets-build

FROM base AS build
RUN apk add --no-cache protoc unzip
COPY --from=composer /usr/bin/composer /usr/local/bin/composer
WORKDIR /app
ENV COMPOSER_ALLOW_SUPERUSER=1
COPY composer.* compiler.proto ./
COPY app ./app
RUN mkdir generated \
    && protoc --php_out=generated compiler.proto \
    && composer install --no-dev --no-interaction --prefer-dist --classmap-authoritative

FROM php:8.4-cli-alpine3.23 AS runner
RUN apk add --no-cache coreutils
COPY runner.sh /usr/local/bin/run-solution
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM base AS compiler
COPY --from=roadrunner /usr/bin/rr /usr/local/bin/rr
WORKDIR /app
COPY --from=build /app /app
COPY worker.php .rr.yaml ./
USER 65534:65534
EXPOSE 8080
CMD ["rr", "serve", "-c", ".rr.yaml"]
