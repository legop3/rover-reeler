# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM espressif/idf:v5.4.5 AS firmware
ARG REELER_BUILD=0
WORKDIR /controller
COPY CMakeLists.txt sdkconfig.defaults ./
COPY main ./main
RUN bash -c 'source /opt/esp/idf/export.sh && idf.py set-target esp32 && idf.py -DREELER_BUILD="$REELER_BUILD" build && idf.py -DREELER_BUILD="$REELER_BUILD" merge-bin -o reeler-controller.bin'
RUN mkdir -p /firmware-dist && \
    cp build/reeler-controller.bin "/firmware-dist/reeler-controller-1.0.0-dev.$REELER_BUILD.bin" && \
    cp build/reeler_controller.bin "/firmware-dist/reeler-controller-1.0.0-dev.$REELER_BUILD-app.bin" && \
    cp build/bootloader/bootloader.bin build/partition_table/partition-table.bin /firmware-dist/
FROM scratch AS firmware-export
COPY --from=firmware /firmware-dist/ /
