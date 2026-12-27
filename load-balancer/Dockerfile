# Builds the web app and puts only the finished files into the NGINX image. The build context is the root of the
# repository, because the legal texts are outside web/. The .dockerignore there lets in only what is copied here.
FROM node:24.24.0-alpine3.24 AS build
ENV NG_CLI_ANALYTICS=false
WORKDIR /build/web
COPY web/package.json web/package-lock.json ./
# npm waits 5 minutes for a connection that has stalled. This gives up sooner and tries again.
RUN --mount=type=cache,target=/root/.npm npm ci --fetch-timeout=30000 --fetch-retries=5
COPY legal ../legal
COPY web ./
RUN npm run build
# Without the placeholder the browser would refuse every style that the app adds, so the build stops here instead.
RUN cd dist/safesend-web/browser \
  && find . -name '*.map' -delete \
  && grep -qi 'ngCspNonce="CSP_NONCE_PLACEHOLDER"' index.html \
  && test -s legal/terms.md && test -s legal/privacy.md \
  && chmod -R a+rX .

# load-balancer/test.sh uses the image of this line too. nginx.conf is not copied: Compose mounts it.
FROM nginx:1.30.9-alpine
COPY --from=build /build/web/dist/safesend-web/browser /srv/safesend-web
USER 101:101
