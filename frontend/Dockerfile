# syntax=docker/dockerfile:1
# Frontend estatico: prepara apenas os arquivos publicos, sem toolchain no runtime.
FROM alpine:3.22 AS assets
WORKDIR /assets
COPY frontend/index.html frontend/styles.css frontend/app.js frontend/config.js ./
RUN test -s index.html && test -s app.js && test -s styles.css && test -s config.js

FROM nginx:alpine AS runtime
COPY --from=assets /assets/ /usr/share/nginx/html/
COPY frontend/default.conf.template /etc/nginx/templates/default.conf.template
COPY frontend/40-config-api.sh /docker-entrypoint.d/40-config-api.sh
RUN sed -i 's/\r$//' /docker-entrypoint.d/40-config-api.sh && chmod +x /docker-entrypoint.d/40-config-api.sh
ENV PORT=8080
ENV API_URL=http://localhost:8080
EXPOSE 8080
