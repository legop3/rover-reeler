# syntax=docker/dockerfile:1
# Standalone firmware build. Context is firmware/.
FROM --platform=$BUILDPLATFORM espressif/idf:v5.4.5 AS firmware
WORKDIR /controller
COPY CMakeLists.txt sdkconfig.defaults sdkconfig.keepalive.defaults ./
COPY main ./main
RUN bash -c 'source /opt/esp/idf/export.sh && idf.py set-target esp32 && idf.py build && idf.py merge-bin -o freepbxselect-gamepad.bin'
RUN mkdir -p /firmware-dist && cp build/freepbxselect-gamepad.bin build/bootloader/bootloader.bin build/partition_table/partition-table.bin build/freepbxselect_gamepad.bin /firmware-dist/

# Same hardware/config, separate build directory and HID identity.
RUN bash -c 'source /opt/esp/idf/export.sh && idf.py -B build-keyboard -DSELECT_KEYBOARD=ON build && idf.py -B build-keyboard -DSELECT_KEYBOARD=ON merge-bin -o freepbxselect-keyboard.bin'
RUN cp build-keyboard/freepbxselect-keyboard.bin build-keyboard/freepbxselect_keyboard.bin /firmware-dist/ && \
    cp build-keyboard/bootloader/bootloader.bin /firmware-dist/keyboard-bootloader.bin && \
    cp build-keyboard/partition_table/partition-table.bin /firmware-dist/keyboard-partition-table.bin

# Isolated configuration: do not change CPU frequency or tasks in normal builds.
RUN bash -c 'source /opt/esp/idf/export.sh && idf.py -B build-keepalive -DSDKCONFIG=/controller/sdkconfig.keepalive -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;sdkconfig.keepalive.defaults" -DSELECT_KEYBOARD=ON -DSELECT_KEEPALIVE=ON build && idf.py -B build-keepalive -DSDKCONFIG=/controller/sdkconfig.keepalive -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;sdkconfig.keepalive.defaults" -DSELECT_KEYBOARD=ON -DSELECT_KEEPALIVE=ON merge-bin -o freepbxselect-keyboard-keepalive.bin'
RUN cp build-keepalive/freepbxselect-keyboard-keepalive.bin build-keepalive/freepbxselect_keyboard_keepalive.bin /firmware-dist/ && \
    cp build-keepalive/bootloader/bootloader.bin /firmware-dist/keepalive-bootloader.bin && \
    cp build-keepalive/partition_table/partition-table.bin /firmware-dist/keepalive-partition-table.bin

FROM scratch AS firmware-export
COPY --from=firmware /firmware-dist/ /
