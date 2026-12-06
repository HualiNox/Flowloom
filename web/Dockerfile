# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM node:24-alpine AS builder
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . ./
ARG VITE_API_PROXY_TARGET=""
ENV VITE_API_PROXY_TARGET=${VITE_API_PROXY_TARGET}
RUN npm run build

FROM nginx:alpine
LABEL org.opencontainers.image.title="Flowloom Web" \
      org.opencontainers.image.description="Flowloom Web Console (Nginx SPA + API Proxy)" \
      org.opencontainers.image.source="https://github.com/HualiNox/Flowloom"

COPY --from=builder /src/dist /usr/share/nginx/html
COPY nginx.conf.template /etc/nginx/templates/default.conf.template

ENV CORE_UPSTREAM=http://core:8080 \
    NGINX_ENVSUBST_FILTER=CORE_UPSTREAM

EXPOSE 80
