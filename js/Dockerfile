FROM node:26-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY tsconfig.json ./
COPY src ./src
RUN npm run build && npm prune --omit=dev --ignore-scripts --no-audit --no-fund

FROM node:26-alpine AS runner
WORKDIR /app
RUN apk add --no-cache coreutils
COPY --from=build /app/node_modules ./node_modules
COPY runner.sh /usr/local/bin/run-solution
ENV NODE_PATH=/app/node_modules
USER node
ENTRYPOINT ["/usr/bin/timeout", "--signal=TERM", "--kill-after=1s"]

FROM node:26-alpine AS compiler
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY compiler.proto ./
USER 65534:65534
EXPOSE 8080 8081
CMD ["node", "dist/server.js"]
