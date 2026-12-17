STORE_ID := tunnl

.PHONY: run build test deps clean distclean

# Native OpenVPN 3 core, asio, fmt, lz4 and a static OpenSSL for arm64 (pinned in native/deps.sh).
deps:
	./native/deps.sh

run: deps
	flutter pub get && flutter run

build: deps
	flutter pub get && flutter build apk --release --target-platform android-arm64

test:
	flutter analyze

clean:
	flutter clean
	rm -rf dist

# Also removes the fetched native sources and the OpenSSL build (refetched by `make deps`).
distclean: clean
	rm -rf native/third_party

# deploy, release, bump, store-check, store-meta, version
include store.mk
