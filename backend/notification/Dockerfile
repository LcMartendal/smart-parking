# Contexto de build: raiz do repositório (precisa de contracts/)
FROM node:22-alpine AS build
WORKDIR /build
COPY backend/notification/package*.json ./
RUN npm ci --no-audit --no-fund || npm install --no-audit --no-fund
COPY backend/notification/tsconfig.json ./
COPY backend/notification/src ./src
COPY backend/notification/test ./test
RUN npm run build && npm prune --omit=dev

FROM node:22-alpine
WORKDIR /app
ENV NODE_ENV=production CONTRATOS_DIR=/contracts
COPY --from=build /build/node_modules ./node_modules
COPY --from=build /build/dist ./dist
COPY backend/notification/package.json ./
COPY contracts /contracts
EXPOSE 3000
# liveness: qualquer resposta HTTP serve (banco fora dá 503 e não deve reiniciar o contêiner); processo travado não responde
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=5 \
  CMD wget -q -S -O /dev/null http://127.0.0.1:3000/health 2>&1 | grep -q "HTTP/" || exit 1
CMD ["node", "dist/src/main.js"]
