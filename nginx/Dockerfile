FROM node:22-alpine AS frontend-build
WORKDIR /build
RUN corepack enable
COPY frontend/package.json frontend/pnpm-lock.yaml ./
RUN pnpm --version && pnpm install --frozen-lockfile
COPY frontend/ ./
RUN pnpm build

FROM nginx:1.30.8-alpine
COPY --from=frontend-build /build/dist/ /usr/share/nginx/html/
