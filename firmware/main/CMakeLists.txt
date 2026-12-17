idf_component_register(SRCS "main.c" "keepalive.c" INCLUDE_DIRS "." REQUIRES bt nvs_flash esp_driver_gpio esp_driver_ledc esp_timer esp_hw_support)
target_compile_definitions(${COMPONENT_LIB} PRIVATE REELER_BUILD=${REELER_BUILD})
