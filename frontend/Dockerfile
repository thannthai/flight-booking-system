FROM node:24-bookworm-slim AS build
WORKDIR /app

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN npm install --global "$(node -p 'require("./package.json").packageManager')" \
    && pnpm install --frozen-lockfile

COPY . .
RUN pnpm build

FROM nginx:1.27-alpine
COPY --from=build /app/dist/ /usr/share/nginx/html/
COPY nginx.conf /etc/nginx/conf.d/default.conf
RUN sed -i 's|proxy_pass http://127\.0\.0\.1:8080;|proxy_pass http://backend:8080;|' /etc/nginx/conf.d/default.conf \
    && grep -qF 'proxy_pass http://backend:8080;' /etc/nginx/conf.d/default.conf
