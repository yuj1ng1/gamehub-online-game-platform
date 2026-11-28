FROM node:20-alpine AS frontend-build
WORKDIR /build
RUN npm install --global pnpm@9.15.9
COPY frontend/package.json frontend/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY frontend/ ./
RUN pnpm build

FROM nginx:1.27-alpine
COPY --from=frontend-build /build/dist/ /usr/share/nginx/html/
