# syntax=docker/dockerfile:1
# SASI web: builds the React app, then serves it with nginx (HTTPS, the /api proxy, security headers).
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# some source files are owner-only on a developer machine; the web server must be able to read the result
RUN npm run build && chmod -R a+rX dist

FROM nginxinc/nginx-unprivileged:1.31.7-alpine
# pick up OS security fixes published since the base image was built
USER root
RUN apk upgrade --no-cache
USER 101
COPY nginx/http.conf /etc/nginx/conf.d/default.conf
COPY nginx/https.conf nginx/security-headers.conf /etc/nginx/sms/
COPY --chmod=755 nginx/enable-tls.sh /docker-entrypoint.d/40-enable-tls.sh
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 8080 8443
HEALTHCHECK --interval=30s --timeout=3s --retries=3 CMD wget -qO /dev/null http://127.0.0.1:8080/nginx-health || exit 1
