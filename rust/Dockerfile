FROM rust:1-slim-trixie AS build
WORKDIR /src
COPY . .
RUN cargo build --release --locked -p ketchi-relay

FROM debian:trixie-slim
COPY --from=build /src/target/release/ketchi-relay /usr/local/bin/
USER nobody
EXPOSE 8787
CMD ["ketchi-relay"]
