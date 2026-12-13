# Builds everything in Docker, so the only requirement on the host is Docker.
# Results go to dist/.
#
#   make              server binaries + APK
#   make server       server binaries (after running the tests)
#   make apk          signed release APK
#   make install      build the APK and install it on the phone plugged in over USB
#   make clean        remove dist/
#   make distclean    also remove the build image and cache volumes
#
# RUN_NUMBER sets the APK's versionCode and the version 1.0.<RUN_NUMBER>. CI uses the
# GitHub run number; a local build only installs over an app with the same or a
# lower number, so pass the number of the latest release if you mix the two:
#   make apk RUN_NUMBER=42

RUN_NUMBER ?= 1
VERSION    := 1.0.$(RUN_NUMBER)
TARGETS    ?= linux/amd64 linux/arm64 linux/arm darwin/arm64

GO_IMAGE      := golang:1.26
ANDROID_IMAGE := filebrother-android-build
DIST          := $(CURDIR)/dist
OWNER         := $(shell id -u):$(shell id -g)
DOCKER_RUN    := docker run --rm -v $(CURDIR):/src:ro -v $(DIST):/out

.PHONY: all server apk android-image install clean distclean

all: server apk

$(DIST):
	mkdir -p $@

server: | $(DIST)
	$(DOCKER_RUN) \
	  -v filebrother-gomod:/go/pkg/mod -v filebrother-gocache:/root/.cache/go-build \
	  -e GOFLAGS=-buildvcs=false -e CGO_ENABLED=0 -w /src/server $(GO_IMAGE) sh -euc '\
	    go vet ./... && go test ./... ; \
	    for t in $(TARGETS); do \
	      os=$${t%/*}; arch=$${t#*/}; echo "building $$os/$$arch"; \
	      GOOS=$$os GOARCH=$$arch go build -trimpath -ldflags "-s -w -X main.version=$(VERSION)" \
	        -o /out/filebrother-server-$$os-$$arch . ; \
	    done; \
	    chown $(OWNER) /out/filebrother-server-*'

android-image:
	docker build -q -t $(ANDROID_IMAGE) -f docker/android.Dockerfile docker >/dev/null

# The sources are copied inside the container, so the build never touches the host's
# android/ directory (its local.properties points at the host's SDK).
apk: android-image | $(DIST)
	$(DOCKER_RUN) -v filebrother-gradle:/root/.gradle -e GITHUB_RUN_NUMBER=$(RUN_NUMBER) \
	  $(ANDROID_IMAGE) sh -euc '\
	    mkdir /build && tar -C /src/android -c \
	      --exclude=./local.properties --exclude=./.gradle --exclude=./.kotlin --exclude=build . \
	      | tar -C /build -x; \
	    cd /build && ./gradlew --no-daemon -q assembleRelease; \
	    $$ANDROID_HOME/build-tools/35.0.0/apksigner verify app/build/outputs/apk/release/filebrother-$(VERSION)-release.apk; \
	    cp app/build/outputs/apk/release/filebrother-$(VERSION)-release.apk /out/filebrother-$(VERSION).apk; \
	    chown $(OWNER) /out/filebrother-$(VERSION).apk'
	@echo "APK: $(DIST)/filebrother-$(VERSION).apk"

install: apk
	adb install -r $(DIST)/filebrother-$(VERSION).apk

clean:
	rm -rf $(DIST)

distclean: clean
	-docker rmi $(ANDROID_IMAGE)
	-docker volume rm filebrother-gomod filebrother-gocache filebrother-gradle
