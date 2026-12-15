LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := xdl_static
LOCAL_CFLAGS := -std=c11 -fPIC -O2 -fvisibility=hidden -Wno-error
LOCAL_C_INCLUDES := \
    $(LOCAL_PATH) \
    $(LOCAL_PATH)/include
LOCAL_EXPORT_C_INCLUDES := \
    $(LOCAL_PATH) \
    $(LOCAL_PATH)/include

LOCAL_SRC_FILES := \
    xdl_prefix.c \
    xdl_iterate.c \
    xdl_linker.c \
    xdl_lzma.c \
    xdl_util.c

include $(BUILD_STATIC_LIBRARY)
