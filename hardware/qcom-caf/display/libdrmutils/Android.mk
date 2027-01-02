LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)

LOCAL_MODULE                  := libdrmutils
LOCAL_VENDOR_MODULE           := true
LOCAL_MODULE_TAGS             := optional
LOCAL_C_INCLUDES              := external/libdrm \
                                 $(SOONG_OUT_DIR)/.intermediates/vendor/lineage/build/soong/generated_kernel_includes/gen/usr/include
LOCAL_SHARED_LIBRARIES        := libdrm libdl
LOCAL_CFLAGS                  := -DLOG_TAG=\"DRMUTILS\" -Wall -std=c++11 -Werror -fno-operator-names -Wno-error
LOCAL_CLANG                   := true
LOCAL_ADDITIONAL_DEPENDENCIES := $(SOONG_OUT_DIR)/.intermediates/vendor/lineage/build/soong/generated_kernel_includes/gen/$(if $(wildcard vendor/lineage/config/evolution.mk),.dummy_dep,generated.headers_hash)
LOCAL_SRC_FILES               := drm_master.cpp drm_res_mgr.cpp drm_lib_loader.cpp

include $(BUILD_SHARED_LIBRARY)
