LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := vx_lsplant
LOCAL_SRC_FILES := lsplant.cc
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include $(LOCAL_PATH)
LOCAL_CPPFLAGS := -std=c++23 -frtti -fexceptions -Wall -Wno-unused-parameter -Wno-gnu-string-literal-operator-template
LOCAL_STATIC_LIBRARIES := dex_builder_static xdl_static dobby_static
LOCAL_LDLIBS := -llog -latomic -lz
include $(BUILD_SHARED_LIBRARY)
