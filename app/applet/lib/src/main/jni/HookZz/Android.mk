LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

ZZ_SRC := \
    source/allocator.c \
    source/interceptor.c \
    source/memory.c \
    source/stack.c \
    source/trampoline.c \
    source/zzinfo.c \
    source/zzdeps/common/memory-utils-common.c \
    source/zzdeps/linux/memory-utils-linux.c \
    source/zzdeps/posix/thread-utils-posix.c \
    source/platforms/backend-linux/memory-linux.c \
    source/platforms/backend-posix/thread-posix.c \
    source/platforms/arch-arm64/reader-arm64.c \
    source/platforms/arch-arm64/writer-arm64.c \
    source/platforms/arch-arm64/instructions.c \
    source/platforms/arch-arm64/relocator-arm64.c \
    source/platforms/arch-arm64/regs-arm64.c \
    source/platforms/backend-arm64/interceptor-arm64.c \
    source/platforms/backend-arm64/thunker-arm64.c \
    source/platforms/backend-arm64/interceptor-template-arm64.s

LOCAL_MODULE := hookzz
LOCAL_CFLAGS := -Wno-error -Wno-implicit-function-declaration -Wno-int-conversion -Wno-incompatible-function-pointer-types
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include $(LOCAL_PATH)/source
LOCAL_EXPORT_C_INCLUDES := $(LOCAL_PATH)/include
LOCAL_SRC_FILES := $(ZZ_SRC)

include $(BUILD_STATIC_LIBRARY)
